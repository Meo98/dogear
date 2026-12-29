package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.scan.GefundeneDatei
import app.liber.server.comic.NATUERLICHE_REIHENFOLGE

/**
 * Spuren, Kapitel, Gesamtdauer und Metadaten eines Hörbuchs aus seinen geprobten Audiodateien.
 * [kapitel] ist leer, wenn nach Ruling 9 nichts gespeichert wird.
 */
data class Hoerbuchaufbau(
    val spuren: List<SpurZeile>,
    val kapitel: List<KapitelZeile>,
    val dauer: Double,
    val meta: Metadaten,
)

/** Kapitel kürzer als das gelten als Rest des Nachbarteils (wie ABS #3361) und fallen weg. */
private const val MIN_KAPITEL_SEKUNDEN = 0.1

/**
 * Baut ein Hörbuch aus [dateien]:
 * - Reihenfolge nach Ruling 8 ([spurfolge]); `start` ist die Summe der vorigen Dauern, `idx` ab 0.
 * - Kapitel nach Ruling 9: eine Datei → ihre eingebetteten Kapitel; mehrere Dateien, die alle
 *   Kapitel haben → aneinandergehängt mit Offset; sonst keine.
 * - Metadaten aus den Tags der ersten Spur ([metaAusTags]).
 */
fun hoerbuchBauen(dateien: List<Pair<GefundeneDatei, AudioProbe>>): Hoerbuchaufbau {
    val folge = spurfolge(dateien)
    val spuren = ArrayList<SpurZeile>(folge.size)
    var start = 0.0
    for ((i, paar) in folge.withIndex()) {
        val (datei, probe) = paar
        spuren += SpurZeile(i, datei.relPfad, start, probe.dauer, audioMime(datei.relPfad.substringAfterLast('.', "")))
        start += probe.dauer
    }
    return Hoerbuchaufbau(
        spuren = spuren,
        kapitel = kapitelBauen(folge.map { it.second }),
        dauer = start,
        meta = folge.firstOrNull()?.let { metaAusTags(it.second.tags) } ?: Metadaten(),
    )
}

/**
 * Ruling 8: nach Disc-Tag, dann Track-Tag, sonst natürliche Sortierung des relativen Pfads, nie mtime.
 * Wie ABS (`runSmartTrackOrder`) zählt der Disc-Tag nur, wenn jede Datei einen hat und die Nummern
 * lückenlos aufsteigen; der Track-Tag nur, wenn jede Datei einen hat und er (je Disc) eindeutig ist.
 * Sonst entscheidet allein der Pfad. Gleichstände löst immer der Pfad.
 */
internal fun spurfolge(dateien: List<Pair<GefundeneDatei, AudioProbe>>): List<Pair<GefundeneDatei, AudioProbe>> {
    val pfad = compareBy(NATUERLICHE_REIHENFOLGE) { p: Pair<GefundeneDatei, AudioProbe> -> p.first.relPfad }
    val probes = dateien.map { it.second }

    val discs = probes.map { it.disc }
    val mitDisc = discs.all { it != null } && lueckenlos(discs.filterNotNull().distinct().sorted())
    val discSchluessel: (AudioProbe) -> Int = { if (mitDisc) it.disc!! else 0 }

    val mitTrack = probes.all { it.track != null } &&
        probes.groupBy(discSchluessel).values.all { gruppe -> gruppe.map { it.track }.toSet().size == gruppe.size }

    var vergleich: Comparator<Pair<GefundeneDatei, AudioProbe>> = compareBy { discSchluessel(it.second) }
    if (mitTrack) vergleich = vergleich.thenBy { it.second.track!! }
    return dateien.sortedWith(vergleich.then(pfad))
}

private fun lueckenlos(nummern: List<Int>): Boolean =
    nummern.isNotEmpty() && nummern.zipWithNext().all { (a, b) -> b - a <= 1 }

/**
 * Ruling 9; [probes] in Spurfolge. Jedes Kapitel wird auf die Dauer seiner Datei geklemmt; was danach
 * kürzer als [MIN_KAPITEL_SEKUNDEN] ist (auch ganz hinter dem Dateiende), fällt weg. `idx` bleibt lückenlos.
 */
private fun kapitelBauen(probes: List<AudioProbe>): List<KapitelZeile> {
    if (probes.isEmpty()) return emptyList()
    if (probes.size > 1 && probes.any { it.kapitel.isEmpty() }) return emptyList()
    val ergebnis = ArrayList<KapitelZeile>()
    var offset = 0.0
    for (p in probes) {
        for (k in p.kapitel) {
            val start = k.start.coerceIn(0.0, p.dauer)
            val ende = k.ende.coerceIn(start, p.dauer)
            if (ende - start < MIN_KAPITEL_SEKUNDEN) continue
            ergebnis += KapitelZeile(ergebnis.size, start + offset, ende + offset, k.titel)
        }
        offset += p.dauer
    }
    return ergebnis
}

