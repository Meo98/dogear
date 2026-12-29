package app.liber.server.lesen

import app.liber.shared.BuchFormat
import app.liber.shared.Fehler
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.CDataNode
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.nodes.XmlDeclaration
import org.jsoup.parser.Parser
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Meldung, wenn `readium` fehlt (503) oder nicht antwortet (502). */
const val EPUB_WEG = "EPUB im Web gerade nicht verfügbar"

/** Höchstens so lange wartet der Proxy auf Daten von `readium` (Verbindung offen, aber still). */
const val PUB_ZEITLIMIT_MS = 30_000L

/** Meldung für Skripte aus einem Buch (Endung oder JavaScript-MIME). */
const val SKRIPT_GESPERRT = "Skripte in Büchern sind gesperrt"

/**
 * Zweite CSP auf jeder Antwort unter `/api/buch/{id}/pub/` (zusätzlich zur allgemeinen [app.liber.server.web.CSP];
 * der Browser erzwingt beide). Readium holt die Ressourcen per `fetch` und baut daraus blob:-Dokumente, die die
 * CSP der Leser-Seite erben – diese hier wirkt darum nur, wenn jemand eine Buchdatei direkt im Browser öffnet:
 * dann läuft sie ohne Skripte in einem eigenen, undurchsichtigen Ursprung (`sandbox`).
 */
const val PUB_CSP = "sandbox; script-src 'none'; object-src 'none'"

/** Ein Segment unter `/pub/` ist leer, `.`, `..` oder enthält nach dem Dekodieren `/`, `\` oder Steuerzeichen. */
class UngueltigerPubPfad : Exception("Ungültiger Pfad")

/**
 * Reicht Readium-Web-Publikationen von `readium serve` an den Browser durch (`/api/buch/{id}/pub/…`).
 *
 * Schutz, weil EPUB-Inhalte mit der Sitzung des Browsers auf dem eigenen Ursprung laufen (Readium-iframes
 * haben `allow-same-origin allow-scripts`, die Sandbox schützt also nicht):
 * - Nichts ist als Skript ladbar: `.js`/`.mjs` und JavaScript-MIME geben 404, alles andere bekommt eine feste
 *   MIME aus einer Liste (Markup, CSS, Bilder, Schriften, JSON) – Unbekanntes gibt 404. Mit `nosniff` (überall
 *   gesetzt) führt der Browser so nichts davon als Skript aus.
 * - XHTML/HTML/SVG werden mit einem echten Parser entschärft ([entschaerfen]): `<script>`, eingebettete
 *   Frames/Objekte, `on…`-Attribute, `javascript:`-URLs, DOCTYPE/Entities und `xml-stylesheet` (XSLT) fallen weg.
 * - Cache: `private, no-cache` mit ETag/Last-Modified (aus Buchdatei, Pfad und `readium`-Fassung), 304 ohne
 *   `readium`; nur `If-None-Match: *` fragt erst `readium`, ob es die Ressource gibt.
 * - Manifeste und andere JSON-Antworten verlieren alle internen URLs von `readium` und den `self`-Link.
 * - [PUB_CSP] als zweite CSP.
 *
 * [basis] liefert `http://127.0.0.1:<port>/webpub` (siehe [ReadiumDienst.basis]) oder null.
 */
