package app.liber.server.verwaltung

import app.liber.server.abs.AbsItem
import app.liber.server.abs.AbsReihe
import app.liber.server.abs.zuKurz
import app.liber.server.anfrage.normalisiert
import app.liber.server.bibliothek.anzeigeTitel
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import app.liber.shared.TrefferFeld
import app.liber.shared.VerwaltungsEintrag
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Regeln der Verwaltungsübersicht (Plan Teil 7, Rulings 3–5). ABS 2.38.0 kennt selbst keine Doppelten.

/** Sortierschlüssel: Anzeigetitel ohne Gross-/Kleinschreibung und Satzzeichen. */
private fun AbsItem.titelSchluessel(): String = normalisiert(anzeigeTitel(media.metadata.title))

/** Einträge, deren Dateien ABS nicht findet oder die es für ungültig hält, nach Titel sortiert. */
internal fun fehlend(items: List<AbsItem>): List<AbsItem> =
    items.filter { it.isMissing || it.isInvalid }.sortedBy { it.titelSchluessel() }

/** Ab so vielen fehlenden Einträgen einer Bibliothek kann sie als nicht erreichbar gelten (Ruling V3b). */
private const val OFFLINE_MIN_FEHLEND = 5

/**
 * Wirkt die Bibliothek [bibliothekId] nicht erreichbar (Medienordner nicht eingehängt)? Ja, wenn darin
 * mindestens [OFFLINE_MIN_FEHLEND] Einträge fehlen (`isMissing`) und das mehr als 20 % ihrer Einträge sind.
 * Ungültige Einträge (`isInvalid`, etwa leere Ordner) zählen nicht: Sie sprechen nicht für einen
 * weggefallenen Ordner. Dann entfernt Liber keinen fehlenden Eintrag, sonst gingen bei einem kurz fehlenden
 * Laufwerk alle verloren.
 */
internal fun bibliothekWirktOffline(items: List<AbsItem>, bibliothekId: String): Boolean {
    val eintraege = items.filter { it.libraryId == bibliothekId }
    val fehlen = eintraege.count { it.isMissing }
    return fehlen >= OFFLINE_MIN_FEHLEND && fehlen * 5 > eintraege.size
}

/** ISBN nur aus Ziffern und X; null, wenn sie danach nicht 10 oder 13 Zeichen lang ist. */
private fun isbnSchluessel(isbn: String?): String? =
    isbn?.filter { it.isDigit() || it == 'X' || it == 'x' }?.uppercase()?.takeIf { it.length == 10 || it.length == 13 }

/**
 * Gruppen doppelter Einträge (ab 2), über Union-Find aus zwei Schlüsseln:
 * A = normalisierter Anzeigetitel (ab 2 Zeichen) | normalisierter Autor | Format,
 * B = ISBN | Format. Buch und Hörbuch oder EPUB und PDF sind darum nie doppelt; ohne Autor
 * trifft ein Eintrag über A nur andere ohne Autor. In der Gruppe nach `addedAt`, die Gruppen nach
 * dem Titel ihres ersten Eintrags.
 *
 * Die Bibliothek gehört bewusst nicht zum Schlüssel: Dasselbe Buch in zwei Buch-Bibliotheken ist doppelt
 * (Liber zeigt alle Buch-Bibliotheken als eine). Umlaute und «ß» werden nicht umgeschrieben («Proceß» ≠
 * «Process»): lieber ein Doppelter zu wenig als ein falsch entfernter.
 */
internal fun doppelteGruppen(items: List<AbsItem>): List<List<AbsItem>> {
    val eltern = IntArray(items.size) { it }
    fun wurzel(i: Int): Int {
        var x = i
        while (eltern[x] != x) {
            eltern[x] = eltern[eltern[x]]
            x = eltern[x]
        }
        return x
    }
    val ersterZuSchluessel = HashMap<String, Int>()
    items.forEachIndexed { i, item ->
        val format = item.zuKurz(null).format
        val titel = item.titelSchluessel()
        val schluessel = buildList {
            if (titel.length >= 2) add("t|$titel|${normalisiert(item.media.metadata.authorName.orEmpty())}|$format")
            isbnSchluessel(item.media.metadata.isbn)?.let { add("i|$it|$format") }
        }
        for (s in schluessel) {
            val j = ersterZuSchluessel.putIfAbsent(s, i) ?: continue
            eltern[wurzel(i)] = wurzel(j)
        }
    }
    return items.indices.groupBy { wurzel(it) }.values
        .filter { it.size >= 2 }
        .map { g -> g.map { items[it] }.sortedBy { it.addedAt } }
        .sortedBy { it.first().titelSchluessel() }
}

