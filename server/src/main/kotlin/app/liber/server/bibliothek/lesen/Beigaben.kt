package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.scan.GefundeneDatei
import app.liber.server.verwaltung.MAX_HTML_EINGABE
import app.liber.server.verwaltung.htmlZuText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.lesen.Beigaben")

// --- Grenzen für Beigabe-Dateien (nicht vertrauenswürdig) ---

/** Höchstgrösse einer OPF-, NFO- oder `metadata.json`-Beigabe; grössere werden übergangen. */
internal const val MAX_BEIGABE_BYTES = 1024 * 1024

/** Höchstgrösse von `desc.txt`. */
internal const val MAX_DESC_BYTES = 256 * 1024

/** Höchstgrösse von `reader.txt` (nur die erste Zeile zählt). */
internal const val MAX_READER_BYTES = 16 * 1024

// --- Feldgrenzen (E8) ---
internal const val MAX_TITEL = 500
internal const val MAX_NAME = 200
internal const val MAX_NAMEN = 20
internal const val MAX_REIHEN = 10
internal const val MAX_FOLGE = 20
internal const val MAX_BESCHREIBUNG = 20_000
internal const val MAX_ISBN = 32
internal const val MAX_ASIN = 20
internal const val MAX_SPRACHE = 35
internal const val MAX_JAHR = 10
internal const val MAX_SCHLAGWORT = 100
internal const val MAX_SCHLAGWOERTER = 50

/**
 * Liest eine ABS-kompatible `.nfo` (wie ABS 2.38.0 `parseNfoMetadata`): Zeilen `Schlüssel: Wert`,
 * alles nach der Zeile `Book Description` ist die Beschreibung (Zeilen aus `=` fallen weg).
 * `Title: A: B` gibt Titel A und Untertitel B; Namen und Genres sind mit Komma getrennt.
 */
fun nfoLesen(text: String): Metadaten {
    var m = Metadaten()
    var reiheName: String? = null
    var folge: String? = null
    val beschreibung = StringBuilder()
    var inBeschreibung = false
    for (zeile in text.removePrefix("﻿").lines()) {
        if (BOOK_DESCRIPTION.matches(zeile)) {
            inBeschreibung = true
            continue
        }
        if (inBeschreibung) {
            if (!NUR_GLEICH.matches(zeile)) beschreibung.append(zeile).append('\n')
            continue
        }
        val doppelpunkt = zeile.indexOf(':')
        if (doppelpunkt < 0) continue
        val schluessel = zeile.substring(0, doppelpunkt).trim().lowercase()
        val wert = zeile.substring(doppelpunkt + 1).trim()
        if (wert.isEmpty()) continue
        fun komma() = wert.split(KOMMA).filter { it.isNotEmpty() }
        m = when (schluessel) {
            "title" -> {
                val teil = Regex("^(.*?): (.*)$").matchEntire(wert)
                if (teil != null) m.copy(titel = teil.groupValues[1].trim(), untertitel = teil.groupValues[2].trim()) else m.copy(titel = wert)
            }
            "author" -> m.copy(autoren = komma())
            "narrator", "read by" -> m.copy(sprecher = komma())
            "series name" -> m.also { reiheName = wert }
            "position in series" -> m.also { folge = wert }
            "genre" -> m.copy(genres = komma())
            "tags" -> m.copy(tags = komma())
            "copyright", "audible.com release", "audiobook copyright", "book copyright",
            "recording copyright", "release date", "date",
            -> Regex("\\d{4}").findAll(wert).lastOrNull()?.let { m.copy(jahr = it.value) } ?: m
            "publisher" -> m.copy(verlag = wert)
            "asin" -> m.copy(asin = wert)
            "isbn", "isbn-10", "isbn-13" -> m.copy(isbn = wert)
            "language", "lang" -> m.copy(sprache = wert)
            else -> m
        }
    }
    val name = reiheName
    if (name != null) m = m.copy(reihen = listOf(Reihe(name, folge)))
    val text = beschreibung.toString().trim()
    return if (text.isNotEmpty()) m.copy(beschreibungHtml = text) else m
}

private val BOOK_DESCRIPTION = Regex("^\\s*book description\\s*$", RegexOption.IGNORE_CASE)
private val NUR_GLEICH = Regex("^\\s*=+\\s*$")
private val KOMMA = Regex("\\s*,\\s*")

private val ABS_JSON = Json { ignoreUnknownKeys = true }

/**
 * Liest eine ABS-`metadata.json` (wie ABS 2.38.0 `abmetadataGenerator.parseJson`): auch das alte
 * Format mit verschachteltem `metadata`. Texte dürfen Zahlen sein, Listen nur aus Texten; falsche
 * Typen fallen weg. `series` sind `"Name #n"`. Kaputtes JSON gibt leere [Metadaten].
 */