class PubProxy(
    private val basis: suspend () -> String?,
    private val http: HttpClient = httpClient(),
    /** Kennung des `readium`-Programms (z. B. `readium --version`); geht ins ETag, ein Update macht neue ETags. */
    private val readiumFassung: String = "",
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    constructor(readium: ReadiumDienst) : this({ readium.basis() }, readiumFassung = readium.fassung())

    /** (Schlüssel des Aufrufers, Buch-ID) → (Publikation oder null = kein EPUB, gültig bis). */
    private val zuordnung = ConcurrentHashMap<Pair<String, String>, Pair<Publikation?, Long>>()

    /** Wächst bei jedem [vergessen]; eine Zuordnung, die davor zu rechnen begann, wird nicht gemerkt. */
    private val stand = AtomicLong()

    /** Eine EPUB-Datei für `readium serve`: [pfad] ist das Pfadsegment ([pubPfad]), [geaendert]/[groesse] der Buchdatei. */
    data class Publikation(val pfad: String, val geaendert: Long, val groesse: Long)

    /**
     * Die Publikation des Buchs, 5 min je (Schlüssel, ID) gemerkt; null, wenn es kein EPUB ist. [token] ist
     * `Aufrufer.schluessel` (Bearer oder `v:<hash>` einer Web-Sitzung). [datei] liefert den realen Pfad unter
     * `medienDir` (siehe [app.liber.server.abs.buchPfad]).
     */
    suspend fun pubPfad(token: String, id: String, medienDir: Path, datei: suspend () -> Path): Publikation? {
        val schluessel = token to id
        val jetzt = uhr()
        zuordnung[schluessel]?.let { (pfad, bis) -> if (bis > jetzt) return pfad }
        val vorher = stand.get()
        val real = datei()
        val endung = real.fileName.toString().substringAfterLast('.', "")
        val pfad = if (BuchFormat.ausEndung(endung) == BuchFormat.EPUB) {
            withContext(Dispatchers.IO) {
                Publikation(pubPfad(medienDir, real), Files.getLastModifiedTime(real).toMillis(), Files.size(real))
            }
        } else {
            null
        }
        if (zuordnung.size >= MAX_EINTRAEGE) {
            zuordnung.entries.removeIf { it.value.second <= jetzt }
            if (zuordnung.size >= MAX_EINTRAEGE) zuordnung.clear()
        }
        zuordnung[schluessel] = pfad to (jetzt + DAUER_MS)
        // Kam während der Rechnung ein Widerruf, könnte der Aufrufer schon ungültig sein: dann nicht merken.
        if (stand.get() != vorher) zuordnung.remove(schluessel)
        return pfad
    }

    /**
     * Vergisst sofort alle Zuordnungen, deren Schlüssel [passt] (E24: ein widerrufener Token liest nicht aus dem
     * Speicher weiter). Main hängt das an `EigeneKonten.beimWiderruf`.
     */
    fun vergessen(passt: (token: String) -> Boolean) {
        stand.incrementAndGet()
        zuordnung.keys.removeIf { passt(it.first) }
    }

    /** Nur für Tests: die Schlüssel, für die gerade Zuordnungen gemerkt sind. */
    internal fun schluesselImSpeicher(): Set<String> = zuordnung.keys.mapTo(HashSet()) { it.first }

    /** Holt `<basis>/<pubPfad>/<segmente>` und antwortet geprüft (siehe Klassenbeschreibung). */
    suspend fun ausliefern(call: ApplicationCall, pub: Publikation, segmente: List<String>) {
        if (skriptEndung(segmente.last())) return call.respond(HttpStatusCode.NotFound, Fehler(SKRIPT_GESPERRT))
        // Ressourcen ändern sich nur mit der Buchdatei (oder mit dieser Liber-Fassung): dann ein neues ETag.
        val etag = etag(pub, segmente)
        val bekannt = call.request.header(HttpHeaders.IfNoneMatch)?.split(',')?.map { it.trim() }.orEmpty()
        if (etag in bekannt) {
            cacheHeader(call, etag, pub)
            return call.respond(HttpStatusCode.NotModified)
        }
        // `*` passt nur auf eine vorhandene Ressource: erst readium fragen (fehlt sie, bleibt es 404).
        val stern = "*" in bekannt
        val wurzel = basis() ?: return call.respond(HttpStatusCode.ServiceUnavailable, Fehler(EPUB_WEG))
        val prefix = "$wurzel/${pub.pfad}/"
        val url = prefix + segmente.joinToString("/") { it.encodeURLPathPart() }
        // Markup und JSON werden umgeschrieben, darum nur ganz: Teilstücke liessen sich nicht sicher prüfen.
        val range = call.request.header(HttpHeaders.Range)?.takeUnless { umgeschriebeneEndung(segmente.last()) }
        try {
            http.prepareGet(url) {
                if (range != null) header(HttpHeaders.Range, range)
            }.execute { antwort -> antworten(call, antwort, prefix, wurzel, stern) { cacheHeader(call, etag, pub) } }
        } catch (e: IOException) {
            if (call.response.isCommitted) throw e
            log.warn("Readium nicht erreichbar: {}", e.toString())
            call.respond(HttpStatusCode.BadGateway, Fehler(EPUB_WEG))
        }
    }

    /**
     * Antwortet auf [antwort]; [cache] setzt die Cache-Header, nur für Erfolgsantworten. [stern] = `If-None-Match: *`:
     * eine vorhandene, erlaubte Ressource gibt dann 304.
     */
    private suspend fun antworten(
        call: ApplicationCall,
        antwort: HttpResponse,
        prefix: String,
        wurzel: String,
        stern: Boolean,
        cache: () -> Unit,
    ) {
        val status = antwort.status
        when {
            status == HttpStatusCode.NotFound -> return call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
            status == HttpStatusCode.RequestedRangeNotSatisfiable -> {
                antwort.headers[HttpHeaders.ContentRange]?.let { call.response.header(HttpHeaders.ContentRange, it) }
                return call.respond(HttpStatusCode.RequestedRangeNotSatisfiable, Fehler("Bereich ungültig"))
            }
            status != HttpStatusCode.OK && status != HttpStatusCode.PartialContent -> {
                log.warn("Readium antwortete {}", status.value)
                return call.respond(HttpStatusCode.BadGateway, Fehler(EPUB_WEG))
            }
        }
        val roh = antwort.headers[HttpHeaders.ContentType]
        val basisTyp = roh?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (basisTyp in SKRIPT_TYPEN) return call.respond(HttpStatusCode.NotFound, Fehler(SKRIPT_GESPERRT))
        val art = ERLAUBT[basisTyp] ?: run {
            log.info("Buch-Ressource mit nicht erlaubtem Typ «{}» abgelehnt", basisTyp.take(80))
            return call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
        }
        if (stern) {
            cache()
            return call.respond(HttpStatusCode.NotModified)
        }
        val typ = ContentType.parse(basisTyp)
        if (art == Art.DATEI) {
            cache()
            for (name in listOf(HttpHeaders.ContentRange, HttpHeaders.AcceptRanges)) {
                antwort.headers[name]?.let { call.response.header(name, it) }
            }
            val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            return call.respondBytesWriter(contentType = typ, status = status, contentLength = laenge) {
                antwort.bodyAsChannel().copyTo(this)
            }
        }
        // Markup und JSON nur ganz und begrenzt gross.
        if (status != HttpStatusCode.OK) return call.respond(HttpStatusCode.BadGateway, Fehler(EPUB_WEG))
        val max = if (art == Art.JSON) MAX_JSON else MAX_MARKUP
        val bytes = lesenBis(antwort.bodyAsChannel(), max)
            ?: return call.respond(HttpStatusCode.BadGateway, Fehler("Datei im Buch zu gross"))
        when (art) {
            Art.JSON -> {
                val text = jsonUmschreiben(bytes.toString(Charsets.UTF_8), prefix, ursprung(wurzel))
                    ?: return call.respond(HttpStatusCode.BadGateway, Fehler(EPUB_WEG))
                cache()
                call.respondBytes(text.toByteArray(Charsets.UTF_8), typ)
            }
            Art.MARKUP -> {
                val sauber = entschaerfen(bytes, xml = basisTyp != "text/html")
                    ?: return call.respond(HttpStatusCode.NotFound, Fehler("Datei im Buch lässt sich im Web nicht anzeigen"))
                cache()
                call.respondBytes(sauber, typ.withParameter("charset", "utf-8"))
            }
            Art.DATEI -> error("oben behandelt")
        }
    }

    internal enum class Art { MARKUP, JSON, DATEI }

    /** Immer nachfragen (`no-cache`), aber mit ETag/Last-Modified, damit die Antwort meist 304 ist. */
    private fun cacheHeader(call: ApplicationCall, etag: String, pub: Publikation) {
        call.response.header(HttpHeaders.CacheControl, "private, no-cache")
        call.response.header(HttpHeaders.ETag, etag)
        call.response.header(HttpHeaders.LastModified, HTTP_DATUM.format(Instant.ofEpochMilli(pub.geaendert)))
    }

    private fun etag(pub: Publikation, segmente: List<String>): String {
        val roh = listOf(FASSUNG, readiumFassung, pub.pfad, pub.geaendert, pub.groesse, segmente.joinToString("/")).joinToString("\u0000")
        val hash = MessageDigest.getInstance("SHA-256").digest(roh.toByteArray(Charsets.UTF_8))
        return "\"" + hash.take(12).joinToString("") { "%02x".format(it) } + "\""
    }

    companion object {
        private val log = LoggerFactory.getLogger(PubProxy::class.java)
        private const val DAUER_MS = 5 * 60_000L
        private const val MAX_EINTRAEGE = 500
        private const val MAX_JSON = 5L * 1024 * 1024
        private const val MAX_MARKUP = 16L * 1024 * 1024

        /**
         * Fassung der Umschreibung; erhöhen, wenn sich Entschärfen oder JSON-Umschreiben ändern (neue ETags).
         * Die Fassung von `readium` selbst kommt über [readiumFassung] dazu.
         */
        private const val FASSUNG = "2"
        private val HTTP_DATUM: DateTimeFormatter = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC)

        /**
         * Eigener Client: keine Weiterleitungen, kurze Verbindungsfrist und [zeitlimitMs] ohne Daten von `readium`
         * (Socket-Zeitlimit; kein Gesamt-Zeitlimit, damit grosse Bilder zu langsamen Geräten durchgehen).
         */
        fun httpClient(zeitlimitMs: Long = PUB_ZEITLIMIT_MS): HttpClient = HttpClient(CIO) {
            followRedirects = false
            install(HttpTimeout) {
                socketTimeoutMillis = zeitlimitMs
                connectTimeoutMillis = 5_000
            }
            engine {
                requestTimeout = 0
                endpoint.connectTimeout = 5_000
            }
        }

        /** JavaScript-MIME (RFC 9239 und Altlasten); `module` laut Plan. */
        internal val SKRIPT_TYPEN = setOf(
            "application/javascript", "text/javascript", "application/ecmascript", "text/ecmascript",
            "application/x-javascript", "text/x-javascript", "application/x-ecmascript", "module",
        )

        /** Erlaubte MIME-Typen (klein, ohne Parameter) und wie sie behandelt werden; alles andere ist 404. */
        internal val ERLAUBT: Map<String, Art> = buildMap {
            for (t in listOf("application/xhtml+xml", "text/html", "image/svg+xml")) put(t, Art.MARKUP)
            for (t in listOf(
                "application/webpub+json", "application/vnd.readium.position-list+json",
                "application/guided-navigation+json", "application/json",
            )) put(t, Art.JSON)
            for (t in listOf(
                "text/css",
                "image/jpeg", "image/png", "image/gif", "image/webp", "image/avif", "image/bmp",
                "font/otf", "font/ttf", "font/woff", "font/woff2", "font/sfnt", "font/collection",
                "application/font-woff", "application/font-sfnt", "application/vnd.ms-opentype",
                "application/x-font-ttf", "application/x-font-otf", "application/x-font-truetype",
                "application/x-font-opentype",
            )) put(t, Art.DATEI)
        }

        private fun skriptEndung(segment: String): Boolean =
            segment.lowercase().let { it.endsWith(".js") || it.endsWith(".mjs") }

        private fun umgeschriebeneEndung(segment: String): Boolean =
            segment.substringAfterLast('.', "").lowercase() in setOf("xhtml", "html", "htm", "xml", "svg", "json")

        /** `http://127.0.0.1:<port>` aus der Basis-URL. */
        private fun ursprung(wurzel: String): String = URI(wurzel).let { "${it.scheme}://${it.rawAuthority}" }
    }
}

