package app.liber.app.verwaltung

import app.liber.shared.Faehigkeit
import app.liber.shared.VerwaltungsRechte

/** Wie im Web: «Verwaltung» gibt es bei admin, ändern oder löschen. */
fun VerwaltungsRechte.irgendeinRecht(): Boolean = admin || aendern || loeschen

/**
 * Meldet der Server die Fähigkeit [f] (Werte aus [Faehigkeit])? Was er nicht meldet, zeigt die App nicht (kein 503
 * im Alltag). Ein älterer Server ohne Feld `faehigkeiten` liefert die Vorgabe: keine.
 */
fun VerwaltungsRechte.kann(f: String): Boolean = f in faehigkeiten

/** Abschnitt «Konten» der Verwaltung: nur Admins, nur unter eigenen Konten (wie im Web). */
fun VerwaltungsRechte.zeigtKonten(): Boolean = admin && kann(Faehigkeit.KONTEN)

/** Abschnitt «Ignoriert»: unter eigenen Konten mit Admin- oder Löschrecht (wie im Web). */
fun VerwaltungsRechte.zeigtIgnoriert(): Boolean = kann(Faehigkeit.IGNORIERLISTE) && (admin || loeschen)
