package app.dogear.server.vorschlag

import app.dogear.server.abs.AbsFortschritt
import app.dogear.server.abs.AbsItem
import app.dogear.server.abs.anteil
import app.dogear.server.abs.zuKurz
import app.dogear.shared.VerlaufEintrag

/** Höchste gelesene Nummer einer Reihe; null, wenn kein gelesener Band eine Nummer trägt. */
data class ReihenStand(val name: String, val hoechsteNummer: Double?)

/** Was der Benutzer liest: Lieblingsautoren, Reihen und Genre-Rohtexte (mit Gewicht). */
data class Leseprofil(
    val autoren: List<String>,
    val reihen: List<ReihenStand>,
    val genres: Map<String, Int>,
)

private const val MAX_AUTOREN = 3
private const val MAX_REIHEN = 3
private const val MAX_VERLAUF = 100
private val reiheMitNummer = Regex("^(.*?)(?: #([0-9.]+))?$")

private fun AbsFortschritt.gelesen(): Boolean = progress > 0 || (ebookProgress ?: 0.0) > 0 || isFinished

/** Items, zu denen der Benutzer Fortschritt hat, mit ihrem Fortschrittseintrag. */
private fun gelesene(items: List<AbsItem>, fortschritt: List<AbsFortschritt>): List<Pair<AbsItem, AbsFortschritt>> {
    val nachId = fortschritt.filter { it.libraryItemId != null }.associateBy { it.libraryItemId!! }
    return items.mapNotNull { item -> nachId[item.id]?.takeIf { it.gelesen() }?.let { item to it } }
}

/** Gewicht eines Buchs im Profil: fertig 2, angefangen 1. */
private fun AbsFortschritt.gewicht(): Int = if (isFinished) 2 else 1

fun leseprofil(items: List<AbsItem>, fortschritt: List<AbsFortschritt>): Leseprofil {
    val gelesen = gelesene(items, fortschritt)

    val autorGewicht = linkedMapOf<String, Int>()
    val genres = linkedMapOf<String, Int>()
    // Reihenname -> (Gewicht, höchste Nummer)
    val reihen = linkedMapOf<String, Pair<Int, Double?>>()

    for ((item, f) in gelesen) {
        val w = f.gewicht()
        val meta = item.media.metadata
        meta.authorName?.split(", ")?.map { it.trim() }?.filter { it.isNotEmpty() }?.forEach {
            autorGewicht.merge(it, w, Int::plus)
        }
        meta.genres.map { it.trim() }.filter { it.isNotEmpty() }.forEach { genres.merge(it, w, Int::plus) }
        val roh = meta.seriesName?.substringBefore(", ")?.trim()?.takeIf { it.isNotEmpty() }
        if (roh != null) {
            val m = reiheMitNummer.matchEntire(roh)
            val name = m?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: roh
            val nummer = m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
            reihen.merge(name, w to nummer) { alt, neu ->
                val hoechste = listOfNotNull(alt.second, neu.second).maxOrNull()
                (alt.first + neu.first) to hoechste
            }
        }
    }

    return Leseprofil(
        autoren = autorGewicht.entries.sortedByDescending { it.value }.take(MAX_AUTOREN).map { it.key },
        reihen = reihen.entries.sortedByDescending { it.value.first }.take(MAX_REIHEN)
            .map { ReihenStand(it.key, it.value.second) },
        genres = genres,
    )
}

/** Verlauf: alles mit Fortschritt oder fertig, neueste zuerst, höchstens 100. */
fun verlauf(items: List<AbsItem>, fortschritt: List<AbsFortschritt>): List<VerlaufEintrag> =
    gelesene(items, fortschritt)
        .sortedByDescending { (_, f) -> f.lastUpdate }
        .take(MAX_VERLAUF)
        .map { (item, f) ->
            VerlaufEintrag(
                buch = item.zuKurz(f.anteil()),
                zuletzt = f.lastUpdate,
                fertigAm = if (f.isFinished) f.finishedAt else null,
            )
        }