private val DATEI_ENDUNGEN = listOf(".epub", ".pdf", ".cbr", ".cbz", ".mp3", ".m4b", ".m4a")

/**
 * Sieht der rohe ABS-Titel wie ein Dateiname aus? Ja bei `_` ohne Leerzeichen, bei einer Buch-/Audio-Endung
 * oder ohne Leerzeichen mit mindestens zwei Trennern aus `_.-` («Kafka-Der-Process», nicht «Jean-Paul»).
 */
internal fun siehtWieDateinameAus(titel: String): Boolean {
    val t = titel.trim()
    val ohneLeerzeichen = !t.contains(' ')
    return (ohneLeerzeichen && t.contains('_')) ||
        DATEI_ENDUNGEN.any { t.endsWith(it, ignoreCase = true) } ||
        (ohneLeerzeichen && t.count { it in "_.-" } >= 2)
}

/** Einträge, deren roher Titel wie ein Dateiname aussieht ([siehtWieDateinameAus]), nach Titel sortiert. */
internal fun dateinamenTitel(items: List<AbsItem>): List<AbsItem> =
    items.filter { siehtWieDateinameAus(it.media.metadata.title) }.sortedBy { it.titelSchluessel() }

/** Ein Eintrag für die Verwaltungslisten; `pfad` ist der relative ABS-Pfad. */
internal fun AbsItem.zuEintrag(): VerwaltungsEintrag =
    VerwaltungsEintrag(buch = zuKurz(null), pfad = relPath, fehlt = isMissing, ungueltig = isInvalid)

// --- Metadaten bearbeiten (Ruling 10) ---

private val REIHEN_NUMMER = Regex("[0-9A-Za-z.,-]*")

/** Bidi-Steuerzeichen (ALM, LRM/RLM, LRE…RLO, LRI…PDI): sie drehen die Anzeige um («‮»-Trick). */
private fun Char.istBidiSteuerzeichen(): Boolean =
    this == '\u061C' || this == '\u200E' || this == '\u200F' || this in '\u202A'..'\u202E' || this in '\u2066'..'\u2069'

/** Steuerzeichen (C0, DEL, C1) und Bidi-Steuerzeichen; [erlaubt] nimmt einzelne davon aus. */
private fun String.hatSteuerzeichen(erlaubt: Set<Char> = emptySet()): Boolean =
    any { (it.isISOControl() || it.istBidiSteuerzeichen()) && it !in erlaubt }

/** Beschreibung: `\n` und `\t` erlaubt, `\r` nur als Teil von `\r\n` (Formular unter Windows). */
private fun String.beschreibungSteuerzeichenOk(): Boolean =
    !replace("\r\n", "\n").hatSteuerzeichen(erlaubt = setOf('\n', '\t'))

/**
 * Der Name des ersten ungültigen Felds (`titel`, `autoren`, `reihe`, `reihenNummer`, `beschreibung`) oder null.
 * Grenzen aus den Global Constraints von Teil 7; Längen nach `trim`.
 */
internal fun metadatenPruefen(m: MetadatenAendern): String? {
    val titel = m.titel.trim()
    if (titel.length !in 1..300 || titel.none { it.isLetterOrDigit() } || titel.hatSteuerzeichen()) return "titel"
    if (m.autoren.size > 10 || m.autoren.any { a -> a.trim().length !in 1..200 || a.hatSteuerzeichen() }) return "autoren"
    val reihe = m.reihe?.trim().orEmpty()
    if (reihe.length > 200 || reihe.hatSteuerzeichen()) return "reihe"
    val nummer = m.reihenNummer?.trim().orEmpty()
    if (nummer.length > 20 || !REIHEN_NUMMER.matches(nummer)) return "reihenNummer"
    val beschreibung = m.beschreibung.orEmpty()
    if (beschreibung.length > 20_000 || !beschreibung.beschreibungSteuerzeichenOk()) return "beschreibung"
    return null
}

/** Autoren eines Treffers: ABS fügt sie mit `", "` zusammen (`GoogleBooks`/`Audible.cleanResult`). */
internal fun AbsTreffer.autorenListe(): List<String> =
    author.orEmpty().split(", ").map { it.trim() }.filter { it.isNotEmpty() }

/**
 * Der Name des ersten ungültigen gewählten Felds eines Treffers oder null. Anbieterwerte kommen ungeprüft
 * von aussen; darum dieselben Grenzen wie [metadatenPruefen]. Felder, die der Treffer nicht hat, gehen
 * ohnehin nicht mit ([trefferPatch]) und gelten als gültig. Die Beschreibung zählt als Text ([htmlZuText]),
 * so wie Liber sie zeigt; ihr HTML säubert ABS.
 */
