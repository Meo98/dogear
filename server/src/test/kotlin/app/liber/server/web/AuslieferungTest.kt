package app.liber.server.web

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuslieferungTest {

    /** Temporärer Web-Ordner wie ein Vite-Build, daneben eine Datei, die nie ausgeliefert werden darf. */
    private val wurzel: Path = Files.createTempDirectory("liber-web")
    private val webDir: Path = wurzel.resolve("web").also { dir ->
        Files.createDirectories(dir.resolve("assets"))
        Files.createDirectories(dir.resolve("pdfjs/cmaps"))
        Files.writeString(dir.resolve("index.html"), "<!doctype html><title>Liber</title>")
        Files.writeString(dir.resolve("assets/app-abc123.js"), "console.log('liber')")
        Files.write(dir.resolve("pdfjs/cmaps/x.bcmap"), byteArrayOf(1, 2, 3))
        Files.writeString(wurzel.resolve("geheim.txt"), GEHEIM)
    }

    private fun mitWeb(webDir: Path?, test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"), webDir = webDir)
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }))
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))
        application { liber(abs, einst, sm, null, null) }
        test()
    }

    private fun assertCsp(r: HttpResponse, wo: String) {
        assertEquals(CSP, r.headers["Content-Security-Policy"], "CSP fehlt bei $wo")
        assertEquals("nosniff", r.headers["X-Content-Type-Options"], "nosniff fehlt bei $wo")
        assertEquals("same-origin", r.headers["Referrer-Policy"], "Referrer-Policy fehlt bei $wo")
        assertEquals("SAMEORIGIN", r.headers["X-Frame-Options"], "X-Frame-Options fehlt bei $wo")
    }

    @Test
    fun spaPfadLiefertIndex() = mitWeb(webDir) {
        for (pfad in listOf("/", "/bibliothek", "/buch/abc")) {
            val r = client.get(pfad)
            assertEquals(HttpStatusCode.OK, r.status, pfad)
            assertTrue((r.contentType()?.match(ContentType.Text.Html) == true), "$pfad: ${r.contentType()}")
            assertTrue(r.bodyAsText().contains("<title>Liber</title>"), pfad)
            assertEquals("no-cache", r.headers[HttpHeaders.CacheControl], pfad)
        }
    }

    @Test
    fun assetImmutable() = mitWeb(webDir) {
        val r = client.get("/assets/app-abc123.js")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("console.log('liber')", r.bodyAsText())
        assertTrue((r.contentType()?.match(ContentType.Text.JavaScript) == true) || (r.contentType()?.match(ContentType.Application.JavaScript) == true))
        assertEquals("public, max-age=31536000, immutable", r.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun pdfjsEinTagGecacht() = mitWeb(webDir) {
        val r = client.get("/pdfjs/cmaps/x.bcmap")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("max-age=86400", r.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun fehlendesAssetIst404() = mitWeb(webDir) {
        for (pfad in listOf("/assets/app-alt999.js", "/pdfjs/cmaps/fehlt.bcmap")) {
            val r = client.get(pfad)
            assertEquals(HttpStatusCode.NotFound, r.status, pfad)
            // Nie index.html als Skript: sonst stirbt die alte Seite nach einem Update mit einem Syntaxfehler.
            assertFalse(r.bodyAsText().contains("<title>Liber</title>"), pfad)
        }
    }

    @Test
    fun apiUnbekanntBleibt404Json() = mitWeb(webDir) {
        for (pfad in listOf("/api/gibtsnicht", "/api/gibts/nicht/tief", "/api")) {
            val r = client.get(pfad)
            assertEquals(HttpStatusCode.NotFound, r.status, pfad)
            assertTrue((r.contentType()?.match(ContentType.Application.Json) == true), "$pfad: ${r.contentType()}")
            assertTrue(r.bodyAsText().contains(""""meldung":"Nicht gefunden""""), pfad)
        }
        // Bekannte Routen bleiben erreichbar, die Auffangroute verdeckt sie nicht.
        assertEquals(HttpStatusCode.OK, client.get("/api/status").status)
    }

    @Test
    fun cspAufAllenAntworten() = mitWeb(webDir) {
        assertCsp(client.get("/"), "/")
        assertCsp(client.get("/bibliothek"), "/bibliothek")
        assertCsp(client.get("/assets/app-abc123.js"), "Asset")
        assertCsp(client.get("/pdfjs/cmaps/x.bcmap"), "pdfjs")
        assertCsp(client.get("/api/status"), "/api/status")
        assertCsp(client.get("/api/gibtsnicht"), "API-404")
        assertCsp(client.get("/assets/fehlt.js"), "Asset-404")
        assertCsp(client.get("/api/bibliothek"), "401")
    }

    @Test
    fun cspWortlautWieRuling() {
        // Ruling 4 wörtlich; insbesondere kein 'unsafe-inline' für Skripte (einziger Schutz vor EPUB-Skripten).
        assertEquals(
            "default-src 'self'; script-src 'self' blob: 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline' blob:; " +
                "img-src 'self' blob: data:; font-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self' blob:; " +
                "worker-src 'self' blob:; frame-src 'self' blob:; object-src 'none'; base-uri 'self'; form-action 'self'; " +
                "frame-ancestors 'self'",
            CSP,
        )
        val skriptQuellen = CSP.split(';').map { it.trim() }.single { it.startsWith("script-src ") }
        assertFalse(skriptQuellen.contains("'unsafe-inline'"))
        assertFalse(skriptQuellen.contains("'unsafe-eval'"))
    }

    @Test
    fun ohneWebDirKeinIndex() {
        mitWeb(null) {
            val r = client.get("/")
            assertEquals(HttpStatusCode.NotFound, r.status)
            assertCsp(r, "404 ohne Web")
            assertEquals(HttpStatusCode.NotFound, client.get("/bibliothek").status)
            assertEquals(HttpStatusCode.OK, client.get("/api/status").status)
        }
        // Ordner da, aber ohne index.html (z. B. kaputter Build): ebenfalls nichts mounten.
        val leer = Files.createTempDirectory("liber-web-leer")
        Files.createDirectories(leer.resolve("assets"))
        Files.writeString(leer.resolve("assets/app-abc123.js"), "x")
        mitWeb(leer) {
            assertEquals(HttpStatusCode.NotFound, client.get("/").status)
            assertEquals(HttpStatusCode.NotFound, client.get("/assets/app-abc123.js").status)
        }
    }

    @Test
    fun pfadAusbruchVerboten() = mitWeb(webDir) {
        val versuche = listOf(
            "/..%2f..%2fetc/passwd",
            "/..%2f..%2f..%2f..%2f..%2f..%2fetc%2fpasswd",
            "/..%2fgeheim.txt",
            "/%2e%2e/geheim.txt",
            "/%2e%2e%2fgeheim.txt",
            "/assets/..%2f..%2fgeheim.txt",
            "/assets/%2e%2e/%2e%2e/geheim.txt",
            "/pdfjs/..%2f..%2fgeheim.txt",
            "/pdfjs/cmaps/..%2f..%2f..%2fgeheim.txt",
            "/..%5c..%5cgeheim.txt",
            "/assets/..%5c..%5cgeheim.txt",
            "/assets/%2fetc%2fpasswd",
        )
        for (pfad in versuche) {
            val r = client.get(pfad)
            val text = r.bodyAsText()
            assertFalse(text.contains(GEHEIM), "$pfad lieferte die Datei ausserhalb des Web-Ordners")
            assertFalse(text.contains("root:"), "$pfad lieferte /etc/passwd")
            assertTrue(r.status == HttpStatusCode.NotFound || r.status == HttpStatusCode.BadRequest, "$pfad: ${r.status}")
            assertCsp(r, pfad)
        }
    }

    @Test
    fun punktPunktKodiertIstGenau400() = mitWeb(webDir) {
        val r = client.get("/..%2f..%2fgeheim.txt")
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertFalse(r.bodyAsText().contains(GEHEIM))
        assertCsp(r, "400")
    }

    @Test
    fun symlinkNachAussenWirdNichtAusgeliefert() {
        // Eine Datei und ein Ordner im Web-Ordner, die per Symlink nach draussen zeigen.
        Files.createSymbolicLink(webDir.resolve("link.txt"), wurzel.resolve("geheim.txt"))
        Files.createSymbolicLink(webDir.resolve("assets/aussen"), wurzel)
        Files.createSymbolicLink(webDir.resolve("pdfjs/cmaps/aussen.bcmap"), wurzel.resolve("geheim.txt"))
        // Ein Symlink innerhalb des Web-Ordners bleibt erlaubt.
        Files.createSymbolicLink(webDir.resolve("assets/innen.js"), webDir.resolve("assets/app-abc123.js"))
        mitWeb(webDir) {
            for (pfad in listOf("/link.txt", "/assets/aussen/geheim.txt", "/pdfjs/cmaps/aussen.bcmap")) {
                val r = client.get(pfad)
                assertFalse(r.bodyAsText().contains(GEHEIM), "$pfad lieferte die Datei hinter dem Symlink")
                assertTrue(r.status == HttpStatusCode.NotFound || r.status == HttpStatusCode.Forbidden, "$pfad: ${r.status}")
            }
            assertEquals("console.log('liber')", client.get("/assets/innen.js").bodyAsText())
        }
    }

    @Test
    fun webDirAusUmgebung() {
        assertNull(Einstellungen.ausUmgebung(emptyMap()).webDir)
        assertNull(Einstellungen.ausUmgebung(mapOf("LIBER_WEB_DIR" to " ")).webDir)
        assertEquals(Paths.get("/srv/liber-web"), Einstellungen.ausUmgebung(mapOf("LIBER_WEB_DIR" to "/srv/liber-web")).webDir)
    }

    private companion object {
        const val GEHEIM = "GEHEIMNIS-AUSSERHALB-DES-WEBORDNERS"
    }
}
