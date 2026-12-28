package app.liber.server.verwaltung

import app.liber.server.verwaltung.VerwaltungTestHilfe.antwort
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** Scan mit dem Token des Aufrufers, nur Buch-Bibliotheken. Nur MockEngine, nie ein echter Scan. */
class ScanTest {

    private fun abs(
        anfragen: MutableList<HttpRequestData>,
        authorize: String = fixture("authorize-admin.json"),
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        anfragen += req
        val pfad = req.url.encodedPath
        when {
            pfad == "/api/authorize" && req.method == HttpMethod.Post -> antwortJson(authorize)
            pfad == "/api/libraries" -> antwort("libraries.json")
            pfad.endsWith("/scan") && req.method == HttpMethod.Post -> respond("", HttpStatusCode.OK)
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private fun List<HttpRequestData>.scans() = filter { it.url.encodedPath.endsWith("/scan") }

    @Test
    fun scanAlleBuchbibliothekenMitEigenemToken() {
        val anfragen = mutableListOf<HttpRequestData>()
        // libraries.json: lib_buecher (book) und lib_podcasts (podcast).
        mitAbs(abs(anfragen), adminToken = "ADMIN-SCHLUESSEL") {
            val r = client.post("/api/verwaltung/scan") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.Accepted, r.status)
            assertEquals("", r.bodyAsText())
            val scan = anfragen.scans().single()
            assertEquals(HttpMethod.Post, scan.method)
            assertEquals("/api/libraries/lib_buecher/scan", scan.url.encodedPath)
            assertEquals("Bearer TEST-TOKEN", scan.headers[HttpHeaders.Authorization])
            // Der Admin-Schlüssel des Abgleichs kommt in der Verwaltung nie vor.
            assertEquals(emptyList(), anfragen.filter { it.headers[HttpHeaders.Authorization] != "Bearer TEST-TOKEN" })
        }
    }

    @Test
    fun scanOhneAdmin403OhneAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        // Normaler Benutzer, auch mit allen Einzelrechten: Scan bleibt Admin-Sache.
        val alleRechte = fixture("authorize-leser.json")
            .replace("\"update\":false", "\"update\":true")
            .replace("\"delete\":false", "\"delete\":true")
            .replace("\"upload\":false", "\"upload\":true")
        mitAbs(abs(anfragen, alleRechte)) {
            val r = client.post("/api/verwaltung/scan") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            assertEquals(listOf("/api/authorize"), anfragen.map { it.url.encodedPath })
        }
    }

    @Test
    fun nurLesen503OhneScan() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            val r = client.post("/api/verwaltung/scan") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Fehler(NUR_LESEN), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            assertEquals(emptyList(), anfragen)
        }
    }

    @Test
    fun ohneTokenIst401() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(abs(anfragen)) {
            assertEquals(HttpStatusCode.Unauthorized, client.post("/api/verwaltung/scan").status)
            assertEquals(emptyList(), anfragen)
        }
    }
}