/**
 * Zerlegt den rohen Anfragepfad hinter `/api/buch/<id>/pub/` in dekodierte Segmente. Wirft
 * [UngueltigerPubPfad] für leere Segmente, `.`, `..` und Segmente, die nach dem Dekodieren `/`, `\` oder
 * Steuerzeichen enthalten (so kommt nichts aus der Publikation hinaus, auch nicht über `%2e%2e` oder `%2f`).
 */
internal fun pubSegmente(rohPfad: String, id: String): List<String> {
    val praefix = "/api/buch/$id/pub/"
    if (!rohPfad.startsWith(praefix)) throw UngueltigerPubPfad()
    val segmente = rohPfad.removePrefix(praefix).split('/').map { roh ->
        val klar = runCatching { roh.decodeURLPart() }.getOrNull() ?: throw UngueltigerPubPfad()
        if (klar.isEmpty() || klar == "." || klar == ".." || klar.any { it == '/' || it == '\\' || it.isISOControl() }) {
            throw UngueltigerPubPfad()
        }
        klar
    }
    return segmente
}

/** Elemente, die samt Inhalt wegfallen (lokaler Name, ohne Präfix, klein). */
private val ENTFERNTE_ELEMENTE = setOf(
    "script", "iframe", "frame", "frameset", "object", "embed", "applet", "portal", "fencedframe", "base",
)

