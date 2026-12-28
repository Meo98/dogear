package app.liber.server.verwaltung

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** 404, wenn Liber für einen Treffer kein Cover zeigen kann oder will. */
internal const val KEINE_VORSCHAU = "Keine Vorschau"

/** Grösste Vorschau, gezählt beim Lesen (Ruling 7). */
internal const val MAX_VORSCHAU_BYTES = 5L * 1024 * 1024

/** Höchstens so viele Weiterleitungen folgt die Vorschau (jede neu geprüft). */
private const val MAX_WEITERLEITUNGEN = 3

/** Gesamtzeit je Abruf (Ruling 7). */
private const val VORSCHAU_ZEITLIMIT_MS = 10_000L

/** Hosts der ABS-Anbieter, exakt (Ruling 7). */
private val VORSCHAU_HOSTS = setOf(
    "books.google.com",
    "books.googleusercontent.com",
    "covers.openlibrary.org",
    "archive.org",
    "m.media-amazon.com",
)

/** Erlaubte Endungen für Teilbereiche (`ia800100.us.archive.org`, `is1-ssl.mzstatic.com`); nie der Bereich selbst. */
private val VORSCHAU_ENDUNGEN = listOf(".us.archive.org", ".mzstatic.com")

/** Hostname aus Buchstaben, Ziffern und Bindestrichen, mindestens zwei Teile, letzter Teil mit Buchstaben. */
private val HOSTNAME = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z][a-z0-9-]*$")

private val WEITERLEITUNG = setOf(301, 302, 303, 307, 308)

/**
 * Ob Liber [url] für eine Cover-Vorschau abrufen darf (Ruling 7): nur `https` auf Port 443, kein Userinfo,
 * keine IP-Literale, Host exakt in der Liste oder ein Teilbereich mit erlaubter Endung. Geprüft mit
 * `java.net.URI` UND Ktors `Url`; beide müssen denselben Host sehen, damit kein Parser-Unterschied durchrutscht.
 */
internal fun vorschauErlaubt(url: String): Boolean {
    val uri = try {
        URI(url)
    } catch (_: Exception) {
        return false
    }
    if (uri.isOpaque || !uri.scheme.equals("https", ignoreCase = true)) return false
    if (uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)) return false
    val host = uri.host?.lowercase() ?: return false
    if (!HOSTNAME.matches(host)) return false
    if (host !in VORSCHAU_HOSTS && VORSCHAU_ENDUNGEN.none { host.endsWith(it) && host.length > it.length }) return false
    // Zweiter Parser: so ruft der Client die URL wirklich ab.
    val ktor = try {
        Url(url)
    } catch (_: Exception) {
        return false
    }
    return ktor.protocol == URLProtocol.HTTPS && ktor.port == 443 && ktor.user == null && ktor.host.lowercase() == host
}

/**
 * Adressen, die Liber nie abruft: Loopback, privat, link-local, Multicast, unspezifiziert, CGNAT/Tailnet
 * (100.64.0.0/10), ULA (fc00::/7) und IPv6-Formen mit eingebetteter IPv4 (6to4, NAT64, IPv4-kompatibel).
 */
internal fun nichtOeffentlich(a: InetAddress): Boolean {
    if (a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) {
        return true
    }
    val b = a.address.map { it.toInt() and 0xFF }
    return when (a) {
        is Inet4Address ->
            b[0] == 0 || b[0] >= 240 || (b[0] == 100 && b[1] in 64..127) || (b[0] == 198 && b[1] in 18..19)
        is Inet6Address ->
            (b[0] and 0xFE) == 0xFC ||
                (b[0] == 0x20 && b[1] == 0x02) ||
                (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B) ||
                b.subList(0, 12).all { it == 0 }
        else -> true
    }
}

/**
 * Holt Cover-Vorschauen der Treffer von den Anbieter-Hosts (Ruling 7). Folgt Weiterleitungen nur von Hand
 * (der Client darf das nicht selbst, siehe [httpClient]), prüft jedes Ziel mit [vorschauErlaubt] und die
 * aufgelösten Adressen mit [nichtOeffentlich]. Nur JPEG, PNG oder WebP nach Magic Bytes, mit Bildtyp im
 * Header (kein SVG), höchstens [MAX_VORSCHAU_BYTES].
 *
 * [aufloesen] ist die DNS-Auflösung (in Tests ersetzt). Der HTTP-Client löst danach selbst noch einmal auf;
 * gegen DNS-Rebinding schützt darum vor allem die feste Host-Liste, die Prüfung hier fängt den Rest.
 */
