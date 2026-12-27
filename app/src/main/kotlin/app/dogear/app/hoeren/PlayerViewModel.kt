package app.dogear.app.hoeren

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.shared.Kapitel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Was der Player anzeigt, abgeleitet aus dem [WiedergabeZustand]; alle Zeiten in Sekunden. */
data class PlayerAnsicht(
    val buchId: String?,
    val titel: String,
    val autor: String?,
    val laeuft: Boolean,
    val tempo: Float,
    val fehler: String?,
    val kapitelListe: List<Kapitel>,
    /** Kapitel an der aktuellen Position; ohne Kapitelliste ein Kapitel über das ganze Buch. */
    val kapitel: Kapitel,
    val kapitelIndex: Int,
    val kapitelTitel: String,
    /** Position im Kapitel. */
    val kapitelSekunden: Double,
    val kapitelDauer: Double,
    /** Reglerstellung 0..1 über das Kapitel. */
    val reglerAnteil: Float,
    /** Restzeit des ganzen Buchs. */
    val restGesamt: Double,
)

fun ansicht(z: WiedergabeZustand): PlayerAnsicht {
    val k = if (z.kapitel.isEmpty()) {
        Kapitel(0, "", 0.0, z.dauer)
    } else {
        z.kapitel.lastOrNull { it.start <= z.sekunden } ?: z.kapitel.first()
    }
    val laenge = k.ende - k.start
    val imKapitel = (z.sekunden - k.start).coerceIn(0.0, maxOf(laenge, 0.0))
    return PlayerAnsicht(
        buchId = z.buchId,
        titel = z.titel,
        autor = z.autor,
        laeuft = z.laeuft,
        tempo = z.tempo,
        fehler = z.fehler,
        kapitelListe = z.kapitel,
        kapitel = k,
        kapitelIndex = z.kapitel.indexOf(k).coerceAtLeast(0),
        kapitelTitel = k.titel,
        kapitelSekunden = imKapitel,
        kapitelDauer = laenge,
        reglerAnteil = if (laenge > 0) (imKapitel / laenge).toFloat() else 0f,
        restGesamt = (z.dauer - z.sekunden).coerceAtLeast(0.0),
    )
}

/** Buchzeit für eine Reglerstellung [anteil] (0..1) innerhalb von [kapitel]. */
fun reglerZuBuchzeit(kapitel: Kapitel, anteil: Float): Double =
    kapitel.start + (kapitel.ende - kapitel.start) * anteil.toDouble().coerceIn(0.0, 1.0)

/** «2:14 h übrig» ab einer Stunde, sonst «14 min übrig». */
fun restzeitText(sekunden: Double): String {
    val min = (sekunden / 60).toInt().coerceAtLeast(0)
    return if (min >= 60) "${min / 60}:${(min % 60).toString().padStart(2, '0')} h übrig" else "$min min übrig"
}

/** «3:05» bzw. «1:02:03». */
fun zeitText(sekunden: Double): String {
    val s = sekunden.toLong().coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${r.toString().padStart(2, '0')}" else "$m:${r.toString().padStart(2, '0')}"
}

val TEMPI = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
val SCHLAFTIMER_MINUTEN = listOf(15, 30, 45, 60)

class PlayerViewModel(private val wiedergabe: WiedergabeVerbindung, val schlaftimer: Schlaftimer) : ViewModel() {
    val zustand: StateFlow<PlayerAnsicht> = wiedergabe.zustand
        .map { ansicht(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ansicht(wiedergabe.zustand.value))

    fun abspielenPause() = wiedergabe.abspielenPause()
    fun nochmals() = wiedergabe.nochmals()
    fun vor30() = wiedergabe.vor30()
    fun zurueck30() = wiedergabe.zurueck30()
    fun tempo(f: Float) = wiedergabe.tempo(f)
    fun kapitel(index: Int) = wiedergabe.kapitel(index)

    fun naechstesKapitel() = kapitel(zustand.value.kapitelIndex + 1)

    /** Wie bei Musik-Apps: kurz nach dem Kapitelanfang geht es zum vorigen, sonst an den Anfang. */
    fun vorigesKapitel() {
        val a = zustand.value
        kapitel(if (a.kapitelSekunden > 3.0) a.kapitelIndex else a.kapitelIndex - 1)
    }

    fun reglerLoslassen(anteil: Float) = wiedergabe.springen(reglerZuBuchzeit(zustand.value.kapitel, anteil))

    fun schlaftimerMinuten(n: Int) = schlaftimer.minuten(n)
    fun schlaftimerKapitelende() {
        val a = zustand.value
        if (a.kapitelListe.isNotEmpty()) schlaftimer.kapitelende(a.kapitel.ende)
    }
    fun schlaftimerAus() = schlaftimer.aus()

    class Fabrik(private val wiedergabe: WiedergabeVerbindung, private val schlaftimer: Schlaftimer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = PlayerViewModel(wiedergabe, schlaftimer) as T
    }
}
