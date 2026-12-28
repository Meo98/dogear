package app.liber.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.copyTo

/**
 * CSP für durchgereichte Dateien: öffnet jemand eine davon direkt im Browser, läuft sie ohne Skripte in
 * einem eigenen, undurchsichtigen Ursprung. Bilder, Audio und PDF.js (lädt per fetch) stört das nicht.
 */
internal const val DATEI_CSP = "sandbox; script-src 'none'; object-src 'none'"

/**
 * Welche Inhaltstypen eine durchgereichte Antwort tragen darf. Wegen `script-src 'self'` darf vom eigenen
 * Ursprung nichts als Skript, HTML oder SVG kommen, was ABS bzw. Shelfmark als Typ angibt.
 */
internal enum class Durchreiche(val erlaubt: (ContentType) -> Boolean) {
    /** Rasterbilder (kein SVG). */
    BILD({ it.contentType == "image" && it.contentSubtype != "svg+xml" }),

    /** Buchformate; heruntergeladen (attachment), nur PDF bleibt inline. */
    BUCH({
        it.contentType == "application" &&
            (it.contentSubtype in setOf("epub+zip", "pdf", "octet-stream") || it.contentSubtype.startsWith("vnd.comicbook"))
    }),
    AUDIO({ it.contentType == "audio" }),
}

/**
 * Streamt den ABS-Body samt Status und Datei-Headern weiter, ohne ihn im Speicher zu halten. Der Typ kommt
 * nur durch, wenn [art] ihn erlaubt, sonst `application/octet-stream`.
 */
internal suspend fun ApplicationCall.durchreichen(antwort: HttpResponse, art: Durchreiche) {
    for (name in listOf(HttpHeaders.ContentRange, HttpHeaders.AcceptRanges)) {
        antwort.headers[name]?.let { response.header(name, it) }
    }
    val gemeldet = antwort.headers[HttpHeaders.ContentType]
        ?.let { runCatching { ContentType.parse(it.lowercase()).withoutParameters() }.getOrNull() }
    val typ = gemeldet?.takeIf(art.erlaubt) ?: ContentType.Application.OctetStream
    response.header("Content-Security-Policy", DATEI_CSP)
    if (art == Durchreiche.BUCH && !typ.match(ContentType.Application.Pdf)) {
        response.header(HttpHeaders.ContentDisposition, "attachment")
    }
    val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    respondBytesWriter(contentType = typ, status = antwort.status, contentLength = laenge) {
        antwort.bodyAsChannel().copyTo(this)
    }
}
