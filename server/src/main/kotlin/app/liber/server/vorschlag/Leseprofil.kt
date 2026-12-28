package app.liber.server.vorschlag

import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.gelesen
import app.liber.server.bibliothek.zuKurz
import app.liber.shared.VerlaufEintrag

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

/** Bücher, zu denen der Benutzer einen gelesenen Stand hat, mit diesem Stand. */
private fun gelesene(buecher: List<Buch>, staende: List<Lesestand>): List<Pair<Buch, Lesestand>> {
    val nachId = staende.associateBy { it.buchId }
    return buecher.mapNotNull { b -> nachId[b.id]?.takeIf { it.gelesen() }?.let { b to it } }
}

/** Gewicht eines Buchs im Profil: fertig 2, angefangen 1. */
private fun Lesestand.gewicht(): Int = if (fertig) 2 else 1

fun leseprofil(buecher: List<Buch>, staende: List<Lesestand>): Leseprofil {
    val gelesen = gelesene(buecher, staende)

    val autorGewicht = linkedMapOf<String, Int>()
    val genres = linkedMapOf<String, Int>()
    // Reihenname -> (Gewicht, höchste Nummer)
    val reihen = linkedMapOf<String, Pair<Int, Double?>>()

    for ((b, s) in gelesen) {
        val w = s.gewicht()
        b.autoren.map { it.trim() }.filter { it.isNotEmpty() }.forEach { autorGewicht.merge(it, w, Int::plus) }
        b.genres.map { it.trim() }.filter { it.isNotEmpty() }.forEach { genres.merge(it, w, Int::plus) }
        // Nur die erste Reihe zählt; eine Folge, die keine endliche Zahl ist (auch «NaN»), heisst «ohne Nummer».
        val reihe = b.reihen.firstOrNull()
        val name = reihe?.name?.trim()?.takeIf { it.isNotEmpty() }
        if (name != null) {
            val nummer = reihe.folge?.toDoubleOrNull()?.takeIf { it.isFinite() }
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
fun verlauf(buecher: List<Buch>, staende: List<Lesestand>): List<VerlaufEintrag> =
    gelesene(buecher, staende)
        .sortedByDescending { (_, s) -> s.aktualisiert }
        .take(MAX_VERLAUF)
        .map { (b, s) ->
            VerlaufEintrag(
                buch = b.zuKurz(s.anteil),
                zuletzt = s.aktualisiert,
                fertigAm = if (s.fertig) s.fertigAm else null,
            )
        }
