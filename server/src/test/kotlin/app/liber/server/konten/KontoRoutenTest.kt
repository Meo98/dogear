package app.liber.server.konten

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Fortschritte
import app.liber.server.backend.Herkunft
import app.liber.server.backend.KeinZugriff
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.server.lesen.PubProxy
import app.liber.server.lesen.TestEpub
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.web.GUELTIG_MS
import app.liber.server.web.WebSitzungen
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.Geraet
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.LiberJson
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
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.application.ApplicationCall
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Konto-Routen unter eigenen Konten (Task 7): Geräte, überall abmelden, Passwort ändern. */
class KontoRoutenTest {

    private val ordner: Path = Files.createTempDirectory("liber-konto-routen")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private var jetzt = 1_000_000_000L
    private val db = KontenDb(anfrageDb, uhr = { jetzt })
    private val bremse = Anmeldebremse(uhr = { jetzt })
    private val einst = Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache"))

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    /** Billig statt Argon2: «Hash» ist `ok:<passwort>`; zählt die Prüfungen, [beimPruefen] läuft in jeder. */
    private class BilligePasswoerter : Passwoerter {
        val pruefungen = AtomicInteger()
        var beimPruefen: () -> Unit = {}
        override fun hashen(passwort: String) = "ok:$passwort"
        override fun pruefen(passwort: String, hash: String): Boolean {
            pruefungen.incrementAndGet()
            beimPruefen()
            return passwort.isNotEmpty() && hash == "ok:$passwort"
        }
        override fun brauchtNeuHash(hash: String) = false
        override fun dummyPruefen(passwort: String, wieHash: String?) = false
    }

