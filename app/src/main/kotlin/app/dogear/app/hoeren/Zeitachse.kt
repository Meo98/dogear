package app.dogear.app.hoeren

import app.dogear.shared.Kapitel
import app.dogear.shared.Spur
import kotlin.math.roundToLong

/**
 * Rechnet zwischen der Buchzeit (Sekunden ab Buchanfang) und der Position in einer
 * einzelnen Spur (Index, Millisekunden) um. Eine Spurgrenze gehört zur folgenden Spur
 * (100.0 s bei Spuren à 100 s → Spur 1, 0 ms); nur das Buchende bleibt in der letzten Spur.
 */
class Zeitachse(private val spuren: List<Spur>, val kapitel: List<Kapitel>) {

    /** Gesamtdauer aus den Spuren. */
    val dauer: Double = spuren.lastOrNull()?.let { it.start + it.dauer } ?: kapitel.lastOrNull()?.ende ?: 0.0

    /** Spurindex und Position in ms für [sekunden]; ausserhalb des Buchs auf Anfang/Ende begrenzt. */
    fun zuSpur(sekunden: Double): Pair<Int, Long> {
        if (spuren.isEmpty()) return 0 to 0L
        val s = sekunden.coerceIn(0.0, dauer)
        val i = spuren.indexOfLast { it.start <= s }.coerceAtLeast(0)
        val spur = spuren[i]
        val ms = ((s - spur.start) * 1000).roundToLong().coerceIn(0L, (spur.dauer * 1000).roundToLong())
        return i to ms
    }

    /** Buchzeit in Sekunden für eine Position in Spur [spur]. */
    fun zuGesamt(spur: Int, positionMs: Long): Double {
        val sp = spuren.getOrNull(spur) ?: return 0.0
        return sp.start + positionMs / 1000.0
    }

    /** Kapitel, in dem [sekunden] liegt; vor dem Anfang das erste, ab dem Ende das letzte. */
    fun kapitelBei(sekunden: Double): Kapitel {
        if (kapitel.isEmpty()) return Kapitel(0, "", 0.0, dauer)
        return kapitel.lastOrNull { it.start <= sekunden } ?: kapitel.first()
    }
}
