package app.liber.app.verwaltung

import app.liber.shared.VerwaltungsRechte

/** Wie im Web: «Verwaltung» gibt es bei admin, ändern oder löschen. */
fun VerwaltungsRechte.irgendeinRecht(): Boolean = admin || aendern || loeschen
