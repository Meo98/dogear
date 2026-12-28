package app.liber.server.bibliothek

import java.text.Normalizer
import java.util.Locale

/** Höchstens so viele Zeichen der Eingabe gehen in die Suche; der Rest wird abgeschnitten. */
internal const val MAX_SUCHLAENGE = 200

/** Höchstens so viele Wörter gehen in den FTS-Ausdruck; weitere werden ignoriert. */
internal const val MAX_SUCHWOERTER = 8

/** So viele Zeichen der Beschreibung kommen in den Suchindex. */
private const val BESCHREIBUNG_IM_INDEX = 2000

/** Alles ausser Buchstaben, Ziffern und kombinierenden Zeichen trennt Wörter (Satzzeichen, `_`, Steuerzeichen). */
private val TRENNER = Regex("[^\\p{L}\\p{N}\\p{M}]+")

private val UMLAUT = Regex("[äöü]")
private val UMSCHRIFT = Regex("ae|oe|ue")

/**
 * Suchtext ohne Umlaut-Zusatz: NFC (ein Dateiname in NFD findet sich so auch), Kleinschrift, `ß→ss`,
 * alles ausser Buchstaben und Ziffern zu einem Leerzeichen. Die übrigen Diakritika entfernt FTS5
 * selbst (`remove_diacritics 2`), deshalb bleiben `ä/ö/ü` hier stehen.
 */
internal fun suchNormal(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase(Locale.ROOT)
        .replace("ß", "ss")
        .replace(TRENNER, " ")
        .trim()

private fun umschrift(wort: String): String = wort.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")

private fun woerter(text: String): List<String> = suchNormal(text).split(' ').filter { it.isNotEmpty() }

/**
 * Text für den Index: [suchNormal], dazu je Wort mit Umlaut die `ae/oe/ue`-Form angehängt.
 * FTS5 macht aus «märchen» schon «marchen»; der Zusatz «maerchen» lässt auch diese Schreibweise treffen.
 */
internal fun indexText(text: String): String {
    val w = woerter(text)
    val zusatz = w.filter { UMLAUT.containsMatchIn(it) }.map(::umschrift)
    return (w + zusatz).joinToString(" ")
}

/** Suchtext je FTS-Spalte für [b]. */
fun ftsText(b: Buch): FtsText = FtsText(
    titel = indexText(listOfNotNull(b.titel, b.untertitel).joinToString(" ")),
    personen = indexText((b.autoren + b.sprecher).joinToString(" ")),
    reihe = indexText(b.reihen.joinToString(" ") { r -> listOfNotNull(r.name, r.folge).joinToString(" ") }),
    beschreibung = indexText(b.beschreibung.orEmpty().take(BESCHREIBUNG_IM_INDEX)),
)

/** Ein Wort als FTS5-Zeichenkette mit Präfix-Stern; ein `"` im Wort wird verdoppelt. */
private fun praefix(wort: String): String = "\"" + wort.replace("\"", "\"\"") + "\"*"

/**
 * FTS5-Ausdruck zur Nutzereingabe [q], null, wenn nach der Normalisierung kein Wort bleibt.
 * Jedes Wort wird ein Präfix in Anführungszeichen, alle Wörter mit `AND` verbunden; ein Wort mit Umlaut
 * bzw. mit `ae/oe/ue` sucht beide Schreibweisen (`("märchen"* OR "maerchen"*)`). Weil [suchNormal] alle
 * Satzzeichen entfernt und jedes Wort in Anführungszeichen steht, wirken Operatoren der Eingabe
 * (`AND`, `OR`, `NOT`, `NEAR`, `:`, `^`, `(`, `*`) nie. Eingabe auf [MAX_SUCHLAENGE] Zeichen und
 * [MAX_SUCHWOERTER] Wörter begrenzt.
 */
internal fun ftsAusdruck(q: String): String? {
    val w = woerter(q.take(MAX_SUCHLAENGE)).distinct().take(MAX_SUCHWOERTER)
    if (w.isEmpty()) return null
    return w.joinToString(" AND ") { wort ->
        val anders = when {
            UMLAUT.containsMatchIn(wort) -> umschrift(wort)
            UMSCHRIFT.containsMatchIn(wort) -> wort.replace("ae", "a").replace("oe", "o").replace("ue", "u")
            else -> null
        }
        if (anders == null || anders == wort) praefix(wort) else "(${praefix(wort)} OR ${praefix(anders)})"
    }
}
