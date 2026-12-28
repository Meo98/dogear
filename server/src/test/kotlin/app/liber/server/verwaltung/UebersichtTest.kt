package app.liber.server.verwaltung

import app.liber.server.verwaltung.VerwaltungTestHilfe.antwort
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.VerwaltungUebersicht
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UebersichtTest {

    /** ABS mit Rechten aus [authorize] und der ausgedachten Bibliothek `items-verwaltung.json`. */
    private fun abs(
        authorize: String,
        anfragen: MutableList<HttpRequestData> = mutableListOf(),
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        anfragen += req
        val pfad = req.url.encodedPath
        when {
            pfad == "/api/authorize" && req.method == HttpMethod.Post -> antwortJson(authorize)
            pfad == "/api/libraries" -> antwort("libraries.json")
            pfad == "/api/libraries/lib_buecher/items" -> antwort("items-verwaltung.json")
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.uebersicht(): VerwaltungUebersicht {
        val r = client.get("/api/verwaltung/uebersicht") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(VerwaltungUebersicht.serializer(), r.bodyAsText())
    }

    @Test
    fun uebersichtFuerAdmin() = mitAbs(abs(fixture("authorize-admin.json"))) {
        val u = uebersicht()
        assertEquals(listOf("li_fehlt", "li_ungueltig"), u.fehlend.map { it.buch.id })
        assertEquals(listOf(true to false, false to true), u.fehlend.map { it.fehlt to it.ungueltig })
        assertEquals(listOf(listOf("li_verwandlung_alt", "li_verwandlung_neu")), u.doppelt.map { g -> g.map { it.buch.id } })
        assertEquals(listOf("li_verwandlung_neu", "li_dateiname"), u.dateinamenTitel.map { it.buch.id })
        // Der Titel der Liste ist schon der Anzeigetitel (Unterstriche zu Leerzeichen).
        assertEquals("Die Verwandlung", u.dateinamenTitel.first().buch.titel)
    }

    @Test
    fun uebersichtOhneRecht403OhneItemAbruf() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(fixture("authorize-leser.json"), anfragen)) {
            val r = client.get("/api/verwaltung/uebersicht") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            assertEquals(listOf("/api/authorize"), anfragen.map { it.url.encodedPath })
        }
    }

    @Test
    fun uebersichtNurMitAendernReicht() {
        // Normaler Benutzer mit «update»: darf die Übersicht sehen.
        val nurAendern = fixture("authorize-leser.json").replace("\"update\":false", "\"update\":true")
        assertTrue(nurAendern.contains("\"update\":true"), "Fixture-Form geändert")
        mitAbs(abs(nurAendern)) { uebersicht() }
    }

    @Test
    fun ohneTokenIst401() = mitAbs(abs(fixture("authorize-admin.json"))) {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verwaltung/uebersicht").status)
    }

    @Test
    fun pfadIstRelPath() = mitAbs(abs(fixture("authorize-admin.json"))) {
        val u = uebersicht()
        assertEquals("Kafka/Das Schloss.epub", u.fehlend.first().pfad)
        assertEquals(listOf("Kafka/Die Verwandlung.epub", "Die_Verwandlung.epub"), u.doppelt.single().map { it.pfad })
        val alle = u.fehlend + u.doppelt.flatten() + u.dateinamenTitel
        assertTrue(alle.none { it.pfad.startsWith("/") }, "kein absoluter Pfad nach aussen")
    }
}
