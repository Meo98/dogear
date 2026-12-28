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
    val w = suchwoerter(q)
    if (w.isEmpty()) return null
    return w.joinToString(" AND ") { wort -> oder(varianten(wort), ::praefix) }
}

/** Mindestlänge eines Worts für die Teilwort-Suche; kürzere Wörter treffen nur als Wortanfang. */
internal const val MIN_TEILWORT = 3

/**
 * Ausdrücke einer Suche (E13): [wortanfang] für `buch_fts` (wie [ftsAusdruck]); [teilwort] für die
 * Trigramm-Tabelle `buch_tri` mit allen Wörtern ab [MIN_TEILWORT] Zeichen, [kurz] die kürzeren Wörter als
 * Wortanfang in `buch_fts`, die ein Teilwort-Treffer zusätzlich erfüllen muss. [teilwort] null heisst:
 * keine Teilwort-Suche; [kurz] null: kein kurzes Wort.
 */
data class Suchausdruck(val wortanfang: String, val teilwort: String?, val kurz: String?)

/**
 * [Suchausdruck] zur Nutzereingabe [q], null, wenn nach der Normalisierung kein Wort bleibt. Gleiche
 * Normalisierung, Grenzen und gleicher Schutz wie [ftsAusdruck]: Im Trigramm-Ausdruck steht jedes Wort als
 * Zeichenkette in Anführungszeichen (ohne Stern, eine Zeichenkette trifft dort überall im Text), alle mit `AND`.
 */
internal fun suchausdruck(q: String): Suchausdruck? {
    val wortanfang = ftsAusdruck(q) ?: return null
    val (lang, kurz) = suchwoerter(q).partition { it.length >= MIN_TEILWORT }
    if (lang.isEmpty()) return Suchausdruck(wortanfang, null, null)
    val teilwort = lang.joinToString(" AND ") { wort -> oder(varianten(wort), ::zeichenkette) }
    val kurzAusdruck = kurz.takeIf { it.isNotEmpty() }?.joinToString(" AND ") { wort -> oder(varianten(wort), ::praefix) }
    return Suchausdruck(wortanfang, teilwort, kurzAusdruck)
}

/** Normalisierte Suchwörter der Eingabe, ohne Doppel, auf [MAX_SUCHLAENGE] Zeichen und [MAX_SUCHWOERTER] Wörter begrenzt. */
private fun suchwoerter(q: String): List<String> = woerter(q.take(MAX_SUCHLAENGE)).distinct().take(MAX_SUCHWOERTER)

/** Das Wort und, wenn es einen Umlaut bzw. `ae/oe/ue` enthält, seine andere Schreibweise. */
private fun varianten(wort: String): List<String> {
    val anders = when {
        UMLAUT.containsMatchIn(wort) -> umschrift(wort)
        UMSCHRIFT.containsMatchIn(wort) -> wort.replace("ae", "a").replace("oe", "o").replace("ue", "u")
        else -> null
    }
    return if (anders == null || anders == wort) listOf(wort) else listOf(wort, anders)
}

private fun oder(varianten: List<String>, form: (String) -> String): String =
    if (varianten.size == 1) form(varianten[0]) else varianten.joinToString(" OR ", "(", ")", transform = form)

/** Ein Wort als FTS5-Zeichenkette ohne Präfix-Stern; ein `"` im Wort wird verdoppelt. */
private fun zeichenkette(wort: String): String = "\"" + wort.replace("\"", "\"\"") + "\""
