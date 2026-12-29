package app.liber.server.bibliothek.lesen

/**
 * Namen zerlegen wie ABS 2.38.0 (E26): `utils/parsers/parseNameString.js` `parse` samt `parseFullName.js`
 * (aus `parse-full-name`, kurze Listen). Bewusst Zeile für Zeile portiert, auch die Eigenheiten, damit Liber
 * Autoren und Sprecher gleich zerlegt wie ABS (Übernahme-Vergleich in Etappe 3). Abweichungen sind Fehler.
 */

/**
 * Trenner wie ABS, nur der erste vorhandene gilt: `&`, dann ` and `, dann `;`; danach jedes Stück an `,`.
 * Mit Komma und erstem Stück ohne Vornamen gilt «Nachname, Vorname, Nachname, Vorname». Ergebnis «Vorname
 * Nachname», ohne leere und doppelte. Leer oder null: leere Liste.
 */
fun namenZerlegen(roh: String?): List<String> {
    if (roh.isNullOrEmpty()) return emptyList()
    val kommaGetrennt = ',' in roh
    var stuecke: List<String> = when {
        '&' in roh -> roh.split('&').flatMap { it.split(',') }
        " and " in roh -> roh.split(" and ").flatMap { it.split(',') }
        ';' in roh -> roh.split(';').flatMap { it.split(',') }
        else -> roh.split(',')
    }.map(::jsTrim)

    // Chinesisch, Japanisch: unverändert (ABS prüft nur das erste Stück).
    if (CJK.containsMatchIn(stuecke[0])) return ohneDoppelte(stuecke)

    val namen = mutableListOf<Pair<String, String>>() // Vorname to Nachname
    if (stuecke.size == 1) {
        namen += nameTeilen(roh)
    } else {
        val ersterIstNachname = kommaGetrennt && istNachname(stuecke[0])
        if (stuecke.size % 2 != 0 && ersterIstNachname) stuecke = stuecke.dropLast(1)
        if (ersterIstNachname) {
            for (i in 0 until stuecke.size / 2) namen += stuecke[2 * i + 1] to stuecke[2 * i]
        } else {
            stuecke.forEach { namen += nameTeilen(it) }
        }
    }
    return ohneDoppelte(
        namen.filter { (vor, nach) -> vor.isNotEmpty() || nach.isNotEmpty() }
            .map { (vor, nach) -> if (vor.isNotEmpty()) "$vor $nach" else nach },
    )
}

/** Wie ABS `parseName`: Vorname samt Mittelnamen, Nachname. */
private fun nameTeilen(name: String): Pair<String, String> {
    val teile = vollerName(name)
    var vor = teile.first
    if (vor.isNotEmpty() && teile.middle.isNotEmpty()) vor += " " + teile.middle
    return vor to teile.last
}

/** Wie ABS `checkIsALastName`: ohne Leerschlag oder ohne erkannten Vornamen («von Mises») ein Nachname. */
private fun istNachname(name: String): Boolean = ' ' !in name || vollerName(name).first.isEmpty()

/** Wie ABS `dedupeNames`: getrimmt, leere weg, erste Schreibung bleibt. */
private fun ohneDoppelte(namen: List<String>): List<String> =
    namen.map(::jsTrim).filter { it.isNotEmpty() }.distinct()

private val CJK = Regex("[\\u4e00-\\u9fff\\u3040-\\u30ff\\u31f0-\\u31ff]")

/** Die Teile, die `namenZerlegen` aus `parseFullName` braucht (Titel, Suffix, Spitzname fallen weg). */
internal data class VollerName(val first: String, val middle: String, val last: String)

/**
 * Wie `parseFullName(name)` ohne weitere Argumente: Spitzname, Suffixe, Titel heraus, Präfixe und Bindewörter
 * angehängt, Komma-Form «Nachname, Vorname», Schreibung korrigiert nur bei ganz klein oder ganz gross.
 */
