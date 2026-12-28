package app.liber.server.bibliothek

import app.liber.server.backend.Fortschritte
import app.liber.server.backend.NichtVerfuegbar
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen

/**
 * Fortschritt im Probebetrieb der eigenen Bibliothek: nichts gespeichert, Setzen antwortet 503.
 * Jede Methode prüft zuerst Token und Admin-Recht ([nurAdmin], E18); die Routen prüfen nur, ob ein Token da ist.
 */
class KeineFortschritte(private val istAdmin: suspend (token: String) -> Boolean) : Fortschritte {
    override suspend fun alle(a: Aufrufer): List<Lesestand> {
        a.nurAdmin(istAdmin)
        return emptyList()
    }

    override suspend fun weiter(a: Aufrufer): List<Buch> {
        a.nurAdmin(istAdmin)
        return emptyList()
    }

    override suspend fun von(a: Aufrufer, id: String): Fortschritt? {
        a.nurAdmin(istAdmin)
        return null
    }

    override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? {
        a.nurAdmin(istAdmin)
        return null
    }

    override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) {
        a.nurAdmin(istAdmin)
        throw NichtVerfuegbar("Fortschritt im Probebetrieb nicht verfügbar")
    }
}
