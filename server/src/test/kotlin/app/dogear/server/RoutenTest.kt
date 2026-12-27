package app.dogear.server

import app.dogear.server.abs.AbsClient
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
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

    private fun mitAbs(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine(handler)))
        application { dogear(abs, einst) }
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
        assertEquals("dogear", o["app"]!!.jsonPrimitive.content)
        assertEquals("0.1.0", o["version"]!!.jsonPrimitive.content)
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
            return DogearJson.decodeFromString(ListSerializer(BuchKurz.serializer()), r.bodyAsText())
        }
        val buecher = liste("buecher")
        assertTrue(buecher.isNotEmpty())
        assertTrue(buecher.none { it.format == BuchFormat.HOERBUCH })
        assertTrue(liste("hoerbuecher").all { it.format == BuchFormat.HOERBUCH })
        assertEquals(2, liste("alle").size)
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
        val h = DogearJson.decodeFromString(app.dogear.shared.HoerbuchInhalt.serializer(), r.bodyAsText())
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
}
