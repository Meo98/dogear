package app.liber.server.verwaltung

import app.liber.server.abs.AbsItem
import app.liber.server.abs.anzeigeTitel
import app.liber.server.abs.zuKurz
import app.liber.server.anfrage.normalisiert
import app.liber.shared.VerwaltungsEintrag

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
