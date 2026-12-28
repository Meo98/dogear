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
 */
class Zeitplan(
    private val scanner: Scanner,
    private val uhrzeit: LocalTime,
    private val zone: ZoneId,
    private val scope: CoroutineScope,
    private val startVerzugMs: Long = 30_000,
) {
    fun starten(): Job = scope.launch(CoroutineName("liber-zeitplan")) {
        delay(startVerzugMs)
        scannen("Startscan")
        while (true) {
            val jetzt = ZonedDateTime.now(zone)
            val naechster = naechsterLauf(jetzt, uhrzeit)
            log.info("Nächster Vollscan {}", naechster)
            delay(Duration.between(jetzt, naechster).toMillis())
            scannen("Nächtlicher Vollscan")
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
