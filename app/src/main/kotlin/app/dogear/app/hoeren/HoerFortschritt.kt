package app.dogear.app.hoeren

import app.dogear.app.daten.ApiFehler
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

/** Abstand der Speicherungen während der Wiedergabe. */
internal const val SPEICHER_ABSTAND_MS = 15_000L

/** Schutzzeit nach dem Start eines Hörbuchs, in der nie gespeichert wird. */
internal const val START_SCHUTZ_MS = 5_000L

/** So knapp vor dem Ende gilt ein fertig gehörtes Buch als «am Schluss» und beginnt von vorn (wie ABS: 10 s). */
internal const val SCHLUSS_S = 10.0

/** Nach so langer Pause fragt ▶ zuerst den Server, ob anderswo weitergehört wurde. */
internal const val PAUSE_PRUEFEN_AB_MS = 60_000L

/** Mehr als so viel muss der fremde Stand abweichen, damit dorthin gesprungen wird. */
internal const val FREMD_ABWEICHUNG_S = 5.0

/**
 * Startposition aus dem Server-Stand: von vorn nur, wenn das Buch fertig ist und am Schluss
 * steht; sonst an der gespeicherten Position (auch bei von Hand als fertig markierten Büchern).
 */
internal fun startSekunden(stand: Fortschritt?, dauer: Double): Double {
    val s = stand?.sekunden ?: return 0.0
    return if (stand.fertig && s >= dauer - SCHLUSS_S) 0.0 else s
}

/** Ergebnis des Fortschritt-Lesens vor dem Start. */
internal sealed interface StartStand {
    data class Bei(val sekunden: Double) : StartStand

    /** Fortschritt nicht lesbar: nicht abspielen, sonst würde bei 0 begonnen und das überschrieben. */
    data object NichtLesbar : StartStand
}

/** Liest den Fortschritt über [lesen] (null = keiner vorhanden). Abgelaufene Anmeldung geht weiter. */
internal suspend fun startStand(dauer: Double, lesen: suspend () -> Fortschritt?): StartStand {
    val stand = try {
        lesen()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiFehler.AnmeldungAbgelaufen) {
        throw e
    } catch (e: Exception) {
        return StartStand.NichtLesbar
    }
    return StartStand.Bei(startSekunden(stand, dauer))
}

/** true, wenn das Buch so lange pausiert war, dass vor ▶ der Server-Stand geholt wird; null = lief nicht/pausiert nicht. */
internal fun standPruefen(pausiertMs: Long?): Boolean = pausiertMs != null && pausiertMs > PAUSE_PRUEFEN_AB_MS

/**
 * Wurde anderswo weitergehört? Liefert die Position des Server-Stands, wenn er sich um mehr als
 * 5 s von [zuletztGespeichertSek] (letzter eigener Save bzw. Ladestand) UND von [lokal] unterscheidet;
 * sonst null. Der Zeitstempel zählt bewusst nicht: Uhrabweichung darf nicht auf den eigenen
 * älteren Stand zurückspringen lassen. Anderswo fertig gehört zählt nicht (das Ende springt nicht).
 */
internal fun fremdeSekunden(server: Fortschritt?, zuletztGespeichertSek: Double?, lokal: Double): Double? {
    val s = server?.sekunden ?: return null
    if (server.fertig) return null
    if (abs(s - lokal) <= FREMD_ABWEICHUNG_S) return null
    if (zuletztGespeichertSek != null && abs(s - zuletztGespeichertSek) <= FREMD_ABWEICHUNG_S) return null
    return s
}

/** So lange nach der Übernahme eines fremden Stands gilt der Seek auf dessen Position nicht als Sprung. */
internal const val UEBERNAHME_FENSTER_MS = 2_000L

/** Mehr als so weit zurück gilt ein Sprung als ausdrückliche Aktion (−30 s nicht, Kapitel zurück schon). */
internal const val AUSDRUECKLICH_ZURUECK_S = 31.0

/** true, wenn der Sprung von [von] nach [nach] so weit zurückgeht, dass er den Server-Stand ersetzen soll. */
internal fun ausdruecklichZurueck(von: Double, nach: Double): Boolean = von - nach > AUSDRUECKLICH_ZURUECK_S

/**
 * Entscheidet, wann die Hörposition zum Server geht: alle 15 s während der Wiedergabe,
 * sofort bei Pause, Sprung und Beenden – aber nie in den ersten 5 s nach dem Start
 * (eine frische Wiedergabe meldet anfangs Positionen, die noch nicht stimmen).
 *
 * Eine Instanz gilt für ein Hörbuch; sie wird beim Start angelegt. [scope] darf beim
 * Beenden des Dienstes nicht abgebrochen werden, sonst geht die letzte Position verloren.
 * Gespeichert wird immer der neueste Stand; schlägt das Speichern fehl, versucht es der
 * nächste Anlass nochmals.
 *
 * [startSekunden] ist die Position, mit der das Buch geladen wurde; danach zählen die Sekunden
 * der letzten erfolgreichen eigenen Speicherung ([zuletztGespeichertSek]).
 */
