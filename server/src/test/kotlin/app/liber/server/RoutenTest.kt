package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.anfrage.FALSCHE_VERSION_MELDUNG
import app.liber.server.anfrage.GELOESCHT_MELDUNG
import app.liber.server.anfrage.Ursache
import app.liber.server.backend.Backend
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.vorschlag.Aufloeser
import app.liber.server.vorschlag.FluechtigerAufloesungsCache
import app.liber.server.vorschlag.ShelfmarkQuelle
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.server.vorschlag.VorschlagSpeicher
import app.liber.server.verwaltung.NUR_LESEN
import app.liber.shared.GenreAuswahl
import app.liber.shared.GenreWahl
import app.liber.shared.Vorschlaege
import app.liber.shared.Anfrage
import app.liber.shared.Angebot
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import app.liber.shared.Suchergebnis
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.FalscheVersion
import app.liber.shared.Fehler
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.shared.VerlaufEintrag
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoutenTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    private fun MockRequestHandleScope.antwort(name: String): HttpResponseData =
        respond(fixture(name), HttpStatusCode.OK, json)

    /** Standard: Shelfmark nicht erreichbar. */
    private val shelfmarkWeg: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
        throw java.io.IOException("Connection refused")
    }

    private fun neueDb() = AnfrageDb(Files.createTempDirectory("liber-routen").resolve("liber.db"))

    private fun mitAbs(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        shelfmark: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = shelfmarkWeg,
        db: AnfrageDb? = neueDb(),
        einst: Einstellungen = this.einst,
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine(handler)))
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(shelfmark)))
        val backend = Backend.abs(abs, einst)
        val speicher = db?.let { VorschlagSpeicher(it) }
        val vorschlaege = VorschlagDienst(
            sm, listOf(ShelfmarkQuelle(sm)), Aufloeser(sm, speicher ?: FluechtigerAufloesungsCache()),
            backend.bibliothek, backend.fortschritte, speicher, db,
        )
        application { liber(abs, einst, sm, db, db?.let { Abgleich(it, sm, backend.bibliothek, hintergrund = null) }, vorschlaege) }
        test()
    }

    private val standardAbs: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        when (req.url.encodedPath) {
            "/api/libraries" -> antwort("libraries.json")
            "/api/libraries/lib_buecher/items" -> antwort("items.json")
            "/api/me" -> antwort("me.json")
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    @Test
    fun statusOhneToken200() = mitAbs(standardAbs) {
        val r = client.get("/api/status")
        assertEquals(HttpStatusCode.OK, r.status)
        val o = Json.parseToJsonElement(r.bodyAsText()).jsonObject
        assertEquals("liber", o["app"]!!.jsonPrimitive.content)
        // Version kommt aus dem Gradle-Projekt (build.gradle.kts reicht sie als Systemeigenschaft durch).
        val erwartet = checkNotNull(System.getProperty("liber.projektVersion")) { "Projektversion fehlt" }
        assertEquals(erwartet, o["version"]!!.jsonPrimitive.content)
    }

    @Test
    fun bibliothekOhneToken401() = mitAbs(standardAbs) {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek").status)
    }

    @Test
    fun filterBuecherOhneHoerbuecher() = mitAbs(standardAbs) {
        suspend fun liste(typ: String): List<BuchKurz> {
            val r = client.get("/api/bibliothek?typ=$typ") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            return LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), r.bodyAsText())
        }
        val buecher = liste("buecher")
        assertTrue(buecher.isNotEmpty())
        assertTrue(buecher.none { it.format == BuchFormat.HOERBUCH })
        assertTrue(liste("hoerbuecher").all { it.format == BuchFormat.HOERBUCH })
        assertEquals(2, liste("alle").size)
    }

    @Test
    fun verlaufOhneToken401() = mitAbs(standardAbs) {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verlauf").status)
    }

    @Test
    fun verlaufAusAbs() = mitAbs({ req ->
        when (req.url.encodedPath) {
            "/api/me" -> antwort("me-verlauf.json")
            else -> standardAbs(req)
        }
    }) {
        val r = client.get("/api/verlauf") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status)
        val v = LiberJson.decodeFromString(ListSerializer(VerlaufEintrag.serializer()), r.bodyAsText())
        assertEquals(listOf("li_cbr", "li_hoerbuch"), v.map { it.buch.id })
        assertEquals(1766800000000, v[0].zuletzt)
        assertEquals(1766800000000, v[0].fertigAm)
        assertEquals(null, v[1].fertigAm)
        assertEquals(1.0, v[0].buch.fortschritt)
    }

    @Test
    fun abs401WirdZu401() = mitAbs({ respond("nope", HttpStatusCode.Unauthorized) }) {
        val r = client.get("/api/weiter") { bearerAuth("alt") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertTrue(r.bodyAsText().contains("Anmeldung abgelaufen"))
    }

    @Test
    fun abs500WirdZu502() = mitAbs({ respond("kaputt", HttpStatusCode.InternalServerError) }) {
        val r = client.get("/api/weiter") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.BadGateway, r.status)
        assertTrue(r.bodyAsText().contains("Audiobookshelf antwortet nicht"))
    }

    @Test
    fun rangeWirdDurchgereicht() {
        var range: String? = null
        val inhalt = ByteArray(100) { it.toByte() }
        mitAbs({ req ->
            range = req.headers[HttpHeaders.Range]
            respond(
                inhalt, HttpStatusCode.PartialContent,
                headersOf(
                    HttpHeaders.ContentType to listOf("application/epub+zip"),
                    HttpHeaders.ContentRange to listOf("bytes 0-99/5000"),
                    HttpHeaders.AcceptRanges to listOf("bytes"),
                    HttpHeaders.ContentLength to listOf("100"),
                ),
            )
        }) {
            val r = client.get("/api/buch/li_cbr/datei") {
                bearerAuth("TEST-TOKEN")
                header(HttpHeaders.Range, "bytes=0-99")
            }
            assertEquals(HttpStatusCode.PartialContent, r.status)
            assertEquals("bytes=0-99", range)
            assertEquals("bytes 0-99/5000", r.headers[HttpHeaders.ContentRange])
            assertEquals("bytes", r.headers[HttpHeaders.AcceptRanges])
            assertEquals("application/epub+zip", r.headers[HttpHeaders.ContentType])
            assertContentEquals(inhalt, r.bodyAsBytes())
        }
    }

    /**
     * M1: Durchgereichte Dateien tragen nur Typen aus der Liste ihrer Route, sonst application/octet-stream;
     * dazu die Sandbox-CSP und bei Buchdateien (ausser PDF, das PDF.js per fetch lädt) attachment.
     */
    @Test
    fun durchreichenNurErlaubteTypen() {
        // Pfad -> (Typ von ABS, erwarteter Typ, erwartete Content-Disposition)
        val faelle = listOf(
            Triple("/api/buch/li_cbr/datei", "application/epub+zip", "application/epub+zip") to "attachment",
            Triple("/api/buch/li_cbr/datei", "application/pdf", "application/pdf") to null,
            Triple("/api/buch/li_cbr/datei", "application/vnd.comicbook-rar", "application/vnd.comicbook-rar") to "attachment",
            Triple("/api/buch/li_cbr/datei", "application/vnd.comicbook+zip", "application/vnd.comicbook+zip") to "attachment",
            Triple("/api/buch/li_cbr/datei", "application/octet-stream", "application/octet-stream") to "attachment",
            Triple("/api/buch/li_cbr/datei", "text/html; charset=utf-8", "application/octet-stream") to "attachment",
            Triple("/api/buch/li_cbr/datei", "application/javascript", "application/octet-stream") to "attachment",
            Triple("/api/buch/li_cbr/cover", "image/webp", "image/webp") to null,
            Triple("/api/buch/li_cbr/cover", "image/svg+xml", "application/octet-stream") to null,
            Triple("/api/buch/li_cbr/cover", "text/html", "application/octet-stream") to null,
            Triple("/api/buch/li_hoerbuch/spur/0", "audio/mp4", "audio/mp4") to null,
            Triple("/api/buch/li_hoerbuch/spur/0", "text/javascript", "application/octet-stream") to null,
            Triple("/api/buch/li_hoerbuch/spur/0", "image/jpeg", "application/octet-stream") to null,
        )
        for ((fall, anhang) in faelle) {
            val (pfad, absTyp, erwartet) = fall
            mitAbs({ req ->
                if (req.url.encodedPath == "/api/items/li_hoerbuch") antwort("item-hoerbuch-expanded.json")
                else respond(byteArrayOf(1, 2), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, absTyp))
            }) {
                val r = client.get(pfad) { bearerAuth("TEST-TOKEN") }
                assertEquals(HttpStatusCode.OK, r.status, "$pfad $absTyp")
                assertEquals(erwartet, r.headers[HttpHeaders.ContentType], "$pfad $absTyp")
                assertEquals(anhang, r.headers[HttpHeaders.ContentDisposition], "$pfad $absTyp")
                assertTrue(
                    r.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox; script-src 'none'") },
                    "$pfad $absTyp: ${r.headers.getAll("Content-Security-Policy")}",
                )
                assertContentEquals(byteArrayOf(1, 2), r.bodyAsBytes())
            }
        }
    }

    @Test
    fun coverHatCacheHeader() = mitAbs({
        respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
    }) {
        val r = client.get("/api/buch/li_cbr/cover") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("max-age=86400", r.headers[HttpHeaders.CacheControl])
        assertEquals("image/jpeg", r.headers[HttpHeaders.ContentType])
        assertContentEquals(byteArrayOf(1, 2, 3), r.bodyAsBytes())
    }

    @Test
    fun fortschrittPutLeitetWeiter() {
        var methode: HttpMethod? = null
        var pfad = ""
        var body = ""
        mitAbs({ req ->
            methode = req.method
            pfad = req.url.encodedPath
            body = String(req.body.toByteArray())
            respond("", HttpStatusCode.OK)
        }) {
            val r = client.put("/api/buch/li_cbr/fortschritt") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody("""{"anteil":0.4,"locator":"{\"typ\":\"comic\",\"seite\":9}","fertig":false}""")
            }
            assertEquals(HttpStatusCode.NoContent, r.status)
            assertEquals(HttpMethod.Patch, methode)
            assertEquals("/api/me/progress/li_cbr", pfad)
            assertEquals(0.4, Json.parseToJsonElement(body).jsonObject["ebookProgress"]!!.jsonPrimitive.content.toDouble())
        }
    }

    @Test
    fun hoerbuchLiefertInhalt() = mitAbs({ antwort("item-hoerbuch-expanded.json") }) {
        val r = client.get("/api/buch/li_hoerbuch/hoerbuch") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status)
        val h = LiberJson.decodeFromString(app.liber.shared.HoerbuchInhalt.serializer(), r.bodyAsText())
        assertEquals(3, h.spuren.size)
        assertEquals(4, h.kapitel.size)
    }

    @Test
    fun hoerbuchOhneToken401() = mitAbs(standardAbs) {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/buch/li_hoerbuch/hoerbuch").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/buch/li_hoerbuch/spur/0").status)
    }

    @Test
    fun spurRangeWirdDurchgereicht() {
        var range: String? = null
        val inhalt = ByteArray(10) { it.toByte() }
        mitAbs({ req ->
            if (req.url.encodedPath == "/api/items/li_hoerbuch") antwort("item-hoerbuch-expanded.json")
            else {
                range = req.headers[HttpHeaders.Range]
                respond(
                    inhalt, HttpStatusCode.PartialContent,
                    headersOf(
                        HttpHeaders.ContentType to listOf("audio/mpeg"),
                        HttpHeaders.ContentRange to listOf("bytes 0-9/19200000"),
                        HttpHeaders.AcceptRanges to listOf("bytes"),
                        HttpHeaders.ContentLength to listOf("10"),
                    ),
                )
            }
        }) {
            val r = client.get("/api/buch/li_hoerbuch/spur/0") {
                bearerAuth("TEST-TOKEN")
                header(HttpHeaders.Range, "bytes=0-9")
            }
            assertEquals(HttpStatusCode.PartialContent, r.status)
            assertEquals("bytes=0-9", range)
            assertEquals("bytes 0-9/19200000", r.headers[HttpHeaders.ContentRange])
            assertEquals("bytes", r.headers[HttpHeaders.AcceptRanges])
            assertEquals("audio/mpeg", r.headers[HttpHeaders.ContentType])
            assertContentEquals(inhalt, r.bodyAsBytes())
        }
    }

    @Test
    fun spurIndexAusserhalb404() = mitAbs({ antwort("item-hoerbuch-expanded.json") }) {
        assertEquals(HttpStatusCode.NotFound, client.get("/api/buch/li_hoerbuch/spur/3") { bearerAuth("TEST-TOKEN") }.status)
    }

    @Test
    fun spurUngueltigerIndexUndIdGibt400() {
        var absAnfragen = 0
        mitAbs({ absAnfragen++; respond("", HttpStatusCode.OK) }) {
            for (pfad in listOf("/api/buch/li_hoerbuch/spur/-1", "/api/buch/li_hoerbuch/spur/x", "/api/buch/a.b/spur/0", "/api/buch/a.b/hoerbuch")) {
                assertEquals(HttpStatusCode.BadRequest, client.get(pfad) { bearerAuth("TEST-TOKEN") }.status, pfad)
            }
            assertEquals(0, absAnfragen)
        }
    }

    @Test
    fun fortschrittGet404Wird204() = mitAbs({ respond("", HttpStatusCode.NotFound) }) {
        assertEquals(HttpStatusCode.NoContent, client.get("/api/buch/x/fortschritt") { bearerAuth("TEST-TOKEN") }.status)
    }

    @Test
    fun ungueltigeBuchIdGibt400OhneAbsAnfrage() {
        var absAnfragen = 0
        mitAbs({ absAnfragen++; respond("", HttpStatusCode.OK) }) {
            for (pfad in listOf("/api/buch/a.b", "/api/buch/a%20b/cover", "/api/buch/..%2Fetc/fortschritt", "/api/buch/%C3%A4/comic")) {
                val r = client.get(pfad) { bearerAuth("TEST-TOKEN") }
                assertEquals(HttpStatusCode.BadRequest, r.status, pfad)
                assertEquals("Ungültige Buch-ID", Json.parseToJsonElement(r.bodyAsText()).jsonObject["meldung"]!!.jsonPrimitive.content)
            }
            assertEquals(0, absAnfragen)
        }
    }

    @Test
    fun anmeldenMitFalschenDatenGibt401MitPassendemText() = mitAbs({ respond("Unauthorized", HttpStatusCode.Unauthorized) }) {
        val r = client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser","passwort":"falsch"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertTrue(r.bodyAsText().contains("Benutzername oder Passwort falsch"))
    }

    @Test
    fun standardEngineHatKeinGesamtZeitlimit() {
        // Verhaltenstest unpraktisch (550-MB-Stream); geprüft wird die angewandte Konfiguration.
        val konfig = io.ktor.client.engine.cio.CIOEngineConfig().apply(AbsClient.cioKonfiguration)
        assertEquals(0L, konfig.requestTimeout)
        assertEquals(10_000L, konfig.endpoint.connectTimeout)
        AbsClient.standardEngine().close()
    }

    // --- Suchen und Anfordern ---

    private fun shelfmarkFixture(name: String): String =
        checkNotNull(javaClass.getResource("/shelfmark/$name")) { "Fixture fehlt: $name" }.readText()

    @Test
    fun sucheOhneShelfmarkLiefertBibliothek() = mitAbs(standardAbs) {
        val r = client.get("/api/suche?q=buchhaim") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status)
        val e = LiberJson.decodeFromString(Suchergebnis.serializer(), r.bodyAsText())
        assertEquals(listOf("li_cbr"), e.bibliothek.map { it.id })
        assertTrue(e.quellen.isEmpty())
        assertEquals("Quellen gerade nicht erreichbar", e.quellenHinweis)
    }

    @Test
    fun sucheMitShelfmarkLiefertBeides() = mitAbs(standardAbs, shelfmark = { req ->
        assertEquals("/api/metadata/search", req.url.encodedPath)
        respond(shelfmarkFixture("suche.json"), HttpStatusCode.OK, json)
    }) {
        val r = client.get("/api/suche?q=Kafka") { bearerAuth("TEST-TOKEN") }
        val e = LiberJson.decodeFromString(Suchergebnis.serializer(), r.bodyAsText())
        assertTrue(e.bibliothek.isEmpty())
        assertEquals(listOf("hardcover:1001", "hardcover:1002"), e.quellen.map { it.quelleId })
        assertEquals(null, e.quellenHinweis)
    }

    @Test
    fun sucheMitUngueltigemTokenFragtShelfmarkNicht() {
        var shelfmarkAufrufe = 0
        mitAbs({ respond("nope", HttpStatusCode.Unauthorized) }, shelfmark = { _ ->
            shelfmarkAufrufe++
            respond(shelfmarkFixture("suche.json"), HttpStatusCode.OK, json)
        }) {
            val r = client.get("/api/suche?q=Kafka") { bearerAuth("FALSCH") }
            assertEquals(HttpStatusCode.Unauthorized, r.status)
        }
        assertEquals(0, shelfmarkAufrufe)
    }

    @Test
    fun sucheOhneToken401() = mitAbs(standardAbs) {
        for (pfad in listOf("/api/suche?q=x", "/api/anfragen", "/api/quelle/angebote?quelleId=a:1&art=BUCH", "/api/quelle/cover/abc")) {
            assertEquals(HttpStatusCode.Unauthorized, client.get(pfad).status, pfad)
        }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/anfragen").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/anfragen/1/nochmals").status)
    }

    @Test
    fun coverNurShelfmarkPfade() {
        var shelfmarkAufrufe = 0
        var gesehen = ""
        mitAbs(standardAbs, shelfmark = { req ->
            shelfmarkAufrufe++
            if (req.url.encodedPath == "/api/metadata/search") {
                respond(shelfmarkFixture("suche.json"), HttpStatusCode.OK, json)
            } else {
                gesehen = req.url.encodedPathAndQuery
                respond(byteArrayOf(7, 8), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            }
        }) {
            // Unbekannte oder gebastelte IDs: nie an Shelfmark (kein Proxy für fremde URLs).
            val boese = listOf(
                "/api/quelle/cover/unbekannt" to HttpStatusCode.NotFound,
                "/api/quelle/cover/x%3Furl%3DaHR0cHM6Ly9ldmlsLnRlc3Q%3D" to HttpStatusCode.BadRequest,
                "/api/quelle/cover/a%2Fb" to HttpStatusCode.BadRequest,
                "/api/quelle/cover?pfad=/api/covers/x?url=aHR0cHM6Ly9ldmlsLnRlc3Q=" to HttpStatusCode.NotFound,
            )
            for ((pfad, status) in boese) {
                assertEquals(status, client.get(pfad) { bearerAuth("TEST-TOKEN") }.status, pfad)
            }
            assertEquals(0, shelfmarkAufrufe)
            // Bekannt wird eine ID erst durch die Suche.
            val e = LiberJson.decodeFromString(
                Suchergebnis.serializer(),
                client.get("/api/suche?q=Kafka") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
            )
            val coverUrl = checkNotNull(e.quellen.first().coverUrl)
            val r = client.get(coverUrl) { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("image/jpeg", r.headers[HttpHeaders.ContentType])
            assertEquals("max-age=86400", r.headers[HttpHeaders.CacheControl])
            assertTrue(r.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox;") })
            assertContentEquals(byteArrayOf(7, 8), r.bodyAsBytes())
            assertEquals("/api/covers/hardcover_1001?url=aHR0cHM6Ly9leGFtcGxlLnRlc3QvY292ZXIuanBn", gesehen)
        }
    }

    @Test
    fun nochmalsFremdeAnfrage404() {
        val db = neueDb()
        val fremd = db.anlegen("usr_andere", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "t1")
        db.aktualisieren(fremd.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null)
        var shelfmarkAufrufe = 0
        mitAbs(standardAbs, shelfmark = { shelfmarkAufrufe++; respond("{}", HttpStatusCode.OK, json) }, db = db) {
            val r = client.post("/api/anfragen/${fremd.id}/nochmals") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.NotFound, r.status)
            assertEquals(HttpStatusCode.NotFound, client.post("/api/anfragen/999/nochmals") { bearerAuth("TEST-TOKEN") }.status)
            assertEquals(HttpStatusCode.BadRequest, client.post("/api/anfragen/x/nochmals") { bearerAuth("TEST-TOKEN") }.status)
            // Fremde Anfragen tauchen auch in der Liste nicht auf.
            val liste = client.get("/api/anfragen") { bearerAuth("TEST-TOKEN") }
            assertEquals("[]", liste.bodyAsText())
            assertEquals(0, shelfmarkAufrufe)
        }
    }

    @Test
    fun nochmalsEigeneAnfrageLoestRetryAus() {
        val db = neueDb()
        val eigene = db.anlegen("usr_test0001", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "1:https://indexer.test/details/a2")
        db.aktualisieren(eigene.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null, ursache = Ursache.SHELFMARK_FEHLER)
        var segmente = emptyList<String>()
        mitAbs(standardAbs, shelfmark = { req ->
            segmente = req.url.segments
            respond("""{"status":"queued"}""", HttpStatusCode.OK, json)
        }, db = db) {
            val r = client.post("/api/anfragen/${eigene.id}/nochmals") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            val a = LiberJson.decodeFromString(Anfrage.serializer(), r.bodyAsText())
            assertEquals(AnfrageStand.WARTET, a.stand)
            assertEquals(null, a.meldung)
            assertEquals(listOf("api", "download", "1:https://indexer.test/details/a2", "retry"), segmente)
        }
    }

    @Test
    fun anfordernLegtEigeneAnfrageAn() {
        val db = neueDb()
        var downloads = 0
        mitAbs(standardAbs, shelfmark = { req ->
            when (req.url.encodedPath) {
                "/api/releases" -> respond(shelfmarkFixture("angebote-buch.json"), HttpStatusCode.OK, json)
                "/api/releases/download" -> { downloads++; respond(shelfmarkFixture("download.json"), HttpStatusCode.OK, json) }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }, db = db) {
            val r = client.post("/api/anfragen") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody("""{"quelleId":"hardcover:1001","art":"BUCH"}""")
            }
            assertEquals(HttpStatusCode.OK, r.status)
            val a = LiberJson.decodeFromString(Anfrage.serializer(), r.bodyAsText())
            assertEquals("Die Verwandlung", a.titel)
            assertEquals(AnfrageStand.WARTET, a.stand)
            assertEquals(1, downloads)
            assertEquals(listOf(a.id), db.fuerBenutzer("usr_test0001").map { it.id })
            val ungueltig = client.post("/api/anfragen") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody("""{"quelleId":"kein doppelpunkt","art":"BUCH"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, ungueltig.status)
        }
    }

    private fun anfordernShelfmark(zaehler: MutableMap<String, Int>, sourceIds: MutableList<String> = mutableListOf()):
        suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        zaehler.merge(req.url.encodedPath, 1, Int::plus)
        when (req.url.encodedPath) {
            "/api/releases" -> respond(shelfmarkFixture("angebote-buch.json"), HttpStatusCode.OK, json)
            "/api/releases/download" -> {
                sourceIds += Json.parseToJsonElement(String(req.body.toByteArray())).jsonObject["source_id"]!!.jsonPrimitive.content
                respond(shelfmarkFixture("download.json"), HttpStatusCode.OK, json)
            }
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private suspend fun ApplicationTestBuilder.anfordern(body: String) = client.post("/api/anfragen") {
        bearerAuth("TEST-TOKEN")
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    /** ABS mit «Die Verwandlung» von Franz Kafka (anderes Format/Schreibweise) in der Bibliothek. */
    private val absMitVerwandlung: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        when (req.url.encodedPath) {
            "/api/libraries" -> antwort("libraries.json")
            "/api/libraries/lib_buecher/items" -> respond(
                """{"results":[{"id":"li_v","addedAt":1,"media":{"metadata":{"title":"Die  Verwandlung!","authorName":"Franz Kafka"},"ebookFormat":"epub"}}]}""",
                HttpStatusCode.OK, json,
            )
            "/api/me" -> antwort("me.json")
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    @Test
    fun anfordernWarntBeiSchonVorhandenemBuch() {
        val db = neueDb()
        val aufrufe = mutableMapOf<String, Int>()
        mitAbs(absMitVerwandlung, shelfmark = anfordernShelfmark(aufrufe), db = db) {
            val r = anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","warnungOk":true}""")
            assertEquals(HttpStatusCode.Conflict, r.status)
            val f = LiberJson.decodeFromString(app.liber.shared.Fehler.serializer(), r.bodyAsText())
            assertEquals("Schon in deiner Bibliothek", f.meldung)
            assertEquals("li_v", f.buchId)
            assertEquals(null, aufrufe["/api/releases/download"])
            assertEquals(0, db.fuerBenutzer("usr_test0001").size)
        }
    }

    @Test
    fun anfordernOhnePassendeVersionLaedtNichts() {
        // Live-Fall: zu «Jede_ Frau» (Lavoyer) nur Releases fremder Bücher wie «Wie Sie jede Frau Rumkriegen».
        val db = neueDb()
        val aufrufe = mutableMapOf<String, Int>()
        val shelfmark: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            aufrufe.merge(req.url.encodedPath, 1, Int::plus)
            when (req.url.encodedPath) {
                "/api/releases" -> respond(shelfmarkFixture("angebote-lavoyer-live.json"), HttpStatusCode.OK, json)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        mitAbs(absMitVerwandlung, shelfmark = shelfmark, db = db) {
            val r = anfordern("""{"quelleId":"hardcover:1912990","art":"BUCH"}""")
            assertEquals(HttpStatusCode.Conflict, r.status)
            val f = LiberJson.decodeFromString(app.liber.shared.Fehler.serializer(), r.bodyAsText())
            assertEquals("Keine passende Version gefunden – bitte «Andere Version» wählen", f.meldung)
            assertEquals(null, aufrufe["/api/releases/download"])
            assertEquals(1, aufrufe["/api/releases"])
            assertEquals(0, db.fuerBenutzer("usr_test0001").size)
        }
    }

    @Test
    fun anfordernTrotzdemUmgehtDieWarnung() {
        val db = neueDb()
        val aufrufe = mutableMapOf<String, Int>()
        mitAbs(absMitVerwandlung, shelfmark = anfordernShelfmark(aufrufe), db = db) {
            val r = anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","warnungOk":true,"trotzdem":true}""")
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals(1, aufrufe["/api/releases/download"])
        }
    }

    @Test
    fun anfordernWarntNichtBeiAnderemAutor() {
        val abs: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            if (req.url.encodedPath == "/api/libraries/lib_buecher/items") {
                respond(
                    """{"results":[{"id":"li_x","addedAt":1,"media":{"metadata":{"title":"Die Verwandlung","authorName":"Ovid"},"ebookFormat":"epub"}}]}""",
                    HttpStatusCode.OK, json,
                )
            } else standardAbs(req)
        }
        mitAbs(abs, shelfmark = anfordernShelfmark(mutableMapOf())) {
            assertEquals(HttpStatusCode.OK, anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","warnungOk":true}""").status)
        }
    }

    @Test
    fun anfordernOhneWarnungOkBestelltNormal() {
        val aufrufe = mutableMapOf<String, Int>()
        mitAbs(absMitVerwandlung, shelfmark = anfordernShelfmark(aufrufe)) {
            // Alte App ohne `warnungOk`: kein 409, sondern die normale Bestellung.
            assertEquals(HttpStatusCode.OK, anfordern("""{"quelleId":"hardcover:1001","art":"BUCH"}""").status)
            assertEquals(1, aufrufe["/api/releases/download"])
        }
    }

    @Test
    fun anfordernWarntNichtOhneBekanntenAutor() {
        val aufrufe = mutableMapOf<String, Int>()
        val ohneAutor: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            if (req.url.encodedPath == "/api/releases") {
                respond(shelfmarkFixture("angebote-buch.json").replace("[\"Franz Kafka\"]", "[]"), HttpStatusCode.OK, json)
            } else anfordernShelfmark(aufrufe)(this, req)
        }
        mitAbs(absMitVerwandlung, shelfmark = ohneAutor) {
            assertEquals(HttpStatusCode.OK, anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","warnungOk":true}""").status)
            assertEquals(1, aufrufe["/api/releases/download"])
        }
    }

    @Test
    fun anfordernBestelltAuchWennAbsBeiDerPruefungAusfaellt() {
        val aufrufe = mutableMapOf<String, Int>()
        val absKaputt: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            if (req.url.encodedPath.startsWith("/api/libraries")) respond("", HttpStatusCode.InternalServerError) else standardAbs(req)
        }
        mitAbs(absKaputt, shelfmark = anfordernShelfmark(aufrufe)) {
            assertEquals(HttpStatusCode.OK, anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","warnungOk":true}""").status)
            assertEquals(1, aufrufe["/api/releases/download"])
        }
    }

    @Test
    fun anfordernDoppeltGibtVorhandeneAnfrage() {
        val db = neueDb()
        val aufrufe = mutableMapOf<String, Int>()
        mitAbs(standardAbs, shelfmark = anfordernShelfmark(aufrufe), db = db) {
            val erste = LiberJson.decodeFromString(Anfrage.serializer(), anfordern("""{"quelleId":"hardcover:1001","art":"BUCH"}""").bodyAsText())
            val zweite = anfordern("""{"quelleId":"hardcover:1001","art":"BUCH"}""")
            assertEquals(HttpStatusCode.OK, zweite.status)
            assertEquals(erste.id, LiberJson.decodeFromString(Anfrage.serializer(), zweite.bodyAsText()).id)
            assertEquals(1, db.fuerBenutzer("usr_test0001").size)
            // Kein zweiter Download und keine zweite Release-Suche.
            assertEquals(1, aufrufe["/api/releases/download"])
            assertEquals(1, aufrufe["/api/releases"])
        }
    }

    @Test
    fun anfordernMitAngebotAusAngeboten() {
        val aufrufe = mutableMapOf<String, Int>()
        val sourceIds = mutableListOf<String>()
        mitAbs(standardAbs, shelfmark = anfordernShelfmark(aufrufe, sourceIds)) {
            val r = client.get("/api/quelle/angebote?quelleId=hardcover:1001&art=BUCH") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue(!r.bodyAsText().contains("indexer.test"), r.bodyAsText())
            val pdf = LiberJson.decodeFromString(ListSerializer(Angebot.serializer()), r.bodyAsText())[1]
            val a = anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","angebotId":"${pdf.angebotId}"}""")
            assertEquals(HttpStatusCode.OK, a.status)
            assertEquals(listOf("1:https://indexer.test/details/a2"), sourceIds)
            assertEquals(1, aufrufe["/api/releases"])
        }
    }

    @Test
    fun nochmalsBeiVerschwundenerAufgabe409() {
        val db = neueDb()
        val weg = db.anlegen("usr_test0001", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "t1")
        db.aktualisieren(weg.id, AnfrageStand.FEHLGESCHLAGEN, null, "In Shelfmark nicht mehr gefunden", null, ursache = Ursache.VERSCHWUNDEN)
        var shelfmarkAufrufe = 0
        mitAbs(standardAbs, shelfmark = { shelfmarkAufrufe++; respond("{}", HttpStatusCode.OK, json) }, db = db) {
            assertEquals(HttpStatusCode.Conflict, client.post("/api/anfragen/${weg.id}/nochmals") { bearerAuth("TEST-TOKEN") }.status)
            assertEquals(0, shelfmarkAufrufe)
        }
    }

    @Test
    fun nochmalsShelfmarkLehntAbGibt409() {
        val db = neueDb()
        val eigene = db.anlegen("usr_test0001", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "t1")
        db.aktualisieren(eigene.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null, ursache = Ursache.SHELFMARK_FEHLER)
        for (status in listOf(HttpStatusCode.Conflict, HttpStatusCode.Forbidden)) {
            mitAbs(standardAbs, shelfmark = { respond("""{"error":"Download is not retryable"}""", status, json) }, db = db) {
                val r = client.post("/api/anfragen/${eigene.id}/nochmals") { bearerAuth("TEST-TOKEN") }
                assertEquals(HttpStatusCode.Conflict, r.status, status.toString())
                assertEquals(
                    "Dieser Download lässt sich nicht wiederholen",
                    Json.parseToJsonElement(r.bodyAsText()).jsonObject["meldung"]!!.jsonPrimitive.content,
                )
                assertEquals(AnfrageStand.FEHLGESCHLAGEN, db.eigene("usr_test0001", eigene.id)!!.stand)
            }
        }
    }

    @Test
    fun bibliothekSucheNachWoertern() = mitAbs({ req ->
        when (req.url.encodedPath) {
            "/api/libraries" -> antwort("libraries.json")
            "/api/libraries/lib_buecher/items" -> respond(
                """{"results":[{"id":"li_p","addedAt":1,"media":{"metadata":{"title":"Der Process","authorName":"Franz Kafka"},"ebookFormat":"epub"}}]}""",
                HttpStatusCode.OK, json,
            )
            "/api/me" -> antwort("me.json")
            else -> respond("", HttpStatusCode.NotFound)
        }
    }) {
        suspend fun treffer(q: String) = LiberJson.decodeFromString(
            Suchergebnis.serializer(),
            client.get("/api/suche?q=${q.replace(" ", "%20")}") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
        ).bibliothek.map { it.id }
        assertEquals(listOf("li_p"), treffer("kafka process"))
        assertEquals(listOf("li_p"), treffer("Process Kafka"))
        assertEquals(emptyList(), treffer("kafka schloss"))
    }

    @Test
    fun ohneAnfrageDbAnfragen503RestLaeuft() = mitAbs(standardAbs, db = null) {
        assertEquals(HttpStatusCode.OK, client.get("/api/bibliothek") { bearerAuth("TEST-TOKEN") }.status)
        val antworten = listOf(
            client.get("/api/anfragen") { bearerAuth("TEST-TOKEN") },
            anfordern("""{"quelleId":"hardcover:1001","art":"BUCH"}"""),
            client.post("/api/anfragen/1/nochmals") { bearerAuth("TEST-TOKEN") },
        )
        for (r in antworten) {
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals("Anfragen gerade nicht verfügbar", Json.parseToJsonElement(r.bodyAsText()).jsonObject["meldung"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun anfrageDbNichtOeffnenbarGibtNull() {
        // Ein Verzeichnis statt einer Datei: SQLite kann es nicht öffnen.
        val kaputt = Files.createTempDirectory("liber-kaputt").resolve("liber.db").also { Files.createDirectories(it) }
        assertEquals(null, anfragenOeffnen(kaputt))
        val gut = anfragenOeffnen(Files.createTempDirectory("liber-gut").resolve("liber.db"))
        assertTrue(gut != null)
        gut.close()
    }

    // --- Vorschläge und Genres ---

    private fun genreBody(vararg schluessel: String) =
        LiberJson.encodeToString(GenreAuswahl.serializer(), GenreAuswahl(schluessel.toList()))

    @Test
    fun vorschlaegeOhneToken401() = mitAbs(standardAbs) {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/vorschlaege").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/genres").status)
        assertEquals(HttpStatusCode.Unauthorized, client.put("/api/genres") {
            contentType(ContentType.Application.Json)
            setBody(genreBody("krimi"))
        }.status)
    }

    @Test
    fun putUnbekanntesGenre400() = mitAbs(standardAbs) {
        suspend fun put(vararg s: String) = client.put("/api/genres") {
            bearerAuth("TEST-TOKEN")
            contentType(ContentType.Application.Json)
            setBody(genreBody(*s))
        }.status
        assertEquals(HttpStatusCode.BadRequest, put("krimi", "gibtsnicht"))
        assertEquals(HttpStatusCode.BadRequest, put("fantasy", "science-fiction", "krimi", "thriller", "horror", "liebesroman", "historisch", "jugendbuch", "klassiker"))
        assertEquals(HttpStatusCode.NoContent, put("fantasy", "science-fiction", "krimi", "thriller", "horror", "liebesroman", "historisch", "jugendbuch"))
    }

    @Test
    fun putGenresDannGetZeigtGewaehlt() = mitAbs({ req ->
        when (req.url.encodedPath) {
            // Profil mit Genre «Epic Fantasy» aus dem Lesen.
            "/api/libraries/lib_buecher/items" -> respond(
                fixture("items.json").replaceFirst("\"genres\":[]", "\"genres\":[\"Epic Fantasy\"]"),
                HttpStatusCode.OK, json,
            )
            else -> standardAbs(req)
        }
    }) {
        val r = client.put("/api/genres") {
            bearerAuth("TEST-TOKEN")
            contentType(ContentType.Application.Json)
            setBody(genreBody("krimi", "horror"))
        }
        assertEquals(HttpStatusCode.NoContent, r.status)
        val g = client.get("/api/genres") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, g.status)
        val wahl = LiberJson.decodeFromString(ListSerializer(GenreWahl.serializer()), g.bodyAsText())
        assertEquals(app.liber.server.vorschlag.GENRES.map { it.schluessel }, wahl.map { it.schluessel })
        assertEquals(setOf("krimi", "horror"), wahl.filter { it.gewaehlt }.map { it.schluessel }.toSet())
        assertEquals(listOf("fantasy"), wahl.filter { it.ausLesen }.map { it.schluessel })
        assertEquals("Krimi", wahl.first { it.schluessel == "krimi" }.name)
    }

    @Test
    fun genresOhneDb503() = mitAbs(standardAbs, db = null) {
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/genres") { bearerAuth("TEST-TOKEN") }.status)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.put("/api/genres") {
            bearerAuth("TEST-TOKEN")
            contentType(ContentType.Application.Json)
            setBody(genreBody("krimi"))
        }.status)
        // Vorschläge gehen trotzdem (ohne Cache, ohne Lieblingsgenres); Shelfmark ist hier weg.
        val v = client.get("/api/vorschlaege") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, v.status)
        assertEquals("Quellen gerade nicht erreichbar", LiberJson.decodeFromString(Vorschlaege.serializer(), v.bodyAsText()).hinweis)
    }

    @Test
    fun vorschlaegeRufenNieReleases() {
        val gesehen = java.util.Collections.synchronizedList(mutableListOf<HttpRequestData>())
        val buch = """{"provider":"hardcover","provider_id":"77","title":"Rumo","authors":["Walter Moers"],""" +
            """"series_name":"Die Stadt der Träumenden Bücher","series_position":2}"""
        mitAbs(standardAbs, shelfmark = { req ->
            gesehen += req
            respond("""{"books":[$buch]}""", HttpStatusCode.OK, json)
        }) {
            val p = client.put("/api/genres") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody(genreBody("fantasy"))
            }
            assertEquals(HttpStatusCode.NoContent, p.status)
            val r = client.get("/api/vorschlaege") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            val v = LiberJson.decodeFromString(Vorschlaege.serializer(), r.bodyAsText())
            assertTrue(v.reihen.isNotEmpty())
            assertTrue(gesehen.isNotEmpty())
            // Nur lesende Metadatensuche: nie Releases, nie Downloads, nie etwas anderes als GET.
            assertTrue(gesehen.all { it.method == HttpMethod.Get && it.url.encodedPath == "/api/metadata/search" }, gesehen.map { "${it.method.value} ${it.url}" }.toString())
        }
    }

    // --- Löschen und «Falsches Buch» (nur MockEngine: nie echte Löschungen) ---

    /** ABS, das Löschungen nur aufzeichnet; [loeschStatus] ist die Antwort auf DELETE. */
    private fun loeschAbs(
        loeschungen: MutableList<HttpRequestData>,
        loeschStatus: HttpStatusCode = HttpStatusCode.OK,
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        when {
            req.method == HttpMethod.Delete -> { loeschungen += req; respond("", loeschStatus) }
            req.url.encodedPath == "/api/items/li_hoerbuch" -> antwort("item-hoerbuch-expanded.json")
            else -> standardAbs(req)
        }
    }

    /** Eigene Anfrage (usr_test0001 aus me.json), die mit Release a3 im Buch li_hoerbuch landete. */
    private fun dbMitGeladenerAnfrage(): Pair<AnfrageDb, Anfrage> {
        val db = neueDb()
        val a = db.anlegen("usr_test0001", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, "1:https://indexer.test/details/a3")
        db.aktualisieren(a.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_hoerbuch")
        return db to a
    }

    @Test
    fun loeschenHartMitEigenemTokenUndAnfrageFehlgeschlagen() {
        val (db, a) = dbMitGeladenerAnfrage()
        val fremd = db.anlegen("usr_andere", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "t9")
        db.aktualisieren(fremd.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_hoerbuch")
        val speicher = VorschlagSpeicher(db)
        speicher.cacheSetzen("usr_test0001", Vorschlaege(emptyList(), 5_000, null))
        speicher.cacheSetzen("usr_andere", Vorschlaege(emptyList(), 5_000, null))
        val loeschungen = mutableListOf<HttpRequestData>()
        mitAbs(loeschAbs(loeschungen), db = db) {
            val r = client.delete("/api/buch/li_hoerbuch") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.NoContent, r.status)
            val req = loeschungen.single()
            assertEquals("/api/items/li_hoerbuch", req.url.encodedPath)
            assertEquals("1", req.url.parameters["hard"])
            assertEquals("Bearer TEST-TOKEN", req.headers[HttpHeaders.Authorization])
            val z = checkNotNull(db.eigeneZeile("usr_test0001", a.id))
            assertEquals(AnfrageStand.FEHLGESCHLAGEN, z.anfrage.stand)
            assertEquals(GELOESCHT_MELDUNG, z.anfrage.meldung)
            assertEquals(false, z.anfrage.nochmalsMoeglich)
            // Keine Sperre beim einfachen Löschen; fremde Anfragen und Caches bleiben.
            assertEquals(emptySet(), db.gesperrte("usr_test0001", "hardcover:1001"))
            assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("usr_andere", fremd.id)?.stand)
            assertEquals(0L, speicher.cache("usr_test0001")?.second)
            assertEquals(5_000L, speicher.cache("usr_andere")?.second)
        }
    }

    @Test
    fun loeschenOhneRecht403UndNichtsVeraendert() {
        val (db, a) = dbMitGeladenerAnfrage()
        val loeschungen = mutableListOf<HttpRequestData>()
        mitAbs(loeschAbs(loeschungen, HttpStatusCode.Forbidden), db = db) {
            for (r in listOf(
                client.delete("/api/buch/li_hoerbuch") { bearerAuth("TEST-TOKEN") },
                client.post("/api/buch/li_hoerbuch/falsch") { bearerAuth("TEST-TOKEN") },
            )) {
                assertEquals(HttpStatusCode.Forbidden, r.status)
                assertTrue(r.bodyAsText().contains("Keine Berechtigung zum Löschen"), r.bodyAsText())
            }
            assertEquals(2, loeschungen.size)
            assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("usr_test0001", a.id)?.stand)
            assertEquals(emptySet(), db.gesperrte("usr_test0001", "hardcover:1001"))
        }
    }

    @Test
    fun pruefmodusSperrtLoeschenUndFalschesBuchVorAbs() {
        val (db, a) = dbMitGeladenerAnfrage()
        val absAnfragen = mutableListOf<HttpRequestData>()
        val loeschungen = mutableListOf<HttpRequestData>()
        val abs = loeschAbs(loeschungen)
        mitAbs({ req -> absAnfragen += req; abs(req) }, db = db, einst = einst.copy(verwaltungNurLesen = true)) {
            for (r in listOf(
                client.delete("/api/buch/li_hoerbuch") { bearerAuth("TEST-TOKEN") },
                client.post("/api/buch/li_hoerbuch/falsch") { bearerAuth("TEST-TOKEN") },
            )) {
                assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
                assertEquals(Fehler(NUR_LESEN), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            }
            // Vor jedem ABS-Aufruf (auch vor /api/me), nichts in der Datenbank geändert.
            assertEquals(emptyList(), absAnfragen.map { "${it.method.value} ${it.url}" })
            assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("usr_test0001", a.id)?.stand)
            assertEquals(emptySet(), db.gesperrte("usr_test0001", "hardcover:1001"))
            // Lesen geht weiter.
            assertEquals(HttpStatusCode.OK, client.get("/api/buch/li_hoerbuch") { bearerAuth("TEST-TOKEN") }.status)
        }
    }

    @Test
    fun loeschenOhneTokenUndMitUngueltigerIdLoeschtNichts() {
        val loeschungen = mutableListOf<HttpRequestData>()
        mitAbs(loeschAbs(loeschungen)) {
            assertEquals(HttpStatusCode.Unauthorized, client.delete("/api/buch/li_hoerbuch").status)
            assertEquals(HttpStatusCode.Unauthorized, client.post("/api/buch/li_hoerbuch/falsch").status)
            assertEquals(HttpStatusCode.BadRequest, client.delete("/api/buch/a.b") { bearerAuth("TEST-TOKEN") }.status)
            assertEquals(0, loeschungen.size)
        }
    }

    @Test
    fun falschesBuchSperrtReleaseLoeschtUndLiefertQuelle() {
        val (db, a) = dbMitGeladenerAnfrage()
        val loeschungen = mutableListOf<HttpRequestData>()
        val aufrufe = mutableMapOf<String, Int>()
        val sourceIds = mutableListOf<String>()
        mitAbs(loeschAbs(loeschungen), shelfmark = anfordernShelfmark(aufrufe, sourceIds), db = db) {
            val r = client.post("/api/buch/li_hoerbuch/falsch") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            // Titel und Autoren der Anfrage, nicht der ABS-Titel des falschen Buchs.
            assertEquals(
                FalscheVersion("hardcover:1001", Art.BUCH, "Die Verwandlung", listOf("Franz Kafka")),
                LiberJson.decodeFromString(FalscheVersion.serializer(), r.bodyAsText()),
            )
            assertEquals("1", loeschungen.single().url.parameters["hard"])
            val z = checkNotNull(db.eigeneZeile("usr_test0001", a.id))
            assertEquals(AnfrageStand.FEHLGESCHLAGEN, z.anfrage.stand)
            assertEquals(FALSCHE_VERSION_MELDUNG, z.anfrage.meldung)
            assertEquals(false, z.anfrage.nochmalsMoeglich)
            assertEquals(setOf("1:https://indexer.test/details/a3"), db.gesperrte("usr_test0001", "hardcover:1001"))

            // Angebote ohne das falsche EPUB (a3) …
            val angebote = LiberJson.decodeFromString(
                ListSerializer(Angebot.serializer()),
                client.get("/api/quelle/angebote?quelleId=hardcover:1001&art=BUCH") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
            )
            assertEquals(3, angebote.size)
            assertTrue(angebote.none { it.format == "epub" }, angebote.toString())
            // … und die automatische Wahl nimmt nicht wieder a3.
            assertEquals(HttpStatusCode.OK, anfordern("""{"quelleId":"hardcover:1001","art":"BUCH"}""").status)
            assertEquals(listOf("1:https://indexer.test/details/a2"), sourceIds)
        }
    }

    /** ABS löscht; danach ist die Liber-DB kaputt (hier: geschlossen). */
    private fun loeschAbsDannDbKaputt(db: AnfrageDb, loeschungen: MutableList<HttpRequestData>):
        suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData {
        val abs = loeschAbs(loeschungen)
        return { req ->
            val antwort = abs(req)
            if (req.method == HttpMethod.Delete) db.close()
            antwort
        }
    }

    @Test
    fun loeschenMeldetErfolgAuchWennDbDanachScheitert() {
        // In ABS ist das Buch weg: ein DB-Fehler danach darf kein 500 liefern (die App räumte sonst nicht auf).
        val (db, _) = dbMitGeladenerAnfrage()
        val loeschungen = mutableListOf<HttpRequestData>()
        mitAbs(loeschAbsDannDbKaputt(db, loeschungen), db = db) {
            val r = client.delete("/api/buch/li_hoerbuch") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.NoContent, r.status)
            assertEquals(1, loeschungen.size)
        }
    }

    @Test
    fun falschesBuchAntwortetAuchWennDbDanachScheitert() {
        val (db, _) = dbMitGeladenerAnfrage()
        val loeschungen = mutableListOf<HttpRequestData>()
        mitAbs(loeschAbsDannDbKaputt(db, loeschungen), db = db) {
            val r = client.post("/api/buch/li_hoerbuch/falsch") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals(
                FalscheVersion("hardcover:1001", Art.BUCH, "Die Verwandlung", listOf("Franz Kafka")),
                LiberJson.decodeFromString(FalscheVersion.serializer(), r.bodyAsText()),
            )
            assertEquals(1, loeschungen.size)
        }
    }

    @Test
    fun manuelleWahlEinerGesperrtenVersion409() {
        val db = neueDb()
        val sourceIds = mutableListOf<String>()
        mitAbs(standardAbs, shelfmark = anfordernShelfmark(mutableMapOf(), sourceIds), db = db) {
            // Angebotsliste von vor «Falsch» …
            val angebote = LiberJson.decodeFromString(
                ListSerializer(Angebot.serializer()),
                client.get("/api/quelle/angebote?quelleId=hardcover:1001&art=BUCH") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
            )
            val epub = angebote.single { it.format == "epub" }
            // … dann als falsch markiert (a3 ist das EPUB).
            db.sperren("usr_test0001", "hardcover:1001", "1:https://indexer.test/details/a3")
            val r = anfordern("""{"quelleId":"hardcover:1001","art":"BUCH","angebotId":"${epub.angebotId}"}""")
            assertEquals(HttpStatusCode.Conflict, r.status)
            val f = LiberJson.decodeFromString(app.liber.shared.Fehler.serializer(), r.bodyAsText())
            assertEquals("Diese Version hast du als falsch markiert", f.meldung)
            assertEquals(emptyList(), sourceIds)
        }
    }

    @Test
    fun sperreGiltNurFuerDenEigenenBenutzer() {
        val db = neueDb()
        // Ein anderes Konto hat a3 gesperrt; usr_test0001 sieht und bekommt es weiterhin.
        db.sperren("usr_andere", "hardcover:1001", "1:https://indexer.test/details/a3")
        val sourceIds = mutableListOf<String>()
        mitAbs(standardAbs, shelfmark = anfordernShelfmark(mutableMapOf(), sourceIds), db = db) {
            val angebote = LiberJson.decodeFromString(
                ListSerializer(Angebot.serializer()),
                client.get("/api/quelle/angebote?quelleId=hardcover:1001&art=BUCH") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
            )
            assertEquals(4, angebote.size)
            assertEquals(HttpStatusCode.OK, anfordern("""{"quelleId":"hardcover:1001","art":"BUCH"}""").status)
            assertEquals(listOf("1:https://indexer.test/details/a3"), sourceIds)
        }
    }

    @Test
    fun falschesBuchOhneEigeneAnfrage404OhneLoeschen() {
        val db = neueDb()
        // Nur eine fremde Anfrage zeigt auf das Buch.
        val fremd = db.anlegen("usr_andere", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "t9")
        db.aktualisieren(fremd.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_hoerbuch")
        val loeschungen = mutableListOf<HttpRequestData>()
        mitAbs(loeschAbs(loeschungen), db = db) {
            val r = client.post("/api/buch/li_hoerbuch/falsch") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.NotFound, r.status)
            assertTrue(r.bodyAsText().contains("Nicht über Liber angefordert"), r.bodyAsText())
            assertEquals(0, loeschungen.size)
            assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("usr_andere", fremd.id)?.stand)
            assertEquals(emptySet(), db.gesperrte("usr_andere", "hardcover:1001"))
        }
    }

    @Test
    fun buchDetailZeigtAusAnfrageNurFuerEigeneAnfrage() {
        suspend fun ApplicationTestBuilder.detail() = LiberJson.decodeFromString(
            BuchDetail.serializer(),
            client.get("/api/buch/li_hoerbuch") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
        )
        val (db, _) = dbMitGeladenerAnfrage()
        mitAbs(loeschAbs(mutableListOf()), db = db) { assertEquals(true, detail().ausAnfrage) }
        val fremdDb = neueDb()
        val fremd = fremdDb.anlegen("usr_andere", "hardcover:1001", "X", emptyList(), Art.BUCH, "t9")
        fremdDb.aktualisieren(fremd.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_hoerbuch")
        mitAbs(loeschAbs(mutableListOf()), db = fremdDb) { assertEquals(false, detail().ausAnfrage) }
        mitAbs(loeschAbs(mutableListOf()), db = null) { assertEquals(false, detail().ausAnfrage) }
    }
}
