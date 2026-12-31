package app.liber.server.fortschritt

import app.liber.server.backend.Fortschritte
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.lokalNeu
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ein Hörbuch mit weniger Rest als so viele Sekunden gilt als fertig (Spec «Fortschritt»). */
const val HOERBUCH_SCHLUSS_S = 10.0

/**
 * Der nächste eigene Stand nach [f] (Entscheid 10): die Regeln von [lokalNeu] («fertig» nur ausdrücklich, nie durch
 * ein normales Setzen gelöscht, «von vorn» setzt zurück, Locator höchstens 4096 Bytes), dazu Auto-Fertig für
 * Hörbücher: Rest unter [HOERBUCH_SCHLUSS_S] heisst fertig mit Anteil 1. Nie automatisch wieder unfertig.
 * `aktualisiert` ist Serveruhr und wächst je Zeile streng, auch wenn die Uhr steht oder zurückspringt.
 */
internal fun fortschrittNeu(alt: Lesestand?, id: String, f: FortschrittSetzen, jetzt: Long): Lesestand {
    val basis = lokalNeu(alt, id, f, jetzt)
    val aktualisiert = maxOf(jetzt, (alt?.aktualisiert ?: 0) + 1)
    val sekunden = f.sekunden
    val dauer = f.dauer
    val amEnde = !f.vonVorn && sekunden != null && sekunden.isFinite() && dauer != null && dauer.isFinite() && dauer > 0 &&
        dauer - sekunden < HOERBUCH_SCHLUSS_S
    return if (amEnde) {
        basis.copy(fertig = true, anteil = 1.0, fertigAm = alt?.fertigAm ?: jetzt, aktualisiert = aktualisiert)
    } else {
        basis.copy(aktualisiert = aktualisiert)
    }
}

/**
 * Libers Regel für «Weiter» (Spec «Fortschritt»): nicht fertig und angefangen (Sekunden oder Anteil > 0), nach
 * `aktualisiert` absteigend (bei Gleichstand bleibt die Folge von [staende]), nur Bücher aus [buecher]. Gibt die
 * Buch-IDs. Die Übernahme vergleicht damit die ABS-Liste (F12).
 */
internal fun weiterFolge(staende: List<Lesestand>, buecher: Set<String>): List<String> =
    staende.filter { !it.fertig && ((it.sekunden ?: 0.0) > 0 || it.anteil > 0) && it.buchId in buecher }
        .sortedByDescending { it.aktualisiert }
        .map { it.buchId }

/**
 * [Fortschritte] aus Libers eigener Tabelle `fortschritt` (unter `nativ` + `eigen`). Jede Methode lädt zuerst den
 * Aufrufer: Anmeldefehler (401, 429) gehen unverändert weiter. Online-Schreiben geht direkt durch, auch rückwärts;
 * die Sync-Regel für offline nachgereichte Stände bleibt in der App (Spec-Entscheid 2).
 */
class EigeneFortschritte(
    private val db: FortschrittDb,
    private val bib: BibliothekDb,
    private val uhr: () -> Long = System::currentTimeMillis,
) : Fortschritte {

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    override suspend fun alle(a: Aufrufer): List<Lesestand> {
        val ich = a.ich()
        return io { db.alle(ich.id) }
    }

    /** «Weiter»: nicht fertig und angefangen (Sekunden oder Anteil > 0), zuletzt geänderte zuerst, nur Bücher in `buch`. */
    override suspend fun weiter(a: Aufrufer): List<Buch> {
        val ich = a.ich()
        return io {
            val nachId = bib.alle().associateBy { it.id }
            weiterFolge(db.alle(ich.id), nachId.keys).map { nachId.getValue(it) }
        }
    }

    override suspend fun von(a: Aufrufer, id: String): Fortschritt? {
        val ich = a.ich()
        return io { db.von(ich.id, id) }?.let {
            Fortschritt(buchId = it.buchId, anteil = it.anteil, locator = it.locator, fertig = it.fertig, aktualisiert = it.aktualisiert, sekunden = it.sekunden)
        }
    }

    override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? {
        val ich = a.ich()
        return io { db.von(ich.id, id) }?.anteil
    }

    override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) {
        val ich = a.ich()
        io {
            if (bib.zeile(id) == null) throw NichtGefunden()
            db.aendern(ich.id, id, f.dauer) { alt -> fortschrittNeu(alt, id, f, uhr()) }
        }
    }
}
