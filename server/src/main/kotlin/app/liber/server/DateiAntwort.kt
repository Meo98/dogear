package app.liber.server

import app.liber.server.backend.NichtGefunden
import app.liber.shared.Fehler
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption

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
    val typ = dateiHeader(gemeldet, art)
    val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    respondBytesWriter(contentType = typ, status = antwort.status, contentLength = laenge) {
        antwort.bodyAsChannel().copyTo(this)
    }
}

/**
 * Setzt CSP und (für Bücher ausser PDF) `attachment`; liefert den Typ, der tatsächlich gesendet wird:
 * [gemeldet], wenn [art] ihn erlaubt, sonst `application/octet-stream`.
 */
private fun ApplicationCall.dateiHeader(gemeldet: ContentType?, art: Durchreiche): ContentType {
    val typ = gemeldet?.takeIf(art.erlaubt) ?: ContentType.Application.OctetStream
    response.header("Content-Security-Policy", DATEI_CSP)
    if (art == Durchreiche.BUCH && !typ.match(ContentType.Application.Pdf)) {
        response.header(HttpHeaders.ContentDisposition, "attachment")
    }
    return typ
}

/** Ergebnis von [bereichAus]: ganze Datei, ein Teil (Grenzen einschliesslich) oder nicht erfüllbar (416). */
internal sealed interface Bereich {
    data object Ganz : Bereich
    data class Teil(val start: Long, val ende: Long) : Bereich
    data object Ungueltig : Bereich
}

private val BEREICH = Regex("""bytes=(\d*)-(\d*)""")

/** Ziffernfolge als Zahl; zu gross für Long heisst «unendlich» (Long.MAX_VALUE), kein Überlauf. */
private fun zahl(ziffern: String): Long = ziffern.toLongOrNull() ?: Long.MAX_VALUE

/**
 * Wertet einen `Range`-Header für eine Datei mit [laenge] Bytes aus. Nur ein einzelner Bereich der Einheit
 * `bytes`: `a-b` (Ende auf die Datei gekappt), `a-` und `-n` (die letzten n). Mehrere Bereiche, andere
 * Einheiten, kaputte Syntax, `a > b`, ein Start hinter dem Ende und `-0` sind [Bereich.Ungueltig].
 */
internal fun bereichAus(range: String?, laenge: Long): Bereich {
    if (range == null) return Bereich.Ganz
    val m = BEREICH.matchEntire(range.trim()) ?: return Bereich.Ungueltig
    val (von, bis) = m.destructured
    if (laenge <= 0) return Bereich.Ungueltig
    return when {
        von.isEmpty() && bis.isEmpty() -> Bereich.Ungueltig
        von.isEmpty() -> {
            val n = zahl(bis)
            if (n == 0L) Bereich.Ungueltig else Bereich.Teil(if (n >= laenge) 0 else laenge - n, laenge - 1)
        }
        else -> {
            val start = zahl(von)
            val ende = if (bis.isEmpty()) laenge - 1 else zahl(bis)
            if (start > ende || start >= laenge) Bereich.Ungueltig else Bereich.Teil(start, minOf(ende, laenge - 1))
        }
    }
}

private const val PUFFER = 64 * 1024

/**
 * Liefert die lokale Datei [pfad] mit eigener `Range`-Auswertung aus ([bereichAus]): 200 ganz, 206 mit
 * `Content-Range`, 416 mit `bytes *` und der Länge. Typ, CSP und `attachment` wie bei [durchreichen]; der Typ
 * kommt nur durch, wenn [art] ihn erlaubt. [pfad] muss schon geprüft sein (real, unter einer Wurzel);
 * geöffnet wird ohne Symlinks zu folgen. Fehlt die Datei: [NichtGefunden].
 */
internal suspend fun ApplicationCall.lokalAusliefern(pfad: Path, typ: ContentType, art: Durchreiche) {
    val kanal = withContext(Dispatchers.IO) {
        try {
            FileChannel.open(pfad, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        } catch (e: NoSuchFileException) {
            throw NichtGefunden("Datei fehlt")
        }
    }
    kanal.use {
        // Länge vom offenen Kanal: dieselbe Datei, die gleich gelesen wird.
        val laenge = withContext(Dispatchers.IO) { kanal.size() }
        val gesendet = dateiHeader(typ.withoutParameters(), art)
        response.header(HttpHeaders.AcceptRanges, "bytes")
        val (start, anzahl, status) = when (val b = bereichAus(request.header(HttpHeaders.Range), laenge)) {
            Bereich.Ganz -> Triple(0L, laenge, HttpStatusCode.OK)
            is Bereich.Teil -> {
                response.header(HttpHeaders.ContentRange, "bytes ${b.start}-${b.ende}/$laenge")
                Triple(b.start, b.ende - b.start + 1, HttpStatusCode.PartialContent)
            }
            Bereich.Ungueltig -> {
                response.header(HttpHeaders.ContentRange, "bytes */$laenge")
                return respond(HttpStatusCode.RequestedRangeNotSatisfiable, Fehler("Ungültiger Bereich"))
            }
        }
        respondBytesWriter(contentType = gesendet, status = status, contentLength = anzahl) {
            val puffer = ByteBuffer.allocate(PUFFER)
            var pos = start
            var rest = anzahl
            while (rest > 0) {
                puffer.clear()
                puffer.limit(minOf(PUFFER.toLong(), rest).toInt())
                val n = withContext(Dispatchers.IO) { kanal.read(puffer, pos) }
                // Datei wurde während der Auslieferung kürzer: abbrechen statt eine falsche Länge zu senden.
                if (n < 0) throw EOFException("Datei kürzer als angekündigt")
                writeFully(puffer.array(), 0, n)
                pos += n
                rest -= n
            }
        }
    }
}