internal fun vollerName(teil: String): VollerName {
    val p = Teile()
    if (teil.isEmpty()) return p.fertig(false)
    var rest = jsTrim(teil)
    val schreibungKorrigieren = rest == rest.uppercase() || rest == rest.lowercase()

    // Spitzname: Teile in Anführungszeichen oder Klammern heraus (der Wert selbst wird nicht gebraucht).
    val spitz = SPITZNAME.findAll(" $rest ").map { it.value }.toList()
    for (s in spitz) rest = jsTrim(" $rest ".replaceFirst(s, " "))
    if (jsTrim(rest).isEmpty()) return p.fertig(schreibungKorrigieren)

    // In Teile an einzelnen Leerschlägen; ein Komma am Ende eines Teils wird vermerkt.
    val teile = mutableListOf<String>()
    val kommas = mutableListOf<Boolean?>(null) // null = Platzhalter vorne wie im Original, sonst Komma ja/nein
    for (roh in rest.split(' ')) {
        val komma = roh.endsWith(',')
        teile += if (komma) roh.dropLast(1) else roh
        kommas += if (komma) true else false
    }

    // Suffixe (von hinten, nie das erste Wort).
    val suffixe = mutableListOf<String>()
    for (i in teile.size - 1 downTo 1) {
        if (inListe(teile[i], SUFFIXE)) {
            suffixe.add(0, teile.removeAt(i))
            if (kommas[i] == true) kommas.removeAt(i + 1) else kommas.removeAt(i)
        }
    }
    if (suffixe.isNotEmpty()) p.suffix = suffixe.joinToString(", ")
    if (teile.isEmpty()) return p.fertig(schreibungKorrigieren)

    // Titel (von hinten, auch das erste Wort).
    val titel = mutableListOf<String>()
    for (i in teile.size - 1 downTo 0) {
        if (inListe(teile[i], TITEL)) {
            titel.add(0, teile.removeAt(i))
            if (kommas[i] == true) kommas.removeAt(i + 1) else kommas.removeAt(i)
        }
    }
    if (titel.isNotEmpty()) p.title = titel.joinToString(", ")
    if (teile.isEmpty()) return p.fertig(schreibungKorrigieren)

    // Präfixe an den folgenden Namen hängen.
    if (teile.size > 1) {
        for (i in teile.size - 2 downTo 0) {
            if (teile[i].lowercase() in PRAEFIXE) {
                teile[i] = teile[i] + " " + teile[i + 1]
                teile.removeAt(i + 1)
                kommas.removeAt(i + 1)
            }
        }
    }

    // Bindewörter mit den Namen links und rechts verbinden.
    if (teile.size > 2) {
        var i = teile.size - 3
        while (i >= 0) {
            if (teile[i + 1].lowercase() in BINDEWOERTER) {
                teile[i] = teile[i] + " " + teile[i + 1] + " " + teile[i + 2]
                repeat(2) { teile.removeAt(i + 1) }
                repeat(2) { if (i + 1 < kommas.size) kommas.removeAt(i + 1) }
                i--
            }
            i--
        }
    }

    // Teile nach weiteren Kommas sind Suffixe.
    kommas.removeAt(kommas.lastIndex)
    val erstesKomma = kommas.indexOf(true)
    var weitereKommas = kommas.count { it == true }
    if (erstesKomma > 1 || weitereKommas > 1) {
        for (i in teile.size - 1 downTo 2) {
            if (kommas.getOrNull(i) == true) {
                suffixe.add(0, teile.removeAt(i))
                kommas.removeAt(i)
                weitereKommas--
            } else {
                break
            }
        }
    }

    // Nachname: alles vor dem ersten Komma, ohne Komma das letzte Wort.
    if (weitereKommas > 0) {
        val k = kommas.indexOf(true)
        if (k != 0) { // JS: `if (nameCommas.indexOf(','))`, 0 ist falsch
            val bis = k.coerceAtLeast(0) // `splice(0, -1)` nimmt nichts
            p.last = teile.subList(0, bis).joinToString(" ")
            repeat(bis) { teile.removeAt(0) }
            repeat(bis) { kommas.removeAt(0) }
        }
    } else {
        p.last = teile.removeAt(teile.lastIndex)
    }
    if (teile.isEmpty()) return p.fertig(schreibungKorrigieren)

    p.first = teile.removeAt(0)
    if (teile.isEmpty()) return p.fertig(schreibungKorrigieren)

    p.middle = teile.joinToString(" ")
    return p.fertig(schreibungKorrigieren)
}