/**
 * Buch-Metadaten aus den Tags einer Spur, Tag-Namen und Rangfolge wie ABS `setBookMetadataFromAudioMetaTags`
 * (Bücher) mit `tryGrabTags`: titel `album` vor `title`; autoren `artist` vor `album_artist` (wie ABS bei
 * Büchern; `album_artist` enthält oft den Sprecher, erst ABS-Podcasts nehmen ihn zuerst); Reihe
 * `series`/`show`/`mvnm` mit Teil aus `series-part`/`episode_id`/`mvin`/`part`, sonst `grouping`
 * (`"Name #2; Andere #3"`); beschreibung `description` vor `comment`; jahr aus `date`; sprache `language`;
 * genres `genre`. Bewusste Abweichungen: jahr ersatzweise aus `year` (ABS nur `date`) und sprecher
 * `narrator` vor `composer` (ABS kennt nur `composer`, siehe [sprecherAusNarratorErklaert]).
 * Werte sind schon getrimmt ([probeAusJson]).
 * Die Beschreibung ist roh und wird vor dem Speichern mit `htmlZuText` gewandelt (E4).
 */
internal fun metaAusTags(tags: Map<String, String>): Metadaten {
    val reihen = reiheAusTags(tags)
    return Metadaten(
        titel = tag(tags, "album", "talb", "tal") ?: tag(tags, "title", "tit2", "tt2"),
        untertitel = tag(tags, "subtitle", "tit3", "tt3"),
        autoren = namen(tag(tags, "artist", "tpe1", "tp1") ?: tag(tags, "albumartist", "album_artist", "album artist", "tpe2")),
        sprecher = namen(tag(tags, *NARRATOR_TAGS) ?: tag(tags, *COMPOSER_TAGS)),
        reihen = reihen,
        beschreibungHtml = tag(tags, "description", "desc") ?: tag(tags, "comment", "comm", "com"),
        isbn = tag(tags, "isbn"),
        asin = tag(tags, "asin", "audible_asin"),
        sprache = tag(tags, "language", "lang"),
        verlag = tag(tags, "publisher", "tpub", "tpb"),
        jahr = jahr(tag(tags, "date", "tyer", "tye") ?: tag(tags, "year")),
        genres = genres(tag(tags, "genre", "tcon", "tco")),
    )
}

private fun reiheAusTags(tags: Map<String, String>): List<Reihe> {
    val name = tag(tags, "series", "show", "mvnm")
    val teil = tag(tags, "series-part", "episode_id", "mvin", "part")
    if (name != null) {
        // Mehrere Reihen nur, wenn Name und Teil `;` enthalten und gleich viele Stücke haben (wie ABS).
        if (';' in name && teil != null && ';' in teil) {
            val namen = name.split(';').map { it.trim() }.filter { it.isNotEmpty() }
            val teile = teil.split(';').map { it.trim() }.filter { it.isNotEmpty() }
            if (namen.size > 1 && namen.size == teile.size) return namen.zip(teile) { n, t -> Reihe(n, t) }
        }
        return listOf(Reihe(name, teil))
    }
    val gruppe = tag(tags, "grouping", "grp1") ?: return emptyList()
    return gruppe.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { teil ->
        val treffer = Regex("^(.+?)\\s*#\\s*([^#\\s]+)$").find(teil)
        if (treffer != null) Reihe(treffer.groupValues[1].trim(), treffer.groupValues[2]) else Reihe(teil, null)
    }
}

private val NARRATOR_TAGS = arrayOf("narrator", "narratedby")
private val COMPOSER_TAGS = arrayOf("composer", "tcom", "tcm")

/**
 * Ob die Rangfolge `narrator` vor `composer` eine Sprecher-Abweichung erklärt: Liber hat genau die
 * narrator-Namen ([nativ]), ABS genau die composer-Namen ([abs], null = kein composer). Namen zerlegt wie
 * beim Scan und mit `", "` verbunden wie im Schattenbericht. Für den Schattenbericht.
 */
internal fun sprecherAusNarratorErklaert(tags: Map<String, String>, abs: String?, nativ: String?): Boolean {
    val eigen = namen(tag(tags, *NARRATOR_TAGS)).takeIf { it.isNotEmpty() } ?: return false
    val composer = namen(tag(tags, *COMPOSER_TAGS))
    if (eigen == composer) return false
    return nativ == eigen.joinToString(", ") && abs == composer.joinToString(", ").ifEmpty { null }
}

/** Getrennt an `;`, `/` und ` & `; getrimmt, leere und doppelte weg. */
private fun namen(wert: String?): List<String> =
    wert?.split(';', '/')?.flatMap { it.split(" & ") }
        ?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct().orEmpty()

/** Wie ABS `parseGenresString`: am ersten vorkommenden Trenner `/` bzw. `;`. */
private fun genres(wert: String?): List<String> {
    if (wert.isNullOrBlank()) return emptyList()
    val trenner = listOf("/", ";").firstOrNull { it in wert } ?: return listOf(wert.trim())
    return wert.split(trenner).map { it.trim() }.filter { it.isNotEmpty() }
}

/** `2019-05-01` oder `2019` → `2019`; ohne vierstellige Jahreszahl der Wert selbst. */
private fun jahr(wert: String?): String? =
    wert?.let { Regex("\\b(\\d{4})\\b").find(it)?.groupValues?.get(1) ?: it }
