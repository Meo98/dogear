package app.liber.server.verwaltung.anbieter

import app.liber.server.backend.NichtVerfuegbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Erste Pause ohne `Retry-After` (Entscheid 17); jede weitere verdoppelt sich. */
private const val BACKOFF_START_MS = 15L * 60 * 1000

/** Längste Pause, auch mit `Retry-After`. */
private const val BACKOFF_MAX_MS = 6L * 3600 * 1000

/**
 * Sucht bei einem Anbieter: zuerst im [cache] (30 Tage), sonst beim Anbieter (höchstens [zeitlimitMs]).
 * Abfragen an denselben Anbieter laufen nacheinander (nur Einzelabfragen, eine gleiche Suche trifft danach
 * den Cache).
 *
 * Antwortet ein Anbieter 429 oder 403, pausiert er im Speicher (Entscheid 17): `Retry-After` (Sekunden
 * oder Datum), sonst 15 min, bei jedem weiteren Mal doppelt, höchstens 6 h; ein Erfolg setzt zurück.
 * Während der Pause gibt es kein HTTP, nur [NichtVerfuegbar] mit [ANBIETER_BREMST]. Netz, Zeitlimit,
 * andere Status und kaputtes JSON werden zu [AnbieterFehler]. Geloggt werden nur Name und Status.
 */
class AnbieterDienst(
    anbieter: List<Anbieter>,
    private val cache: AnbieterCache,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val zeitlimitMs: Long = ANBIETER_ZEITLIMIT_MS,
) {
    private val log = LoggerFactory.getLogger(AnbieterDienst::class.java)

    private val nachName: Map<String, Anbieter> = anbieter.associateBy { it.name }
    private val sperren: Map<String, Mutex> = nachName.mapValues { Mutex() }

    /** Pause bis [bis] (Serveruhr), [stufe] = Anzahl Bremsungen in Folge. */
    private data class Bremse(val bis: Long, val stufe: Int)

    private val bremsen = HashMap<String, Bremse>()

    init {
        require(nachName.size == anbieter.size) { "Anbieter-Namen doppelt" }
    }

    /** Namen der eingerichteten Anbieter. */
    val namen: Set<String> get() = nachName.keys

    suspend fun suchen(name: String, titel: String, autor: String): List<AnbieterTreffer> {
        val a = nachName[name] ?: throw IllegalArgumentException("Unbekannter Anbieter")
        val schluessel = AnbieterCache.schluessel(titel, autor)
        cache.holen(name, schluessel)?.let { return it }
        return sperren.getValue(name).withLock {
            // Wer gewartet hat, findet die gleiche Suche vielleicht schon im Cache.
            cache.holen(name, schluessel)?.let { return@withLock it }
            if (synchronized(bremsen) { bremsen[name]?.bis?.let { uhr() < it } } == true) {
                throw NichtVerfuegbar(ANBIETER_BREMST)
            }
            val treffer = abfragen(a, titel, autor).asSequence().fertig()
            synchronized(bremsen) { bremsen.remove(name) }
            cache.ablegen(name, schluessel, treffer)
            treffer
        }
    }

    private suspend fun abfragen(a: Anbieter, titel: String, autor: String): List<AnbieterTreffer> {
        try {
            return withTimeoutOrNull(zeitlimitMs) { a.suchen(titel, autor) } ?: run {
                log.warn("Anbieter {}: keine Antwort in {} ms", a.name, zeitlimitMs)
                throw AnbieterFehler(null)
            }
        } catch (e: AnbieterFehler) {
            if (e.status == 429 || e.status == 403) {
                val pause = bremsen(a.name, e.retryAfter)
                log.warn("Anbieter {} bremst ({}), Pause {} s", a.name, e.status, pause / 1000)
                throw NichtVerfuegbar(ANBIETER_BREMST)
            }
            log.warn("Anbieter {}: unbrauchbare Antwort ({})", a.name, e.status ?: "kein JSON oder zu gross")
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nur der Typ: Meldungen des HTTP-Clients enthalten die URL samt Key.
            log.warn("Anbieter {} nicht erreichbar ({})", a.name, e::class.simpleName)
            throw AnbieterFehler(null)
        }
    }

    /** Setzt die nächste Pause für [name] und gibt ihre Länge in ms zurück. */
    private fun bremsen(name: String, retryAfter: String?): Long = synchronized(bremsen) {
        val jetzt = uhr()
        val stufe = (bremsen[name]?.stufe ?: 0) + 1
        val pause = (wartenAus(retryAfter, jetzt) ?: (BACKOFF_START_MS shl minOf(stufe - 1, 10)))
            .coerceIn(1_000, BACKOFF_MAX_MS)
        bremsen[name] = Bremse(jetzt + pause, stufe)
        pause
    }

    /** `Retry-After` als Sekunden oder HTTP-Datum, in ms ab [jetzt]; null, wenn fehlend oder unlesbar. */
    private fun wartenAus(kopf: String?, jetzt: Long): Long? {
        val k = kopf?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        k.toLongOrNull()?.let { return if (it >= 0) it * 1000 else null }
        return runCatching { ZonedDateTime.parse(k, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - jetzt }
            .getOrNull()?.takeIf { it > 0 }
    }
}
