package app.liber.server.web

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Fortschritte
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.server.konten.Anmeldebremse
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Passwoerter
import app.liber.server.konten.Rechte
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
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
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Web-Sitzung unter eigenen Konten (Entscheid 3, Task 6): sie verweist auf einen Token, Abmelden widerruft ihn. */
class WebSitzungTokenTest {

    private val ordner: Path = Files.createTempDirectory("liber-websitzung-token")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private var jetzt = 1_000_000_000L
    private val db = KontenDb(anfrageDb, uhr = { jetzt })
    private val bremse = Anmeldebremse(uhr = { jetzt })
    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))
    private val sitzungen = WebSitzungen(anfrageDb, uhr = { jetzt })

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    /** Billig statt Argon2: «Hash» ist `ok:<passwort>`. */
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

    /** Testhost mit eigenen Konten (wie später unter `nativ`+`eigen`). */
    private fun mitEigen(test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, LeereBibliothek(), KeineFortschritte())
        application { liber(backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = sitzungen) }
        test()
    }

    /** Web-Anmeldung; liefert den `Cookie`-Header-Wert. [alt] ist das Cookie einer schon vorhandenen Sitzung. */
    private suspend fun ApplicationTestBuilder.webAnmelden(alt: String? = null): String {
        val r = client.post("/api/web/anmelden") {
            contentType(ContentType.Application.Json)
            header(WEB_HEADER, "1")
            header(HttpHeaders.UserAgent, "Testbrowser/1.0")
            alt?.let { header(HttpHeaders.Cookie, it) }
            setBody("""{"benutzer":"leser1","passwort":"geheim-leser1"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status)
        return assertNotNull(r.headers[HttpHeaders.SetCookie]).substringBefore(';')
    }

    private suspend fun ApplicationTestBuilder.appAnmelden(): String {
        val r = client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser1","passwort":"geheim-leser1"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status)
        return LiberJson.decodeFromString(AnmeldeAntwort.serializer(), r.bodyAsText()).token
    }

    private suspend fun ApplicationTestBuilder.mitCookie(pfad: String, cookie: String): HttpResponse =
        client.get(pfad) { header(HttpHeaders.Cookie, cookie) }

    /** (abs_token, token_hash) aller Web-Sitzungen. */
    private fun sitzungsZeilen(): List<Pair<String, String?>> = synchronized(anfrageDb) {
        anfrageDb.verbindung.createStatement().use { st ->
            st.executeQuery("SELECT abs_token, token_hash FROM web_sitzung ORDER BY rowid").use { rs ->
                buildList { while (rs.next()) add(rs.getString(1) to rs.getString(2)) }
            }
        }
    }

    private fun tokenHashes(): Set<String> = db.tokens(leser1.id).map { it.hash }.toSet()

    @Test
    fun webAnmeldungSpeichertNurHash() = mitEigen {
        val cookie = webAnmelden()
        val (absToken, hash) = sitzungsZeilen().single()
        assertEquals("", absToken)
        assertTrue(hash != null && Regex("[0-9a-f]{64}").matches(hash), "token_hash: $hash")
        assertEquals(setOf(hash), tokenHashes())
        assertEquals("Web – Testbrowser/1.0", db.tokens(leser1.id).single().geraet)
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", cookie).status)
        val ich = mitCookie("/api/web/ich", cookie)
        assertEquals(HttpStatusCode.OK, ich.status)
        assertEquals("""{"benutzer":"leser1"}""", ich.bodyAsText())
    }

    @Test
    fun verweisAlsBearerAbgelehnt() = mitEigen {
        webAnmelden()
        val hash = assertNotNull(sitzungsZeilen().single().second)
        for (bearer in listOf("verweis:$hash", hash, "VERWEIS:$hash")) {
            val r = client.get("/api/bibliothek") { bearerAuth(bearer) }
            assertEquals(HttpStatusCode.Unauthorized, r.status, bearer)
        }
    }

    @Test
    fun abmeldenWiderruftToken() = mitEigen {
        val cookie = webAnmelden()
        assertEquals(1, tokenHashes().size)
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", cookie).status)
        val r = client.post("/api/web/abmelden") {
            header(WEB_HEADER, "1")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.NoContent, r.status)
        assertEquals(emptySet(), tokenHashes())
        assertEquals(emptyList(), sitzungsZeilen())
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/bibliothek", cookie).status)

        // App: POST /api/abmelden mit Bearer, danach ist derselbe Bearer ungültig.
        val token = appAnmelden()
        assertEquals(HttpStatusCode.OK, client.get("/api/bibliothek") { bearerAuth(token) }.status)
        assertEquals(HttpStatusCode.NoContent, client.post("/api/abmelden") { bearerAuth(token) }.status)
        assertEquals(emptySet(), tokenHashes())
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek") { bearerAuth(token) }.status)
        // Ohne Anmeldung ebenfalls 204.
        assertEquals(HttpStatusCode.NoContent, client.post("/api/abmelden").status)
    }

    @Test
    fun apiAbmeldenMitSitzungWiderruftToken() = mitEigen {
        val cookie = webAnmelden()
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", cookie).status)
        val r = client.post("/api/abmelden") {
            header(WEB_HEADER, "1")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.NoContent, r.status)
        assertEquals(emptySet(), tokenHashes())
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/bibliothek", cookie).status)
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/web/ich", cookie).status)
    }

    @Test
    fun neueAnmeldungWiderruftAlteSitzung() = mitEigen {
        val erstes = webAnmelden()
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", erstes).status)
        val alterHash = tokenHashes().single()
        val zweites = webAnmelden(alt = erstes)
        val neu = tokenHashes()
        assertEquals(1, neu.size)
        assertTrue(alterHash !in neu)
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/bibliothek", erstes).status)
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/web/ich", erstes).status)
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", zweites).status)
    }

    /** Ruling P7: Widerruf von aussen (z. B. Gerät abmelden) wirkt ohne Cache-Fenster, auch für `/api/web/ich`. */
    @Test
    fun widerrufenerTokenBeendetSitzungSofort() = mitEigen {
        val cookie = webAnmelden()
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", cookie).status)
        assertEquals(HttpStatusCode.OK, mitCookie("/api/web/ich", cookie).status)
        konten.widerrufen(db.tokensLoeschen(leser1.id))
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/bibliothek", cookie).status)
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/web/ich", cookie).status)
    }

    @Test
    fun alteAbsSitzungUnterEigenUngueltig() = mitEigen {
        val id = sitzungen.anlegen("jwt-aus-abs", "leser1")
        val cookie = "$SITZUNG_COOKIE=$id"
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/bibliothek", cookie).status)
        assertEquals(HttpStatusCode.Unauthorized, mitCookie("/api/web/ich", cookie).status)
    }

    @Test
    fun aufraeumenNimmtTokenMit() = mitEigen {
        val cookie = webAnmelden()
        assertEquals(HttpStatusCode.OK, mitCookie("/api/bibliothek", cookie).status)
        // Ein App-Token desselben Kontos ohne Sitzung bleibt.
        val app = appAnmelden()
        assertEquals(2, tokenHashes().size)
        jetzt += 31L * 24 * 60 * 60 * 1000
        sitzungen.aufraeumen()
        assertEquals(emptyList(), sitzungsZeilen())
        assertEquals(1, tokenHashes().size)
        assertNull(sitzungen.aufloesen(cookie.substringAfter('=')))
        assertEquals(HttpStatusCode.OK, client.get("/api/bibliothek") { bearerAuth(app) }.status)
    }
}
