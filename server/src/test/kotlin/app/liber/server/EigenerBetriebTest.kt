package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsKonten
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.Werkzeuge
import app.liber.server.bibliothek.braucht
import app.liber.server.fortschritt.EigeneFortschritte
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.KontenDb
import app.liber.server.lesen.PubProxy
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.anbieter.AnbieterCache
import app.liber.server.verwaltung.anbieter.anbieterHttp
import app.liber.server.vorschlag.OpenLibraryQuelle
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Art
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.Geraet
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenStand
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import io.ktor.server.application.Application
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task 15b: `LIBER_BACKEND=nativ` + `LIBER_KONTEN=eigen` aus [serverTeileBauen] – eigene Konten, Fortschritt,
 * Verwaltung und Anbieter, ohne einen einzigen ABS-Aufruf. `abs` + `eigen` warnt und bleibt `abs`.
 */
class EigenerBetriebTest {
    private val ordner: Path = Files.createTempDirectory("liber-eigen")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecher: Path = Files.createDirectories(medien.resolve("buecher"))
    private val hoer: Path = Files.createDirectories(medien.resolve("hoerbuecher"))
    private val state: Path = Files.createDirectories(ordner.resolve("state"))

    /** Erster Admin aus einer Datei (`name:passwort`), wie auf einer Prüfinstanz. */
    private val adminDatei: Path = ordner.resolve("erster-admin").also {
        Files.writeString(it, "admin1:geheim-admin1\n")
        Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
    }

    private val gebaut = mutableListOf<ServerTeile>()

    @AfterTest
    fun aufraeumen() {
        gebaut.forEach { schliessen(it) }
        ordner.toFile().deleteRecursively()
    }