class CoverVorschau(
    private val http: HttpClient,
    private val aufloesen: suspend (String) -> List<InetAddress> = { host ->
        withContext(Dispatchers.IO) { InetAddress.getAllByName(host).toList() }
    },
) {
    /** Ausgang eines einzelnen Abrufs. */
    private sealed interface Schritt {
        data class Bild(val typ: ContentType, val bytes: ByteArray) : Schritt
        data class Weiter(val ziel: String) : Schritt
        data object Nichts : Schritt
    }

    /**
     * Ruft [url] ab und gibt [block] mit Typ (aus den Magic Bytes) und Bytes weiter; null, wenn etwas nicht
     * passt (Host, Adresse, Weiterleitung, Typ, Grösse, Fehler). Fehler in [block] gehen an den Aufrufer.
     */
    suspend fun <T> holen(url: String, block: suspend (ContentType, ByteArray) -> T): T? {
        var ziel = url
        for (versuch in 0..MAX_WEITERLEITUNGEN) {
            when (val s = abrufen(ziel)) {
                is Schritt.Bild -> return block(s.typ, s.bytes)
                is Schritt.Weiter -> ziel = s.ziel
                Schritt.Nichts -> return null
            }
        }
        // Die vierte Weiterleitung: ihr Ziel wird nicht mehr abgerufen.
        return null
    }

    private suspend fun abrufen(url: String): Schritt {
        if (!vorschauErlaubt(url)) return Schritt.Nichts
        return try {
            val adressen = aufloesen(URI(url).host)
            if (adressen.isEmpty() || adressen.any(::nichtOeffentlich)) return Schritt.Nichts
            http.prepareGet(url) { header(HttpHeaders.Accept, "image/jpeg, image/png, image/webp") }
                .execute { antwort -> auswerten(url, antwort) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Schritt.Nichts
        }
    }

    private suspend fun auswerten(url: String, antwort: HttpResponse): Schritt {
        val status = antwort.status.value
        if (status in WEITERLEITUNG) {
            val ort = antwort.headers[HttpHeaders.Location]?.takeIf { it.isNotBlank() } ?: return Schritt.Nichts
            // Relative Ziele gegen die aktuelle URL; geprüft wird das Ergebnis im nächsten Schritt.
            return Schritt.Weiter(URI(url).resolve(ort).toString())
        }
        if (status != 200) return Schritt.Nichts
        val gemeldet = antwort.headers[HttpHeaders.ContentType]
            ?.let { runCatching { ContentType.parse(it.lowercase()).withoutParameters() }.getOrNull() }
            ?: return Schritt.Nichts
        if (gemeldet.contentType != "image" || gemeldet.contentSubtype == "svg+xml") return Schritt.Nichts
        val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (laenge != null && laenge > MAX_VORSCHAU_BYTES) return Schritt.Nichts
        val bytes = hoechstens(antwort) ?: return Schritt.Nichts
        val endung = coverEndung(bytes) ?: return Schritt.Nichts
        return Schritt.Bild(ContentType.parse(bildTyp(endung)), bytes)
    }

    /** Liest den Body, solange er höchstens [MAX_VORSCHAU_BYTES] hat; sonst null beim ersten Byte darüber. */
    private suspend fun hoechstens(antwort: HttpResponse): ByteArray? {
        val kanal = antwort.bodyAsChannel()
        val aus = ByteArrayOutputStream()
        val puffer = ByteArray(64 * 1024)
        var gelesen = 0L
        while (true) {
            val n = kanal.readAvailable(puffer, 0, puffer.size)
            if (n == -1) break
            gelesen += n
            if (gelesen > MAX_VORSCHAU_BYTES) return null
            aus.write(puffer, 0, n)
        }
        return aus.toByteArray()
    }

    companion object {
        /**
         * Eigener Client der Vorschau: folgt nie selbst Weiterleitungen (sonst liefe ein Ziel an [vorschauErlaubt]
         * vorbei), 10 s Gesamtzeit. [engine] nur für Tests.
         */
        fun httpClient(engine: HttpClientEngine? = null): HttpClient {
            val konfig: HttpClientConfig<*>.() -> Unit = {
                followRedirects = false
                expectSuccess = false
                install(HttpTimeout) {
                    requestTimeoutMillis = VORSCHAU_ZEITLIMIT_MS
                    connectTimeoutMillis = 5_000
                }
            }
            return if (engine == null) HttpClient(CIO, konfig) else HttpClient(engine, konfig)
        }
    }
}