/** Attribute, die wegfallen (lokaler Name, klein); dazu alle `on…`. */
private val ENTFERNTE_ATTRIBUTE = setOf("srcdoc", "formaction", "http-equiv")

/** Erlaubte `data:`-URLs (Rasterbilder); alle anderen `data:` sowie `javascript:`/`vbscript:` fallen weg. */
private val ERLAUBTE_DATA = Regex("^data:image/(png|jpeg|jpg|gif|webp|avif);", RegexOption.IGNORE_CASE)

/**
 * Zusätzlich im HTML-Modus samt Inhalt entfernt: Fremdinhalt (`math`, `svg`), in dem jsoup und Browser `<style>`
 * verschieden lesen (mXSS), und Elemente, deren Inhalt je nach Skript-Schalter Markup oder Rohtext ist.
 */
private val ENTFERNTE_ELEMENTE_HTML = setOf("math", "svg", "noscript", "noembed", "noframes", "xmp", "plaintext")

/** SMIL-Animationen, die auf `href`/`xlink:href` zielen, fallen weg (lokale Namen, klein). */
private val SMIL = setOf("animate", "set", "animatemotion", "animatetransform")

/** So oft wird höchstens entschärft, bis die Ausgabe sich nicht mehr ändert. */
private const val MAX_DURCHGAENGE = 3

