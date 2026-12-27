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
    fun loeschenHartMitTokenDesBenutzers() = runTest {
        val gesehen = mutableListOf<HttpRequestData>()
        val abs = client { req ->
            gesehen += req
            respond("OK", HttpStatusCode.OK)
        }
        abs.loeschen("TEST-TOKEN", "li_cbr")
        val req = gesehen.single()
        assertEquals(HttpMethod.Delete, req.method)
        assertEquals("/api/items/li_cbr", req.url.encodedPath)
        assertEquals("1", req.url.parameters["hard"])
        assertEquals("Bearer TEST-TOKEN", req.headers[HttpHeaders.Authorization])
    }

    @Test
    fun loeschenOhneRechtWirft403() = runTest {
        val abs = client { respond("Forbidden", HttpStatusCode.Forbidden) }
        assertEquals(403, assertFailsWith<AbsFehler> { abs.loeschen("TEST-TOKEN", "li_cbr") }.status)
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
        assertFalse("isFinished" in obj, "fertig=false darf nicht als isFinished:false an ABS gehen: $body")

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

        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(0.5, null, fertig = false))
        assertFalse("isFinished" in Json.parseToJsonElement(body).jsonObject, body)

        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(1.0, null, fertig = true))
        assertEquals("true", Json.parseToJsonElement(body).jsonObject["isFinished"]!!.jsonPrimitive.content)
    }

    @Test
    fun vonVornEbookSchicktZweiPatches() = runTest {
        for (fertig in listOf(true, null)) { // fertiger und unfertiger Eintrag: gleiche Sequenz
            val bodies = mutableListOf<String>()
            val abs = client { req ->
                bodies += String(req.body.toByteArray())
                respond("", HttpStatusCode.OK)
            }
            abs.fortschrittSetzen(
                "TEST-TOKEN", "li_cbr",
                FortschrittSetzen(0.7, """{"typ":"comic","seite":3}""", fertig = fertig, vonVorn = true),
            )
            assertEquals(2, bodies.size, "fertig=$fertig: $bodies")
            val erst = Json.parseToJsonElement(bodies[0]).jsonObject
            assertEquals(setOf("isFinished"), erst.keys, bodies[0])
            assertEquals("true", erst["isFinished"]!!.jsonPrimitive.content)
            val zweit = Json.parseToJsonElement(bodies[1]).jsonObject
            assertEquals("false", zweit["isFinished"]!!.jsonPrimitive.content)
            assertEquals(0.0, zweit["progress"]!!.jsonPrimitive.content.toDouble())
            assertEquals(0.0, zweit["ebookProgress"]!!.jsonPrimitive.content.toDouble())
            assertEquals(JsonNull, zweit["ebookLocation"])
            assertFalse("currentTime" in zweit, bodies[1])
            assertFalse("markAsFinishedTimeRemaining" in zweit, bodies[1])
        }
    }

    @Test
    fun vonVornHoerbuchSchicktZweiPatches() = runTest {
        for (fertig in listOf(true, null)) {
            val bodies = mutableListOf<String>()
            val abs = client { req ->
                bodies += String(req.body.toByteArray())
                respond("", HttpStatusCode.OK)
            }
            abs.fortschrittSetzen(
                "TEST-TOKEN", "li_hoerbuch",
                FortschrittSetzen(0.0, null, fertig = fertig, sekunden = 0.0, dauer = 3600.0, vonVorn = true),
            )
            assertEquals(2, bodies.size, "fertig=$fertig: $bodies")
            val erst = Json.parseToJsonElement(bodies[0]).jsonObject
            assertEquals(setOf("isFinished"), erst.keys, bodies[0])
            assertEquals("true", erst["isFinished"]!!.jsonPrimitive.content)
            val zweit = Json.parseToJsonElement(bodies[1]).jsonObject
            assertEquals("false", zweit["isFinished"]!!.jsonPrimitive.content)
            assertEquals(0.0, zweit["currentTime"]!!.jsonPrimitive.content.toDouble())
            assertEquals(0.0, zweit["progress"]!!.jsonPrimitive.content.toDouble())
            assertEquals(0.0, zweit["markAsFinishedTimeRemaining"]!!.jsonPrimitive.content.toDouble())
            assertFalse("ebookProgress" in zweit, bodies[1])
            assertFalse("ebookLocation" in zweit, bodies[1])
        }
    }

    @Test
    fun ohneVonVornNieIsFinishedFalse() = runTest {
        var body = ""
        val abs = client { req ->
            body = String(req.body.toByteArray())
            respond("", HttpStatusCode.OK)
        }
        abs.fortschrittSetzen("TEST-TOKEN", "li_cbr", FortschrittSetzen(0.5, null, fertig = false, vonVorn = false))
        assertFalse("isFinished" in Json.parseToJsonElement(body).jsonObject, body)
    }

    @Test
    fun hoerbuchAusFixture() = runTest {
        val abs = client { req ->
            assertEquals("/api/items/li_hoerbuch", req.url.encodedPath)
            assertEquals("1", req.url.parameters["expanded"])
            antwort("item-hoerbuch-expanded.json")
        }
        val h = abs.hoerbuch("TEST-TOKEN", "li_hoerbuch")
        assertEquals("li_hoerbuch", h.buchId)
        assertEquals(3600.5, h.dauer)
        assertEquals(3, h.spuren.size)
        assertEquals(1200.0, h.spuren[1].start)
        assertEquals(1200.0, h.spuren[1].dauer)
        assertEquals("audio/mpeg", h.spuren[2].mime)
        assertEquals(listOf(0, 1, 2), h.spuren.map { it.index })
        assertEquals(4, h.kapitel.size)
        assertEquals("Erstes Kapitel", h.kapitel[1].titel)
        assertEquals(900.0, h.kapitel[1].start)
        assertEquals(1800.0, h.kapitel[1].ende)
    }

    @Test
    fun hoerbuchOhneKapitelErzeugtSpurKapitel() = runTest {
        val abs = client { antwort("item-hoerbuch-ohne-kapitel.json") }
        val h = abs.hoerbuch("TEST-TOKEN", "li_hoerbuch")
        assertEquals(listOf("Kapitel 01", "Kapitel 02", "Kapitel 03"), h.kapitel.map { it.titel })
        assertEquals(1200.0, h.kapitel[1].start)
        assertEquals(2400.0, h.kapitel[1].ende)
        assertEquals(3600.5, h.kapitel[2].ende)
    }

    @Test
    fun spurStreamtDateiDerSpurUndReichtRangeDurch() = runTest {
        var pfad = ""
        var range: String? = null
        val abs = client { req ->
            if (req.url.encodedPath == "/api/items/li_hoerbuch") antwort("item-hoerbuch-expanded.json")
            else {
                pfad = req.url.encodedPath
                range = req.headers[HttpHeaders.Range]
                respond("audio", HttpStatusCode.PartialContent)
            }
        }
        val status = abs.spur("TEST-TOKEN", "li_hoerbuch", 1, "bytes=0-9") { it.status }
        assertEquals(HttpStatusCode.PartialContent, status)
        assertEquals("/api/items/li_hoerbuch/file/2002", pfad)
        assertEquals("bytes=0-9", range)
        assertEquals(404, assertFailsWith<AbsFehler> {
            abs.spur("TEST-TOKEN", "li_hoerbuch", 3, null) { }
        }.status)
    }

    @Test
    fun audioFortschrittSchicktCurrentTime() = runTest {
        var body = ""
        val abs = client { req ->
            body = String(req.body.toByteArray())
            respond("", HttpStatusCode.OK)
        }
        abs.fortschrittSetzen("TEST-TOKEN", "li_hoerbuch", FortschrittSetzen(0.5, null, sekunden = 1800.0, dauer = 3600.0))
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals(1800.0, obj["currentTime"]!!.jsonPrimitive.content.toDouble())
        assertEquals(3600.0, obj["duration"]!!.jsonPrimitive.content.toDouble())
        assertEquals(0.5, obj["progress"]!!.jsonPrimitive.content.toDouble())
        assertFalse("ebookLocation" in obj, body)
        assertFalse("ebookProgress" in obj, body)
        assertFalse("isFinished" in obj, body)

        abs.fortschrittSetzen("TEST-TOKEN", "li_hoerbuch", FortschrittSetzen(1.0, null, fertig = true, sekunden = 3600.0, dauer = 3600.0))
        assertEquals("true", Json.parseToJsonElement(body).jsonObject["isFinished"]!!.jsonPrimitive.content)
    }

    @Test
    fun fortschrittLiestSekunden() = runTest {
        val abs = client {
            respond(
                """{"libraryItemId":"li_hoerbuch","progress":0.5,"currentTime":1800.25,"isFinished":false,"lastUpdate":1}""",
                HttpStatusCode.OK, json,
            )
        }
        assertEquals(1800.25, abs.fortschritt("TEST-TOKEN", "li_hoerbuch")!!.sekunden)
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