internal fun trefferPruefen(t: AbsTreffer, felder: Set<TrefferFeld>): String? {
    if (TrefferFeld.TITEL in felder) {
        val titel = t.title?.trim().orEmpty()
        if (titel.isNotEmpty() && (titel.length > 300 || titel.none { it.isLetterOrDigit() } || titel.hatSteuerzeichen())) return "titel"
    }
    if (TrefferFeld.AUTOREN in felder) {
        val autoren = t.autorenListe()
        if (autoren.size > 10 || autoren.any { it.length > 200 || it.hatSteuerzeichen() }) return "autoren"
    }
    if (TrefferFeld.REIHE in felder) {
        t.reiheVon()?.let { (name, nummer) ->
            if (name.length > 200 || name.hatSteuerzeichen()) return "reihe"
            val n = nummer.orEmpty()
            if (n.length > 20 || !REIHEN_NUMMER.matches(n)) return "reihenNummer"
        }
    }
    if (TrefferFeld.BESCHREIBUNG in felder) {
        val text = t.description?.let(::htmlZuText).orEmpty()
        if (text.length > 20_000 || !text.beschreibungSteuerzeichenOk()) return "beschreibung"
    }
    return null
}

/** Text aus dem Formular als HTML für ABS: `& < > "` maskiert, Zeilenumbrüche (`\r?\n`) als `<br>`. */
internal fun beschreibungAlsHtml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace(Regex("\r?\n"), "<br>")

/** So viele Zeichen ABS-HTML sieht [htmlZuText] höchstens an: Anbieterwerte haben kein Limit, die Regexe sollen klein bleiben. */
internal const val MAX_HTML_EINGABE = 200_000

private val SKRIPT_ODER_STIL = Regex("<(script|style)\\b[^>]*>.*?</\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val UMBRUCH_TAG = Regex("<br\\b[^>]*>|</(p|div|li)\\s*>", RegexOption.IGNORE_CASE)
private val TAG = Regex("<[^>]*>")
private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]+);")
private val VIELE_UMBRUECHE = Regex("\\n{3,}")
private val BENANNTE_ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00a0")

/** Eine HTML-Entity als Text; unbekannte und ungültige bleiben, wie sie sind. */
private fun entityText(m: MatchResult): String {
    val name = m.groupValues[1]
    val zahl = when {
        name.startsWith("#x") || name.startsWith("#X") -> name.drop(2).toIntOrNull(16)
        name.startsWith("#") -> name.drop(1).toIntOrNull()
        else -> return BENANNTE_ENTITIES[name] ?: m.value
    }
    return zahl?.takeIf { Character.isValidCodePoint(it) && it != 0 }?.let { String(Character.toChars(it)) } ?: m.value
}

/**
 * ABS-Beschreibung (HTML) als reiner Text für die Clients, nie HTML. `<br>`, `</p>`, `</div>` und `</li>`
 * werden zu Zeilenumbrüchen (höchstens zwei hintereinander), `<script>`/`<style>` fallen samt Inhalt weg,
 * alle anderen Tags ohne Ersatz. Erst danach werden Entities dekodiert (in einem Durchgang), damit
 * maskierte Spitzklammern Text bleiben. ABS' eigenes `descriptionPlain` taugt nicht: Es verwirft `<br>`
 * ohne Ersatz, ein «A\nB» aus [beschreibungAlsHtml] käme als «AB» zurück. Angesehen werden höchstens die
 * ersten [MAX_HTML_EINGABE] Zeichen.
 */
internal fun htmlZuText(html: String): String =
    html.take(MAX_HTML_EINGABE).replace("\r\n", "\n")
        .replace(SKRIPT_ODER_STIL, "")
        .replace(UMBRUCH_TAG, "\n")
        .replace(TAG, "")
        .replace(ENTITY, ::entityText)
        .replace(VIELE_UMBRUECHE, "\n\n")
        .trim()

/** Beschreibung so, wie Liber sie zeigt und vergleicht: Text aus dem ABS-HTML ([htmlZuText]). */
private fun AbsItem.beschreibungText(): String? = media.metadata.description?.let(::htmlZuText)

