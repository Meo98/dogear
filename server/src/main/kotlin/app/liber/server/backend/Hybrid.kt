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
import java.nio.file.Path

/**
 * Die Weiche je Aufrufer (E19, ersetzt das 403 aus E18 bis Etappe 2): Wer in ABS Admin ist ([istAdmin],
 * gecachte Rechte), bekommt die eigene Bibliothek; alle anderen Konten lesen unverändert über ABS weiter.
 * Zuerst wird das Token geprüft ([Aufrufer.ich], sonst 401), erst dann das Recht.
 */
internal class Weiche(private val istAdmin: suspend (token: String) -> Boolean) {
    suspend fun nativ(a: Aufrufer): Boolean {
        a.ich()
        return istAdmin(a.token)
    }
}

/** [Bibliothek] je Aufrufer: [nativ] für Admins, [abs] für alle anderen (siehe [Weiche]). */
class HybridBibliothek(
    private val nativ: Bibliothek,
    private val abs: Bibliothek,
    istAdmin: suspend (token: String) -> Boolean,
) : Bibliothek {
    private val weiche = Weiche(istAdmin)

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

    override suspend fun scanAnstossen(a: Aufrufer) = weg(a).scanAnstossen(a)
}

/** [Fortschritte] je Aufrufer: [nativ] für Admins, [abs] für alle anderen (siehe [Weiche]). */
class HybridFortschritte(
    private val nativ: Fortschritte,
    private val abs: Fortschritte,
    istAdmin: suspend (token: String) -> Boolean,
) : Fortschritte {
    private val weiche = Weiche(istAdmin)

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
 */
fun hybridBauen(nativ: Backend, abs: AbsClient, einst: Einstellungen, istAdmin: suspend (token: String) -> Boolean): Backend {
    if (nativ.art != BackendArt.NATIV) return nativ
    return Backend(
        BackendArt.NATIV,
        nativ.konten,
        HybridBibliothek(nativ.bibliothek, AbsBibliothek(abs, einst), istAdmin),
        HybridFortschritte(nativ.fortschritte, AbsFortschritte(abs), istAdmin),
    )
}
