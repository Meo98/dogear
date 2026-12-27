package app.dogear.app.hoeren

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** Letzte Sekunden vor dem Stopp, in denen die Lautstärke von 1 auf 0 fällt. */
internal const val RAMPE_MS = 10_000L

private const val TAKT_MS = 250L

/** Läuft die Abfrage über das Kapitelende hinaus, aber höchstens so weit, gilt es als natürlicher Durchlauf. */
private const val DURCHLAUF_SEK = 2.0

/**
 * Schlaftimer: pausiert nach einer Zeit oder am Kapitelende. In den letzten 10 s sinkt die
 * Lautstärke von 1 auf 0, dann kommt [aufStopp] und die Lautstärke geht zurück auf 1.
 *
 * [uhr] liefert Millisekunden (monoton). Im Kapitelende-Modus gibt [positionGeaendert] den Takt vor;
 * ein Sprung in ein anderes Kapitel verschiebt das Ziel auf dessen Ende.
 */
class Schlaftimer(
    private val uhr: () -> Long,
    private val scope: CoroutineScope,
    private val aufStopp: () -> Unit,
    private val lautstaerke: (Float) -> Unit,
) {
    private val _restMs = MutableStateFlow<Long?>(null)

    /** Verbleibende Zeit bis zum Stopp; `null`, wenn kein Timer läuft (oder das Kapitelende noch nicht bekannt ist). */
    val restMs: StateFlow<Long?> = _restMs.asStateFlow()

    private val _kapitelendeAktiv = MutableStateFlow(false)

    /** Der Timer wartet auf das Kapitelende. */
    val kapitelendeAktiv: StateFlow<Boolean> = _kapitelendeAktiv.asStateFlow()

    private var auftrag: Job? = null
    private var kapitelEnde = 0.0

    /** Stoppt nach [n] Minuten. */
    fun minuten(n: Int) {
        zuruecksetzen()
        val ende = uhr() + n * 60_000L
        _restMs.value = n * 60_000L
        auftrag = scope.launch {
            while (true) {
                val rest = ende - uhr()
                if (rest <= 0) {
                    abschliessen()
                    return@launch
                }
                _restMs.value = rest
                rampe(rest)
                delay(minOf(TAKT_MS, rest))
            }
        }
    }

    /** Stoppt am Ende des Kapitels, das bei [ende] (Sekunden ab Buchanfang) aufhört. */
    fun kapitelende(ende: Double) {
        zuruecksetzen()
        kapitelEnde = ende
        _kapitelendeAktiv.value = true
    }

    /** Bricht ab und stellt die Lautstärke wieder her. */
    fun aus() {
        val warAktiv = auftrag != null || _kapitelendeAktiv.value
        zuruecksetzen()
        if (warAktiv) lautstaerke(1f)
    }

    /** Neue Abspielposition samt Ende des dort laufenden Kapitels; nur im Kapitelende-Modus von Belang. */
    fun positionGeaendert(sekunden: Double, kapitelEnde: Double) {
        if (!_kapitelendeAktiv.value) return
        if (kapitelEnde != this.kapitelEnde) {
            val ueberschritten = sekunden - this.kapitelEnde
            if (ueberschritten >= 0 && ueberschritten <= DURCHLAUF_SEK) {
                // Die Wiedergabe ist gerade ins nächste Kapitel gelaufen: Ziel erreicht.
                abschliessen()
                return
            }
            // Gesprungen: das Ziel ist das Ende des neuen Kapitels.
            this.kapitelEnde = kapitelEnde
        }
        val rest = ((this.kapitelEnde - sekunden) * 1000).toLong()
        if (rest <= 0) {
            abschliessen()
            return
        }
        _restMs.value = rest
        rampe(rest)
    }

    private fun rampe(restMs: Long) {
        if (restMs < RAMPE_MS) lautstaerke(restMs.toFloat() / RAMPE_MS)
    }

    private fun abschliessen() {
        lautstaerke(0f)
        aufStopp()
        lautstaerke(1f)
        zuruecksetzen()
    }

    private fun zuruecksetzen() {
        auftrag?.cancel()
        auftrag = null
        _kapitelendeAktiv.value = false
        _restMs.value = null
    }
}

/**
 * Speist den Kapitelende-Modus mit der Abspielposition. Die Wiedergabe-Verbindung wird nur
 * beobachtet, solange der Modus aktiv ist, damit sonst nichts im Takt abgefragt wird.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Schlaftimer.kapitelendeVerfolgen(scope: CoroutineScope, zustand: Flow<WiedergabeZustand>) {
    scope.launch {
        kapitelendeAktiv
            .flatMapLatest { aktiv -> if (aktiv) zustand else emptyFlow() }
            .collect { z ->
                if (z.kapitel.isEmpty()) return@collect
                positionGeaendert(z.sekunden, ansicht(z).kapitel.ende)
            }
    }
}