/** Bearbeitbarer Stand eines erweiterten Items (`?expanded=1`); `stand` ist ABS-`updatedAt`, `beschreibung` reiner Text. */
internal fun AbsItem.zuMetadatenStand(): MetadatenStand {
    val m = media.metadata
    val erste = m.series.firstOrNull()
    return MetadatenStand(
        buchId = id,
        titel = m.title,
        autoren = m.authors.map { it.name },
        reihe = erste?.name,
        reihenNummer = erste?.sequence,
        beschreibung = beschreibungText(),
        stand = updatedAt,
    )
}

/**
 * Der Body für `PATCH /api/items/{id}/media` (`{"metadata":{…}}`) mit nur den Feldern, die sich gegenüber
 * [alt] geändert haben; null, wenn sich nichts geändert hat. [neu] muss [metadatenPruefen] bestanden haben.
 *
 * - `authors` geht als `[{name}]`; ABS legt fehlende Autoren an (`updateAuthorsFromRequest`).
 * - `series` ersetzt in ABS alle Reihen (`updateSeriesFromRequest`). Darum ändert Liber nur die erste und
 *   schickt die übrigen unverändert mit. Ohne Reihe im Formular fällt nur die erste weg.
 * - Eine Beschreibung gleich der angezeigten ([beschreibungText]) geht nicht mit, damit das ABS-HTML bleibt.
 *   Eine geänderte geht als [beschreibungAlsHtml], eine geleerte als `null`.
 */
internal fun mediaPatch(alt: AbsItem, neu: MetadatenAendern): JsonObject? {
    val m = alt.media.metadata
    val metadaten = buildJsonObject {
        val titel = neu.titel.trim()
        if (titel != m.title.trim()) put("title", titel)

        val autoren = neu.autoren.map { it.trim() }
        if (autoren != m.authors.map { it.name }) {
            put("authors", buildJsonArray { autoren.forEach { a -> add(buildJsonObject { put("name", a) }) } })
        }

        val reihe = neu.reihe?.trim().orEmpty()
        val nummer = neu.reihenNummer?.trim()?.takeIf { it.isNotEmpty() }
        val reihen: List<AbsReihe>? = when {
            reihe.isEmpty() -> if (m.series.isNotEmpty()) m.series.drop(1) else null
            else -> mitErsterReihe(m.series, reihe, nummer)
        }
        if (reihen != null) put("series", reihenJson(reihen))

        // Verglichen wird, was Liber nach dem Speichern zeigen würde (Leerraum am Rand, \r\n, 3+ Umbrüche).
        val text = neu.beschreibung.orEmpty().replace("\r\n", "\n").trim()
        val bisher = alt.beschreibungText().orEmpty()
        when {
            htmlZuText(beschreibungAlsHtml(text)) == bisher -> Unit
            text.isBlank() -> if (bisher.isNotBlank()) put("description", JsonNull)
            else -> put("description", beschreibungAlsHtml(text))
        }
    }
    if (metadaten.isEmpty()) return null
    return buildJsonObject { put("metadata", metadaten) }
}

/**
 * Die Reihen eines Buchs mit [reihe]/[nummer] als erster; die übrigen bleiben unverändert dahinter
 * (`series` ersetzt in ABS alle Reihen). null, wenn die erste schon genau so ist. ABS vergleicht
 * Reihennamen ohne Gross-/Kleinschreibung: dieselbe Reihe geht darum nicht zweimal mit.
 */
private fun mitErsterReihe(bisher: List<AbsReihe>, reihe: String, nummer: String?): List<AbsReihe>? {
    val erste = bisher.firstOrNull()
    if (erste != null && erste.name == reihe && erste.sequence == nummer) return null
    return listOf(AbsReihe(reihe, nummer)) + bisher.drop(1).filterNot { it.name.equals(reihe, ignoreCase = true) }
}

