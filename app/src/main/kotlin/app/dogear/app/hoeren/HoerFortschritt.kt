package app.dogear.app.hoeren

import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/** Abstand der Speicherungen während der Wiedergabe. */
internal const val SPEICHER_ABSTAND_MS = 15_000L

/** Schutzzeit nach dem Start eines Hörbuchs, in der nie gespeichert wird. */
internal const val START_SCHUTZ_MS = 5_000L

/** Ab diesem Anteil gilt ein Hörbuch als fertig gehört. */
internal const val FERTIG_AB = 0.98

/**
 * Entscheidet, wann die Hörposition zum Server geht: alle 15 s während der Wiedergabe,
 * sofort bei Pause, Sprung und Beenden – aber nie in den ersten 5 s nach dem Start
 * (eine frische Wiedergabe meldet anfangs Positionen, die noch nicht stimmen).
 *
 * Eine Instanz gilt für ein Hörbuch; sie wird beim Start angelegt. [scope] darf beim
 * Beenden des Dienstes nicht abgebrochen werden, sonst geht die letzte Position verloren.
 * Gespeichert wird immer der neueste Stand; schlägt das Speichern fehl, versucht es der
 * nächste Anlass nochmals.
 */
class HoerFortschritt(
    private val speichern: suspend (FortschrittSetzen) -> Unit,
    private val uhr: () -> Long,
    private val scope: CoroutineScope,
) {
    private data class Stand(val sekunden: Double, val dauer: Double)

    private val start = uhr()
    private var letzterAnlass = start
    private val sperre = Mutex()

    @Volatile private var aktuell: Stand? = null

    /** Zuletzt erfolgreich gespeicherter Stand; nur unter [sperre] gelesen und geschrieben. */
    private var gespeichert: Stand? = null

    /** Neue Abspielposition; während der Wiedergabe wird alle 15 s gespeichert. */
    fun position(sekunden: Double, dauer: Double, laeuft: Boolean) {
        if (dauer <= 0.0 || sekunden.isNaN()) return
        aktuell = Stand(sekunden.coerceIn(0.0, dauer), dauer)
        if (laeuft && uhr() - letzterAnlass >= SPEICHER_ABSTAND_MS) jetztSpeichern()
    }

    /** Wiedergabe angehalten oder gestoppt. */
    fun pause() {
        jetztSpeichern()
    }

    /** Gesprungen (Kapitel, ±30 s, Regler). */
    fun sprung() {
        jetztSpeichern()
    }

    /**
     * Dienst endet oder App wird weggewischt. Liefert den Speicher-Job (null in der Schutzzeit),
     * damit der Dienst kurz darauf warten kann.
     */
    fun beenden(): Job? = jetztSpeichern()

    private fun jetztSpeichern(): Job? {
        val jetzt = uhr()
        if (jetzt - start < START_SCHUTZ_MS) return null
        letzterAnlass = jetzt
        return scope.launch {
            sperre.withLock {
                val stand = aktuell ?: return@withLock
                if (stand == gespeichert) return@withLock
                try {
                    speichern(alsAnfrage(stand))
                    gespeichert = stand
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Netz weg oder Serverfehler: der nächste Anlass versucht es nochmals.
                }
            }
        }
    }

    private fun alsAnfrage(s: Stand): FortschrittSetzen {
        val anteil = (s.sekunden / s.dauer).coerceIn(0.0, 1.0)
        // Nie false: ABS würde ein fertiges Buch sonst auf 0 zurücksetzen.
        return FortschrittSetzen(
            anteil = anteil,
            locator = null,
            fertig = if (anteil >= FERTIG_AB) true else null,
            sekunden = s.sekunden,
            dauer = s.dauer,
        )
    }
}
