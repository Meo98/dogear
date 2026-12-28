package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import java.math.BigDecimal

/**
 * Metadaten aus dem Pfad eines Items relativ zur Wurzel, wie ABS 2.38.0 `getBookDataFromDir`
 * (`utils/scandir.js`):
 * - Die letzte Ebene ist der Titel, davor (bei 3+ Ebenen) die Reihe, davor der Autor; höhere
 *   Ebenen zählen nicht. Bei einer Datei fällt die Endung weg.
 * - Aus dem Titel kommen der Reihe nach heraus: `[B0…]` (ASIN), ` {Sprecher}` am Ende, mit
 *   Reihenordner die Folgenummer (`Vol. 3 - `, `Band 3 - `, `Book 3 - `, `3. `, `3 - `), dann ein
 *   Jahr vorne (`2019 - `, `(2019) - `, `(2019) `).
 * - Ohne Reihenordner gilt zusätzlich das Liber-Muster «Reihe 01 - Titel».
 * - Unterstriche bleiben roh; die Anzeige macht `anzeigeTitel`.
 */
fun ausOrdnername(relPfad: String, istDatei: Boolean): Metadaten {
    val ebenen = relPfad.split('/').filter { it.isNotEmpty() }.toMutableList()
    if (ebenen.isEmpty()) return Metadaten()
    var titelOrdner = ebenen.removeAt(ebenen.lastIndex)
    if (istDatei && '.' in titelOrdner) titelOrdner = titelOrdner.substringBeforeLast('.')
    val reihenOrdner = if (ebenen.size > 1) ebenen.removeAt(ebenen.lastIndex) else null
    val autorOrdner = ebenen.lastOrNull()

    val (ohneAsin, asin) = asinHeraus(titelOrdner)
    val (ohneSprecher, sprecher) = sprecherHeraus(ohneAsin)
    var titel: String
    var jahr: String?
    val reihen: List<Reihe>
    if (reihenOrdner != null) {
        val (ohneFolge, folge) = folgeHeraus(ohneSprecher)
        val j = jahrHeraus(ohneFolge)
        titel = j.first
        jahr = j.second
        reihen = listOf(Reihe(reihenOrdner, folge))
    } else {
        val j = jahrHeraus(ohneSprecher)
        titel = j.first
        jahr = j.second
        val liber = LIBER_MUSTER.matchEntire(titel)
        reihen = if (liber != null) {
            titel = liber.groupValues[3]
            listOf(Reihe(liber.groupValues[1], folgeNormal(liber.groupValues[2])))
        } else {
            emptyList()
        }
    }
    return Metadaten(
        titel = titel.trim().takeIf { it.isNotEmpty() },
        autoren = namenTeilen(autorOrdner),
        sprecher = namenTeilen(sprecher),
        reihen = reihen,
        asin = asin,
        jahr = jahr,
    )
}

/** «Reihe 01 - Titel» bzw. «Reihe 2,5 - Titel» (Liber-Erweiterung, ABS kennt das nicht). */
private val LIBER_MUSTER = Regex("^(.+?) (\\d+(?:[.,]\\d+)?) - (.+)$")

/** Wie ABS `getASIN`, aber nur echte Audible-ASINs (`B0` + 8 Zeichen). */
private val ASIN = Regex("(?: |^)\\[(B0[A-Z0-9]{8})](?= |$)")

private val SPRECHER = Regex("^(.*) \\{(.*)}$")

/** Wie ABS `getSequence`, dazu «Band»; die Folge hat 1–3 Ziffern, optional mit `.`/`,` und 1–2 Nachkommastellen. */
private val FOLGE = Regex("^(vol\\.? |volume |book |band )?(\\d{1,3}(?:[.,]\\d{1,2})?)(\\.?)(?: (.*))?$", RegexOption.IGNORE_CASE)

/** `2019 - Titel`, `(2019) - Titel` (wie ABS) und `(2019) Titel`. */
private val JAHR_STRICH = Regex("^ *\\(?([0-9]{4})\\)? * - *(.+)$")
private val JAHR_KLAMMER = Regex("^ *\\(([0-9]{4})\\) +(.+)$")

private fun asinHeraus(ordner: String): Pair<String, String?> {
    val m = ASIN.find(ordner) ?: return ordner.trim() to null
    return ordner.replaceFirst(m.value, "").trim() to m.groupValues[1]
}

private fun sprecherHeraus(ordner: String): Pair<String, String?> {
    val m = SPRECHER.matchEntire(ordner) ?: return ordner to null
    return m.groupValues[1] to m.groupValues[2]
}

/**
 * Sucht unter den ` - `-Teilen den ersten, der eine Folgenummer ist, und nimmt ihn heraus.
 * Eine Zahl mit Text dahinter zählt nur mit Bezeichnung oder Punkt («101 Dalmatiner» bleibt).
 */
private fun folgeHeraus(ordner: String): Pair<String, String?> {
    val teile = ordner.split(" - ").toMutableList()
    for (i in teile.indices) {
        val m = FOLGE.matchEntire(teile[i]) ?: continue
        val bezeichnung = m.groups[1] != null
        val punkt = m.groupValues[3].isNotEmpty()
        val rest = m.groups[4]?.value
        if (rest != null && !(bezeichnung || punkt)) continue
        val folge = folgeNormal(m.groupValues[2])
        if (rest.isNullOrEmpty()) teile.removeAt(i) else teile[i] = rest
        return teile.joinToString(" - ") to folge
    }
    return ordner to null
}

private fun jahrHeraus(ordner: String): Pair<String, String?> {
    val m = JAHR_STRICH.matchEntire(ordner) ?: JAHR_KLAMMER.matchEntire(ordner) ?: return ordner to null
    return m.groupValues[2] to m.groupValues[1]
}

/** `01` → `1`, `2,50` → `2.5` (wie ABS `Number(…).toString()`). */
private fun folgeNormal(roh: String): String =
    runCatching { BigDecimal(roh.replace(',', '.')).stripTrailingZeros().toPlainString() }.getOrDefault(roh)

/**
 * Namen aus einem Ordner- oder Textteil: getrennt an ` & ` und `; `. Ein Name «Nachname, Vorname»
 * (genau ein Komma, je Teil ein Wort) wird zu «Vorname Nachname».
 */
internal fun namenTeilen(roh: String?): List<String> {
    if (roh.isNullOrBlank()) return emptyList()
    return roh.split(" & ", "; ").map { it.trim() }.filter { it.isNotEmpty() }.map { name ->
        val teile = name.split(',')
        if (teile.size == 2) {
            val nach = teile[0].trim()
            val vor = teile[1].trim()
            if (nach.isNotEmpty() && vor.isNotEmpty() && ' ' !in nach && ' ' !in vor) "$vor $nach" else name
        } else {
            name
        }
    }.distinct()
}
