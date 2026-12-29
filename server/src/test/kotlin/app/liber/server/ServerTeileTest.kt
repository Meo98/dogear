package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsKonten
import app.liber.server.backend.BackendArt
import app.liber.server.backend.HybridBibliothek
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.VERWALTUNG_WEG
import app.liber.server.verwaltung.anbieter.anbieterHttp
import app.liber.server.vorschlag.OpenLibraryQuelle
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task 15a: [serverTeileBauen] baut aus den Einstellungen genau das, was `main` bis 0.9.0 baute. `abs` (mit und
 * ohne Schatten) und der Hybrid (`nativ` ohne `LIBER_KONTEN`) bleiben unverändert; kein echter Dienst wird gerufen.
 */
class ServerTeileTest {
    private val ordner: Path = Files.createTempDirectory("liber-teile")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private var teile: ServerTeile? = null

    init {
        Files.createDirectories(medien.resolve("buecher"))
        Files.createDirectories(medien.resolve("hoerbuecher"))
    }

    @AfterTest
    fun aufraeumen() {
        teile?.let { t ->
            t.nativ?.stoppen()
            t.anfragen?.close()
        }
        ordner.toFile().deleteRecursively()
    }

    /** Pfade, die die ABS-MockEngine gesehen hat. */
    private val absPfade: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun MockRequestHandleScope.antwort(name: String): HttpResponseData =
        respond(fixture(name), HttpStatusCode.OK, json)

    private val absHandler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        absPfade += req.url.encodedPath
        when (req.url.encodedPath) {
            "/api/libraries" -> antwort("libraries.json")
            "/api/libraries/lib_buecher/items" -> antwort("items.json")
            "/api/me" -> antwort("me.json")
            "/api/authorize" -> antwort("authorize-leser.json")
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    /** Alles ausser ABS ist hier nicht erreichbar (kein echter Anbieter, kein Shelfmark). */
    private val weg: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
        throw java.io.IOException("Connection refused")
    }

    private fun http() = ServerHttp(
        abs = AbsClient.httpClient(MockEngine(absHandler)),
        shelfmark = ShelfmarkClient.httpClient(MockEngine(weg)),
        anbieter = anbieterHttp(MockEngine(weg)),
        coverVorschau = CoverVorschau.httpClient(MockEngine(weg)),
        openLibrary = OpenLibraryQuelle.httpClient(MockEngine(weg)),
    )

    private fun env(vararg extra: Pair<String, String>): Map<String, String> = mapOf(
        "LIBER_PORT" to "0",
        "ABS_URL" to "http://abs.test",
        "SHELFMARK_URL" to "http://shelfmark.test",
        "OPENLIBRARY_URL" to "http://openlibrary.test",
        "MEDIEN_DIR" to medien.toString(),
        "CACHE_DIR" to ordner.resolve("cache").toString(),
        "STATE_DIR" to Files.createDirectories(ordner.resolve("state")).toString(),
    ) + extra

    private fun bauen(vararg extra: Pair<String, String>): ServerTeile =
        serverTeileBauen(Einstellungen.ausUmgebung(env(*extra)), http()).also { teile = it }

    @Test
    fun absWie090() {
        val t = bauen("LIBER_BACKEND" to "abs")
        assertEquals(BackendArt.ABS, t.backend.art)
        assertNotNull(t.verwaltung, "Verwaltung unter abs")
        assertNotNull(t.rechte, "Rechte unter abs")
        assertNull(t.nativ, "ohne Schatten kein NativeDienst")
        assertNull(t.schatten)
        assertNotNull(t.anfragen)
        assertNotNull(t.webSitzungen)
        testApplication {
            application { liber(t) }
            assertEquals(HttpStatusCode.OK, client.get("/api/status").status)
            val r = client.get("/api/bibliothek") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue("/api/libraries/lib_buecher/items" in absPfade, "Bibliothek geht an ABS: $absPfade")
            val rechte = client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, rechte.status)
            assertTrue("/api/authorize" in absPfade, "Rechte kommen aus ABS: $absPfade")
        }
    }

    @Test
    fun absMitSchattenWie090() {
        val t = bauen("LIBER_BACKEND" to "abs", "LIBER_SCHATTEN" to "1")
        assertEquals(BackendArt.ABS, t.backend.art)
        assertNotNull(t.verwaltung, "Verwaltung unter abs")
        assertNotNull(t.nativ, "Schatten braucht die eigene Bibliothek")
        assertNotNull(t.schatten, "Schatten unter abs aktiv")
        assertIs<AbsKonten>(t.backend.konten)
    }

    @Test
    fun hybridWie090() {
        val t = bauen("LIBER_BACKEND" to "nativ")
        assertEquals(BackendArt.NATIV, t.backend.art)
        assertIs<AbsKonten>(t.backend.konten)
        assertIs<HybridBibliothek>(t.backend.bibliothek)
        assertNotNull(t.nativ)
        assertNull(t.verwaltung, "Hybrid ohne Verwaltung")
        assertNull(t.rechte)
        assertNull(t.schatten, "Schatten nur mit Verwaltung")
        testApplication {
            application { liber(t) }
            assertEquals(HttpStatusCode.OK, client.get("/api/status").status)
            val r = client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(VERWALTUNG_WEG, LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung)
        }
    }
}
