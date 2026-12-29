package app.liber.app.daten

import app.liber.app.offline.Beginn
import app.liber.shared.EntfernGrund
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ServerApiTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun sitzung(): Sitzung {
        val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
        return Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
    }

    @Test
    fun `401 meldet ab`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val engine = MockEngine { respond("""{"meldung":"Anmeldung abgelaufen"}""", HttpStatusCode.Unauthorized, json) }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { api.weiter() }
        assertNull(s.zustand.first())
    }

    @Test
    fun `bearer wird gesetzt`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test/", "TOKEN", "leser")
        var auth: String? = null
        var url: String? = null
        val engine = MockEngine { req ->
            auth = req.headers[HttpHeaders.Authorization]
            url = req.url.toString()
            respond("[]", HttpStatusCode.OK, json)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertEquals(emptyList(), api.weiter())
        assertEquals("Bearer TOKEN", auth)
        assertEquals("https://x.test/api/weiter", url)
    }

    @Test
    fun `suche und angebote reichen Sonderzeichen unveraendert durch`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val urls = mutableListOf<io.ktor.http.Url>()
        val engine = MockEngine { req ->
            urls += req.url
            val body = if (req.url.encodedPath.endsWith("/suche")) """{"bibliothek":[],"quellen":[],"quellenHinweis":null}""" else "[]"
            respond(body, HttpStatusCode.OK, json)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        api.suche("Käse & ?+x")
        api.angebote("hardcover:1", app.liber.shared.Art.BUCH)

        assertEquals("Käse & ?+x", urls[0].parameters["q"])
        assertEquals("hardcover:1", urls[1].parameters["quelleId"])
        assertEquals("BUCH", urls[1].parameters["art"])
    }

    @Test
    fun `buchdatei laden 401 meldet ab`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val engine = MockEngine { respond("", HttpStatusCode.Unauthorized) }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { api.dateiLaden("b1", 0) { java.io.ByteArrayOutputStream() } }
        assertNull(s.zustand.first())
    }

    @Test
    fun `buchdatei laden schreibt inhalt mit bearer`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var auth: String? = null
        var url: String? = null
        val engine = MockEngine { req ->
            auth = req.headers[HttpHeaders.Authorization]
            url = req.url.toString()
            respond("EPUBDATEN", HttpStatusCode.OK)
        }
        val api = ServerApi(neuerHttpClient(engine), s)
        val aus = java.io.ByteArrayOutputStream()

        api.dateiLaden("b1", 0) { aus }
        assertEquals("EPUBDATEN", aus.toString(Charsets.UTF_8.name()))
        assertEquals("Bearer TOKEN", auth)
        assertEquals("https://x.test/api/buch/b1/datei", url)
    }

    @Test
    fun `anmelden 401 meldet nicht ab`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val engine = MockEngine { respond("""{"meldung":"Benutzername oder Passwort falsch"}""", HttpStatusCode.Unauthorized, json) }
        val api = ServerApi(neuerHttpClient(engine), s)

        val e = assertFailsWith<ApiFehler.Server> { api.anmelden("https://x.test", "leser", "falsch") }
        assertEquals("Benutzername oder Passwort falsch", e.meldung)
        assertEquals("TOKEN", s.zustand.first()?.token)
    }

    @Test
    fun `gateway fehler werden nicht erreichbar`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        for (status in listOf(HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable, HttpStatusCode.GatewayTimeout)) {
            val api = ServerApi(neuerHttpClient(MockEngine { respond("", status) }), s)
            assertFailsWith<ApiFehler.NichtErreichbar>("$status") { api.weiter() }
            assertFailsWith<ApiFehler.NichtErreichbar>("$status") { api.dateiLaden("b1", 0) { java.io.ByteArrayOutputStream() } }
        }
        // Proxy-Seite (HTML) gilt ebenfalls als offline.
        val html = ServerApi(neuerHttpClient(MockEngine {
            respond("<html>Bad Gateway</html>", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "text/html"))
        }), s)
        assertFailsWith<ApiFehler.NichtErreichbar> { html.weiter() }
        // Eigene Fehlermeldung des Liber-Servers (z. B. ABS antwortet nicht) bleibt sichtbar.
        val eigene = ServerApi(neuerHttpClient(MockEngine {
            respond("""{"meldung":"Audiobookshelf antwortet nicht"}""", HttpStatusCode.BadGateway, json)
        }), s)
        assertEquals("Audiobookshelf antwortet nicht", assertFailsWith<ApiFehler.Server> { eigene.weiter() }.meldung)
        assertEquals(
            "Audiobookshelf antwortet nicht",
            assertFailsWith<ApiFehler.Server> { eigene.dateiLaden("b1", 0) { java.io.ByteArrayOutputStream() } }.meldung,
        )
        // 500 bleibt ein Server-Fehler.
        val api = ServerApi(neuerHttpClient(MockEngine { respond("", HttpStatusCode.InternalServerError) }), s)
        assertFailsWith<ApiFehler.Server> { api.weiter() }
        Unit
    }

    @Test
    fun `io fehler wird nicht erreichbar`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val engine = MockEngine { throw java.io.IOException("Netz weg") }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertFailsWith<ApiFehler.NichtErreichbar> { api.weiter() }
        Unit
    }

    @Test
    fun `200 mit html wird unerwartete antwort`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val html = headersOf(HttpHeaders.ContentType, "text/html")
        val engine = MockEngine { respond("<html>Login</html>", HttpStatusCode.OK, html) }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertEquals(ApiFehler.Server("Unerwartete Antwort vom Server"), assertFailsWith<ApiFehler.Server> { api.weiter() })
        assertEquals(ApiFehler.Server("Unerwartete Antwort vom Server"), assertFailsWith<ApiFehler.Server> { api.anmelden("https://x.test", "a", "b") })
    }

    @Test
    fun `200 mit kaputtem json wird unerwartete antwort`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val engine = MockEngine { respond("""{"unsinn":1}""", HttpStatusCode.OK, json) }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertFailsWith<ApiFehler.Server> { api.weiter() }
        Unit
    }

    @Test
    fun `url ohne schema wird adresse ungueltig`() = runBlocking {
        val s = sitzung()
        s.speichern("meo", "TOKEN", "leser")
        val engine = MockEngine { respond("[]", HttpStatusCode.OK, json) }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertEquals(ApiFehler.Server("Adresse ungültig"), assertFailsWith<ApiFehler.Server> { api.weiter() })
        assertEquals(ApiFehler.Server("Adresse ungültig"), assertFailsWith<ApiFehler.Server> { api.anmelden("meo", "a", "b") })
    }

    @Test
    fun `hoerbuch und spurUrl`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test/", "TOKEN", "leser")
        var url: String? = null
        val engine = MockEngine { req ->
            url = req.url.toString()
            respond(
                """{"buchId":"b1","dauer":200.0,"kapitel":[{"index":0,"titel":"A","start":0.0,"ende":200.0}],""" +
                    """"spuren":[{"index":0,"start":0.0,"dauer":200.0,"mime":"audio/mpeg"}]}""",
                HttpStatusCode.OK, json,
            )
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        val inhalt = api.hoerbuch("b1")
        assertEquals("https://x.test/api/buch/b1/hoerbuch", url)
        assertEquals(200.0, inhalt.dauer)
        assertEquals("audio/mpeg", inhalt.spuren.single().mime)
        assertEquals("https://x.test/api/buch/b1/spur/3", api.spurUrl("b1", 3))
    }

    @Test
    fun `angebote und anfordern warten laenger als andere aufrufe`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val limits = mutableMapOf<String, Pair<Long?, Long?>>()
        val engine = MockEngine { req ->
            val t = req.getCapabilityOrNull(io.ktor.client.plugins.HttpTimeoutCapability)
            limits[req.url.encodedPath] = t?.requestTimeoutMillis to t?.socketTimeoutMillis
            val body = if (req.url.encodedPath == "/api/anfragen")
                """{"id":1,"quelleId":"q:1","titel":"A","autoren":[],"art":"BUCH","stand":"WARTET","fortschritt":null,"meldung":null,"buchId":null,"erstellt":1}"""
            else "[]"
            respond(body, HttpStatusCode.OK, json)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        api.angebote("hardcover:1", app.liber.shared.Art.BUCH)
        api.anfordern(app.liber.shared.AnfordernAnfrage("hardcover:1", app.liber.shared.Art.BUCH))
        api.weiter()

        // Release-Suchen dauern teils über eine Minute (OkHttp bricht sonst nach 10 s ab).
        assertEquals(150_000L to 150_000L, limits["/api/quelle/angebote"])
        assertEquals(150_000L to 150_000L, limits["/api/anfragen"])
        // Alles andere bleibt bei den Vorgaben.
        assertEquals(null to null, limits["/api/weiter"])
    }

    @Test
    fun seiteLadenFragtGross() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var url: String? = null
        var auth: String? = null
        val engine = MockEngine { req ->
            url = req.url.toString()
            auth = req.headers[HttpHeaders.Authorization]
            respond("BILD", HttpStatusCode.OK)
        }
        val api = ServerApi(neuerHttpClient(engine), s)
        val aus = java.io.ByteArrayOutputStream()

        api.seiteLaden("b1", 3, aus)
        assertEquals("https://x.test/api/buch/b1/comic/seite/3?groesse=gross", url)
        assertEquals("Bearer TOKEN", auth)
        assertEquals("BILD", aus.toString(Charsets.UTF_8.name()))
    }

    @Test
    fun spurLadenMeldetLaenge() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var url: String? = null
        val engine = MockEngine { req ->
            url = req.url.toString()
            respond("AUDIODATEN", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "10"))
        }
        val api = ServerApi(neuerHttpClient(engine), s)
        val aus = java.io.ByteArrayOutputStream()
        var laenge: Long? = null

        api.spurLaden("b1", 2, 0) { laenge = it.gesamt; aus }
        assertEquals("https://x.test/api/buch/b1/spur/2", url)
        assertEquals(10L, laenge)
        assertEquals("AUDIODATEN", aus.toString(Charsets.UTF_8.name()))
    }

    @Test
    fun ladenMit401MeldetAb() = runBlocking {
        for (laden in listOf<suspend (ServerApi) -> Unit>(
            { it.seiteLaden("b1", 0, java.io.ByteArrayOutputStream()) },
            { it.spurLaden("b1", 0, 0) { java.io.ByteArrayOutputStream() } },
            { it.coverLaden("b1", java.io.ByteArrayOutputStream()) },
            { it.dateiLaden("b1", 0) { java.io.ByteArrayOutputStream() } },
        )) {
            val s = sitzung()
            s.speichern("https://x.test", "TOKEN", "leser")
            val api = ServerApi(neuerHttpClient(MockEngine { respond("", HttpStatusCode.Unauthorized) }), s)
            assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { laden(api) }
            assertNull(s.zustand.first())
        }
    }

    @Test
    fun schreibfehlerBleibtIoFehler() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val api = ServerApi(neuerHttpClient(MockEngine { respond("DATEN", HttpStatusCode.OK) }), s)
        val voll = object : java.io.OutputStream() {
            override fun write(b: Int) = throw java.io.IOException("No space left on device")
            override fun write(b: ByteArray, off: Int, len: Int) = throw java.io.IOException("No space left on device")
        }
        // Volle Platte ist kein Netzfehler: die IOException kommt unverändert an.
        val e = assertFailsWith<java.io.IOException> { api.dateiLaden("b1", 0) { voll } }
        assertEquals("No space left on device", e.message)
    }

    private suspend fun rangeApi(antwort: io.ktor.client.engine.mock.MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData): Pair<ServerApi, MutableList<String?>> {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val ranges = mutableListOf<String?>()
        val engine = MockEngine { req ->
            ranges += req.headers[HttpHeaders.Range]
            antwort(req)
        }
        return ServerApi(neuerHttpClient(engine), s) to ranges
    }

    @Test
    fun `fortsetzen mit 206 liefert nur den rest`() = runBlocking {
        val (api, ranges) = rangeApi {
            respond(
                "DATEN", HttpStatusCode.PartialContent,
                headersOf(HttpHeaders.ContentRange to listOf("bytes 5-9/10"), HttpHeaders.ContentLength to listOf("5")),
            )
        }
        val aus = java.io.ByteArrayOutputStream()
        var beginn: Beginn? = null
        api.dateiLaden("b1", 5) { beginn = it; aus }
        assertEquals(listOf<String?>("bytes=5-"), ranges)
        assertEquals(Beginn(5, 10), beginn)
        assertEquals("DATEN", aus.toString(Charsets.UTF_8.name()))
    }

    @Test
    fun `fortsetzen mit 200 beginnt von vorn`() = runBlocking {
        val (api, ranges) = rangeApi { respond("GANZEDATEI", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "10")) }
        var beginn: Beginn? = null
        api.spurLaden("b1", 0, 5) { beginn = it; java.io.ByteArrayOutputStream() }
        assertEquals(listOf<String?>("bytes=5-"), ranges)
        assertEquals(Beginn(0, 10), beginn)
    }

    @Test
    fun `206 mit falschem bereich oder 416 laedt ohne range neu`() = runBlocking {
        for (erste in listOf<io.ktor.client.engine.mock.MockRequestHandleScope.() -> io.ktor.client.request.HttpResponseData>(
            { respond("X", HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange, "bytes 0-0/10")) },
            { respond("X", HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange to listOf("bytes 5-9/10"), HttpHeaders.ContentLength to listOf("3"))) },
            { respond("", HttpStatusCode.RequestedRangeNotSatisfiable) },
        )) {
            val (api, ranges) = rangeApi { req ->
                if (req.headers[HttpHeaders.Range] != null) erste() else respond("GANZEDATEI", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "10"))
            }
            val aus = java.io.ByteArrayOutputStream()
            var beginn: Beginn? = null
            api.dateiLaden("b1", 5) { beginn = it; aus }
            assertEquals(listOf<String?>("bytes=5-", null), ranges)
            assertEquals(Beginn(0, 10), beginn)
            assertEquals("GANZEDATEI", aus.toString(Charsets.UTF_8.name()))
        }
    }

    @Test
    fun `ohne fortsetzen kein range`() = runBlocking {
        val (api, ranges) = rangeApi { respond("GANZ", HttpStatusCode.OK) }
        api.dateiLaden("b1", 0) { java.io.ByteArrayOutputStream() }
        assertEquals(listOf<String?>(null), ranges)
    }

    @Test
    fun `vorschlaegeUndGenres`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val gesehen = mutableListOf<String>()
        var put: String? = null
        val engine = MockEngine { req ->
            gesehen += req.method.value + " " + req.url.encodedPath
            when {
                req.url.encodedPath == "/api/vorschlaege" ->
                    respond("""{"reihen":[],"erstellt":3,"hinweis":"Vorschläge werden berechnet"}""", HttpStatusCode.OK, json)
                req.method.value == "PUT" -> {
                    put = (req.body as io.ktor.http.content.TextContent).text
                    respond("", HttpStatusCode.NoContent)
                }
                else -> respond("""[{"schluessel":"krimi","name":"Krimi","gewaehlt":true,"ausLesen":false}]""", HttpStatusCode.OK, json)
            }
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertEquals("Vorschläge werden berechnet", api.vorschlaege().hinweis)
        assertEquals(listOf("krimi"), api.genres().map { it.schluessel })
        api.genresSetzen(listOf("krimi", "fantasy"))

        assertEquals("""{"schluessel":["krimi","fantasy"]}""", put)
        assertEquals(listOf("GET /api/vorschlaege", "GET /api/genres", "PUT /api/genres"), gesehen)
    }

    // Verwaltung (Teil 7)

    @Test
    fun `coverHochladenPutMitTyp`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var methode: String? = null
        var pfad: String? = null
        var typ: String? = null
        var laenge: Long? = null
        var inhalt: ByteArray? = null
        val engine = MockEngine { req ->
            methode = req.method.value
            pfad = req.url.encodedPath
            typ = req.body.contentType?.toString()
            laenge = req.body.contentLength
            inhalt = (req.body as io.ktor.http.content.OutgoingContent.ByteArrayContent).bytes()
            respond("", HttpStatusCode.NoContent)
        }
        val api = ServerApi(neuerHttpClient(engine), s)
        val bild = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2)

        api.coverHochladen("li_1", bild, "image/jpeg")

        assertEquals("PUT", methode)
        assertEquals("/api/verwaltung/buch/li_1/cover", pfad)
        assertEquals("image/jpeg", typ)
        assertEquals(5L, laenge)
        assertContentEquals(bild, inhalt)
    }

    @Test
    fun `eintragEntfernenGrundKlein`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val gesehen = mutableListOf<String>()
        val engine = MockEngine { req ->
            gesehen += "${req.method.value} ${req.url.encodedPath} ${req.url.parameters["grund"]}"
            respond("", HttpStatusCode.NoContent)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        api.eintragEntfernen("li_1", EntfernGrund.FEHLT)
        api.eintragEntfernen("li_2", EntfernGrund.DOPPELT)

        assertEquals(
            listOf("DELETE /api/verwaltung/eintrag/li_1 fehlt", "DELETE /api/verwaltung/eintrag/li_2 doppelt"),
            gesehen,
        )
    }

    @Test
    fun `trefferMitParametern`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var url: io.ktor.http.Url? = null
        val engine = MockEngine { req ->
            url = req.url
            respond(
                """[{"trefferId":"t1","anbieter":"google","titel":"Die Pest","untertitel":null,"autoren":"Camus",""" +
                    """"jahr":"1947","reihe":null,"reihenNummer":null,"beschreibung":null,"hatCover":true}]""",
                HttpStatusCode.OK, json,
            )
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        val t = api.treffer("li_1", "audible.de", "Käse & ?+x", "Ö/Ä")

        assertEquals("/api/verwaltung/buch/li_1/treffer", url!!.encodedPath)
        assertEquals("audible.de", url!!.parameters["anbieter"])
        assertEquals("Käse & ?+x", url!!.parameters["titel"])
        assertEquals("Ö/Ä", url!!.parameters["autor"])
        assertEquals(listOf("t1"), t.map { it.trefferId })
        assertEquals("https://x.test/api/verwaltung/treffer/t1/cover", api.trefferCoverUrl("t1"))
    }

    @Test
    fun `verwaltung403WirdKeineBerechtigung`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var mitBody = true
        val engine = MockEngine {
            if (mitBody) respond("""{"meldung":"Keine Berechtigung"}""", HttpStatusCode.Forbidden, json)
            else respond("", HttpStatusCode.Forbidden)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertEquals(ApiFehler.Server("Keine Berechtigung", 403), assertFailsWith<ApiFehler.Server> { api.scan() })
        mitBody = false
        assertEquals(
            ApiFehler.Server("Keine Berechtigung", 403),
            assertFailsWith<ApiFehler.Server> { api.eintragEntfernen("li_1", EntfernGrund.DOPPELT) },
        )
        // 403 meldet nicht ab
        assertEquals("TOKEN", s.zustand.first()?.token)
    }

    @Test
    fun `429 traegt retryAfter`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        var kopf = "120"
        val engine = MockEngine {
            respond(
                """{"meldung":"Zu viele Versuche – bitte später noch einmal"}""", HttpStatusCode.TooManyRequests,
                headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf(kopf)),
            )
        }
        // Geräteuhr fest: ein HTTP-Datum zählt ab ihr.
        val jetzt = java.time.ZonedDateTime.parse("2026-12-29T10:00:00Z").toInstant().toEpochMilli()
        val api = ServerApi(neuerHttpClient(engine), s, uhr = { jetzt })

        val f = assertFailsWith<ApiFehler.Server> { api.anmelden("https://x.test", "leser1", "falsch-geheim") }
        assertEquals(ApiFehler.Server("Zu viele Versuche – bitte später noch einmal", 429, 120), f)

        kopf = "Tue, 29 Dec 2026 10:05:00 GMT"
        assertEquals(300L, assertFailsWith<ApiFehler.Server> { api.weiter() }.retryAfterS)
        kopf = "bald"
        assertNull(assertFailsWith<ApiFehler.Server> { api.weiter() }.retryAfterS)
    }

    @Test
    fun `abmelden widerruft und verschluckt fehler`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val gesehen = mutableListOf<String>()
        var antwort = HttpStatusCode.NoContent
        val engine = MockEngine { req ->
            gesehen += "${req.method.value} ${req.url} ${req.headers[HttpHeaders.Authorization]}"
            if (antwort == HttpStatusCode.ServiceUnavailable) throw java.io.IOException("weg")
            respond("", antwort)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        api.abmelden()
        assertEquals(listOf("POST https://x.test/api/abmelden Bearer TOKEN"), gesehen)
        // Fehler, 401 oder kein Netz: kein Wurf, abgemeldet wird lokal trotzdem.
        antwort = HttpStatusCode.InternalServerError
        api.abmelden()
        antwort = HttpStatusCode.ServiceUnavailable
        api.abmelden()

        // Erst der Server, dann lokal; Adresse für die nächste Anmeldung bleibt.
        antwort = HttpStatusCode.NoContent
        abmelden(api, s)
        assertNull(s.zustand.first())
        assertEquals("https://x.test", s.letzterServer.first())
        assertEquals(4, gesehen.size)
        // Ohne Sitzung: nichts zu widerrufen, kein Aufruf.
        api.abmelden()
        assertEquals(4, gesehen.size)
    }

    @Test
    fun `anmelden schickt den geraetenamen`() = runBlocking {
        val s = sitzung()
        var ua: String? = null
        val engine = MockEngine { req ->
            ua = req.headers[HttpHeaders.UserAgent]
            respond("""{"token":"T1","benutzer":"leser1"}""", HttpStatusCode.OK, json)
        }
        val api = ServerApi(neuerHttpClient(engine), s, geraetName = "Liber-App 0.10.0 (Android 15; Testgerät)")
        api.anmelden("https://x.test", "leser1", "geheim-leser1")
        // Der Server nennt das Gerät nach dem User-Agent (Entscheid 4).
        assertEquals("Liber-App 0.10.0 (Android 15; Testgerät)", ua)
    }
}