/** Alle Felder von `parsedName` in der Reihenfolge von `Object.keys` (ohne `error`). */
private class Teile {
    var title = ""
    var first = ""
    var middle = ""
    var last = ""
    var nick = ""
    var suffix = ""

    /** `fixParsedNameCase`: nur die gebrauchten Felder; jedes Feld für sich, Wort für Wort. */
    fun fertig(korrigieren: Boolean): VollerName =
        if (korrigieren) VollerName(schreibung(first), schreibung(middle), schreibung(last)) else VollerName(first, middle, last)
}

/**
 * Ein Feld wie `fixParsedNameCase`. Eigenheit des Originals: der Suffix-Zweig vergleicht den Index des
 * Wortes mit der Feldliste (`namePartLabels[j] === 'suffix'`, also das 6. Wort) und `!indexOf` (nur `esq`).
 */
private fun schreibung(feld: String): String {
    if (feld.isEmpty()) return feld
    val woerter = feld.split(' ').toMutableList()
    for (j in woerter.indices) {
        val w = woerter[j]
        val fest = FEST.indexOfFirst { it.lowercase() == w.lowercase() }
        woerter[j] = when {
            fest > -1 -> FEST[fest]
            w.length == 1 -> w.uppercase()
            w.length > 2 && w.substring(0, 1) == w.substring(0, 1).uppercase() &&
                w.substring(1, 2) == w.substring(1, 2).lowercase() &&
                w.substring(2) == w.substring(2).uppercase() -> w.substring(0, 3) + w.substring(3).lowercase()
            j == 5 && !w.endsWith('.') && w.lowercase() == SUFFIXE[0] -> if (w == w.lowercase()) w.uppercase() else w
            else -> w.take(1).uppercase() + w.drop(1).lowercase() // auch leere Wörter (doppelter Leerschlag)
        }
    }
    return woerter.joinToString(" ")
}

/** Ein Punkt am Ende fällt für den Vergleich weg; Treffer auch mit angehängtem Punkt. */
private fun inListe(teil: String, liste: List<String>): Boolean {
    val pruefen = (if (teil.endsWith('.')) teil.dropLast(1) else teil).lowercase()
    return pruefen in liste || "$pruefen." in liste
}

/** JS-Leerraum (`\s` und `String.prototype.trim`), nicht Javas engeres `\s`. */
private const val JS_LEER = "\\t\\n\\u000B\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff"
private val TRIM = Regex("^[$JS_LEER]+|[$JS_LEER]+$")
private fun jsTrim(s: String): String = s.replace(TRIM, "")

private val SPITZNAME = Regex(
    "[$JS_LEER](?:[‘’']([^‘’']+)[‘’']|[“”\"]([^“”\"]+)[“”\"]|\\[([^\\]]+)]|\\(([^)]+)\\)),?[$JS_LEER]",
)

private val BINDEWOERTER = listOf("&", "and", "et", "e", "of", "the", "und", "y")
private val SUFFIXE = listOf(
    "esq", "esquire", "jr", "jnr", "sr", "snr", "2", "ii", "iii", "iv",
    "md", "phd", "j.d.", "ll.m.", "m.d.", "d.o.", "d.c.", "p.c.", "ph.d.",
)
private val PRAEFIXE = listOf(
    "ab", "bar", "bin", "da", "dal", "de", "de la", "del", "della", "der",
    "di", "du", "ibn", "l'", "la", "le", "san", "st", "st.", "ste", "ter", "van",
    "van de", "van der", "van den", "vel", "ver", "vere", "von",
)
private val TITEL = listOf(
    "dr", "miss", "mr", "mrs", "ms", "prof", "sir", "frau", "herr", "hr",
    "monsieur", "captain", "doctor", "judge", "officer", "professor", "ind", "misc", "mx",
)
private val FEST = listOf(
    "e", "y", "av", "af", "da", "dal", "de", "del", "der", "di",
    "la", "le", "van", "der", "den", "vel", "von", "II", "III", "IV", "J.D.", "LL.M.",
    "M.D.", "D.O.", "D.C.", "Ph.D.",
)
