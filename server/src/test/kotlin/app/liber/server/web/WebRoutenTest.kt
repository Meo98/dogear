package app.liber.server.web

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WebRoutenTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    /** Was ABS zu sehen bekam: Pfad und Authorization-Header je Aufruf. */
    private val absAufrufe: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())

    private fun mitWeb(
        mitDb: Boolean = true,
        origins: Set<String> = emptySet(),
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine { req ->
            absAufrufe += req.url.encodedPath to req.headers[HttpHeaders.Authorization]
            when (req.url.encodedPath) {
                "/login" -> {
                    val body = String(req.body.toByteArray())
                    if (body.contains("\"geheim\"")) respond(fixture("login.json"), HttpStatusCode.OK, json)
                    else respond("Unauthorized", HttpStatusCode.Unauthorized)
                }
                "/api/libraries" -> respond(fixture("libraries.json"), HttpStatusCode.OK, json)
                "/api/libraries/lib_buecher/items" -> respond(fixture("items.json"), HttpStatusCode.OK, json)
                "/api/me" -> respond(fixture("me.json"), HttpStatusCode.OK, json)
                "/api/me/progress/x" -> respond("", HttpStatusCode.OK)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }))
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))
        val db = if (mitDb) AnfrageDb(Files.createTempDirectory("liber-webrouten").resolve("liber.db")) else null
        application { liber(abs, einst.copy(webOrigins = origins), sm, db, null, null, webSitzungen = db?.let { WebSitzungen(it) }) }
        test()
    }

    private fun HttpRequestBuilder.web() = header("X-Liber-Web", "1")

    private suspend fun ApplicationTestBuilder.anmelden(passwort: String = "geheim"): HttpResponse =
        client.post("/api/web/anmelden") {
            web()
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser","passwort":"$passwort"}""")
        }

    /** Meldet an und liefert den `Cookie`-Header-Wert für Folgeaufrufe. */
    private suspend fun ApplicationTestBuilder.cookie(): String {
        val r = anmelden()
        assertEquals(HttpStatusCode.OK, r.status)
        val setCookie = assertNotNull(r.headers[HttpHeaders.SetCookie])
        return setCookie.substringBefore(';')
    }

    @Test
    fun anmeldenSetztCookieOhneTokenImBody() = mitWeb {
        val r = anmelden()
        assertEquals(HttpStatusCode.OK, r.status)
        val setCookie = assertNotNull(r.headers[HttpHeaders.SetCookie])
        val teile = setCookie.split(';').map { it.trim() }
        assertTrue(teile[0].startsWith("$SITZUNG_COOKIE="), setCookie)
        assertTrue(Regex("[A-Za-z0-9_-]{43}").matches(teile[0].substringAfter('=')), setCookie)
        for (attribut in listOf("HttpOnly", "Secure", "SameSite=Strict", "Path=/", "Max-Age=2592000")) {
            assertTrue(teile.any { it.equals(attribut, ignoreCase = true) }, "$attribut fehlt in $setCookie")
        }
        assertFalse(setCookie.contains("TEST-TOKEN"))
        val body = r.bodyAsText()
        assertEquals("""{"benutzer":"leser"}""", body)
        assertFalse(body.contains("TEST-TOKEN"))
    }

    @Test
    fun anmeldenOhneWebHeader403() = mitWeb {
        val r = client.post("/api/web/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser","passwort":"geheim"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(r.bodyAsText().contains("Anfrage abgelehnt"))
        assertEquals(null, r.headers[HttpHeaders.SetCookie])
        assertTrue(absAufrufe.none { it.first == "/login" }, "ABS-Login trotz fehlendem Header")
    }

    @Test
    fun anmeldenMitFalschenDaten401() = mitWeb {
        val r = anmelden(passwort = "falsch")
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertTrue(r.bodyAsText().contains("Benutzername oder Passwort falsch"))
        assertEquals(null, r.headers[HttpHeaders.SetCookie])
    }

    @Test
    fun cookieReichtFuerBibliothek() = mitWeb {
        val c = cookie()
        absAufrufe.clear()
        val r = client.get("/api/bibliothek") { header(HttpHeaders.Cookie, c) }
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(absAufrufe.isNotEmpty())
        assertTrue(absAufrufe.all { it.second == "Bearer TEST-TOKEN" }, absAufrufe.toString())
        // Ein erfundener Cookie-Wert reicht nicht.
        val falsch = client.get("/api/bibliothek") { header(HttpHeaders.Cookie, "$SITZUNG_COOKIE=erfunden") }
        assertEquals(HttpStatusCode.Unauthorized, falsch.status)
    }

    @Test
    fun bearerGehtWeiter() = mitWeb {
        val r = client.get("/api/bibliothek") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status)
        // Die App schickt keinen Web-Header: mit Bearer braucht es ihn auch bei PUT nicht.
        val put = client.put("/api/buch/x/fortschritt") {
            bearerAuth("TEST-TOKEN")
            contentType(ContentType.Application.Json)
            setBody("""{"anteil":0.4,"locator":null}""")
        }
        assertEquals(HttpStatusCode.NoContent, put.status)
        // Bearer hat Vorrang vor einem gleichzeitig mitgeschickten Cookie.
        val c = cookie()
        absAufrufe.clear()
        client.get("/api/bibliothek") {
            bearerAuth("ANDERES-TOKEN")
            header(HttpHeaders.Cookie, c)
        }
        assertTrue(absAufrufe.all { it.second == "Bearer ANDERES-TOKEN" }, absAufrufe.toString())
    }

    @Test
    fun cookieOhneWebHeaderBeiPut403() = mitWeb {
        val c = cookie()
        absAufrufe.clear()
        val r = client.put("/api/buch/x/fortschritt") {
            header(HttpHeaders.Cookie, c)
            contentType(ContentType.Application.Json)
            setBody("""{"anteil":0.4,"locator":null}""")
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(r.bodyAsText().contains("Anfrage abgelehnt"))
        assertTrue(absAufrufe.isEmpty(), "ABS aufgerufen: $absAufrufe")
        // Mit Header geht derselbe Aufruf durch.
        val ok = client.put("/api/buch/x/fortschritt") {
            header(HttpHeaders.Cookie, c)
            web()
            contentType(ContentType.Application.Json)
            setBody("""{"anteil":0.4,"locator":null}""")
        }
        assertEquals(HttpStatusCode.NoContent, ok.status)
        assertEquals(listOf("/api/me/progress/x" to "Bearer TEST-TOKEN"), absAufrufe.toList())
    }

    @Test
    fun fremderOrigin403() = mitWeb {
        val c = cookie()
        absAufrufe.clear()
        val fremd = client.get("/api/bibliothek") {
            header(HttpHeaders.Cookie, c)
            header(HttpHeaders.Origin, "https://boese.test")
        }
        assertEquals(HttpStatusCode.Forbidden, fremd.status)
        val fremdPut = client.put("/api/buch/x/fortschritt") {
            header(HttpHeaders.Cookie, c)
            header(HttpHeaders.Origin, "https://boese.test")
            web()
            contentType(ContentType.Application.Json)
            setBody("""{"anteil":0.4,"locator":null}""")
        }
        assertEquals(HttpStatusCode.Forbidden, fremdPut.status)
        // Gleicher Host mit anderem Port ist ein anderer Ursprung.
        val anderePort = client.get("/api/bibliothek") {
            header(HttpHeaders.Cookie, c)
            header(HttpHeaders.Host, "liber.test:8924")
            header(HttpHeaders.Origin, "https://liber.test:9999")
        }
        assertEquals(HttpStatusCode.Forbidden, anderePort.status)
        val kaputt = client.get("/api/bibliothek") {
            header(HttpHeaders.Cookie, c)
            header(HttpHeaders.Origin, "null")
        }
        assertEquals(HttpStatusCode.Forbidden, kaputt.status)
        assertTrue(absAufrufe.isEmpty(), "ABS aufgerufen: $absAufrufe")
        // Eigener Ursprung geht.
        val eigen = client.get("/api/bibliothek") {
            header(HttpHeaders.Cookie, c)
            header(HttpHeaders.Host, "liber.test:8924")
            header(HttpHeaders.Origin, "https://liber.test:8924")
        }
        assertEquals(HttpStatusCode.OK, eigen.status)
    }

    @Test
    fun konfigurierteOriginGiltHinterProxy() = mitWeb(origins = setOf("https://liber.test:8924", "https://zweit.test")) {
        val c = cookie()
        // Hinter einem Proxy kommt Host = interne Adresse an; die öffentliche Origin steht in LIBER_ORIGIN.
        suspend fun mitOrigin(origin: String, weitere: HttpRequestBuilder.() -> Unit = {}) =
            client.put("/api/buch/x/fortschritt") {
                header(HttpHeaders.Cookie, c)
                header(HttpHeaders.Host, "127.0.0.1:8095")
                header(HttpHeaders.Origin, origin)
                web()
                weitere()
                contentType(ContentType.Application.Json)
                setBody("""{"anteil":0.4,"locator":null}""")
            }.status
        assertEquals(HttpStatusCode.NoContent, mitOrigin("https://liber.test:8924"))
        assertEquals(HttpStatusCode.NoContent, mitOrigin("https://zweit.test"))
        // Nur exakt: anderer Port, anderes Schema, Unterdomain, Präfix → abgelehnt.
        for (falsch in listOf("https://liber.test", "http://liber.test:8924", "https://a.liber.test:8924", "https://liber.test:89245", "https://zweit.test:443")) {
            assertEquals(HttpStatusCode.Forbidden, mitOrigin(falsch), falsch)
        }
        // X-Forwarded-Host zählt nicht.
        assertEquals(HttpStatusCode.Forbidden, mitOrigin("https://boese.test") { header("X-Forwarded-Host", "boese.test") })
        // Der Host-Vergleich gilt weiterhin.
        assertEquals(HttpStatusCode.NoContent, mitOrigin("http://127.0.0.1:8095"))
    }

    @Test
    fun ohneLiberOriginNurHost() = mitWeb {
        val c = cookie()
        val r = client.get("/api/bibliothek") {
            header(HttpHeaders.Cookie, c)
            header(HttpHeaders.Host, "127.0.0.1:8095")
            header(HttpHeaders.Origin, "https://liber.test:8924")
            header("X-Forwarded-Host", "liber.test:8924")
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
    }

    @Test
    fun abmeldenMachtCookieWertlos() = mitWeb {
        val c = cookie()
        assertEquals(HttpStatusCode.OK, client.get("/api/web/ich") { header(HttpHeaders.Cookie, c) }.status)
        // Abmelden ist auch ein POST mit Cookie: ohne Web-Header abgelehnt.
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/web/abmelden") { header(HttpHeaders.Cookie, c) }.status)
        val r = client.post("/api/web/abmelden") {
            header(HttpHeaders.Cookie, c)
            web()
        }
        assertEquals(HttpStatusCode.NoContent, r.status)
        val setCookie = assertNotNull(r.headers[HttpHeaders.SetCookie])
        assertTrue(setCookie.startsWith("$SITZUNG_COOKIE=;"), setCookie)
        assertTrue(setCookie.split(';').map { it.trim() }.contains("Max-Age=0"), setCookie)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/web/ich") { header(HttpHeaders.Cookie, c) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek") { header(HttpHeaders.Cookie, c) }.status)
    }

    @Test
    fun neuAnmeldenBeendetAlteSitzung() = mitWeb {
        val alt = cookie()
        val r = client.post("/api/web/anmelden") {
            header(HttpHeaders.Cookie, alt)
            web()
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser","passwort":"geheim"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status)
        val neu = assertNotNull(r.headers[HttpHeaders.SetCookie]).substringBefore(';')
        assertTrue(neu != alt, "gleiche Sitzung wiederverwendet")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/web/ich") { header(HttpHeaders.Cookie, alt) }.status)
        assertEquals(HttpStatusCode.OK, client.get("/api/web/ich") { header(HttpHeaders.Cookie, neu) }.status)
    }

    @Test
    fun fehlgeschlagenesNeuAnmeldenLaesstAlteSitzung() = mitWeb {
        val alt = cookie()
        val r = client.post("/api/web/anmelden") {
            header(HttpHeaders.Cookie, alt)
            web()
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser","passwort":"falsch"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertEquals(HttpStatusCode.OK, client.get("/api/web/ich") { header(HttpHeaders.Cookie, alt) }.status)
    }

    @Test
    fun ichOhneCookie401() = mitWeb {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/web/ich").status)
        val c = cookie()
        val r = client.get("/api/web/ich") { header(HttpHeaders.Cookie, c) }
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("""{"benutzer":"leser"}""", r.bodyAsText())
    }

    @Test
    fun anmeldenOhneDb503() = mitWeb(mitDb = false) {
        val r = anmelden()
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertTrue(r.bodyAsText().contains("Web-Anmeldung gerade nicht verfügbar"))
        assertEquals(null, r.headers[HttpHeaders.SetCookie])
    }
}