fun absMetadatenLesen(json: String): Metadaten {
    val wurzel = try {
        ABS_JSON.parseToJsonElement(json.removePrefix("﻿")) as? JsonObject
    } catch (e: Exception) {
        null
    } catch (e: StackOverflowError) {
        null
    } ?: return Metadaten()
    val alt = wurzel["metadata"] as? JsonObject
    val felder = if (alt != null) wurzel + alt else wurzel

    // Wie ABS: ein Text darf auch eine Zahl sein, sonst nichts (kein null, kein Wahrheitswert).
    fun text(name: String): String? = (felder[name] as? JsonPrimitive)
        ?.takeIf { it !is JsonNull && (it.isString || it.content.toDoubleOrNull() != null) }
        ?.content?.trim()?.takeIf { it.isNotEmpty() }
    fun liste(name: String): List<String> = (felder[name] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
        .distinct()

    return Metadaten(
        titel = text("title"),
        untertitel = text("subtitle"),
        autoren = liste("authors"),
        sprecher = liste("narrators"),
        reihen = liste("series").map(::reiheAusText),
        beschreibungHtml = text("description"),
        isbn = text("isbn"),
        asin = text("asin"),
        sprache = text("language"),
        verlag = text("publisher"),
        jahr = text("publishedYear") ?: text("publishedDate")?.let { Regex("\\d{4}").find(it)?.value },
        genres = liste("genres"),
        tags = liste("tags"),
    )
}

/** Wie ABS `parseSeriesString`: «Name #1a» → (Name, 1a); ohne ` #…` am Ende nur der Name. */
private fun reiheAusText(s: String): Reihe {
    val m = Regex(" #([^#\\s]+)$").find(s) ?: return Reihe(s, null)
    return Reihe(s.removeRange(m.range).trim(), m.groupValues[1])
}

/**
 * Liest die Beigaben direkt im Item-Ordner, nach Rang (Ruling 10): `*.opf` > `metadata.json` >
 * `*.nfo`, dann wie ABS `desc.txt` (Beschreibung) und `reader.txt` (Sprecher, erste Zeile).
 * Von mehreren gleicher Art zählt die erste in natürlicher Sortierung. Eine zu grosse, unlesbare
 * oder kaputte Beigabe wird übergangen; sie macht das Buch nie ungültig.
 */
internal fun beigabenLesen(dateien: List<GefundeneDatei>): List<Metadaten> {
    // Nur Dateien direkt im Item-Ordner; `dateien` sind schon natürlich sortiert.
    val oben = dateien.filter { '/' !in it.relPfad }
    fun erste(passt: (String) -> Boolean) = oben.firstOrNull { passt(it.relPfad.lowercase()) }

    val ergebnis = mutableListOf<Metadaten>()
    erste { it.endsWith(".opf") }?.let { d ->
        textLesen(d, MAX_BEIGABE_BYTES)?.let { xml ->
            try {
                ergebnis += EpubLeser.opfLesen(xml)
            } catch (e: UngueltigeDatei) {
                log.debug("OPF-Beigabe übergangen: {} ({})", d.pfad, e.meldung)
            }
        }
    }
    erste { it == "metadata.json" }?.let { d -> textLesen(d, MAX_BEIGABE_BYTES)?.let { ergebnis += absMetadatenLesen(it) } }
    erste { it.endsWith(".nfo") }?.let { d -> textLesen(d, MAX_BEIGABE_BYTES)?.let { ergebnis += nfoLesen(it) } }
    val desc = erste { it == "desc.txt" }?.let { textLesen(it, MAX_DESC_BYTES) }?.trim()?.takeIf { it.isNotEmpty() }
    val reader = erste { it == "reader.txt" }?.let { textLesen(it, MAX_READER_BYTES) }?.lineSequence()?.firstOrNull()?.trim()
    if (desc != null || !reader.isNullOrEmpty()) {
        ergebnis += Metadaten(beschreibungHtml = desc, sprecher = namenZerlegen(reader))
    }
    return ergebnis
}

/** Liest höchstens [grenze] Bytes als UTF-8 (ohne Links zu folgen); grösser oder Fehler → null. */
private fun textLesen(d: GefundeneDatei, grenze: Int): String? = try {
    val bytes = Files.newInputStream(d.pfad, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(grenze + 1) }
    if (bytes.size > grenze) {
        log.info("Beigabe zu gross, übergangen: {}", d.pfad)
        null
    } else {
        String(bytes, Charsets.UTF_8).removePrefix("﻿")
    }
} catch (e: IOException) {
    log.debug("Beigabe nicht lesbar: {} ({})", d.pfad, e.message)
    null
}

/**
 * Führt Metadaten nach Rang zusammen (Ruling 10): je Feld der erste nicht leere Wert, bei Listen
 * die erste nicht leere Liste. Vorher wird jede Quelle bereinigt (E8): Steuerzeichen, NUL und
 * Bidi-Steuerzeichen weg, Längen und Anzahlen begrenzt; ein danach leeres Feld zählt als leer.
 * [Metadaten.beschreibung] ist der Klartext der gewählten Beschreibung (`htmlZuText`, E4).
 */
fun zusammenfuehren(nachRang: List<Metadaten>): Metadaten {
    val q = nachRang.map(::bereinigen)
    fun <T> erstes(feld: (Metadaten) -> T?): T? = q.firstNotNullOfOrNull(feld)
    fun <T> ersteListe(feld: (Metadaten) -> List<T>): List<T> = q.map(feld).firstOrNull { it.isNotEmpty() }.orEmpty()

    // Die Beschreibung gilt nur als nicht leer, wenn auch ihr Klartext etwas enthält.
    val beschreibung = q.firstNotNullOfOrNull { m -> m.beschreibungHtml?.let { html -> beschreibungText(html)?.let { html to it } } }
    return Metadaten(
        titel = erstes { it.titel },
        untertitel = erstes { it.untertitel },
        autoren = ersteListe { it.autoren },
        sprecher = ersteListe { it.sprecher },
        reihen = ersteListe { it.reihen },
        beschreibungHtml = beschreibung?.first,
        isbn = erstes { it.isbn },
        asin = erstes { it.asin },
        sprache = erstes { it.sprache },
        verlag = erstes { it.verlag },
        jahr = erstes { it.jahr },
        genres = ersteListe { it.genres },
        tags = ersteListe { it.tags },
        beschreibung = beschreibung?.second,
    )
}

/** Klartext einer Beschreibung: `htmlZuText`, bereinigt, höchstens [MAX_BESCHREIBUNG] Zeichen. */
private fun beschreibungText(html: String): String? =
    feld(htmlZuText(html), MAX_BESCHREIBUNG, mehrzeilig = true)

/** E8: jedes Feld einer Quelle bereinigen und begrenzen. */
internal fun bereinigen(m: Metadaten): Metadaten = Metadaten(
    titel = feld(m.titel, MAX_TITEL),
    untertitel = feld(m.untertitel, MAX_TITEL),
    autoren = namen(m.autoren, MAX_NAME, MAX_NAMEN),
    sprecher = namen(m.sprecher, MAX_NAME, MAX_NAMEN),
    reihen = m.reihen.mapNotNull { r -> feld(r.name, MAX_NAME)?.let { Reihe(it, feld(r.folge, MAX_FOLGE)) } }
        .distinct().take(MAX_REIHEN),
    // Das HTML bleibt roh (für `beschreibung_html`), nur ohne Steuerzeichen und auf die Eingabegrenze von htmlZuText gekürzt.
    beschreibungHtml = feld(m.beschreibungHtml, MAX_HTML_EINGABE, mehrzeilig = true),
    isbn = feld(m.isbn, MAX_ISBN),
    asin = feld(m.asin, MAX_ASIN),
    sprache = feld(m.sprache, MAX_SPRACHE),
    verlag = feld(m.verlag, MAX_NAME),
    jahr = feld(m.jahr, MAX_JAHR),
    genres = namen(m.genres, MAX_SCHLAGWORT, MAX_SCHLAGWOERTER),
    tags = namen(m.tags, MAX_SCHLAGWORT, MAX_SCHLAGWOERTER),
    beschreibung = feld(m.beschreibung, MAX_BESCHREIBUNG, mehrzeilig = true),
)

private fun namen(liste: List<String>, laenge: Int, anzahl: Int): List<String> =
    liste.mapNotNull { feld(it, laenge) }.distinct().take(anzahl)

/**
 * Entfernt Steuerzeichen (ausser Zeilenumbruch und Tab in [mehrzeilig]en Feldern), NUL,
 * Bidi-Steuerzeichen, BOM und einzelne Surrogate; trimmt und kürzt auf [max] Zeichen,
 * ohne ein Zeichenpaar zu zerschneiden. Leer → null.
 */
internal fun feld(wert: String?, max: Int, mehrzeilig: Boolean = false): String? {
    if (wert == null) return null
    val sb = StringBuilder(minOf(wert.length, max + 16))
    var i = 0
    while (i < wert.length) {
        val c = wert[i]
        when {
            Character.isHighSurrogate(c) && i + 1 < wert.length && Character.isLowSurrogate(wert[i + 1]) -> {
                sb.append(c).append(wert[i + 1])
                i += 2
                continue
            }
            Character.isSurrogate(c) -> Unit
            c == '\n' || c == '\t' -> sb.append(if (mehrzeilig) c else ' ')
            c == '\r' -> if (!mehrzeilig) sb.append(' ')
            Character.isISOControl(c) -> Unit
            c in BIDI || c == '﻿' -> Unit
            else -> sb.append(c)
        }
        i++
    }
    var s = sb.toString().trim()
    if (s.length > max) {
        var ende = max
        if (Character.isLowSurrogate(s[ende]) && Character.isHighSurrogate(s[ende - 1])) ende--
        s = s.substring(0, ende).trimEnd()
    }
    return s.ifEmpty { null }
}

/** Bidi-Steuerzeichen (LRM/RLM/ALM, Einbettungen, Überschreibungen, Isolate). */
private val BIDI: Set<Char> = buildSet {
    add('‎'); add('‏'); add('؜')
    for (c in '‪'..'‮') add(c)
    for (c in '⁦'..'⁩') add(c)
}

/** Grenzt Freitext aus Kapiteltiteln ein (E8 gilt auch für Audio-Tags). */
internal fun kapitelTitel(titel: String, ersatz: String): String = feld(titel, MAX_TITEL) ?: ersatz
