package app.liber.server.verwaltung

import app.liber.server.anfrage.GELOESCHT_MELDUNG
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwort
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.server.verwaltung.VerwaltungTestHilfe.neueDb
import app.liber.server.vorschlag.VorschlagSpeicher
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.Vorschlaege
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Eintrag entfernen: nur `DELETE /api/items/{id}` ohne `hard`, nur wenn der Grund frisch noch gilt. Nur MockEngine. */
class EntfernenTest {

    private val admin = fixture("authorize-admin.json")
    private val leser = fixture("authorize-leser.json")

    /** Die Items aus `items-verwaltung.json`, ohne die IDs in [ohne]. */
    private fun items(ohne: Set<String> = emptySet()): List<JsonObject> =
        LiberJson.parseToJsonElement(fixture("items-verwaltung.json")).jsonObject["results"]!!.jsonArray
            .map { it.jsonObject }
            .filter { it["id"]!!.jsonPrimitive.content !in ohne }

    private fun itemsAntwort(ohne: Set<String>): String =
        JsonObject(mapOf("results" to JsonArray(items(ohne)), "total" to JsonPrimitive(items(ohne).size))).toString()

    /**
     * ABS-Mock: `authorize` aus [authorize], `GET /api/items/{id}` liefert das Item aus der Fixture
     * (mit [aenderung] angepasst), die Liste ohne [weg]; DELETE antwortet [loeschStatus]. Alles landet in [anfragen].
     */
    private fun abs(
        anfragen: MutableList<HttpRequestData>,
        authorize: String = admin,
        weg: Set<String> = emptySet(),
        loeschStatus: HttpStatusCode = HttpStatusCode.OK,
        aenderung: (JsonObject) -> JsonObject = { it },
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        anfragen += req
        val pfad = req.url.encodedPath
        when {
            pfad == "/api/authorize" && req.method == HttpMethod.Post -> antwortJson(authorize)
            req.method == HttpMethod.Delete -> respond("", loeschStatus)
            pfad == "/api/libraries" -> antwort("libraries.json")
            pfad == "/api/libraries/lib_buecher/items" -> antwortJson(itemsAntwort(weg))
            pfad.startsWith("/api/items/") && req.method == HttpMethod.Get -> {
                val id = pfad.removePrefix("/api/items/")
                items(weg).firstOrNull { it["id"]!!.jsonPrimitive.content == id }
                    ?.let { antwortJson(aenderung(it).toString()) }
                    ?: respond("", HttpStatusCode.NotFound)
            }
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.entfernen(id: String, grund: String?): HttpResponse =
        client.delete("/api/verwaltung/eintrag/$id" + (grund?.let { "?grund=$it" } ?: "")) { bearerAuth("TEST-TOKEN") }

    private fun List<HttpRequestData>.loeschungen() = filter { it.method == HttpMethod.Delete }

    private fun fehler(text: String) = LiberJson.decodeFromString(Fehler.serializer(), text)

    @Test
    fun fehlendEntfernenOhneHard() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            val r = entfernen("li_fehlt", "fehlt")
            assertEquals(HttpStatusCode.NoContent, r.status, r.bodyAsText())
            // Frisch geprüft mit dem eigenen Token, dann genau ein DELETE ohne jeden Query-Parameter.
            val pruefung = anfragen.single { it.method == HttpMethod.Get && it.url.encodedPath == "/api/items/li_fehlt" }
            assertEquals("1", pruefung.url.parameters["expanded"])
            val req = anfragen.loeschungen().single()
            assertEquals("/api/items/li_fehlt", req.url.encodedPath)
            assertTrue(req.url.parameters.isEmpty(), "DELETE mit Parametern: ${req.url}")
            assertEquals(null, req.url.parameters["hard"])
            assertEquals("Bearer TEST-TOKEN", req.headers[HttpHeaders.Authorization])
        }
    }

