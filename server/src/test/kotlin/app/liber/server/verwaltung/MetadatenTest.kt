package app.liber.server.verwaltung

import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Metadaten lesen und ändern: nur geänderte Felder per `PATCH /api/items/{id}/media`, Stand gegen 409. Nur MockEngine. */
class MetadatenTest {

    private val admin = fixture("authorize-admin.json")
    private val leser = fixture("authorize-leser.json")
    private val stand0 = 1766650000000L

    /**
     * ABS-Mock mit einem Item im Speicher: GET liefert es, PATCH auf `/media` übernimmt den Titel und setzt
     * `updatedAt` neu. [vorDemLesen] ändert das Item, bevor Liber es frisch holt (gleichzeitige Änderung).
     */
    private fun abs(
        anfragen: MutableList<HttpRequestData>,
        authorize: String = admin,
        vorDemLesen: (JsonObject) -> JsonObject = { it },
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData {
        var item = LiberJson.parseToJsonElement(fixture("item-expanded-reihen.json")).jsonObject
        var gelesen = false
        return { req ->
            anfragen += req
            val pfad = req.url.encodedPath
            when {
                pfad == "/api/authorize" && req.method == HttpMethod.Post -> antwortJson(authorize)
                pfad == "/api/items/li_reihen" && req.method == HttpMethod.Get -> {
                    if (!gelesen) {
                        item = vorDemLesen(item)
                        gelesen = true
                    }
                    antwortJson(item.toString())
                }
                pfad == "/api/items/li_reihen/media" && req.method == HttpMethod.Patch -> {
                    val patch = LiberJson.parseToJsonElement(String(req.body.toByteArray())).jsonObject
                    val p = patch["metadata"]!!.jsonObject
                    val media = item["media"]!!.jsonObject
                    val meta = media["metadata"]!!.jsonObject
                    // Wie ABS: description speichert das HTML, descriptionPlain verwirft alle Tags ohne Ersatz.
                    val beschreibung = p["description"]?.let { d ->
                        val html = (d as? JsonPrimitive)?.takeIf { it.isString }?.content
                        mapOf(
                            "description" to (html?.let { JsonPrimitive(it) } ?: JsonNull),
                            "descriptionPlain" to (html?.let { JsonPrimitive(absOhneTags(it)) } ?: JsonNull),
                        )
                    }.orEmpty()
                    val neu = meta + listOfNotNull(p["title"]?.let { "title" to it }) + beschreibung
                    item = JsonObject(
                        item + mapOf(
                            "updatedAt" to JsonPrimitive(stand0 + 1000),
                            "media" to JsonObject(media + ("metadata" to JsonObject(neu))),
                        ),
                    )
                    antwortJson("""{"updated":true,"libraryItem":$item}""")
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
    }

    /** ABS' `stripAllTags` (htmlSanitizer.js): Tags weg ohne Ersatz, dann Entities dekodiert. */
    private fun absOhneTags(html: String): String =
        html.replace(Regex("<[^>]*>"), "").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    private fun aendern(
        titel: String = "Die_Verwandlung",
        stand: Long = stand0,
        reihe: String? = "Erzählungen",
        beschreibung: String? = "Gregor Samsa erwacht verwandelt.",
    ) = MetadatenAendern(titel, listOf("Franz Kafka", "Max Brod"), reihe, "2", beschreibung, stand)

    private suspend fun ApplicationTestBuilder.speichern(m: MetadatenAendern): HttpResponse =
        client.put("/api/verwaltung/buch/li_reihen/metadaten") {
            bearerAuth("TEST-TOKEN")
            contentType(ContentType.Application.Json)
            setBody(LiberJson.encodeToString(MetadatenAendern.serializer(), m))
        }

    private fun List<HttpRequestData>.patches() = filter { it.method == HttpMethod.Patch }

    private fun List<HttpRequestData>.itemAufrufe() = filter { it.url.encodedPath.startsWith("/api/items/") }

    private fun fehler(text: String) = LiberJson.decodeFromString(Fehler.serializer(), text)

    private fun stand(text: String) = LiberJson.decodeFromString(MetadatenStand.serializer(), text)

    @Test
    fun lesenLiefertRohtitelUndStand() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = client.get("/api/verwaltung/buch/li_reihen/metadaten") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertEquals(
                MetadatenStand(
                    buchId = "li_reihen",
                    titel = "Die_Verwandlung",
                    autoren = listOf("Franz Kafka", "Max Brod"),
                    reihe = "Erzählungen",
                    reihenNummer = "2",
                    beschreibung = "Gregor Samsa erwacht verwandelt.",
                    stand = stand0,
                ),
                stand(r.bodyAsText()),
            )
            // Frisch mit dem Token des Aufrufers (V2), erweitert.
            val get = anfragen.itemAufrufe().single()
            assertEquals("1", get.url.parameters["expanded"])
            assertEquals("Bearer TEST-TOKEN", get.headers[HttpHeaders.Authorization])
        }
    }

    @Test
    fun speichernSchicktPatch() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = speichern(aendern(titel = "Die Verwandlung"))
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val patch = anfragen.patches().single()
            assertEquals("/api/items/li_reihen/media", patch.url.encodedPath)
            assertEquals("Bearer TEST-TOKEN", patch.headers[HttpHeaders.Authorization])
            val body = LiberJson.parseToJsonElement(String(patch.body.toByteArray())).jsonObject
            // Nur der Titel hat sich geändert, also nur er geht an ABS.
            assertEquals(setOf("title"), body["metadata"]!!.jsonObject.keys)
            assertEquals("Die Verwandlung", body["metadata"]!!.jsonObject["title"]!!.jsonPrimitive.content)
            // Antwort: der neue Stand, frisch geholt (nicht aus der PATCH-Antwort).
            val neu = stand(r.bodyAsText())
            assertEquals("Die Verwandlung", neu.titel)
            assertEquals(stand0 + 1000, neu.stand)
            val gets = anfragen.itemAufrufe().filter { it.method == HttpMethod.Get }
            assertEquals(2, gets.size)
            assertTrue(anfragen.indexOf(gets[1]) > anfragen.indexOf(patch))
        }
    }