/**
 * Entschärft XHTML/SVG ([xml] = true, XML-Parser: Gross-/Kleinschreibung und Namensräume bleiben) bzw. HTML mit
 * jsoup und serialisiert neu, immer als UTF-8:
 * - Elemente aus [ENTFERNTE_ELEMENTE] fallen samt Inhalt weg, unabhängig von Präfix und Namensraum (auch
 *   `<svg:script>`, `<é:script>`), ebenso `<meta http-equiv>` und SMIL-Animationen auf `href`. Im HTML-Modus
 *   zusätzlich [ENTFERNTE_ELEMENTE_HTML].
 * - Attribute `on…`, `srcdoc`, `formaction` fallen weg (nach lokalem Namen); ebenso jedes Attribut, dessen Wert
 *   (Entities schon aufgelöst, Leer- und Steuerzeichen entfernt) mit `javascript:`, `vbscript:` oder einem
 *   `data:` ausser Rasterbildern beginnt.
 * - Kommentare, DOCTYPE (samt internen Entity-Deklarationen) und Verarbeitungshinweise ausser `<?xml …?>` (also
 *   auch `xml-stylesheet`/XSLT) fallen weg; CDATA wird zu escaptem Text. So ist eine XHTML-Ausgabe auch dann
 *   harmlos, wenn sie jemand als HTML liest. Benannte Entities löst jsoup schon beim Lesen auf.
 * - Das Ganze läuft, bis ein weiterer Durchgang nichts mehr ändert (höchstens [MAX_DURCHGAENGE]); sonst null.
 *
 * Die CSP bleibt der eigentliche Schutz; das hier ist die zweite Linie. null, wenn jsoup die Datei nicht liest.
 */
internal fun entschaerfen(bytes: ByteArray, xml: Boolean): ByteArray? =
    bisStabil(bytes) { einmalEntschaerfen(it, xml) }

/** Wendet [schritt] an, bis ein weiterer Schritt nichts mehr ändert; null nach [max] Wiederholungen oder bei null. */
internal fun bisStabil(bytes: ByteArray, max: Int = MAX_DURCHGAENGE, schritt: (ByteArray) -> ByteArray?): ByteArray? {
    var aktuell = schritt(bytes) ?: return null
    repeat(max) {
        val nochmals = schritt(aktuell) ?: return null
        if (nochmals.contentEquals(aktuell)) return aktuell
        aktuell = nochmals
    }
    return null
}