    private fun schliessen(t: ServerTeile) {
        t.abgleich?.stoppen()
        t.nativ?.stoppen()
        t.anfragen?.close()
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    /** Jeder Aufruf an ABS zählt; ABS antwortet immer 500. */
    private val absAufrufe = AtomicInteger()
    private val absPfade: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Was die Anbieter-Engine gesehen hat (Host und Query, ohne Antwort). */
    private val anbieterUrls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun http() = ServerHttp(
        abs = AbsClient.httpClient(MockEngine { req ->
            absAufrufe.incrementAndGet()
            absPfade += req.url.encodedPath
            respond("", HttpStatusCode.InternalServerError)
        }),
        // Shelfmark liefert leer: keine Aktivität, keine Funde.
        shelfmark = ShelfmarkClient.httpClient(MockEngine { req ->
            if ("activity" in req.url.encodedPath) respond("""{"status":{}}""", HttpStatusCode.OK, json)
            else respond("""{"books":[]}""", HttpStatusCode.OK, json)
        }),
        // Eine leere Antwort, die zu allen vier Anbietern passt.
        anbieter = anbieterHttp(MockEngine { req ->
            anbieterUrls += req.url.toString()
            respond("""{"docs":[],"items":[],"products":[],"results":[],"resultCount":0,"totalItems":0}""", HttpStatusCode.OK, json)
        }),
        coverVorschau = CoverVorschau.httpClient(MockEngine { throw java.io.IOException("weg") }),
        openLibrary = OpenLibraryQuelle.httpClient(MockEngine { respond("""{"docs":[],"works":[]}""", HttpStatusCode.OK, json) }),
    )

    /** Readium-Mock wie in `PubProxyTest`: jede Ressource ist ein kleines PNG. */
    private val pubProxy = PubProxy(
        { "http://127.0.0.1:15080/webpub" },
        HttpClient(MockEngine { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png")) }),
    )

    private fun env(vararg extra: Pair<String, String>): Map<String, String> = mapOf(
        "LIBER_PORT" to "0",
        "ABS_URL" to "http://abs.test",
        "SHELFMARK_URL" to "http://shelfmark.test",
        "OPENLIBRARY_URL" to "http://openlibrary.test",
        "MEDIEN_DIR" to medien.toString(),
        "CACHE_DIR" to ordner.resolve("cache").toString(),
        "STATE_DIR" to state.toString(),
    ) + extra

    private val eigen = arrayOf("LIBER_BACKEND" to "nativ", "LIBER_KONTEN" to "eigen")

    private fun bauen(vararg extra: Pair<String, String>): ServerTeile =
        serverTeileBauen(Einstellungen.ausUmgebung(env(*extra)), http()) { pubProxy }.also { gebaut += it }

    private fun eigenBauen(vararg extra: Pair<String, String>): ServerTeile =
        bauen(*eigen, "LIBER_ERSTER_ADMIN_DATEI" to adminDatei.toString(), *extra)

    /** Ein EPUB und ein Hörbuch aus zwei Spuren. */
    private fun medienAnlegen(mitAudio: Boolean = true) {
        TestMedien.epub(buecher.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
        if (mitAudio) {
            val weg = Files.createDirectories(hoer.resolve("Hans Autor/Langer Weg"))
            for (n in 1..2) {
                TestMedien.audio(
                    weg.resolve("0$n.mp3"), sekunden = 2.0,
                    tags = mapOf("title" to "Teil $n", "album" to "Langer Weg", "artist" to "Hans Autor", "track" to "$n"),
                )
            }
        }
    }

    private fun scannen(t: ServerTeile) = runBlocking { assertNotNull(t.nativ).scanner.vollscan() }

    private suspend fun ApplicationTestBuilder.anmelden(name: String = "admin1", passwort: String = "geheim-$name", geraet: String = "Testgeraet/1.0"): String {
        val r = client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, geraet)
            setBody("""{"benutzer":"$name","passwort":"$passwort"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(AnmeldeAntwort.serializer(), r.bodyAsText()).token
    }

    /** Antwort muss 2xx sein; sonst mit URL, Code und Text rot. */
    private suspend fun HttpResponse.ok(): HttpResponse {
        assertTrue(status.isSuccess(), "${call.request.method.value} ${call.request.url.encodedPath}: $status ${bodyAsText()}")
        return this
    }

    private suspend fun ApplicationTestBuilder.bibliothek(token: String): List<BuchKurz> {
        val r = client.get("/api/bibliothek") { bearerAuth(token) }.ok()
        return LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.kontoAnlegen(admin: String, name: String, aendern: Boolean) {
        client.post("/api/verwaltung/konten") {
            bearerAuth(admin)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"$name","passwort":"geheim-$name","admin":false,"aendern":$aendern,"loeschen":false,"hochladen":false}""")
        }.also { assertEquals(HttpStatusCode.Created, it.status, it.bodyAsText()) }
    }

    /** Fängt die Log-Zeilen von [logger] ab (Stufe und Text), ab DEBUG. */
    private fun <T> mitLog(logger: org.slf4j.Logger, block: () -> T): Pair<T, List<Pair<Level, String>>> {
        val l = logger as Logger
        val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }
        val stufe = l.level
        l.level = Level.DEBUG
        l.addAppender(mitschnitt)
        try {
            return block() to mitschnitt.list.map { it.level to it.formattedMessage }
        } finally {
            l.detachAppender(mitschnitt)
            l.level = stufe
        }
    }

    private val mainLog = LoggerFactory.getLogger("app.liber.server.Main")

    @Test
    fun keinAbsAufruf() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        medienAnlegen()
        val t = eigenBauen()
        assertEquals(BackendArt.NATIV, t.backend.art)
        assertIs<EigeneKonten>(t.backend.konten)
        assertIs<EigeneFortschritte>(t.backend.fortschritte)
        assertNull(t.verwaltung, "keine ABS-Verwaltung unter eigen")
        assertNull(t.rechte)
        assertNull(t.schatten)
        t.starten()
        scannen(t)
        testApplication {
            application { liber(t) }
            // Anmelden: App und Web.
            val token = anmelden()
            val web = client.post("/api/web/anmelden") {
                contentType(ContentType.Application.Json)
                header("X-Liber-Web", "1")
                header(HttpHeaders.UserAgent, "Testbrowser/1.0")
                setBody("""{"benutzer":"admin1","passwort":"geheim-admin1"}""")
            }.ok()
            val cookie = assertNotNull(web.headers[HttpHeaders.SetCookie]).substringBefore(';')
            client.get("/api/web/ich") { header(HttpHeaders.Cookie, cookie) }.ok()
            client.get("/api/bibliothek") { header(HttpHeaders.Cookie, cookie) }.ok()

            // Lesen.
            val liste = bibliothek(token)
            val epub = liste.single { it.format != BuchFormat.HOERBUCH }.id
            val hb = liste.single { it.format == BuchFormat.HOERBUCH }.id
            client.get("/api/buch/$epub") { bearerAuth(token) }.ok()
            client.get("/api/buch/$epub/datei") { bearerAuth(token) }.ok()
            client.get("/api/buch/$hb/hoerbuch") { bearerAuth(token) }.ok()
            client.get("/api/buch/$hb/spur/0") { bearerAuth(token) }.ok()
            client.put("/api/buch/$epub/fortschritt") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody("""{"anteil":0.5,"locator":null}""")
            }.ok()
            val f = client.get("/api/buch/$epub/fortschritt") { bearerAuth(token) }.ok()
            assertEquals(HttpStatusCode.OK, f.status, "Fortschritt steht in liber.db")
            client.get("/api/weiter") { bearerAuth(token) }.ok()
            client.get("/api/verlauf") { bearerAuth(token) }.ok()
            client.get("/api/suche?q=Leuchtfeuer") { bearerAuth(token) }.ok()

            // Verwaltung.
            client.get("/api/verwaltung/rechte") { bearerAuth(token) }.ok()
            kontoAnlegen(token, "leser1", aendern = false)
            val stand = LiberJson.decodeFromString(
                MetadatenStand.serializer(),
                client.get("/api/verwaltung/buch/$epub/metadaten") { bearerAuth(token) }.ok().bodyAsText(),
            )
            client.put("/api/verwaltung/buch/$epub/metadaten") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody("""{"titel":"Das Leuchtfeuer (neu)","autoren":["Ada Beispiel"],"reihe":null,"reihenNummer":null,"beschreibung":null,"stand":${stand.stand}}""")
            }.ok()
            client.get("/api/verwaltung/buch/$epub/treffer?anbieter=openlibrary&titel=Leuchtfeuer") { bearerAuth(token) }.ok()
            client.post("/api/verwaltung/scan") { bearerAuth(token) }.ok()
            client.get("/api/verwaltung/uebersicht") { bearerAuth(token) }.ok()
            // Cover: Das Test-EPUB hat keins (404) oder liefert eins; nie über ABS.
            val cover = client.get("/api/buch/$epub/cover") { bearerAuth(token) }.status
            assertTrue(cover == HttpStatusCode.OK || cover == HttpStatusCode.NotFound, "Cover: $cover")
            client.get("/api/vorschlaege") { bearerAuth(token) }.ok()
            client.get("/api/anfragen") { bearerAuth(token) }.ok()

