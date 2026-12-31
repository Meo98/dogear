package app.liber.server.konten

import app.liber.server.ANMELDEBREMSE
import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Fortschritte
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.web.WEB_HEADER
import app.liber.server.web.WebSitzungen
import app.liber.server.web.bearerToken
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.ApplicationCall
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.SecureRandom
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Anmeldebremse in den Routen (Entscheid 7, Review Focus 3): nur mit dem Attribut [ANMELDEBREMSE]. */
class BremseRoutenTest {

    private val ordner: Path = Files.createTempDirectory("liber-bremse-routen")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private var jetzt = 1_000_000L
    private val db = KontenDb(anfrageDb, uhr = { jetzt })
    private val bremse = Anmeldebremse(uhr = { jetzt })
    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))
    private val zufall = SecureRandom()

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    /** Billig statt Argon2: «Hash» ist `ok:<passwort>`, damit viele Anmeldungen schnell gehen. */
    private object BilligePasswoerter : Passwoerter {
        override fun hashen(passwort: String) = "ok:$passwort"
        override fun pruefen(passwort: String, hash: String) = passwort.isNotEmpty() && hash == "ok:$passwort"
        override fun brauchtNeuHash(hash: String) = false
        override fun dummyPruefen(passwort: String, wieHash: String?) = false
    }

    private val konten = EigeneKonten(db, bremse, uhr = { jetzt }, passwoerter = BilligePasswoerter)
    private val leser1 = db.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte.KEINE)

    /** Bibliothek ohne Bücher, die wie die echte zuerst den Aufrufer prüft. */
    private class LeereBibliothek : Bibliothek {
        override suspend fun buecher(a: Aufrufer): List<Buch> { a.ich(); return emptyList() }
        override suspend fun buch(a: Aufrufer, id: String): Buch = error("unerwartet")
        override suspend fun suchen(a: Aufrufer, q: String): List<Buch> = error("unerwartet")
        override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt = error("unerwartet")
        override suspend fun dateipfad(a: Aufrufer, id: String): Path = error("unerwartet")
        override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = error("unerwartet")
        override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = error("unerwartet")
        override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) = error("unerwartet")
        override suspend fun loeschen(a: Aufrufer, id: String): Boolean = error("unerwartet")
        override suspend fun scanAnstossen(a: Aufrufer) = error("unerwartet")
    }

    private class KeineFortschritte : Fortschritte {
        override suspend fun alle(a: Aufrufer): List<Lesestand> = emptyList()
        override suspend fun weiter(a: Aufrufer): List<Buch> = emptyList()
        override suspend fun von(a: Aufrufer, id: String): Fortschritt? = null
        override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = null
        override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = error("unerwartet")
    }

    private val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))

    /** Testhost mit eigenen Konten und der Bremse als Attribut (wie später unter `nativ`+`eigen`). */
    private fun mitBremse(test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, LeereBibliothek(), KeineFortschritte())
        application {
            attributes.put(ANMELDEBREMSE, bremse)
            liber(backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = WebSitzungen(anfrageDb))
        }
        test()
    }

    private fun fremdesToken(): String {
        val b = ByteArray(32).also(zufall::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private suspend fun ApplicationTestBuilder.anmelden(passwort: String, agent: String? = null): HttpResponse =
        client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            agent?.let { header(HttpHeaders.UserAgent, it) }
            setBody("""{"benutzer":"leser1","passwort":"$passwort"}""")
        }

    private suspend fun ApplicationTestBuilder.bibliothek(token: String): HttpResponse =
        client.get("/api/bibliothek") { bearerAuth(token) }

    private suspend fun HttpResponse.meldung(): String = LiberJson.decodeFromString(Fehler.serializer(), bodyAsText()).meldung

    @Test
    fun sechsFalscheAnmeldungen429() = mitBremse {
        repeat(5) {
            val r = anmelden("falsch-$it")
            assertEquals(HttpStatusCode.Unauthorized, r.status)
            assertEquals("Benutzername oder Passwort falsch", r.meldung())
        }
        jetzt += 60_500 // 1 min 0,5 s später: Sperre bis Fensterende (15 min ab dem ersten Versuch)
        val r = anmelden("geheim-leser1")
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("Zu viele Versuche – bitte später noch einmal", r.meldung())
        // 15 min − 60,5 s = 839,5 s, aufgerundet.
        assertEquals("840", r.headers[HttpHeaders.RetryAfter])
    }

    @Test
    fun webAnmeldungBremstAuchUndNenntDasGeraet() = mitBremse {
        suspend fun web(passwort: String) = client.post("/api/web/anmelden") {
            contentType(ContentType.Application.Json)
            header(WEB_HEADER, "1")
            header(HttpHeaders.UserAgent, "Testbrowser/1.0")
            setBody("""{"benutzer":"leser1","passwort":"$passwort"}""")
        }
        assertEquals(HttpStatusCode.OK, web("geheim-leser1").status)
        // Task 6: Web-Tokens heissen «Web – <User-Agent>».
        assertEquals("Web – Testbrowser/1.0", db.tokens(leser1.id).single().geraet)
        repeat(5) { assertEquals(HttpStatusCode.Unauthorized, web("falsch").status) }
        val r = web("geheim-leser1")
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("900", r.headers[HttpHeaders.RetryAfter])
    }

    @Test
    fun anmeldenGibtGeraetMit() = mitBremse {
        assertEquals(HttpStatusCode.OK, anmelden("geheim-leser1", agent = "Liber-App/0.10 (Android)").status)
        assertEquals(HttpStatusCode.OK, anmelden("geheim-leser1", agent = "x".repeat(300)).status)
        val geraete = db.tokens(leser1.id).map { it.geraet }.toSet()
        assertEquals(setOf("Liber-App/0.10 (Android)", "x".repeat(80)), geraete)
    }

    @Test
    fun alterTokenSperrtAnmeldungNicht() = mitBremse {
        val alt = konten.anmelden("leser1", "geheim-leser1").token
        assertEquals(HttpStatusCode.OK, bibliothek(alt).status)
        // Gerät abgemeldet: der Token ist jetzt alt, die App schickt ihn weiter (Cover, SyncWorker).
        konten.widerrufen(db.tokensLoeschen(leser1.id))
        val antworten = coroutineScope { List(30) { async { bibliothek(alt) } }.awaitAll() }
        for (r in antworten) {
            assertEquals(HttpStatusCode.Unauthorized, r.status)
            assertEquals("Anmeldung abgelaufen", r.meldung())
        }
        // Derselbe Hash zählt nur einmal; noch weitere 30 Mal ändert nichts.
        repeat(30) { assertEquals(HttpStatusCode.Unauthorized, bibliothek(alt).status) }
        assertNull(bremse.tokenGesperrtBis("localhost"))
        val r = anmelden("geheim-leser1")
        assertEquals(HttpStatusCode.OK, r.status)
        val neu = LiberJson.decodeFromString(AnmeldeAntwort.serializer(), r.bodyAsText()).token
        assertEquals(HttpStatusCode.OK, bibliothek(neu).status)
    }

    @Test
    fun vieleFremdeTokens429NurFuerUnbekannte() = mitBremse {
        val gueltig = konten.anmelden("leser1", "geheim-leser1").token
        repeat(20) { i ->
            val r = bibliothek(if (i % 2 == 0) fremdesToken() else "kein-token-$i")
            assertEquals(HttpStatusCode.Unauthorized, r.status, "Versuch $i")
        }
        jetzt += 1_000
        val r = bibliothek(fremdesToken())
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("Zu viele Versuche – bitte später noch einmal", r.meldung())
        assertEquals("899", r.headers[HttpHeaders.RetryAfter])
        // Ein gültiger Token derselben IP läuft weiter, auch ungecacht.
        assertEquals(HttpStatusCode.OK, bibliothek(gueltig).status)
        konten.kontoVergessen(leser1.id)
        assertEquals(HttpStatusCode.OK, bibliothek(gueltig).status)
        // Die Anmeldung zählt diesen Zähler nicht.
        assertEquals(HttpStatusCode.OK, anmelden("geheim-leser1").status)
        // Ein fremdes X-Forwarded-For hilft nicht: die Gegenstelle ist kein Loopback.
        val mitXff = client.get("/api/bibliothek") {
            bearerAuth(fremdesToken())
            header(HttpHeaders.XForwardedFor, "198.51.100.7")
        }
        assertEquals(HttpStatusCode.TooManyRequests, mitXff.status)
        // Nach dem Fenster wieder 401.
        jetzt += 15 * 60_000L
        assertEquals(HttpStatusCode.Unauthorized, bibliothek(fremdesToken()).status)
    }

    @Test
    fun verweisAlsBearer401() = mitBremse {
        val token = konten.anmelden("leser1", "geheim-leser1").token
        val hash = db.tokens(leser1.id).single().hash
        for (b in listOf("$TOKEN_VERWEIS$hash", "VERWEIS:$hash", hash)) {
            val r = bibliothek(b)
            assertEquals(HttpStatusCode.Unauthorized, r.status, b)
        }
        assertEquals(HttpStatusCode.OK, bibliothek(token).status)
    }

    @Test
    fun bearerTokenWeistVerweisAb() = testApplication {
        // Unabhängig von der Tokenform in `ich()`: ein Verweis kommt gar nicht erst als Bearer an.
        routing { get("/b") { call.respondText(call.request.bearerToken() ?: "-") } }
        suspend fun b(wert: String) = client.get("/b") { header(HttpHeaders.Authorization, wert) }.bodyAsText()
        assertEquals("-", b("Bearer ${TOKEN_VERWEIS}abc"))
        assertEquals("-", b("Bearer VERWEIS:abc"))
        assertEquals("-", b("Bearer "))
        assertEquals("abc", b("Bearer abc"))
        assertEquals("verweisabc", b("bearer verweisabc"))
    }

    @Test
    fun ohneBremseWie090() = testApplication {
        // ABS-Aufbau wie bisher: kein Attribut, ABS lehnt jede Anmeldung und jedes Token ab.
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine { respond("Unauthorized", HttpStatusCode.Unauthorized) }))
        application { liber(abs, einst, shelfmark, null, null) }
        repeat(6) {
            val r = anmelden("falsch-$it")
            assertEquals(HttpStatusCode.Unauthorized, r.status, "Versuch $it")
            assertEquals("Benutzername oder Passwort falsch", r.meldung())
        }
        repeat(21) {
            val r = bibliothek(fremdesToken())
            assertEquals(HttpStatusCode.Unauthorized, r.status, "Token $it")
            assertEquals("Anmeldung abgelaufen", r.meldung())
        }
    }

    @Test
    fun clientIpUeberEchtesNetty() = runBlocking {
        // Echter Server auf 127.0.0.1: nur hier ist die Gegenstelle Loopback wie hinter Tailscale Serve.
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
            routing { get("/ip") { call.respondText(call.clientIp()) } }
        }.start(wait = false)
        try {
            val port = server.engine.resolvedConnectors().first().port
            val http = HttpClient.newHttpClient()
            fun ip(vararg xff: String): String {
                val b = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/ip"))
                xff.forEach { b.header(HttpHeaders.XForwardedFor, it) }
                return http.send(b.build(), BodyHandlers.ofString()).body()
            }
            assertEquals("127.0.0.1", ip())
            assertEquals("198.51.100.7", ip("198.51.100.7"))
            assertEquals("198.51.100.7", ip("203.0.113.1, 198.51.100.7"))
            assertEquals("198.51.100.7", ip("203.0.113.1", "198.51.100.7"))
            // Der XFF-Wert ist nur ein Zählschlüssel: höchstens 64 Zeichen. Kein IP-Literal (Entscheid 19): Gegenstelle.
            assertEquals("127.0.0.1", ip("a".repeat(500)))
            assertEquals(("fe80::1%" + "z".repeat(100)).take(64), ip("fe80::1%" + "z".repeat(100)))
        } finally {
            server.stop(0, 0)
        }
    }
}
