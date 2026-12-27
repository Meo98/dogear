package app.dogear.server.abs

import app.dogear.shared.BuchFormat
import app.dogear.shared.FortschrittSetzen
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AbsClientTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun MockRequestHandleScope.antwort(name: String): HttpResponseData =
        respond(fixture(name), HttpStatusCode.OK, json)

    private fun client(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): AbsClient =
        AbsClient("http://abs.test", AbsClient.httpClient(MockEngine(handler)))

    @Test
    fun anmeldenLiefertToken() = runTest {
        var body = ""
        val abs = client { req ->
            assertEquals(HttpMethod.Post, req.method)
            assertEquals("/login", req.url.encodedPath)
            body = String(req.body.toByteArray())
            antwort("login.json")
        }
        val a = abs.anmelden("leser", "geheim")
        assertEquals("TEST-TOKEN", a.token)
        assertEquals("leser", a.benutzer)
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals("leser", obj["username"]!!.jsonPrimitive.content)
        assertEquals("geheim", obj["password"]!!.jsonPrimitive.content)
    }

    @Test
    fun buecherErkenntCbrUndHoerbuch() = runTest {
        val abs = client { req ->
            assertEquals("Bearer TEST-TOKEN", req.headers[HttpHeaders.Authorization])
            when (req.url.encodedPath) {
                "/api/libraries" -> antwort("libraries.json")
                "/api/libraries/lib_buecher/items" -> {
                    assertEquals("addedAt", req.url.parameters["sort"])
                    assertEquals("0", req.url.parameters["limit"])
                    antwort("items.json")
                }
                "/api/me" -> antwort("me.json")
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val liste = abs.buecher("TEST-TOKEN")
        assertEquals(2, liste.size)
        val cbr = liste.single { it.format == BuchFormat.CBR }
        assertEquals("Die Stadt der Träumenden Bücher 01 - Buchhaim", cbr.titel)
        assertEquals("Walter Moers", cbr.autor)
        assertEquals(1766650000000, cbr.hinzugefuegt)
        assertEquals("Testhörbuch", liste.single { it.format == BuchFormat.HOERBUCH }.titel)
    }

    @Test
    fun buchDetailUndDateipfad() = runTest {
        val abs = client { req ->
            when (req.url.encodedPath) {
                "/api/items/li_cbr" -> antwort("item-cbr.json")
                "/api/items/li_hoerbuch" -> antwort("item-hoerbuch.json")
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val d = abs.buch("TEST-TOKEN", "li_hoerbuch")
        assertEquals(BuchFormat.HOERBUCH, d.kurz.format)
        assertEquals(3600.5, d.dauerSekunden)
        assertEquals("Ein Hörbuch zum Testen.", d.beschreibung)
        assertEquals(
            "/srv/medien/buecher/Die Stadt der Träumenden Bücher 01 - Buchhaim.cbr",
            abs.dateipfad("TEST-TOKEN", "li_cbr"),
        )
        assertFailsWith<AbsFehler> { abs.dateipfad("TEST-TOKEN", "li_hoerbuch") }
    }

    @Test
    fun fortschrittRegelGiltAuchFuerEinzelabfrage() = runTest {
        // ebookProgress 0 -> progress zählt, wie in den Listen
        val abs = client {
            respond(
                """{"libraryItemId":"li_hoerbuch","progress":0.5,"ebookProgress":0,"isFinished":false,"lastUpdate":1}""",
                HttpStatusCode.OK, json,
            )
        }
        assertEquals(0.5, abs.fortschritt("TEST-TOKEN", "li_hoerbuch")!!.anteil)
    }

    @Test
    fun buchDetailUeberlebtFortschrittFehlerAusserAnmeldung() = runTest {
        fun abs(status: HttpStatusCode) = client { req ->
            if (req.url.encodedPath.startsWith("/api/me/progress/")) respond("x", status)
            else antwort("item-hoerbuch.json")
        }
        assertNull(abs(HttpStatusCode.InternalServerError).buch("TEST-TOKEN", "li_hoerbuch").kurz.fortschritt)
        assertEquals(401, assertFailsWith<AbsFehler> {
            abs(HttpStatusCode.Unauthorized).buch("TEST-TOKEN", "li_hoerbuch")
        }.status)
    }

    @Test
    fun inArbeitLiestItems() = runTest {
        val abs = client { req ->
            if (req.url.encodedPath == "/api/me") antwort("me.json") else {
                assertEquals("1000", req.url.parameters["limit"])
                antwort("in-progress.json")
            }
        }
        val liste = abs.inArbeit("TEST-TOKEN")
        assertEquals(listOf("li_cbr"), liste.map { it.id })
        assertEquals(0.37, liste.single().fortschritt)
    }

    @Test
    fun listeHatFortschritt() = runTest {
        val abs = client { req ->
            when (req.url.encodedPath) {
                "/api/libraries" -> antwort("libraries.json")
                "/api/libraries/lib_buecher/items" -> antwort("items.json")
                "/api/me" -> antwort("me.json")
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val liste = abs.buecher("TEST-TOKEN")
        // ebookProgress > 0 gewinnt, sonst progress
        assertEquals(0.37, liste.single { it.id == "li_cbr" }.fortschritt)
        assertEquals(0.5, liste.single { it.id == "li_hoerbuch" }.fortschritt)
    }

    @Test
    fun fortschrittWirdAbgebildet() = runTest {
        val abs = client { antwort("progress.json") }
        val f = abs.fortschritt("TEST-TOKEN", "li_cbr")!!
        assertEquals("li_cbr", f.buchId)
        assertEquals(0.37, f.anteil)
        assertEquals("""{"typ":"comic","seite":12}""", f.locator)
        assertEquals(false, f.fertig)
        assertEquals(1766700000000, f.aktualisiert)
    }

    @Test
    fun fortschritt404IstNull() = runTest {
        val abs = client { respond("Not Found", HttpStatusCode.NotFound) }
        assertNull(abs.fortschritt("TEST-TOKEN", "li_cbr"))
    }

    @Test
    fun fortschrittSetzenSchicktPatch() = runTest {
        var methode: HttpMethod? = null
        var pfad = ""
        var body = ""
        val abs = client { req ->
            methode = req.method
            pfad = req.url.encodedPath
            body = String(req.body.toByteArray())
            respond("", HttpStatusCode.OK)
        }
        val locator = """{"typ":"comic","seite":12}"""
        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(0.37, locator, false))
        assertEquals(HttpMethod.Patch, methode)
        assertEquals("/api/me/progress/li_cbr", pfad)
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals(0.37, obj["ebookProgress"]!!.jsonPrimitive.content.toDouble())
        assertEquals(locator, obj["ebookLocation"]!!.jsonPrimitive.content)
        assertEquals("false", obj["isFinished"]!!.jsonPrimitive.content)

        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(0.5, null))
        assertEquals(JsonNull, Json.parseToJsonElement(body).jsonObject["ebookLocation"])
    }

    @Test
    fun fortschrittSetzenOhneFertigSchicktKeinIsFinished() = runTest {
        // ABS 2.38 setzt bei isFinished:false einen fertigen Eintrag auf progress 0 zurück.
        var body = ""
        val abs = client { req ->
            body = String(req.body.toByteArray())
            respond("", HttpStatusCode.OK)
        }
        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(0.5, null, fertig = null))
        val obj = Json.parseToJsonElement(body).jsonObject
        assertFalse("isFinished" in obj, "isFinished darf nicht mitgehen: $body")

        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(1.0, null, fertig = true))
        assertEquals("true", Json.parseToJsonElement(body).jsonObject["isFinished"]!!.jsonPrimitive.content)
    }

    @Test
    fun ebookReichtRangeDurchUndGibt206AnBlock() = runTest {
        var range: String? = null
        val abs = client { req ->
            range = req.headers[HttpHeaders.Range]
            respond("xyz", HttpStatusCode.PartialContent)
        }
        val status = abs.ebook("TEST-TOKEN", "li_cbr", "bytes=0-9") { it.status }
        assertEquals("bytes=0-9", range)
        assertEquals(HttpStatusCode.PartialContent, status)
    }

    @Test
    fun coverStreamtUndFehlerRuftBlockNichtAuf() = runTest {
        val ok = client { respond("bild", HttpStatusCode.OK) }
        assertEquals("bild", ok.cover("TEST-TOKEN", "li_cbr") { it.bodyAsText() })
        val kaputt = client { respond("", HttpStatusCode.NotFound) }
        var aufgerufen = false
        val e = assertFailsWith<AbsFehler> { kaputt.cover("TEST-TOKEN", "li_cbr") { aufgerufen = true } }
        assertEquals(404, e.status)
        assertEquals(false, aufgerufen)
    }

    @Test
    fun abs401WirftAbsFehler() = runTest {
        val abs = client { respond("Unauthorized", HttpStatusCode.Unauthorized) }
        val e = assertFailsWith<AbsFehler> { abs.buecher("TEST-TOKEN") }
        assertEquals(401, e.status)
    }
}