    @Test
    fun ungueltigEntfernenOhneHard() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            assertEquals(HttpStatusCode.NoContent, entfernen("li_ungueltig", "fehlt").status)
            assertTrue(anfragen.loeschungen().single().url.parameters.isEmpty())
        }
    }

    @Test
    fun doppeltEntfernenOhneHard() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            assertEquals(HttpStatusCode.NoContent, entfernen("li_verwandlung_neu", "doppelt").status)
            val req = anfragen.loeschungen().single()
            assertEquals("/api/items/li_verwandlung_neu", req.url.encodedPath)
            assertTrue(req.url.parameters.isEmpty(), "DELETE mit Parametern: ${req.url}")
        }
    }

    @Test
    fun doppeltEntfernenNurWennNochDoppelt() {
        val anfragen = mutableListOf<HttpRequestData>()
        // Der zweite Eintrag der Gruppe ist inzwischen weg: li_verwandlung_alt ist nicht mehr doppelt.
        mitAbs(abs(anfragen, weg = setOf("li_verwandlung_neu"))) {
            val r = entfernen("li_verwandlung_alt", "doppelt")
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(EINTRAG_GEAENDERT), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.loeschungen())
        }
    }

    @Test
    fun nichtDoppeltGrundDoppelt409() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            assertEquals(HttpStatusCode.Conflict, entfernen("li_gut", "doppelt").status)
            assertEquals(emptyList(), anfragen.loeschungen())
        }
    }

    @Test
    fun nichtMehrFehlend409() {
        val anfragen = mutableListOf<HttpRequestData>()
        // Inzwischen gefunden: isMissing und isInvalid sind false.
        val gefunden: (JsonObject) -> JsonObject = { JsonObject(it + mapOf("isMissing" to JsonPrimitive(false), "isInvalid" to JsonPrimitive(false))) }
        mitAbs(abs(anfragen, aenderung = gefunden)) {
            val r = entfernen("li_fehlt", "fehlt")
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(EINTRAG_GEAENDERT), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.loeschungen())
        }
    }

    @Test
    fun ohneLoeschrecht403OhneAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen, authorize = leser)) {
            val r = entfernen("li_fehlt", "fehlt")
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
            assertEquals(listOf("/api/authorize"), anfragen.map { it.url.encodedPath })
        }
    }

    @Test
    fun absVerweigert403() {
        val anfragen = mutableListOf<HttpRequestData>()
        // Uhr steht: ohne «vergessen» bliebe der Rechte-Cache für den zweiten Aufruf gültig.
        mitAbs(abs(anfragen, loeschStatus = HttpStatusCode.Forbidden), uhr = { 1_000L }) {
            val r = entfernen("li_fehlt", "fehlt")
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
            entfernen("li_fehlt", "fehlt")
            assertEquals(2, anfragen.count { it.url.encodedPath == "/api/authorize" }, "RechteCache.vergessen fehlt")
        }
    }

    @Test
    fun unbekannterGrund400() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            for (grund in listOf(null, "", "hard", "FEHLT")) {
                val r = entfernen("li_fehlt", grund)
                assertEquals(HttpStatusCode.BadRequest, r.status, "grund=$grund")
                assertEquals(Fehler("Ungültig: grund"), fehler(r.bodyAsText()))
            }
            // Nur die Rechte, nie das Item oder ein DELETE.
            assertTrue(anfragen.all { it.url.encodedPath == "/api/authorize" }, anfragen.map { it.url.toString() }.toString())
        }
    }

    @Test
    fun ungueltigeIdGehtNichtAnAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            assertEquals(HttpStatusCode.BadRequest, entfernen("li%2Ffehlt", "fehlt").status)
            assertEquals(emptyList(), anfragen.loeschungen())
        }
    }

    @Test
    fun nurLesen503OhneDelete() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            val r = entfernen("li_fehlt", "fehlt")
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Fehler(NUR_LESEN), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen, "im Prüfmodus kein einziger ABS-Aufruf")
        }
    }

    @Test
    fun anfrageWirdNachgefuehrt() {
        val db = neueDb()
        // usr_admin0001 = ABS-ID aus authorize-admin.json.
        val eigene = db.anlegen("usr_admin0001", "hardcover:1", "Das Schloss", listOf("Franz Kafka"), Art.BUCH, "t1")
        db.aktualisieren(eigene.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_fehlt")
        val fremd = db.anlegen("usr_andere", "hardcover:1", "Das Schloss", emptyList(), Art.BUCH, "t2")
        db.aktualisieren(fremd.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_fehlt")
        val speicher = VorschlagSpeicher(db)
        speicher.cacheSetzen("usr_admin0001", Vorschlaege(emptyList(), 5_000, null))
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen), db = db) {
            assertEquals(HttpStatusCode.NoContent, entfernen("li_fehlt", "fehlt").status)
            val z = checkNotNull(db.eigeneZeile("usr_admin0001", eigene.id))
            assertEquals(AnfrageStand.FEHLGESCHLAGEN, z.anfrage.stand)
            assertEquals(GELOESCHT_MELDUNG, z.anfrage.meldung)
            assertEquals(null, z.anfrage.buchId)
            assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("usr_andere", fremd.id)?.stand)
            // Vorschläge des Kontos sind veraltet.
            assertEquals(0L, speicher.cache("usr_admin0001")?.second)
        }
    }
}
