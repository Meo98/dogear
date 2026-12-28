package app.liber.server.web

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.http.content.staticFiles
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Content-Security-Policy für **alle** Antworten (Plan, Ruling 4, wörtlich).
 *
 * Readium baut EPUB-Dokumente als blob:-iframes mit `allow-same-origin allow-scripts`, die diese CSP erben;
 * weil `script-src` kein `'unsafe-inline'` erlaubt, laufen Inline-Skripte und `on…`-Attribute aus einem EPUB
 * nicht. PDF.js braucht `'wasm-unsafe-eval'` für seine Decoder.
 */
const val CSP =
    "default-src 'self'; script-src 'self' blob: 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline' blob:; " +
        "img-src 'self' blob: data:; font-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self' blob:; " +
        "worker-src 'self' blob:; frame-src 'self' blob:; object-src 'none'; base-uri 'self'; form-action 'self'; " +
        "frame-ancestors 'self'"

private val SicherheitsHeader = createApplicationPlugin("SicherheitsHeader") {
    // Gleich zu Beginn setzen: so tragen auch Fehlerantworten (StatusPages, 404 des Routings) die Header.
    onCall { call ->
        call.response.header("Content-Security-Policy", CSP)
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Referrer-Policy", "same-origin")
        // Für alte Browser ohne `frame-ancestors`.
        call.response.header("X-Frame-Options", "SAMEORIGIN")
    }
}

/** Setzt CSP, `nosniff`, `Referrer-Policy: same-origin` und `X-Frame-Options: SAMEORIGIN` auf jede Antwort des Servers. */
fun Application.sicherheitsHeader() {
    install(SicherheitsHeader)
}

/**
 * Weist Web-Pfade mit Ausbruchsversuch ab, bevor die statische Auslieferung sie sieht: ein Segment `..`
 * oder `.` oder eines, das nach dem Dekodieren einen Schräg- oder Rückstrich enthält (`..%2f`, `%5c`).
 * Ktor normalisiert solche Pfade zwar in den Web-Ordner hinein, die SPA-Rückfallseite würde darauf aber
 * mit 200 und `index.html` antworten; hier gibt es stattdessen klar 400. `/api` hat eigene Prüfungen.
 */
private val WebPfadPruefung = createApplicationPlugin("WebPfadPruefung") {
    onCall { call ->
        val roh = call.request.local.uri.substringBefore('?')
        if (roh == "/api" || roh.startsWith("/api/")) return@onCall
        val verboten = roh.split('/').any { segment ->
            val klar = runCatching { segment.decodeURLPart() }.getOrNull() ?: return@any true
            klar == ".." || klar == "." || '/' in klar || '\\' in klar || '\u0000' in klar
        }
        if (verboten) call.respond(HttpStatusCode.BadRequest)
    }
}

/**
 * Liefert den Vite-Build aus [webDir] aus:
 * - `/assets`: Dateinamen tragen einen Inhalts-Hash, darum ein Jahr `immutable`; Fehlendes ist 404 (nie
 *   `index.html`, sonst stirbt eine alte Seite nach einem Update an HTML statt Skript).
 * - `/pdfjs`: Cmaps, Schriften und Worker von PDF.js ohne Hash, darum nur einen Tag.
 * - `/`: alles andere ist ein SPA-Pfad und bekommt `index.html` mit `no-cache`.
 *
 * Fehlt `index.html` (kein oder kaputter Build), wird nichts angehängt und `/` bleibt 404.
 * Dateien, deren echter Pfad (Symlinks aufgelöst) ausserhalb von [webDir] liegt, werden nie ausgeliefert (403).
 */
fun Route.webAuslieferung(webDir: Path) {
    if (!Files.isRegularFile(webDir.resolve("index.html"))) return
    application.install(WebPfadPruefung)
    val wurzel = webDir.toRealPath()
    val dir = wurzel.toFile()
    // true = nicht ausliefern: Symlink (Datei oder Ordner im Pfad) zeigt aus dem Web-Ordner hinaus.
    // Fehlendes bleibt unberührt (404 bzw. index.html), unlesbarer Pfad gilt als ausserhalb.
    val ausserhalb: (File) -> Boolean = { datei ->
        datei.exists() && runCatching { !datei.toPath().toRealPath().startsWith(wurzel) }.getOrDefault(true)
    }
    staticFiles("/assets", dir.resolve("assets"), index = null) {
        exclude(ausserhalb)
        modify { _, call -> call.response.header(HttpHeaders.CacheControl, "public, max-age=31536000, immutable") }
    }
    staticFiles("/pdfjs", dir.resolve("pdfjs"), index = null) {
        exclude(ausserhalb)
        modify { _, call -> call.response.header(HttpHeaders.CacheControl, "max-age=86400") }
    }
    staticFiles("/", dir) {
        default("index.html")
        exclude(ausserhalb)
        modify { _, call -> call.response.header(HttpHeaders.CacheControl, "no-cache") }
    }
}
