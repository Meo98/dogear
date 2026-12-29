package app.liber.server.backend

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsBibliothek
import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFortschritte
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import io.ktor.server.application.ApplicationCall
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

private val log = LoggerFactory.getLogger("app.liber.server.backend.Hybrid")

/**
 * Die Weiche je Aufrufer (E19, ersetzt das 403 aus E18 bis Etappe 2): Wer in ABS Admin ist ([istAdmin],
 * gecachte Rechte), bekommt die eigene Bibliothek; alle anderen Konten lesen unverändert über ABS weiter.
 * Zuerst wird das Token geprüft ([Aufrufer.ich], sonst 401), erst dann das Recht.
 *
 * Solange die eigene Bibliothek nicht bereit ist ([nativBereit] false: kein Lese-Schlüssel für die ID-Übernahme oder
 * erster Vollscan noch nicht fertig), bekommen auch Admins den ABS-Weg (Fix-Welle C, I3). Das steht einmal je Wechsel im Log
 * (WARN beim Ausweichen, INFO zurück), nicht bei jeder Anfrage.
 */
internal class Weiche(
    private val istAdmin: suspend (token: String) -> Boolean,
    private val nativBereit: suspend () -> Boolean = { true },
) {
    private val ausgewichen = AtomicBoolean(false)

    suspend fun nativ(a: Aufrufer): Boolean {
        a.ich()
        if (!istAdmin(a.token)) return false
        if (!nativBereit()) {
            if (ausgewichen.compareAndSet(false, true)) {
                log.warn("Eigene Bibliothek nicht bereit (kein ABS_ADMIN_TOKEN_FILE oder erster Vollscan nicht fertig): Admins lesen über ABS")
            }
            return false
        }
        if (ausgewichen.compareAndSet(true, false)) log.info("Eigene Bibliothek bereit: Admins lesen wieder aus ihr")
        return true
    }
}

/** [Bibliothek] je Aufrufer: [nativ] für Admins, [abs] für alle anderen (siehe [Weiche]). */
class HybridBibliothek(
    private val nativ: Bibliothek,
    private val abs: Bibliothek,
    istAdmin: suspend (token: String) -> Boolean,
    nativBereit: suspend () -> Boolean = { true },
) : Bibliothek {
    private val weiche = Weiche(istAdmin, nativBereit)

    private suspend fun weg(a: Aufrufer): Bibliothek = if (weiche.nativ(a)) nativ else abs

    override suspend fun buecher(a: Aufrufer): List<Buch> = weg(a).buecher(a)

    override suspend fun buch(a: Aufrufer, id: String): Buch = weg(a).buch(a, id)

    override suspend fun suchen(a: Aufrufer, q: String): List<Buch> = weg(a).suchen(a, q)

    override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt = weg(a).hoerbuch(a, id)

    override suspend fun dateipfad(a: Aufrufer, id: String): Path = weg(a).dateipfad(a, id)

    override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = weg(a).coverAusliefern(a, id, call)

    override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = weg(a).dateiAusliefern(a, id, call)

    override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) =
        weg(a).spurAusliefern(a, id, index, call)

    override suspend fun loeschen(a: Aufrufer, id: String): Boolean = weg(a).loeschen(a, id)

    /**
     * Ein Admin (nativ) stösst zusätzlich den ABS-Scan mit seinem Token an: ABS legt das Item an (für Inhalte nur
     * lesend), damit die ID-Übernahme greift; scheitert das, läuft der eigene Scan trotzdem (Review Fix-Welle C, I1).
     */
    override suspend fun scanAnstossen(a: Aufrufer) {
        if (!weiche.nativ(a)) return abs.scanAnstossen(a)
        try {
            abs.scanAnstossen(a)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("ABS-Scan nicht angestossen ({}): eigener Scan läuft trotzdem", e.toString())
        }
        nativ.scanAnstossen(a)
    }
}

/** [Fortschritte] je Aufrufer: [nativ] für Admins, [abs] für alle anderen (siehe [Weiche]). */
class HybridFortschritte(
    private val nativ: Fortschritte,
    private val abs: Fortschritte,
    istAdmin: suspend (token: String) -> Boolean,
    nativBereit: suspend () -> Boolean = { true },
) : Fortschritte {
    private val weiche = Weiche(istAdmin, nativBereit)

    private suspend fun weg(a: Aufrufer): Fortschritte = if (weiche.nativ(a)) nativ else abs

    override suspend fun alle(a: Aufrufer): List<Lesestand> = weg(a).alle(a)

    override suspend fun weiter(a: Aufrufer): List<Buch> = weg(a).weiter(a)

    override suspend fun von(a: Aufrufer, id: String): Fortschritt? = weg(a).von(a, id)

    override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = weg(a).anteilFuerDetail(a, id)

    override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = weg(a).setzen(a, id, f)
}

/**
 * Das NATIV-Backend [nativ] als Hybrid (E19): Anmeldung bleibt bei [nativ], Bibliothek und Fortschritt gehen
 * je Aufrufer an die eigene Bibliothek (Admins) oder an Audiobookshelf. Ein ABS-Backend bleibt unverändert.
 * [nativBereit] siehe [Weiche] (I3).
 */
fun hybridBauen(
    nativ: Backend,
    abs: AbsClient,
    einst: Einstellungen,
    istAdmin: suspend (token: String) -> Boolean,
    nativBereit: suspend () -> Boolean = { true },
): Backend {
    if (nativ.art != BackendArt.NATIV) return nativ
    return Backend(
        BackendArt.NATIV,
        nativ.konten,
        HybridBibliothek(nativ.bibliothek, AbsBibliothek(abs, einst), istAdmin, nativBereit),
        HybridFortschritte(nativ.fortschritte, AbsFortschritte(abs), istAdmin, nativBereit),
    )
}
