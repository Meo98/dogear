package app.liber.server.verwaltung

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwort
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.VerwaltungsRechte
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RechteTest {

    private val absWeb = "https://abs.example/audiobookshelf"
    private val einstMitWeb = VerwaltungTestHilfe.einst.copy(absWebUrl = absWeb)

    /** ABS mit `/api/authorize` aus [authorize]; jede Anfrage landet in [anfragen]. */
    private fun absMit(
        authorize: String,
        anfragen: MutableList<HttpRequestData> = mutableListOf(),
        sonst: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { respond("", HttpStatusCode.NotFound) },
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        anfragen += req
        if (req.url.encodedPath == "/api/authorize" && req.method == HttpMethod.Post) antwortJson(authorize) else sonst(req)
    }

    private suspend fun rechteAus(r: HttpResponse): VerwaltungsRechte {
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(VerwaltungsRechte.serializer(), r.bodyAsText())
    }

    private val admin = fixture("authorize-admin.json")
    private val leser = fixture("authorize-leser.json")

    @Test
    fun adminHatAlles() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(absMit(admin, anfragen)) {
            val r = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
            assertEquals(VerwaltungsRechte(true, true, true, true, false, null), r)
            val a = anfragen.single()
            assertEquals(HttpMethod.Post, a.method)
            assertEquals("/api/authorize", a.url.encodedPath)
            assertEquals("Bearer TEST-TOKEN", a.headers[HttpHeaders.Authorization])
        }
    }

    @Test
    fun leserHatNichts() = mitAbs(absMit(leser), einst = einstMitWeb) {
        val r = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
        assertEquals(VerwaltungsRechte.KEINE.copy(absWebUrl = absWeb), r)
    }

    @Test
    fun leserMitEinzelnenRechten() {
        // Ein normaler Benutzer mit «update» und «upload», aber ohne «delete»: kein Admin.
        val text = leser.replace("\"update\":false", "\"update\":true").replace("\"upload\":false", "\"upload\":true")
        mitAbs(absMit(text)) {
            val r = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
            assertEquals(VerwaltungsRechte(false, true, false, true, false, null), r)
        }
    }

    @Test
    fun inaktivHatNichts() {
        val text = admin.replace("\"isActive\":true", "\"isActive\":false")
        check(text != admin)
        mitAbs(absMit(text)) {
            val r = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
            assertEquals(VerwaltungsRechte.KEINE, r)
        }
    }

    @Test
    fun fehlendeFelderHeissenNein() {
        // Ältere oder knappe Antwort: ohne permissions und serverSettings darf nichts erlaubt sein.
        mitAbs(absMit("""{"user":{"id":"usr_x","type":"user","isActive":true}}""")) {
            val r = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
            assertEquals(VerwaltungsRechte.KEINE, r)
        }
    }

    @Test
    fun coverImBuchordnerAusServerSettings() {
        val text = admin.replace("\"storeCoverWithItem\":false", "\"storeCoverWithItem\":true")
        check(text != admin)
        mitAbs(absMit(text)) {
            val r = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
            assertTrue(r.coverImBuchordner)
        }
        mitAbs(absMit(leser.replace("\"storeCoverWithItem\":false", "\"storeCoverWithItem\":true"))) {
            assertTrue(rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }).coverImBuchordner)
        }
    }

    @Test
    fun ohneTokenIst401() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(absMit(admin, anfragen)) {
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verwaltung/rechte").status)
            assertEquals(0, anfragen.size)
        }
    }

    @Test
    fun absLehntTokenAbIst401() = mitAbs({ respond("Unauthorized", HttpStatusCode.Unauthorized) }) {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }.status)
    }

    @Test
    fun rechteWerden60sGecacht() {
        val anfragen = mutableListOf<HttpRequestData>()
        var jetzt = 1_000_000L
        mitAbs(absMit(admin, anfragen), uhr = { jetzt }) {
            suspend fun abrufen() = rechteAus(client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") })
            abrufen()
            jetzt += 59_999
            abrufen()
            assertEquals(1, anfragen.size, "innerhalb von 60 s kein zweiter authorize-Aufruf")
            jetzt += 1
            abrufen()
            assertEquals(2, anfragen.size, "nach 60 s neu bei ABS fragen")
            // Anderer Token: eigener Eintrag, nie die Rechte eines anderen Kontos.
            client.get("/api/verwaltung/rechte") { bearerAuth("ANDERER-TOKEN") }
            assertEquals(3, anfragen.size)
            assertEquals("Bearer ANDERER-TOKEN", anfragen.last().headers[HttpHeaders.Authorization])
        }
    }

    @Test
    fun absVerweigert403WirdKeineBerechtigung() =
        mitAbs({ respond("Forbidden", HttpStatusCode.Forbidden) }) {
            val r = client.get("/api/buch/x") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            assertEquals("Keine Berechtigung", KEINE_BERECHTIGUNG)
        }

    @Test
    fun nieAdminToken() {
        val anfragen = mutableListOf<HttpRequestData>()
        for (fixtureText in listOf(admin, leser)) {
            mitAbs(absMit(fixtureText, anfragen), adminToken = "ADMIN") {
                client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }
                client.get("/api/verwaltung/rechte")
                client.get("/api/verwaltung/gibtsnicht") { bearerAuth("TEST-TOKEN") }
            }
        }
        assertTrue(anfragen.isNotEmpty())
        val schluessel = anfragen.map { it.headers[HttpHeaders.Authorization] }
        assertTrue(schluessel.none { it == "Bearer ADMIN" }, "Admin-Schlüssel benutzt: $schluessel")
        assertTrue(schluessel.all { it == "Bearer TEST-TOKEN" }, "nur der Token des Aufrufers: $schluessel")
    }

    @Test
    fun ohneVerwaltungIst503() = testApplicationOhneVerwaltung()

    private fun testApplicationOhneVerwaltung() = testApplication {
        val http = AbsClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val abs = AbsClient("http://abs.test", http)
        val sm = ShelfmarkClient(
            "http://shelfmark.test",
            ShelfmarkClient.httpClient(MockEngine(VerwaltungTestHilfe.shelfmarkWeg)),
        )
        application { liber(abs, VerwaltungTestHilfe.einst, sm, null, null) }
        val r = client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
    }

    /**
     * Prüfroute mit den Hilfen für spätere Tasks: [mitRecht] verlangt `aendern`, danach geht ein Aufruf an ABS.
     * [nurLesen] schaltet den Prüfmodus ein.
     */
    private fun mitPruefroute(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        nurLesen: Boolean = false,
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val http = AbsClient.httpClient(MockEngine(handler))
        val abs = AbsClient("http://abs.test", http)
        val verwaltung = AbsVerwaltung("http://abs.test", http)
        val rechte = RechteCache(verwaltung)
        val einst: Einstellungen = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = nurLesen)
        suspend fun io.ktor.server.application.ApplicationCall.probe() {
            val (token, _) = mitRecht { it.aendern } ?: return
            respond(abs.buch(token, parameters["id"]!!).kurz.titel)
        }
        val sm = ShelfmarkClient(
            "http://shelfmark.test",
            ShelfmarkClient.httpClient(MockEngine(VerwaltungTestHilfe.shelfmarkWeg)),
        )
        application {
            liber(abs, einst, sm, null, null, verwaltung = verwaltung, rechte = rechte)
            routing {
                route("/probe/{id}") {
                    install(VerwaltungKontext) {
                        this.rechte = rechte
                        this.nurLesen = einst.verwaltungNurLesen
                    }
                    get { call.probe() }
                    post { call.probe() }
                    patch { call.probe() }
                    put { call.probe() }
                    delete { call.probe() }
                }
            }
        }
        test()
    }

    @Test
    fun mitRechtAntwortet401Und403OhneAbsAufruf() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitPruefroute(absMit(leser, anfragen)) {
            assertEquals(HttpStatusCode.Unauthorized, client.get("/probe/li_x").status)
            assertEquals(0, anfragen.size)
            val r = client.get("/probe/li_x") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            // Nur authorize, kein Aufruf am Buch.
            assertEquals(listOf("/api/authorize"), anfragen.map { it.url.encodedPath })
        }
    }

    @Test
    fun abs403VergisstGecachteRechte() {
        val anfragen = mutableListOf<HttpRequestData>()
        val abs = absMit(admin, anfragen) { respond("Forbidden", HttpStatusCode.Forbidden) }
        mitPruefroute(abs) {
            for (i in 1..2) {
                val r = client.get("/probe/li_x") { bearerAuth("TEST-TOKEN") }
                assertEquals(HttpStatusCode.Forbidden, r.status)
                assertEquals(Fehler(KEINE_BERECHTIGUNG), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            }
            // Nach dem 403 von ABS fragt Liber beim nächsten Mal neu (ohne Vergessen wäre es 1 authorize).
            assertEquals(2, anfragen.count { it.url.encodedPath == "/api/authorize" })
        }
    }

    @Test
    fun nurLesenAntwortet503OhneAbs() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitPruefroute(absMit(admin, anfragen), nurLesen = true) {
            // Jede nicht lesende Methode: 503, bevor ABS gefragt wird (auch kein authorize).
            for (methode in listOf(HttpMethod.Post, HttpMethod.Patch, HttpMethod.Put, HttpMethod.Delete)) {
                val r = client.request("/probe/li_x") {
                    method = methode
                    bearerAuth("TEST-TOKEN")
                }
                assertEquals(HttpStatusCode.ServiceUnavailable, r.status, methode.value)
                assertEquals(Fehler("Prüfmodus: nur lesen"), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            }
            assertEquals(0, anfragen.size)
        }
    }

    @Test
    fun nurLesenRuftAbsNieMitAendernderMethode() {
        val anfragen = mutableListOf<HttpRequestData>()
        mitAbs(absMit(admin, anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            for (methode in listOf(HttpMethod.Post, HttpMethod.Patch, HttpMethod.Put, HttpMethod.Delete)) {
                for (pfad in listOf("/api/verwaltung/uebersicht", "/api/verwaltung/gibtsnicht/li_x")) {
                    val r = client.request(pfad) {
                        method = methode
                        bearerAuth("TEST-TOKEN")
                    }
                    // Passt eine Route, antwortet das Plugin 503; sonst 404 (Plugin läuft nur auf Routen) – nie ABS.
                    assertTrue(r.status in setOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.NotFound), "${methode.value} $pfad: ${r.status}")
                }
            }
            assertEquals(0, anfragen.size)
            // Lesen bleibt erlaubt.
            assertEquals(HttpStatusCode.OK, client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }.status)
        }
    }

    @Test
    fun nurLesenErlaubtLesen() {
        mitPruefroute(absMit(admin) { req ->
            if (req.url.encodedPath == "/api/items/li_cbr") antwort("item-cbr.json") else respond("", HttpStatusCode.NotFound)
        }, nurLesen = true) {
            assertEquals(HttpStatusCode.OK, client.get("/probe/li_cbr") { bearerAuth("TEST-TOKEN") }.status)
        }
    }

    @Test
    fun mitRechtErlaubtUndRuftAbsMitEigenemToken() {
        val anfragen = mutableListOf<HttpRequestData>()
        val abs = absMit(admin, anfragen) { req ->
            if (req.url.encodedPath == "/api/items/li_cbr") antwort("item-cbr.json") else respond("", HttpStatusCode.NotFound)
        }
        mitPruefroute(abs) {
            val r = client.get("/probe/li_cbr") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertTrue(anfragen.all { it.headers[HttpHeaders.Authorization] == "Bearer TEST-TOKEN" })
        }
    }
    @Test
    fun rechteCacheBehaeltNurDieZuletztGenutzten() {
        val authorize = mutableListOf<String>()
        val http = AbsClient.httpClient(
            MockEngine { req ->
                authorize += req.headers[HttpHeaders.Authorization]!!.removePrefix("Bearer ")
                antwortJson(admin)
            },
        )
        // Uhr steht: nur die Grösse, nicht die Dauer, wirft Einträge hinaus.
        val cache = RechteCache(AbsVerwaltung("http://abs.test", http), uhr = { 1_000L }, maxEintraege = 3)
        runBlocking {
            for (t in listOf("t1", "t2", "t3", "t1")) cache.von(t)
            assertEquals(listOf("t1", "t2", "t3"), authorize, "t1 kam beim zweiten Mal aus dem Cache")
            // t4 verdrängt den am längsten ungenutzten (t2), nicht t1.
            cache.von("t4")
            cache.von("t1")
            cache.von("t3")
            assertEquals(listOf("t1", "t2", "t3", "t4"), authorize)
            cache.von("t2")
            assertEquals(listOf("t1", "t2", "t3", "t4", "t2"), authorize)
        }
        assertEquals(3, cache.groesse())
    }

    @Test
    fun rechteCacheStandardHoechstens500() {
        val http = AbsClient.httpClient(MockEngine { antwortJson(admin) })
        val cache = RechteCache(AbsVerwaltung("http://abs.test", http), uhr = { 1_000L })
        runBlocking { repeat(600) { cache.von("token$it") } }
        assertEquals(500, cache.groesse())
    }
}
