package app.liber.server.verwaltung

import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenStand
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Abgleich: Treffer über ABS' `/api/search/books` suchen, im Register ablegen, gewählte Felder per
 * `PATCH /api/items/{id}/media` übernehmen. Nur MockEngine, nie ein echter Abgleich.
 */
class AbgleichTest {

    private val admin = fixture("authorize-admin.json")
    private val ohneUpload = admin.replace("\"upload\":true", "\"upload\":false")
    private val coverImOrdner = admin.replace("\"storeCoverWithItem\":false", "\"storeCoverWithItem\":true")
    private val anderer = admin.replace("usr_admin0001", "usr_anderer01")
    private val stand0 = 1766650000000L
    private val googleCover = "https://books.google.com/books/content?id=gb_verw1&printsec=frontcover&img=1&zoom=1&source=gbs_api"

    /**
     * ABS-Mock: `authorize` mit [authorize] (Token `ANDERER-TOKEN` mit [anderer]), das Item `li_reihen`,
     * die Suche je `provider` aus der Fixture, ein PATCH auf `/media` setzt `updatedAt` neu.
     */
    private fun abs(
        anfragen: MutableList<HttpRequestData>,
        authorize: String = admin,
        openlibrary: String = "[]",
        coverFehler: Boolean = false,
        aktuell: () -> String = { authorize },
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData {
        var item = LiberJson.parseToJsonElement(fixture("item-expanded-reihen.json")).jsonObject
        return abs@{ req ->
            anfragen += req
            val pfad = req.url.encodedPath
            when {
                pfad == "/api/authorize" && req.method == HttpMethod.Post ->
                    antwortJson(if (req.headers[HttpHeaders.Authorization] == "Bearer ANDERER-TOKEN") anderer else aktuell())
                pfad == "/api/items/li_reihen" && req.method == HttpMethod.Get -> antwortJson(item.toString())
                pfad == "/api/items/li_reihen/media" && req.method == HttpMethod.Patch -> {
                    // Wie ABS (`updateMedia` → `uploadCover`): Download gescheitert = 400, nichts geändert.
                    if (coverFehler && "url" in req.json()) return@abs respond("Failed to download image from url", HttpStatusCode.BadRequest)
                    item = JsonObject(item + ("updatedAt" to JsonPrimitive(stand0 + 1000)))
                    antwortJson("""{"updated":true,"libraryItem":$item}""")
                }
                pfad == "/api/search/books" && req.method == HttpMethod.Get -> when (req.url.parameters["provider"]) {
                    "google" -> antwortJson(fixture("search-books-google.json"))
                    "audible.de" -> antwortJson(fixture("search-books-audible.json"))
                    "itunes" -> antwortJson("""{"error":"kaputt"}""")
                    "openlibrary" -> antwortJson(openlibrary)
                    else -> antwortJson("[]")
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
    }

    private suspend fun ApplicationTestBuilder.suchen(
        anbieter: String = "google",
        titel: String = "Die Verwandlung",
        autor: String? = "Franz Kafka",
        buch: String = "li_reihen",
        token: String = "TEST-TOKEN",
    ): HttpResponse = client.get("/api/verwaltung/buch/$buch/treffer") {
        bearerAuth(token)
        parameter("anbieter", anbieter)
        parameter("titel", titel)
        autor?.let { parameter("autor", it) }
    }

    private fun treffer(text: String): List<Treffer> = LiberJson.decodeFromString(ListSerializer(Treffer.serializer()), text)

    private suspend fun ApplicationTestBuilder.uebernehmen(
        body: String,
        buch: String = "li_reihen",
        token: String = "TEST-TOKEN",
    ): HttpResponse = client.post("/api/verwaltung/buch/$buch/abgleich") {
        bearerAuth(token)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.uebernehmen(
        trefferId: String,
        vararg felder: TrefferFeld,
        stand: Long = stand0,
        token: String = "TEST-TOKEN",
    ): HttpResponse = uebernehmen(
        LiberJson.encodeToString(TrefferUebernehmen.serializer(), TrefferUebernehmen(trefferId, felder.toList(), stand)),
        token = token,
    )

    private fun List<HttpRequestData>.patches() = filter { it.method == HttpMethod.Patch }

    private fun List<HttpRequestData>.suchen() = filter { it.url.encodedPath == "/api/search/books" }

    private suspend fun HttpRequestData.json(): JsonObject = LiberJson.parseToJsonElement(String(body.toByteArray())).jsonObject

    private fun fehler(text: String) = LiberJson.decodeFromString(Fehler.serializer(), text)

    @Test
    fun sucheMitAnzeigeTitel() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = suchen(titel = "Die Stadt", autor = "Walter Moers")
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val s = anfragen.suchen().single()
            assertTrue("title=Die%20Stadt" in s.url.encodedQuery, s.url.encodedQuery)
            assertEquals("google", s.url.parameters["provider"])
            assertEquals("Die Stadt", s.url.parameters["title"])
            assertEquals("Walter Moers", s.url.parameters["author"])
            assertEquals("Bearer TEST-TOKEN", s.headers[HttpHeaders.Authorization])

            // Ein `null` in der ABS-Liste (Google ohne volumeInfo) fällt weg.
            val liste = treffer(r.bodyAsText())
            assertEquals(2, liste.size)
            val erster = liste[0]
            assertEquals("google", erster.anbieter)
            assertEquals("Die Verwandlung", erster.titel)
            assertEquals("Erzählung", erster.untertitel)
            assertEquals("Franz Kafka, Max Brod", erster.autoren)
            assertEquals("1915", erster.jahr)
            assertEquals("Als Gregor Samsa eines Morgens aus unruhigen Träumen erwachte …", erster.beschreibung)
            assertTrue(erster.hatCover)
            assertNull(erster.reihe)
            assertFalse(liste[1].hatCover)
            assertTrue(Regex("[A-Za-z0-9_-]{22}").matches(erster.trefferId))

            // Audible liefert Reihen: die erste mit Nummer.
            val audible = treffer(suchen(anbieter = "audible.de").bodyAsText()).single()
            assertEquals("Kafka-Hörspiele", audible.reihe)
            assertEquals("3", audible.reihenNummer)

            // Ohne Autor kein author-Parameter mit Inhalt; ein Nicht-Array von ABS zählt als leer.
            val leer = suchen(anbieter = "itunes", autor = null)
            assertEquals(HttpStatusCode.OK, leer.status)
            assertEquals(emptyList(), treffer(leer.bodyAsText()))
            assertEquals("", anfragen.suchen().last().url.parameters["author"].orEmpty())
        }
    }

    @Test
    fun unbekannterAnbieter400() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = suchen(anbieter = "amazon")
            assertEquals(HttpStatusCode.BadRequest, r.status)
            assertEquals(Fehler("Ungültig: anbieter"), fehler(r.bodyAsText()))
            assertEquals(HttpStatusCode.BadRequest, suchen(titel = "  ").status)
            assertEquals(HttpStatusCode.BadRequest, suchen(titel = "x".repeat(301)).status)
            assertEquals(HttpStatusCode.BadRequest, suchen(autor = "x".repeat(301)).status)
            assertEquals(HttpStatusCode.OK, suchen(titel = "x".repeat(300), autor = "y".repeat(300)).status)
            assertEquals(1, anfragen.suchen().size)
        }
    }

    @Test
    fun sucheHoltBuchZuerst() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            // Buch, das ABS diesem Konto nicht zeigt (404): keine Suche, kein Treffer im Register.
            val r = suchen(buch = "li_fremd")
            assertEquals(HttpStatusCode.NotFound, r.status)
            assertEquals(emptyList(), anfragen.suchen())
        }
    }

    @Test
    fun trefferOhneUrlNachAussen() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            for (anbieter in listOf("google", "audible.de")) {
                val text = suchen(anbieter = anbieter).bodyAsText()
                assertTrue(text.startsWith("["), text)
                assertFalse("http" in text, text)
            }
        }
    }

    @Test
    fun uebernehmenNurGewaehlteFelder() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val id = treffer(suchen(anbieter = "audible.de").bodyAsText()).single().trefferId
            val r = uebernehmen(id, TrefferFeld.TITEL, TrefferFeld.REIHE)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val patch = anfragen.patches().single().json()
            // Nur metadata, kein url; darin nur Titel und Reihen (erste ersetzt, übrige unverändert).
            assertEquals(setOf("metadata"), patch.keys)
            val meta = patch["metadata"]!!.jsonObject
            assertEquals(setOf("title", "series"), meta.keys)
            assertEquals("Die Verwandlung", meta["title"]!!.jsonPrimitive.content)
            val reihen = buildJsonArray {
                add(buildJsonObject { put("name", "Kafka-Hörspiele"); put("sequence", "3") })
                add(buildJsonObject { put("name", "Klassiker"); put("sequence", JsonNull) })
            }
            assertEquals(reihen, meta["series"])
            // Antwort: der neue Stand, frisch aus ABS.
            assertEquals(stand0 + 1000, LiberJson.decodeFromString(MetadatenStand.serializer(), r.bodyAsText()).stand)

            // Leere Feldliste: 400, kein PATCH.
            val leer = uebernehmen(id, stand = stand0 + 1000)
            assertEquals(HttpStatusCode.BadRequest, leer.status)
            assertEquals(Fehler("Ungültig: felder"), fehler(leer.bodyAsText()))
            // Kaputtes JSON: 400.
            assertEquals(HttpStatusCode.BadRequest, uebernehmen("""{"trefferId":"x"""").status)
            assertEquals(1, anfragen.patches().size)
        }
    }

    @Test
    fun autorenUndBeschreibungAusTreffer() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            val r = uebernehmen(id, TrefferFeld.AUTOREN, TrefferFeld.BESCHREIBUNG)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val meta = anfragen.patches().single().json()["metadata"]!!.jsonObject
            assertEquals(setOf("authors", "description"), meta.keys)
            val autoren = buildJsonArray {
                add(buildJsonObject { put("name", "Franz Kafka") })
                add(buildJsonObject { put("name", "Max Brod") })
            }
            assertEquals(autoren, meta["authors"])
            // Unverändert, wie der Anbieter sie liefert; ABS säubert das HTML selbst.
            assertEquals("<p>Als Gregor Samsa eines Morgens aus unruhigen Träumen erwachte …</p>", meta["description"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun coverAlsUrlAusRegister() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            // Ein `url` vom Client kennt TrefferUebernehmen nicht: es wird ignoriert.
            val body = buildJsonObject {
                put("trefferId", id)
                put("felder", JsonArray(listOf(JsonPrimitive("COVER"))))
                put("stand", stand0)
                put("url", "https://boese.test/x.png")
            }.toString()
            val r = uebernehmen(body)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val patch = anfragen.patches().single().json()
            assertEquals(setOf("url"), patch.keys)
            assertEquals(googleCover, patch["url"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun fremderOderAbgelaufenerTreffer404() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val abgelaufen = uebernehmen("AAAAAAAAAAAAAAAAAAAAAA", TrefferFeld.TITEL)
            assertEquals(HttpStatusCode.NotFound, abgelaufen.status)
            assertEquals(Fehler(TREFFER_ABGELAUFEN), fehler(abgelaufen.bodyAsText()))

            val id = treffer(suchen().bodyAsText())[0].trefferId
            // Anderes Konto: derselbe Treffer gehört ihm nicht.
            val fremd = uebernehmen(id, TrefferFeld.TITEL, token = "ANDERER-TOKEN")
            assertEquals(HttpStatusCode.NotFound, fremd.status)
            // Anderes Buch: der Treffer ist an li_reihen gebunden.
            val anderesBuch = client.post("/api/verwaltung/buch/li_anderes/abgleich") {
                bearerAuth("TEST-TOKEN")
                contentType(ContentType.Application.Json)
                setBody(LiberJson.encodeToString(TrefferUebernehmen.serializer(), TrefferUebernehmen(id, listOf(TrefferFeld.TITEL), stand0)))
            }
            assertEquals(HttpStatusCode.NotFound, anderesBuch.status)
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun coverOhneUploadrecht403() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, authorize = ohneUpload)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            val r = uebernehmen(id, TrefferFeld.TITEL, TrefferFeld.COVER)
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
            // Ohne Cover geht es.
            assertEquals(HttpStatusCode.OK, uebernehmen(id, TrefferFeld.TITEL).status)
        }
    }

    @Test
    fun coverImBuchordner409() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, authorize = coverImOrdner)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            val r = uebernehmen(id, TrefferFeld.COVER)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(COVER_IM_BUCHORDNER), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun coverImBuchordnerFrischGeprueft() {
        val anfragen = mutableListOf<HttpRequestData>()
        var konto = admin
        // Uhr steht: der Rechte-Cache hielte «storeCoverWithItem: false» ewig.
        mitAbs(abs(anfragen, aktuell = { konto }), uhr = { 1_000L }) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            konto = coverImOrdner
            val r = uebernehmen(id, TrefferFeld.TITEL, TrefferFeld.COVER)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(COVER_IM_BUCHORDNER), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun uploadrechtFrischEntzogen403() {
        val anfragen = mutableListOf<HttpRequestData>()
        var konto = admin
        mitAbs(abs(anfragen, aktuell = { konto }), uhr = { 1_000L }) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            konto = ohneUpload
            val r = uebernehmen(id, TrefferFeld.TITEL, TrefferFeld.COVER)
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun alterStand409() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            val r = uebernehmen(id, TrefferFeld.TITEL, stand = stand0 - 1)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(INZWISCHEN_GEAENDERT), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun nurLesen503OhnePatch() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            val vorher = anfragen.size
            val r = uebernehmen(id, TrefferFeld.TITEL)
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Fehler(NUR_LESEN), fehler(r.bodyAsText()))
            // Vor jedem ABS-Aufruf (V1).
            assertEquals(vorher, anfragen.size)
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun sucheErlaubtImPruefmodus() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            val r = suchen()
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertEquals(2, treffer(r.bodyAsText()).size)
        }
    }

    @Test
    fun ohneAendernrecht403() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, authorize = fixture("authorize-leser.json"))) {
            assertEquals(HttpStatusCode.Forbidden, suchen().status)
            assertEquals(HttpStatusCode.Forbidden, uebernehmen("AAAAAAAAAAAAAAAAAAAAAA", TrefferFeld.TITEL).status)
            assertEquals(emptyList(), anfragen.suchen())
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    /** Ein Treffer je Eintrag; ABS liefert ihn so, Liber muss ihn vor dem PATCH wie ein Formular prüfen. */
    private fun treffersListe(vararg t: JsonObject) = JsonArray(t.toList()).toString()

    private fun t(titel: String = "Die Verwandlung", autor: String? = null, reihe: String? = null, nummer: String? = null, beschreibung: String? = null, cover: String? = null) =
        buildJsonObject {
            put("title", titel)
            autor?.let { put("author", it) }
            reihe?.let { r -> put("series", buildJsonArray { add(buildJsonObject { put("series", r); put("sequence", nummer?.let { JsonPrimitive(it) } ?: JsonNull) }) }) }
            beschreibung?.let { put("description", it) }
            cover?.let { put("cover", it) }
        }

    @Test
    fun unsichereTrefferWerte422() {
        val faelle = listOf(
            t(titel = "Die\u0000Verwandlung") to (TrefferFeld.TITEL to "titel"),
            t(titel = "Die \u202EgnuldnawreV") to (TrefferFeld.TITEL to "titel"),
            t(titel = "x".repeat(301)) to (TrefferFeld.TITEL to "titel"),
            t(titel = "!!!") to (TrefferFeld.TITEL to "titel"),
            t(autor = (1..11).joinToString(", ") { "Autor $it" }) to (TrefferFeld.AUTOREN to "autoren"),
            t(autor = "a".repeat(201)) to (TrefferFeld.AUTOREN to "autoren"),
            t(autor = "Franz\u2066Kafka") to (TrefferFeld.AUTOREN to "autoren"),
            t(reihe = "r".repeat(201)) to (TrefferFeld.REIHE to "reihe"),
            t(reihe = "Kafka", nummer = "3 <b>") to (TrefferFeld.REIHE to "reihenNummer"),
            t(beschreibung = "<p>a\u0007b</p>") to (TrefferFeld.BESCHREIBUNG to "beschreibung"),
        )
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, openlibrary = treffersListe(*faelle.map { it.first }.toTypedArray()))) {
            val liste = treffer(suchen(anbieter = "openlibrary").bodyAsText())
            assertEquals(faelle.size, liste.size)
            faelle.forEachIndexed { i, (_, erwartet) ->
                val (feld, name) = erwartet
                val r = uebernehmen(liste[i].trefferId, feld)
                assertEquals(HttpStatusCode.UnprocessableEntity, r.status, "Fall $i: ${r.bodyAsText()}")
                assertEquals(Fehler("Ungültig: $name"), fehler(r.bodyAsText()), "Fall $i")
            }
            assertEquals(emptyList(), anfragen.patches())
            // Ein ungültiges, aber nicht gewähltes Feld hält nichts auf.
            val ok = uebernehmen(liste[0].trefferId, TrefferFeld.COVER)
            assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        }
    }

    @Test
    fun leeresCoverOhneHatCover() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, openlibrary = treffersListe(t(cover = "  "), t(cover = "https://covers.openlibrary.org/b/OLID/X-L.jpg")))) {
            val liste = treffer(suchen(anbieter = "openlibrary").bodyAsText())
            assertFalse(liste[0].hatCover)
            assertTrue(liste[1].hatCover)
        }
    }

    @Test
    fun falscheIdLaenge404() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            for (falsch in listOf(id + "A", id.dropLast(1), "x".repeat(5000))) {
                val r = uebernehmen(falsch, TrefferFeld.TITEL)
                assertEquals(HttpStatusCode.NotFound, r.status)
                assertEquals(Fehler(TREFFER_ABGELAUFEN), fehler(r.bodyAsText()))
            }
            assertEquals(emptyList(), anfragen.patches())
        }
    }

    @Test
    fun coverDownloadFehler502() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, coverFehler = true)) {
            val id = treffer(suchen().bodyAsText())[0].trefferId
            val r = uebernehmen(id, TrefferFeld.TITEL, TrefferFeld.COVER)
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertEquals(Fehler(COVER_NICHT_GELADEN), fehler(r.bodyAsText()))
            assertEquals(1, anfragen.patches().size)
        }
    }
    @Test
    fun zuGrosserBody413() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = uebernehmen("""{"trefferId":"x","felder":["TITEL"],"stand":1}""" + " ".repeat(MAX_JSON_BYTES.toInt()))
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(Fehler(ANFRAGE_ZU_GROSS), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.patches())
        }
    }
}
