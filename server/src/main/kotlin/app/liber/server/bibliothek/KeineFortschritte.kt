package app.liber.server.bibliothek

import app.liber.server.backend.Fortschritte
import app.liber.server.backend.NichtVerfuegbar
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen

/**
 * Fortschritt im Probebetrieb der eigenen Bibliothek: nichts gespeichert, Setzen antwortet 503.
 * Jede Methode prüft zuerst das Token ([Aufrufer.ich]); die Routen selbst prüfen nur, ob eines da ist.
 */
object KeineFortschritte : Fortschritte {
    override suspend fun alle(a: Aufrufer): List<Lesestand> {
        a.ich()
        return emptyList()
    }

    override suspend fun weiter(a: Aufrufer): List<Buch> {
        a.ich()
        return emptyList()
    }

    override suspend fun von(a: Aufrufer, id: String): Fortschritt? {
        a.ich()
        return null
    }

    override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? {
        a.ich()
        return null
    }

    override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) {
        a.ich()
        throw NichtVerfuegbar("Fortschritt im Probebetrieb nicht verfügbar")
    }
}
