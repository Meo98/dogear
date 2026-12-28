package app.liber.server.verwaltung

import app.liber.server.abs.AbsItem
import app.liber.server.abs.AbsReihe
import app.liber.server.abs.anzeigeTitel
import app.liber.server.abs.zuKurz
import app.liber.server.anfrage.normalisiert
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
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

/** ISBN nur aus Ziffern und X; null, wenn sie danach nicht 10 oder 13 Zeichen lang ist. */
private fun isbnSchluessel(isbn: String?): String? =
    isbn?.filter { it.isDigit() || it == 'X' || it == 'x' }?.uppercase()?.takeIf { it.length == 10 || it.length == 13 }

/**
 * Gruppen doppelter Einträge (ab 2), über Union-Find aus zwei Schlüsseln:
 * A = normalisierter Anzeigetitel (ab 2 Zeichen) | normalisierter Autor | Format,
 * B = ISBN | Format. Buch und Hörbuch oder EPUB und PDF sind darum nie doppelt; ohne Autor
 * trifft ein Eintrag über A nur andere ohne Autor. In der Gruppe nach `addedAt`, die Gruppen nach
 * dem Titel ihres ersten Eintrags.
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

/** Steuerzeichen (C0, DEL, C1); [erlaubt] nimmt einzelne davon aus. */
private fun String.hatSteuerzeichen(erlaubt: Set<Char> = emptySet()): Boolean =
    any { it.isISOControl() && it !in erlaubt }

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

/** Text aus dem Formular als HTML für ABS: `& < > "` maskiert, Zeilenumbrüche (`\r?\n`) als `<br>`. */
internal fun beschreibungAlsHtml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace(Regex("\r?\n"), "<br>")

/** Beschreibung so, wie Liber sie zeigt: der Text ohne HTML, sonst das rohe Feld. */
private fun AbsItem.beschreibungText(): String? = media.metadata.descriptionPlain ?: media.metadata.description

/** Bearbeitbarer Stand eines erweiterten Items (`?expanded=1`); `stand` ist ABS-`updatedAt`. */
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
        val erste = m.series.firstOrNull()
        val uebrige = m.series.drop(1)
        val reihen: List<AbsReihe>? = when {
            reihe.isEmpty() -> if (erste != null) uebrige else null
            erste != null && erste.name == reihe && erste.sequence == nummer -> null
            // ABS vergleicht Reihennamen ohne Gross-/Kleinschreibung: dieselbe Reihe nicht zweimal schicken.
            else -> listOf(AbsReihe(reihe, nummer)) + uebrige.filterNot { it.name.equals(reihe, ignoreCase = true) }
        }
        if (reihen != null) {
            put(
                "series",
                buildJsonArray {
                    reihen.forEach { r ->
                        add(buildJsonObject {
                            put("name", r.name)
                            put("sequence", r.sequence?.let { JsonPrimitive(it) } ?: JsonNull)
                        })
                    }
                },
            )
        }

        val text = neu.beschreibung.orEmpty().replace("\r\n", "\n")
        val bisher = alt.beschreibungText().orEmpty()
        when {
            text == bisher -> Unit
            text.isBlank() -> if (bisher.isNotBlank()) put("description", JsonNull)
            else -> put("description", beschreibungAlsHtml(text))
        }
    }
    if (metadaten.isEmpty()) return null
    return buildJsonObject { put("metadata", metadaten) }
}