class HoerFortschritt(
    /** Speichert über den Fortschritt-Weg; [ausdruecklich] markiert einen weiten Sprung zurück. */
    private val speichern: suspend (FortschrittSetzen, ausdruecklich: Boolean) -> Unit,
    private val uhr: () -> Long,
    private val scope: CoroutineScope,
    startSekunden: Double? = null,
) {
    /** [fertig] nur, wenn die letzte Spur zu Ende gespielt hat. */
    private data class Stand(val sekunden: Double, val dauer: Double, val fertig: Boolean = false)

    /** Sekunden des neuesten Stands, den dieses Gerät kennt: Ladestand, letzter erfolgreicher Save oder übernommener fremder Stand. */
    @Volatile var zuletztGespeichertSek: Double? = startSekunden
        private set

    private val start = uhr()
    private var letzterAnlass = start
    private val sperre = Mutex()

    @Volatile private var aktuell: Stand? = null

    /**
     * Zähler der weiten Sprünge zurück; solange er über [gespeicherterSprung] liegt, wartet einer auf
     * eine gelungene Speicherung (auch über die Schutzzeit hinweg). [gespeicherterSprung] nur unter [sperre].
     */
    @Volatile private var sprungNr = 0
    private var gespeicherterSprung = 0

    /** Ziel und Zeitpunkt der letzten Übernahme eines fremden Stands; der folgende Seek darauf gilt nicht als Sprung. */
    @Volatile private var uebernommenZiel: Double? = null
    @Volatile private var uebernommenUm = 0L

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

    /** Letzte Spur zu Ende gespielt: als fertig speichern (nur hier geht fertig=true mit). */
    fun ende(dauer: Double) {
        if (dauer <= 0.0) return
        aktuell = Stand(dauer, dauer, fertig = true)
        jetztSpeichern()
    }

    /** Ein fremder Server-Stand bei [sekunden] wurde übernommen. */
    fun standUebernommen(sekunden: Double) {
        zuletztGespeichertSek = sekunden
        uebernommenZiel = sekunden
        uebernommenUm = uhr()
    }

    /** Gesprungen (Kapitel, ±30 s, Regler) von [vonSekunden] nach [nachSekunden] (Gesamtzeit). */
    fun sprung(vonSekunden: Double, nachSekunden: Double) {
        // Das programmatische Springen auf einen übernommenen fremden Stand ist keine Handlung des Nutzers.
        val uebernommen = uebernommenZiel?.takeIf {
            uhr() - uebernommenUm <= UEBERNAHME_FENSTER_MS && abs(nachSekunden - it) <= 1.0
        }
        uebernommenZiel = null
        if (uebernommen == null && ausdruecklichZurueck(vonSekunden, nachSekunden)) sprungNr++
        jetztSpeichern()
    }

    /**
     * Dienst endet oder App wird weggewischt. Liefert den Speicher-Job (null in der Schutzzeit),
     * damit der Dienst kurz darauf warten kann.
     */
    fun beenden(): Job? = jetztSpeichern()

    /** Gestartete Speicher-Jobs, damit [abwarten] auch ein schon laufendes Speichern abdeckt. */
    private val jobs = java.util.concurrent.ConcurrentLinkedQueue<Job>()

    /** Wartet, bis alle bisher angestossenen Speicherungen durch sind (z. B. vor dem Zurücksetzen). */
    suspend fun abwarten() {
        jobs.toList().forEach { it.join() }
    }

    private fun jetztSpeichern(): Job? {
        val jetzt = uhr()
        if (jetzt - start < START_SCHUTZ_MS) return null
        letzterAnlass = jetzt
        jobs.removeAll { it.isCompleted }
        return scope.launch {
            sperre.withLock {
                val stand = aktuell ?: return@withLock
                if (stand == gespeichert) return@withLock
                val nr = sprungNr
                try {
                    speichern(alsAnfrage(stand), nr != gespeicherterSprung)
                    // Nur als erledigt merken, was mitging; ein inzwischen neuer Sprung bleibt offen.
                    gespeicherterSprung = nr
                    gespeichert = stand
                    zuletztGespeichertSek = stand.sekunden
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Netz weg oder Serverfehler: der nächste Anlass versucht es nochmals.
                }
            }
        }.also { jobs.add(it) }
    }

    private fun alsAnfrage(s: Stand): FortschrittSetzen {
        val anteil = (s.sekunden / s.dauer).coerceIn(0.0, 1.0)
        // Nie false: ABS würde ein fertiges Buch sonst auf 0 zurücksetzen. Sonst null: ABS
        // markiert selbst bei < 10 s Rest als fertig und hebt es auf, wenn mehr übrig ist.
        return FortschrittSetzen(
            anteil = anteil,
            locator = null,
            fertig = if (s.fertig) true else null,
            sekunden = s.sekunden,
            dauer = s.dauer,
        )
    }
}
