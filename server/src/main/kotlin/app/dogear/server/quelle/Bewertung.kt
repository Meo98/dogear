package app.dogear.server.quelle

import app.dogear.shared.Angebot
import app.dogear.shared.Art

/**
 * Release-Angaben, die nicht im [Angebot] stehen (bleiben im Server): Shelfmark-`language`
 * (ISO 639-1, bei Prowlarr meist null), `seeders` (Torrents) und `extra.grabs` (Indexer).
 */
data class ReleaseMerkmale(
    val sprache: String? = null,
    val seeders: Int? = null,
    val grabs: Int? = null,
)

/** Passt die Sprache des Releases zum Fund: klar vor jedem Formatunterschied. */
private const val SPRACHE_PASST = 100

/** Erkennbar andere Sprache: Abzug, aber nicht verwerfen (lieber englisch als gar nicht). */
private const val SPRACHE_FREMD = -60

/** Leseprobe, Platzhalter oder Sammelpaket: schlechter als ein Formatwechsel. */
private const val GROESSE_UNPLAUSIBEL = -50

/** Format-Rangfolge wie bisher (Buch: EPUB > PDF > CBZ/CBR; Hörbuch: M4B > MP3); sonst 0. */
private val FORMAT_PUNKTE = mapOf(
    Art.BUCH to mapOf("epub" to 30, "pdf" to 20, "cbz" to 10, "cbr" to 10),
    Art.HOERBUCH to mapOf("m4b" to 30, "mp3" to 20),
)

/** Bei Comics und PDF (Scans) sagt die Grösse wenig. */
private val GROESSE_FREI = setOf("pdf", "cbz", "cbr")

private const val EBOOK_MIN = 50L * 1000
private const val EBOOK_MAX = 300L * 1000 * 1000
private const val HOERBUCH_MIN = 20L * 1000 * 1000

/** Beliebtheit (Seeder/Grabs) nur als kleiner Bonus, kleiner als ein Formatschritt. */
private const val BELIEBT_ETWAS = 3
private const val BELIEBT_SEHR = 6
private const val BELIEBT_SCHWELLE = 10

/** Wortgrenze: kein Buchstabe und keine Ziffer davor bzw. danach («Germany», «Germanr» zählen nicht). */
private fun tag(muster: String, gross: Boolean = false) =
    Regex("(?<![\\p{L}\\p{N}])(?:$muster)(?![\\p{L}\\p{N}])", if (gross) emptySet() else setOf(RegexOption.IGNORE_CASE))

/**
 * Sprach-Tags in Release-Titeln (Szene-/Usenet-Schreibweise). Kürzel, die auch Wörter sind, zählen nur
 * gross geschrieben: «DE» (französisch «de»), «ENG» (deutsch «eng»), «ITA», «SPA» («Spa»).
 */
private val SPRACH_TAGS: List<Pair<String, List<Regex>>> = listOf(
    "de" to listOf(tag("german|deutsch|ger|deu"), tag("DE", gross = true)),
    "en" to listOf(tag("english"), tag("ENG", gross = true)),
    "fr" to listOf(tag("french|fran[cç]ais|fre")),
    "es" to listOf(tag("spanish|espa[nñ]ol"), tag("SPA", gross = true)),
    "it" to listOf(tag("italian|italiano"), tag("ITA", gross = true)),
    "nl" to listOf(tag("dutch|nederlands")),
    "sv" to listOf(tag("swedish|svenska")),
    "pl" to listOf(tag("polish|polski")),
    "ru" to listOf(tag("russian")),
    "pt" to listOf(tag("portuguese|portugu[eê]s")),
)

/** Sprachen, die ein Release-Titel ausdrücklich nennt (ISO 639-1). */
fun sprachenImTitel(titel: String): Set<String> =
    SPRACH_TAGS.filter { (_, muster) -> muster.any { it.containsMatchIn(titel) } }.map { it.first }.toSet()

/** Vereinheitlicht Sprachangaben (ISO 639-1/-2, englischer Name) auf ISO 639-1; null = keine Angabe. */
fun sprachCode(sprache: String?): String? {
    val s = sprache?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when (s) {
        "de", "ger", "deu", "german", "deutsch" -> "de"
        "en", "eng", "english" -> "en"
        "fr", "fre", "fra", "french" -> "fr"
        "es", "spa", "spanish" -> "es"
        "it", "ita", "italian" -> "it"
        "nl", "dut", "nld", "dutch" -> "nl"
        "sv", "swe", "swedish" -> "sv"
        else -> s
    }
}

/**
 * Punkte für ein Angebot; höher = besser. Sprache (gegen [fundSprache], ISO 639-1; null = egal) vor Format,
 * dann Abzug für unplausible Grösse, zuletzt ein kleiner Bonus für Seeder/Grabs.
 */
fun bewerte(angebot: Angebot, fundSprache: String?, merkmale: ReleaseMerkmale = ReleaseMerkmale()): Int {
    var punkte = 0
    if (fundSprache != null) {
        val sprachen = sprachenImTitel(angebot.titel) + listOfNotNull(sprachCode(merkmale.sprache))
        punkte += when {
            fundSprache in sprachen -> SPRACHE_PASST
            sprachen.isNotEmpty() -> SPRACHE_FREMD
            else -> 0
        }
    }
    val format = angebot.format
    punkte += FORMAT_PUNKTE[angebot.art]?.get(format) ?: 0
    val groesse = angebot.groesse
    if (groesse != null) {
        val unplausibel = when (angebot.art) {
            Art.HOERBUCH -> groesse < HOERBUCH_MIN
            Art.BUCH -> format !in GROESSE_FREI && (groesse < EBOOK_MIN || groesse > EBOOK_MAX)
        }
        if (unplausibel) punkte += GROESSE_UNPLAUSIBEL
    }
    val beliebt = maxOf(merkmale.seeders ?: 0, merkmale.grabs ?: 0)
    punkte += when {
        beliebt >= BELIEBT_SCHWELLE -> BELIEBT_SEHR
        beliebt > 0 -> BELIEBT_ETWAS
        else -> 0
    }
    return punkte
}

/** Bestes Angebot der [art] nach [bewerte]; bei Gleichstand das frühere (Shelfmark-Reihenfolge). */
fun bestesAngebot(
    angebote: List<Angebot>,
    art: Art,
    fundSprache: String? = null,
    merkmale: (Angebot) -> ReleaseMerkmale = { ReleaseMerkmale() },
): Angebot? = angebote.filter { it.art == art }.maxByOrNull { bewerte(it, fundSprache, merkmale(it)) }
