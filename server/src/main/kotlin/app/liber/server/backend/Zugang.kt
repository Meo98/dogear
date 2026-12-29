package app.liber.server.backend

import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.nurAdmin
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.Rechte
import app.liber.server.konten.rechte

/**
 * Wer die eigene Bibliothek lesen darf und mit welchen Rechten (Task 13). [lesen] wirft [NichtAngemeldet]
 * bzw. [KeinZugriff] (403), wenn der Aufrufer nicht lesen darf; [rechte] liefert die wirksamen Rechte.
 */
interface Zugang {
    suspend fun lesen(a: Aufrufer)

    suspend fun rechte(a: Aufrufer): Rechte
}

/**
 * Hybrid (`nativ`+`abs`, E18): lesen nur ABS-Admins ([nurAdmin]); ein Admin hat alle Rechte, sonst gilt
 * [Rechte.KEINE]. Löschen bleibt dort 503 (siehe `NativeBibliothek.loeschen`).
 */
class AdminZugang(private val istAdmin: suspend (token: String) -> Boolean) : Zugang {
    override suspend fun lesen(a: Aufrufer) = a.nurAdmin(istAdmin)

    override suspend fun rechte(a: Aufrufer): Rechte {
        a.ich()
        return if (istAdmin(a.token)) Rechte.ALLE else Rechte.KEINE
    }
}

/** Eigene Konten (`nativ`+`eigen`): lesen darf jedes aktive Konto, die Rechte sind die des Kontos. */
class KontoZugang(private val konten: EigeneKonten) : Zugang {
    override suspend fun lesen(a: Aufrufer) {
        konten.konto(a)
    }

    override suspend fun rechte(a: Aufrufer): Rechte = konten.konto(a).rechte()
}
