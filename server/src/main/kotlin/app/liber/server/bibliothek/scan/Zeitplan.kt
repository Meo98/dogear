package app.liber.server.bibliothek.scan

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.scan.Zeitplan")

/**
 * Der nächste Zeitpunkt [uhrzeit] nach [jetzt]: heute, wenn er noch bevorsteht, sonst morgen. Genau zur
 * Uhrzeit gilt der heutige als vorbei. Fällt [uhrzeit] in eine Zeitumstellungslücke, schiebt
 * `ZonedDateTime.with` sie um die Lücke nach hinten (02:30 → 03:30 am Umstellungstag im März).
 */
fun naechsterLauf(jetzt: ZonedDateTime, uhrzeit: LocalTime): ZonedDateTime {
    val heute = jetzt.with(uhrzeit)
    return if (heute.isAfter(jetzt)) heute else jetzt.plusDays(1).with(uhrzeit)
}

/**
 * Täglicher Vollscan um [uhrzeit] in [zone], dazu einer [startVerzugMs] nach dem Start (Ruling 19). Beide sind
 * inkrementell; gleichzeitige Läufe verhindert die Sperre im [Scanner]. Beendet wird über [scope].
 *
 * Geschlafen wird in Abschnitten von höchstens [abschnittMs] (1 h); nach jedem wird die Restzeit an der Wanduhr
 * neu gemessen. So verschiebt ein Standby oder eine Uhrkorrektur den Lauf höchstens um einen Abschnitt, und ein
 * verpasster Lauf (Rechner schlief über die Uhrzeit) startet gleich nach dem Aufwachen.
 */
class Zeitplan(
    private val scanner: Scanner,
    private val uhrzeit: LocalTime,
    private val zone: ZoneId,
    private val scope: CoroutineScope,
    private val startVerzugMs: Long = 30_000,
) {
    /** Test-Naht: die Wanduhr. */
    internal var jetzt: () -> ZonedDateTime = { ZonedDateTime.now(zone) }

    /** Längster Schlafabschnitt, nach dem die Restzeit neu gemessen wird. */
    internal var abschnittMs: Long = 3_600_000

    private var job: Job? = null

    /** Startet den Plan; ein zweiter Aufruf, solange er läuft, gibt denselben [Job] zurück. */
    @Synchronized
    fun starten(): Job {
        job?.takeIf { it.isActive }?.let { return it }
        return scope.launch(CoroutineName("liber-zeitplan")) {
            delay(startVerzugMs)
            scannen("Startscan")
            while (true) {
                val naechster = naechsterLauf(jetzt(), uhrzeit)
                log.info("Nächster Vollscan {}", naechster)
                warten(naechster)
                scannen("Nächtlicher Vollscan")
            }
        }.also { job = it }
    }

    /** Schläft bis [ziel], in Abschnitten von höchstens [abschnittMs]. */
    private suspend fun warten(ziel: ZonedDateTime) {
        while (true) {
            val rest = Duration.between(jetzt(), ziel).toMillis()
            if (rest <= 0) return
            delay(minOf(rest, abschnittMs))
        }
    }

    private suspend fun scannen(was: String) {
        try {
            log.info("{} fertig: {}", was, scanner.vollscan())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("$was fehlgeschlagen", e)
        }
    }
}