    private val passwoerter = BilligePasswoerter()
    private val konten = EigeneKonten(db, bremse, uhr = { jetzt }, passwoerter = passwoerter)
    private val leser1 = db.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte.KEINE)
    private val leser2 = db.anlegen("leser2", "ok:geheim-leser2", KontoTyp.NORMAL, Rechte.KEINE)

    private val epub: Path = TestEpub.schreiben(medien.resolve("Laterne.epub"))

    /** Bibliothek ohne Bücher, deren Datei immer [epub] ist; prüft wie die echte zuerst den Aufrufer. */
    private inner class EpubBibliothek : Bibliothek {
        override suspend fun buecher(a: Aufrufer): List<Buch> { a.ich(); return emptyList() }
        override suspend fun buch(a: Aufrufer, id: String): Buch = error("unerwartet")
        override suspend fun suchen(a: Aufrufer, q: String): List<Buch> = error("unerwartet")
        override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt = error("unerwartet")
        override suspend fun dateipfad(a: Aufrufer, id: String): Path { a.ich(); return epub }
        override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = error("unerwartet")
        override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = error("unerwartet")
        override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) = error("unerwartet")
        override suspend fun loeschen(a: Aufrufer, id: String): Boolean = error("unerwartet")
        override suspend fun scanAnstossen(a: Aufrufer) = error("unerwartet")
    }

    private class KeineFortschritte : Fortschritte {
        override suspend fun alle(a: Aufrufer): List<Lesestand> = emptyList()
        override suspend fun weiter(a: Aufrufer): List<Buch> = emptyList()
        override suspend fun von(a: Aufrufer, id: String): Fortschritt? = null
        override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = null
        override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = error("unerwartet")
    }

    private val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))

    /** Readium-Mock (Fake-Basis wie in `PubProxyTest`): jede Ressource ist ein kleines PNG. */
    private val pubProxy = PubProxy(
        { "http://127.0.0.1:15080/webpub" },
        HttpClient(MockEngine { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png")) }),
    )

    init {
        // Wie Main (Task 15b): ein Widerruf vergisst die Zuordnungen der widerrufenen Tokens im PubProxy.
        konten.beimWiderruf { hs -> pubProxy.vergessen { schluesselHash(it) in hs } }
    }

    private fun mitEigen(
        eigene: EigeneKonten? = konten,
        webSitzungen: WebSitzungen? = null,
        bib: Bibliothek = EpubBibliothek(),
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, bib, KeineFortschritte())
        application {
            liber(
                backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, pubProxy = pubProxy, eigeneKonten = eigene,
                webSitzungen = webSitzungen,
            )
        }
        test()
    }

    private suspend fun ApplicationTestBuilder.anmelden(name: String, passwort: String, geraet: String = "Testgeraet/1.0"): HttpResponse =
        client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, geraet)
            setBody("""{"benutzer":"$name","passwort":"$passwort"}""")
        }

    private suspend fun ApplicationTestBuilder.token(name: String = "leser1", passwort: String = "geheim-$name", geraet: String = "Testgeraet/1.0"): String {
        val r = anmelden(name, passwort, geraet)
        assertEquals(HttpStatusCode.OK, r.status)
        return LiberJson.decodeFromString(AnmeldeAntwort.serializer(), r.bodyAsText()).token
    }

    private suspend fun ApplicationTestBuilder.bibliothek(token: String): HttpStatusCode =
        client.get("/api/bibliothek") { bearerAuth(token) }.status

    private suspend fun ApplicationTestBuilder.geraete(token: String): List<Geraet> {
        val r = client.get("/api/konto/geraete") { bearerAuth(token) }
        assertEquals(HttpStatusCode.OK, r.status)
        return LiberJson.decodeFromString(ListSerializer(Geraet.serializer()), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.passwortAendern(token: String, body: String): HttpResponse =
        client.put("/api/konto/passwort") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private fun meldung(text: String): String = LiberJson.decodeFromString(Fehler.serializer(), text).meldung

    @Test
    fun geraeteListe() = mitEigen {
        val a = token(geraet = "Testgeraet-A/1.0")
        token(geraet = "Testgeraet-B/2.0")
        val liste = geraete(a)
        assertEquals(setOf("Testgeraet-A/1.0", "Testgeraet-B/2.0"), liste.map { it.name }.toSet())
        assertEquals(listOf("Testgeraet-A/1.0"), liste.filter { it.diesesGeraet }.map { it.name })
        assertTrue(liste.all { it.id.length == 16 && it.id.all { c -> c in "0123456789abcdef" } })
        // Nur das eigene Konto: leser2 sieht seine Geräte, nicht die von leser1.
        val b2 = token("leser2")
        assertEquals(1, geraete(b2).size)
    }

    @Test
    fun geraetAbmeldenWirktSofortAuchImPubProxy() = mitEigen {
        val a = token(geraet = "Testgeraet-A/1.0")
        val b = token(geraet = "Testgeraet-B/1.0")
        // B liest gerade: Konto-Cache und PubProxy-Zuordnung sind warm.
        assertEquals(HttpStatusCode.OK, bibliothek(b))
        assertEquals(HttpStatusCode.OK, client.get("/api/buch/li_epub/pub/bild.png") { bearerAuth(b) }.status)
        assertTrue(b in pubProxy.schluesselImSpeicher())

        val idB = geraete(a).single { !it.diesesGeraet }.id
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/konto/geraete/$idB") { bearerAuth(a) }.status)

        assertEquals(HttpStatusCode.Unauthorized, bibliothek(b))
        assertFalse(b in pubProxy.schluesselImSpeicher(), "Zuordnung des abgemeldeten Geräts bleibt im PubProxy")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/buch/li_epub/pub/bild.png") { bearerAuth(b) }.status)
        assertEquals(HttpStatusCode.OK, bibliothek(a))
    }

    @Test
    fun geraetAbmeldenNurEigeneUndBekannte() = mitEigen {
        val a = token()
        val fremd = token("leser2")
        val idFremd = geraete(fremd).single().id
        // Fremdes Gerät sieht aus wie ein unbekanntes; ungültige IDs ebenso.
        for (id in listOf(idFremd, "0000000000000000", "zu-kurz", "ABCDEF0123456789")) {
            assertEquals(HttpStatusCode.NotFound, client.delete("/api/konto/geraete/$id") { bearerAuth(a) }.status, id)
        }
        assertEquals(HttpStatusCode.OK, bibliothek(fremd))
    }

    @Test
    fun ueberallAbmelden() = mitEigen {
        val a = token(geraet = "Testgeraet-A/1.0")
        val b = token(geraet = "Testgeraet-B/1.0")
        val anderes = token("leser2")
        assertEquals(HttpStatusCode.OK, bibliothek(a))
        assertEquals(HttpStatusCode.OK, bibliothek(b))
        assertEquals(HttpStatusCode.NoContent, client.post("/api/konto/ueberall-abmelden") { bearerAuth(a) }.status)
        assertEquals(HttpStatusCode.Unauthorized, bibliothek(a))
        assertEquals(HttpStatusCode.Unauthorized, bibliothek(b))
        assertEquals(HttpStatusCode.OK, bibliothek(anderes))
        assertEquals(emptyList(), db.tokens(leser1.id))
    }

    @Test
    fun passwortAendern() = mitEigen {
        val a = token(geraet = "Testgeraet-A/1.0")
        val b = token(geraet = "Testgeraet-B/1.0")
        assertEquals(HttpStatusCode.OK, bibliothek(b)) // Cache warm

        val falsch = passwortAendern(a, """{"alt":"falsch-falsch","neu":"neu-geheim-leser1"}""")
        assertEquals(HttpStatusCode.Forbidden, falsch.status)
        assertEquals("Altes Passwort falsch", meldung(falsch.bodyAsText()))

        val kurz = passwortAendern(a, """{"alt":"geheim-leser1","neu":"kurz"}""")
        assertEquals(HttpStatusCode.UnprocessableEntity, kurz.status)
        assertEquals("Passwort zu kurz (mindestens 8 Zeichen)", meldung(kurz.bodyAsText()))

        assertEquals(HttpStatusCode.NoContent, passwortAendern(a, """{"alt":"geheim-leser1","neu":"neu-geheim-leser1"}""").status)
        assertEquals(HttpStatusCode.Unauthorized, anmelden("leser1", "geheim-leser1").status)
        assertEquals(HttpStatusCode.OK, anmelden("leser1", "neu-geheim-leser1").status)
        assertEquals(HttpStatusCode.OK, bibliothek(a))
        assertEquals(HttpStatusCode.Unauthorized, bibliothek(b))
    }

    @Test
    fun passwortAendernPrueftLaengeOhneHash() = mitEigen {
        val a = token()
        val vorher = passwoerter.pruefungen.get()
        val zuLangAlt = passwortAendern(a, """{"alt":"${"x".repeat(257)}","neu":"neu-geheim-leser1"}""")
        assertEquals(HttpStatusCode.Forbidden, zuLangAlt.status)
        assertEquals("Altes Passwort falsch", meldung(zuLangAlt.bodyAsText()))
        val zuLangNeu = passwortAendern(a, """{"alt":"geheim-leser1","neu":"${"x".repeat(257)}"}""")
        assertEquals(HttpStatusCode.UnprocessableEntity, zuLangNeu.status)
        assertEquals("Passwort zu lang", meldung(zuLangNeu.bodyAsText()))
        assertEquals(vorher, passwoerter.pruefungen.get(), "zu lange Passwörter werden nicht gerechnet")
        // Body über 4 KB: 413, ohne zu lesen.
        val gross = passwortAendern(a, """{"alt":"geheim-leser1","neu":"${"x".repeat(5000)}"}""")
        assertEquals(HttpStatusCode.PayloadTooLarge, gross.status)
    }

    @Test
    fun passwortAendernGebremst() = mitEigen {
        val a = token()
        // Ein gestohlener Token darf das alte Passwort nicht beliebig oft raten (P8): dieselbe Bremse je Name.
        repeat(5) {
            assertEquals(HttpStatusCode.Forbidden, passwortAendern(a, """{"alt":"falsch-$it","neu":"neu-geheim-leser1"}""").status)
        }
        val gesperrt = passwortAendern(a, """{"alt":"geheim-leser1","neu":"neu-geheim-leser1"}""")
        assertEquals(HttpStatusCode.TooManyRequests, gesperrt.status)
        assertEquals(HttpStatusCode.TooManyRequests, anmelden("leser1", "geheim-leser1").status)
        // Nach dem Fenster geht es wieder.
        jetzt += 15 * 60_000L + 1
        assertEquals(HttpStatusCode.NoContent, passwortAendern(a, """{"alt":"geheim-leser1","neu":"neu-geheim-leser1"}""").status)
    }

    @Test
    fun passwortAendernPrueftUnterSperreErneut() = runBlocking {
        val a = konten.anmelden("leser1", "geheim-leser1", Herkunft("127.0.0.1", "A"))
        val aufrufer = Aufrufer(a.token, konten::ich)
        // Während die Prüfung rechnet, setzt ein Admin ein neues Passwort: das geprüfte alte gilt nicht mehr.
        passwoerter.beimPruefen = { db.pwHashSetzen(leser1.id, "ok:admin-gesetzt-1") }
        val e = assertFailsWith<KeinZugriff> {
            konten.passwortAendern(aufrufer, "geheim-leser1", "neu-geheim-leser1", Herkunft("127.0.0.1", "A"))
        }
        assertEquals("Altes Passwort falsch", e.message)
        passwoerter.beimPruefen = {}
        assertEquals("ok:admin-gesetzt-1", db.nachName("leser1")!!.second)
    }

    @Test
    fun unterAbs503() = mitEigen(eigene = null) {
        val a = token()
        for (r in listOf(
            client.get("/api/konto/geraete") { bearerAuth(a) },
            client.delete("/api/konto/geraete/0000000000000000") { bearerAuth(a) },
            client.post("/api/konto/ueberall-abmelden") { bearerAuth(a) },
            passwortAendern(a, """{"alt":"geheim-leser1","neu":"neu-geheim-leser1"}"""),
        )) {
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals("Nur mit eigenen Konten verfügbar", meldung(r.bodyAsText()))
        }
        assertEquals(HttpStatusCode.OK, bibliothek(a))
    }

    @Test
    fun ohneAnmeldung401() = mitEigen {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/konto/geraete").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/konto/ueberall-abmelden").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/konto/geraete") { bearerAuth("A".repeat(43)) }.status,
        )
    }

    /** Eine abgelaufene Web-Sitzung steht nicht mehr als «Web – …» in der Geräteliste. */
    @Test
    fun abgelaufeneWebSitzungNichtInGeraeteliste() = mitEigen(webSitzungen = WebSitzungen(anfrageDb, uhr = { jetzt })) {
        val web = client.post("/api/web/anmelden") {
            contentType(ContentType.Application.Json)
            header("X-Liber-Web", "1")
            header(HttpHeaders.UserAgent, "Testbrowser/1.0")
            setBody("""{"benutzer":"leser1","passwort":"geheim-leser1"}""")
        }
        assertEquals(HttpStatusCode.OK, web.status, web.bodyAsText())
        val a = token(geraet = "Testgeraet-A/1.0")
        assertEquals(setOf("Web – Testbrowser/1.0", "Testgeraet-A/1.0"), geraete(a).map { it.name }.toSet())

        jetzt += GUELTIG_MS + 1
        assertEquals(listOf("Testgeraet-A/1.0"), geraete(a).map { it.name })
    }

    /** Bibliothek, deren Liste mit einem Ein-/Ausgabefehler scheitert (etwa ein unlesbarer Medienordner). */
    private inner class IoFehlerBibliothek : Bibliothek by EpubBibliothek() {
        override suspend fun buecher(a: Aufrufer): List<Buch> { a.ich(); throw java.io.IOException("Platte weg") }
    }

    /** Ein IOException unter eigenen Konten nennt kein Audiobookshelf; ohne eigene Konten bleibt der alte Text. */
    @Test
    fun ioFehlerOhneAbsText() {
        mitEigen(bib = IoFehlerBibliothek()) {
            val r = client.get("/api/bibliothek") { bearerAuth(token()) }
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertEquals("Server gerade nicht erreichbar", meldung(r.bodyAsText()))
        }
        mitEigen(eigene = null, bib = IoFehlerBibliothek()) {
            val r = client.get("/api/bibliothek") { bearerAuth(token()) }
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertEquals("Audiobookshelf antwortet nicht", meldung(r.bodyAsText()))
        }
    }
}