/** `series` für den Media-PATCH: `[{name, sequence}]`, fehlende Nummer als `null`. */
private fun reihenJson(reihen: List<AbsReihe>) = buildJsonArray {
    reihen.forEach { r ->
        add(buildJsonObject {
            put("name", r.name)
            put("sequence", r.sequence?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }
}

/**
 * Der Body für `PATCH /api/items/{id}/media` allein aus dem gespeicherten Treffer [t] (Ruling 6/7), nur mit
 * den gewählten [felder]n; null, wenn keines davon etwas beiträgt. [t] muss [trefferPruefen] bestanden haben. Ein Feld, das der Treffer nicht hat,
 * bleibt in ABS unverändert (wird nie geleert).
 *
 * - `TITEL` → `title`; `AUTOREN` → `authors` aus `author.split(", ")` (so fügt ABS sie zusammen).
 * - `REIHE` → erste Reihe wie beim Bearbeiten ([mitErsterReihe]), übrige bleiben.
 * - `BESCHREIBUNG` → `description` unverändert; ABS säubert das HTML selbst (`htmlSanitizer`).
 * - `COVER` → Top-Level `url`: ABS lädt das Bild selbst mit seinem SSRF-Filter. Die Rechte dafür
 *   (`hochladen`, nicht `coverImBuchordner`) prüft die Route vorher.
 */
internal fun trefferPatch(alt: AbsItem, t: AbsTreffer, felder: Set<TrefferFeld>): JsonObject? {
    val metadaten = buildJsonObject {
        if (TrefferFeld.TITEL in felder) t.title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
        if (TrefferFeld.AUTOREN in felder) {
            val autoren = t.autorenListe()
            if (autoren.isNotEmpty()) {
                put("authors", buildJsonArray { autoren.forEach { a -> add(buildJsonObject { put("name", a) }) } })
            }
        }
        if (TrefferFeld.REIHE in felder) {
            t.reiheVon()?.let { (name, nummer) ->
                mitErsterReihe(alt.media.metadata.series, name, nummer)?.let { put("series", reihenJson(it)) }
            }
        }
        if (TrefferFeld.BESCHREIBUNG in felder) t.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
    }
    val url = t.cover?.takeIf { TrefferFeld.COVER in felder && it.isNotBlank() }
    if (metadaten.isEmpty() && url == null) return null
    return buildJsonObject {
        if (metadaten.isNotEmpty()) put("metadata", metadaten)
        url?.let { put("url", it) }
    }
}

/** Höchstgrösse eines hochgeladenen Covers (Ruling 8); ABS selbst hat kein Limit. */
const val MAX_COVER_BYTES = 10L * 1024 * 1024

private fun ByteArray.beginntMit(vararg werte: Int, ab: Int = 0): Boolean =
    size >= ab + werte.size && werte.indices.all { this[ab + it] == werte[it].toByte() }

/**
 * Bildtyp nach Magic Bytes (Ruling 8): `"jpg"` (`FF D8 FF`), `"png"` (`89 50 4E 47 0D 0A 1A 0A`),
 * `"webp"` (`RIFF….WEBP`), sonst null. Nur was ABS kennt (`globals.SupportedImageTypes`); Content-Type
 * und Dateiname des Clients zählen nie.
 */
internal fun bildEndung(kopf: ByteArray): String? = when {
    kopf.beginntMit(0xFF, 0xD8, 0xFF) -> "jpg"
    kopf.beginntMit(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "png"
    kopf.beginntMit(0x52, 0x49, 0x46, 0x46) && kopf.beginntMit(0x57, 0x45, 0x42, 0x50, ab = 8) -> "webp"
    else -> null
}

/** MIME-Typ zu einer Endung aus [bildEndung]. */
internal fun bildTyp(endung: String): String = when (endung) {
    "jpg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    else -> throw IllegalArgumentException("Unbekannte Bildendung: $endung")
}

/**
 * Markup, das in einem Bild nichts verloren hat. Ein Bild mit gültigem Kopf und solchem Inhalt ist ein
 * Polyglot (z. B. JPEG-Kopf mit HTML dahinter) und wird abgelehnt. XMP-Metadaten (`<?xpacket`, `<x:xmpmeta`,
 * `<rdf:`) treffen keines davon. Zufällig in komprimierten Daten: bei 6+ festen Bytes praktisch nie.
 */
private val VERDAECHTIGES_MARKUP = listOf("<html", "<body", "<head", "<script", "<svg", "<iframe", "<object", "<embed", "<!doctype")
    .map { it.toByteArray(Charsets.US_ASCII) }

private fun ByteArray.enthaeltOhneGrossKlein(muster: ByteArray): Boolean {
    val erstes = muster[0]
    outer@ for (i in 0..size - muster.size) {
        if (this[i] != erstes) continue
        for (j in 1 until muster.size) {
            val b = this[i + j].toInt()
            // Nur ASCII-Buchstaben falten; Muster ist klein geschrieben.
            val klein = if (b in 'A'.code..'Z'.code) b + 32 else b
            if (klein != muster[j].toInt()) continue@outer
        }
        return true
    }
    return false
}

/** Endung des Covers [bytes], wenn es ein JPEG/PNG/WebP ohne eingebettetes HTML/SVG/Skript ist; sonst null. */
internal fun coverEndung(bytes: ByteArray): String? =
    bildEndung(bytes)?.takeIf { VERDAECHTIGES_MARKUP.none { bytes.enthaeltOhneGrossKlein(it) } }