private fun einmalEntschaerfen(bytes: ByteArray, xml: Boolean): ByteArray? {
    val doc = try {
        Jsoup.parse(ByteArrayInputStream(bytes), null, "", if (xml) Parser.xmlParser() else Parser.htmlParser())
    } catch (e: Exception) {
        return null
    }
    fun lokal(name: String) = name.substringAfterLast(':').lowercase()
    doc.getAllElements().filter { el ->
        val n = lokal(el.tagName())
        n in ENTFERNTE_ELEMENTE ||
            (!xml && n in ENTFERNTE_ELEMENTE_HTML) ||
            (n == "meta" && el.attributes().any { lokal(it.key) == "http-equiv" }) ||
            (n in SMIL && el.attributes().any { lokal(it.key) == "attributename" && lokal(it.value.trim()) == "href" })
    }.forEach { if (it.parent() != null) it.remove() }
    for (el in doc.getAllElements()) {
        val weg = el.attributes().filter { a ->
            val n = lokal(a.key)
            val wert = a.value.filter { it > ' ' }.lowercase()
            n.startsWith("on") || n in ENTFERNTE_ATTRIBUTE ||
                wert.startsWith("javascript:") || wert.startsWith("vbscript:") ||
                (wert.startsWith("data:") && !ERLAUBTE_DATA.containsMatchIn(wert))
        }.map { it.key }
        weg.forEach { el.removeAttr(it) }
    }
    // Nur Elemente, Text und `<?xml …?>` bleiben; CDATA wird gewöhnlicher (beim Schreiben escapter) Text.
    val weg = mutableListOf<Node>()
    val cdata = mutableListOf<CDataNode>()
    doc.traverse { n, _ ->
        when {
            n is CDataNode -> cdata += n
            n is Element || n is TextNode || n is DataNode || (n is XmlDeclaration && n.name() == "xml") -> Unit
            else -> weg += n
        }
    }
    weg.forEach { it.remove() }
    cdata.forEach { it.replaceWith(TextNode(it.text())) }
    doc.outputSettings()
        .syntax(if (xml) Document.OutputSettings.Syntax.xml else Document.OutputSettings.Syntax.html)
        .prettyPrint(false)
        .escapeMode(Entities.EscapeMode.xhtml)
    // Setzt die Ausgabe auf UTF-8 und passt `<?xml encoding=…?>` bzw. `<meta charset>` an.
    doc.charset(Charsets.UTF_8)
    return doc.outerHtml().toByteArray(Charsets.UTF_8)
}

/**
 * Schreibt ein JSON von `readium` um: In allen Zeichenketten (Werte und Schlüssel) fällt [prefix]
 * (`<basis>/<pubPfad>/`) weg, damit Hrefs relativ werden, und jeder verbliebene interne [ursprung]
 * (`http://127.0.0.1:<port>`) ebenso. Link-Objekte mit `rel` `self` werden entfernt. null bei kaputtem JSON.
 */
internal fun jsonUmschreiben(text: String, prefix: String, ursprung: String): String? {
    val wurzel = try {
        Json.parseToJsonElement(text)
    } catch (e: Exception) {
        return null
    }
    fun str(s: String) = s.replace(prefix, "").replace(ursprung, "")
    fun selbst(e: JsonElement): Boolean {
        val rel = (e as? JsonObject)?.get("rel") ?: return false
        return when (rel) {
            is JsonPrimitive -> rel.contentOrNull == "self"
            is JsonArray -> rel.any { (it as? JsonPrimitive)?.contentOrNull == "self" }
            else -> false
        }
    }
    fun um(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.entries.associate { (k, v) -> str(k) to um(v) })
        is JsonArray -> JsonArray(e.filterNot(::selbst).map(::um))
        is JsonPrimitive -> if (e.isString) JsonPrimitive(str(e.content)) else e
    }
    return um(wurzel).toString()
}

/** Liest höchstens [max] Bytes; null, wenn mehr kommt. */
private suspend fun lesenBis(kanal: ByteReadChannel, max: Long): ByteArray? =
    kanal.readRemaining(max + 1).readByteArray().takeIf { it.size <= max }