    @Test
    fun alterStand409OhnePatch() {
        val anfragen = mutableListOf<HttpRequestData>()
        // Jemand anders hat das Buch nach dem Laden geändert.
        mitAbs(abs(anfragen, vorDemLesen = { JsonObject(it + ("updatedAt" to JsonPrimitive(stand0 + 5))) })) {
            val r = speichern(aendern(titel = "Die Verwandlung"))
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler("Inzwischen geändert – bitte neu laden"), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun ungueltig400OhneAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = speichern(aendern(titel = "  "))
            assertEquals(HttpStatusCode.BadRequest, r.status)
            assertEquals(Fehler("Ungültig: titel"), fehler(r.bodyAsText()))
            val r2 = speichern(aendern(beschreibung = "x".repeat(20_001)))
            assertEquals(Fehler("Ungültig: beschreibung"), fehler(r2.bodyAsText()))
            // Nur die Rechte wurden gefragt, das Buch nicht angefasst.
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }

    @Test
    fun ohneAenderrecht403() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, authorize = leser)) {
            val r = speichern(aendern(titel = "Die Verwandlung"))
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
            val lesen = client.get("/api/verwaltung/buch/li_reihen/metadaten") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.Forbidden, lesen.status)
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }

    @Test
    fun nichtsGeaendertKeinPatch() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = speichern(aendern())
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertEquals(emptyList(), anfragen.patches())
            assertEquals(stand0, stand(r.bodyAsText()).stand)
        }
    }

    @Test
    fun nurLesen503OhnePatch() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            val r = speichern(aendern(titel = "Die Verwandlung"))
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Fehler(NUR_LESEN), fehler(r.bodyAsText()))
            // Vor jedem ABS-Aufruf (V1), auch vor authorize.
            assertEquals(emptyList(), anfragen)
            // Lesen geht im Prüfmodus weiter.
            val lesen = client.get("/api/verwaltung/buch/li_reihen/metadaten") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, lesen.status)
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun ungueltigeIdOhneAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = client.get("/api/verwaltung/buch/li%2Freihen/metadaten") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.BadRequest, r.status)
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }

    @Test
    fun zeilenumbruchUeberlebtSpeichernUndLesen() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = speichern(aendern(beschreibung = "A\nB <c> & \"d\""))
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertEquals("A\nB <c> & \"d\"", stand(r.bodyAsText()).beschreibung)
            val gelesen = client.get("/api/verwaltung/buch/li_reihen/metadaten") { bearerAuth("TEST-TOKEN") }
            assertEquals("A\nB <c> & \"d\"", stand(gelesen.bodyAsText()).beschreibung)
            // Nochmals unverändert gespeichert: kein zweiter PATCH, das HTML in ABS bleibt.
            val nochmal = speichern(aendern(beschreibung = "A\nB <c> & \"d\"", stand = stand0 + 1000))
            assertEquals(HttpStatusCode.OK, nochmal.status, nochmal.bodyAsText())
            assertEquals(1, anfragen.patches().size)
        }
    }

    @Test
    fun beschreibungMitSkriptNurText() {
        val anfragen = mutableListOf<HttpRequestData>()
        val boese = "<p>Gut</p><script>alert(1)</script><img src=x onerror=\"alert(2)\"><b>fett</b>"
        mitAbs(abs(anfragen, vorDemLesen = { item ->
            val media = item["media"]!!.jsonObject
            val meta = media["metadata"]!!.jsonObject + ("description" to JsonPrimitive(boese))
            JsonObject(item + ("media" to JsonObject(media + ("metadata" to JsonObject(meta)))))
        })) {
            val r = client.get("/api/verwaltung/buch/li_reihen/metadaten") { bearerAuth("TEST-TOKEN") }
            val text = stand(r.bodyAsText()).beschreibung!!
            assertEquals("Gut\nfett", text)
            assertTrue('<' !in text && "onerror" !in text && "alert" !in text, text)
        }
    }

    @Test
    fun kaputtesJson400() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            for (body in listOf("{kaputt", """{"titel":"T"}""", "[]")) {
                val r = client.put("/api/verwaltung/buch/li_reihen/metadaten") {
                    bearerAuth("TEST-TOKEN")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                assertEquals(HttpStatusCode.BadRequest, r.status, body)
                assertEquals(Fehler("Ungültig: Anfrage"), fehler(r.bodyAsText()))
            }
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }
    /** Gültiger Body für li_reihen, mit Leerzeichen auf genau [laenge] Bytes aufgefüllt. */
    private fun aufgefuellt(laenge: Int): ByteArray {
        val json = LiberJson.encodeToString(MetadatenAendern.serializer(), aendern(titel = "Neu")).toByteArray()
        return json + ByteArray(laenge - json.size) { ' '.code.toByte() }
    }

    @Test
    fun zuGrosserBody413OhneAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = client.put("/api/verwaltung/buch/li_reihen/metadaten") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody(aufgefuellt(MAX_JSON_BYTES.toInt() + 1))
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(Fehler(ANFRAGE_ZU_GROSS), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }

    @Test
    fun zuGrosserBodyOhneLaenge413() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            // Chunked, ohne Content-Length: Liber bricht beim Lesen ab.
            val bytes = aufgefuellt(MAX_JSON_BYTES.toInt() * 4)
            val r = client.put("/api/verwaltung/buch/li_reihen/metadaten") {
                bearerAuth("TEST-TOKEN")
                setBody(
                    object : OutgoingContent.WriteChannelContent() {
                        override val contentType = ContentType.Application.Json
                        override suspend fun writeTo(channel: ByteWriteChannel) = channel.writeFully(bytes)
                    },
                )
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }

    @Test
    fun bodyGenauAmLimitGeht() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = client.put("/api/verwaltung/buch/li_reihen/metadaten") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody(aufgefuellt(MAX_JSON_BYTES.toInt()))
            }
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertEquals("Neu", stand(r.bodyAsText()).titel)
        }
    }

    @Test
    fun andererInhaltstyp415() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = client.put("/api/verwaltung/buch/li_reihen/metadaten") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Text.Plain)
                setBody(LiberJson.encodeToString(MetadatenAendern.serializer(), aendern()))
            }
            assertEquals(HttpStatusCode.UnsupportedMediaType, r.status)
            assertEquals(emptyList(), anfragen.itemAufrufe())
        }
    }
}