            // Konto, Löschen, Abmelden.
            client.get("/api/konto/geraete") { bearerAuth(token) }.ok()
            client.delete("/api/buch/$hb") { bearerAuth(token) }.ok()
            client.post("/api/abmelden") { bearerAuth(token) }.ok()
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek") { bearerAuth(token) }.status)
        }
        assertEquals(0, absAufrufe.get(), "ABS aufgerufen: $absPfade")
    }

    @Test
    fun ohneKontoStartAbbruch() {
        val e = assertFailsWith<IllegalStateException> { bauen(*eigen) }
        assertTrue("LIBER_ERSTER_ADMIN_DATEI" in e.message.orEmpty(), e.message)
        assertEquals(0, absAufrufe.get())
    }

    @Test
    fun absMitEigenWarnt() {
        val (t, log) = mitLog(mainLog) {
            bauen("LIBER_BACKEND" to "abs", "LIBER_KONTEN" to "eigen", "LIBER_SCHATTEN" to "1")
        }
        assertTrue(
            log.any { (stufe, text) -> stufe == Level.WARN && text == "LIBER_KONTEN=eigen wirkt nur mit LIBER_BACKEND=nativ" },
            log.toString(),
        )
        // Danach gilt `abs` (wie 0.9.0): ABS-Konten und ABS-Verwaltung, Scanner nach der Etappe-1-Regel.
        assertEquals(BackendArt.ABS, t.backend.art)
        assertIs<AbsKonten>(t.backend.konten)
        assertNotNull(t.verwaltung)
        assertNull(t.eigen)
        assertFalse(assertNotNull(t.nativ).scanner.eigeneRegeln, "Schatten unter abs ohne eigene Regeln")
    }

    @Test
    fun fortschrittLokalBeimStart() {
        medienAnlegen(mitAudio = false)
        val erst = eigenBauen()
        scannen(erst)
        val anfragen = assertNotNull(erst.anfragen)
        val adminId = assertNotNull(KontenDb(anfragen).nachName("admin1")).first.id
        val buchId = BibliothekDb(anfragen).alle().single().id
        // Ein Stand aus dem Hybrid (fortschritt_lokal, ABS-Benutzer-ID = spätere Konto-ID).
        BibliothekDb(anfragen).lokalSetzen(adminId, Lesestand(buchId, 0.4, "lok", fertig = false, fertigAm = null, sekunden = null, aktualisiert = 5000))
        assertNull(FortschrittDb(anfragen).von(adminId, buchId))
        schliessen(erst)
        gebaut.remove(erst)

        val (zweit, log) = mitLog(mainLog) { eigenBauen() }
        val f = assertNotNull(FortschrittDb(assertNotNull(zweit.anfragen)).von(adminId, buchId), "lokaler Stand nicht übernommen")
        assertEquals(0.4, f.anteil)
        assertEquals("lok", f.locator)
        assertTrue(log.any { (stufe, text) -> stufe == Level.INFO && "fortschritt_lokal" in text && "1" in text }, log.toString())
    }

    @Test
    fun abgemeldetesGeraetLiestKeinEpubWeiter() {
        medienAnlegen(mitAudio = false)
        val t = eigenBauen()
        scannen(t)
        testApplication {
            application { liber(t) }
            val a = anmelden(geraet = "Testgeraet-A/1.0")
            val b = anmelden(geraet = "Testgeraet-B/1.0")
            val epub = bibliothek(b).single().id
            // B liest gerade: Konto-Cache und PubProxy-Zuordnung sind warm.
            client.get("/api/buch/$epub/pub/bild.png") { bearerAuth(b) }.ok()
            assertTrue(b in pubProxy.schluesselImSpeicher())

            val geraete = LiberJson.decodeFromString(
                ListSerializer(Geraet.serializer()),
                client.get("/api/konto/geraete") { bearerAuth(a) }.ok().bodyAsText(),
            )
            val idB = geraete.single { !it.diesesGeraet }.id
            assertEquals(HttpStatusCode.NoContent, client.delete("/api/konto/geraete/$idB") { bearerAuth(a) }.status)

            assertFalse(b in pubProxy.schluesselImSpeicher(), "Zuordnung des abgemeldeten Geräts bleibt im PubProxy")
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/buch/$epub/pub/bild.png") { bearerAuth(b) }.status)
            client.get("/api/buch/$epub/pub/bild.png") { bearerAuth(a) }.ok()
        }
        assertEquals(0, absAufrufe.get(), "ABS aufgerufen: $absPfade")
    }

    @Test
    fun uebersichtNachRechtUndBibliothekFuerJedesKonto() {
        medienAnlegen(mitAudio = false)
        val t = eigenBauen()
        scannen(t)
        testApplication {
            application { liber(t) }
            val admin = anmelden()
            kontoAnlegen(admin, "leser1", aendern = true)
            kontoAnlegen(admin, "leser2", aendern = false)
            val l1 = anmelden("leser1")
            val l2 = anmelden("leser2")
            // Jedes aktive Konto sieht die Bibliothek (KontoZugang), nicht nur Admins.
            assertEquals(1, bibliothek(l1).size)
            assertEquals(1, bibliothek(l2).size)
            assertEquals(HttpStatusCode.OK, client.get("/api/verwaltung/uebersicht") { bearerAuth(l1) }.status)
            assertEquals(HttpStatusCode.Forbidden, client.get("/api/verwaltung/uebersicht") { bearerAuth(l2) }.status)
        }
    }

    @Test
    fun bremseNurUnterEigen() {
        val t = eigenBauen()
        var app: Application? = null
        testApplication {
            application { liber(t); app = this }
            val admin = anmelden()
            val zufall = SecureRandom()
            fun fremd(): String = ByteArray(32).also { zufall.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            repeat(20) {
                assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek") { bearerAuth(fremd()) }.status)
            }
            val gebremst = client.get("/api/bibliothek") { bearerAuth(fremd()) }
            assertEquals(HttpStatusCode.TooManyRequests, gebremst.status)
            assertNotNull(gebremst.headers[HttpHeaders.RetryAfter])
            // Ein gültiger Token wird nie gebremst.
            assertEquals(HttpStatusCode.OK, client.get("/api/bibliothek") { bearerAuth(admin) }.status)
        }
        assertTrue(assertNotNull(app).attributes.contains(ANMELDEBREMSE))
        schliessen(t)
        gebaut.remove(t)

        // Hybrid wie 0.9.0: keine Bremse in der Anwendung.
        val h = bauen("LIBER_BACKEND" to "nativ")
        testApplication {
            application { liber(h); app = this }
            client.get("/api/status")
        }
        assertFalse(assertNotNull(app).attributes.contains(ANMELDEBREMSE))
    }

    @Test
    fun eigeneRegelnNurUnterEigen() {
        val h = bauen("LIBER_BACKEND" to "nativ")
        assertFalse(assertNotNull(h.nativ).scanner.eigeneRegeln, "Hybrid: Etappe-1-Regel")
        assertNull(h.eigen)
        schliessen(h)
        gebaut.remove(h)
        val e = eigenBauen()
        assertTrue(assertNotNull(e.nativ).scanner.eigeneRegeln, "eigen: Ignorierliste nach Wurzel und Grösse")
    }

    @Test
    fun anbieterCacheBeimStartAufgeraeumt() {
        val t = eigenBauen()
        val db = assertNotNull(t.anfragen)
        AnbieterCache(db, uhr = { 0L }).ablegen("openlibrary", "alt", emptyList())
        AnbieterCache(db).ablegen("openlibrary", "frisch", emptyList())
        t.starten()
        val schluessel = synchronized(db) {
            db.verbindung.createStatement().use { st ->
                st.executeQuery("SELECT schluessel FROM anbieter_cache ORDER BY schluessel").use { rs ->
                    buildList { while (rs.next()) add(rs.getString(1)) }
                }
            }
        }
        assertEquals(listOf("frisch"), schluessel)
    }

    @Test
    fun googleKeyUndAudibleRegionAusEinstellungen() {
        medienAnlegen(mitAudio = false)
        val keyDatei = ordner.resolve("google-key").also {
            Files.writeString(it, "TEST-KEY-123\n")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val t = eigenBauen("GOOGLE_BOOKS_KEY_FILE" to keyDatei.toString(), "AUDIBLE_REGION" to "fr")
        scannen(t)
        testApplication {
            application { liber(t) }
            val admin = anmelden()
            val id = bibliothek(admin).single().id
            client.get("/api/verwaltung/buch/$id/treffer?anbieter=google&titel=Leuchtfeuer") { bearerAuth(admin) }.ok()
            client.get("/api/verwaltung/buch/$id/treffer?anbieter=audible.de&titel=Leuchtfeuer") { bearerAuth(admin) }.ok()
        }
        assertTrue(anbieterUrls.any { "googleapis" in it && "key=TEST-KEY-123" in it }, anbieterUrls.toString())
        assertTrue(anbieterUrls.any { it.startsWith("https://api.audible.fr/") }, anbieterUrls.toString())
    }

    /**
     * E24: Ein Lese-Schlüssel ohne Admin-Recht bekommt von ABS beim Scan 403. Das ist kein Ausfall: einmal INFO,
     * danach nur DEBUG, nie WARN.
     */
    @Test
    fun abgleich403EinmalInfo() {
        val db = AnfrageDb(ordner.resolve("abgleich.db"))
        try {
            val fertig = "1:https://indexer.test/details/h1"
            fun fixture(name: String) = checkNotNull(javaClass.getResource(name)) { "Fixture fehlt: $name" }.readText()
            val abs = AbsClient(
                "http://abs.test",
                AbsClient.httpClient(MockEngine { req ->
                    when {
                        req.method == HttpMethod.Post -> respond("", HttpStatusCode.Forbidden)
                        req.url.encodedPath == "/api/libraries" -> respond(fixture("/abs/libraries.json"), HttpStatusCode.OK, json)
                        else -> respond("""{"results":[]}""", HttpStatusCode.OK, json)
                    }
                }),
            )
            val einst = Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache"))
            val shelfmark = ShelfmarkClient(
                "http://shelfmark.test",
                ShelfmarkClient.httpClient(MockEngine { respond(fixture("/shelfmark/aktivitaet.json"), HttpStatusCode.OK, json) }),
            )
            val leseSchluessel = Aufrufer("LESE-SCHLUESSEL") { Ich("u", "u") }
            val abgleich = Abgleich(db, shelfmark, Backend.abs(abs, einst).bibliothek, leseSchluessel, uhr = { 4_100_000 })
            val (_, log) = mitLog(LoggerFactory.getLogger(Abgleich::class.java)) {
                runBlocking {
                    db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, fertig, jetzt = 4_000_000)
                    abgleich.einmal()
                    // Zweite fertige Anfrage, zweiter Scan, wieder 403.
                    db.anlegen("v", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, fertig, jetzt = 4_000_000)
                    abgleich.einmal()
                }
            }
            val zum403 = log.filter { (_, text) -> "403" in text }
            assertEquals(listOf(Level.INFO, Level.DEBUG), zum403.map { it.first }, log.toString())
            assertTrue(log.none { it.first == Level.WARN }, log.toString())
        } finally {
            db.close()
        }
    }
}
