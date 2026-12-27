package app.dogear.app.hoeren

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource

/** true, wenn der Server eine Spur mit 401 abgelehnt hat: Sitzung ist abgelaufen, Wiedergabe stoppt. */
fun anmeldungAbgelaufen(e: PlaybackException): Boolean =
    generateSequence(e.cause) { it.cause }
        .any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode == 401 }

/** Meldung für die Oberfläche zu einem Wiedergabefehler. */
fun fehlerText(e: PlaybackException): String = when {
    anmeldungAbgelaufen(e) -> "Anmeldung abgelaufen"
    // 2000–2999: Ein-/Ausgabe (Netz weg, Zeitüberschreitung, HTTP-Fehler, ...)
    e.errorCode in 2000..2999 -> "Server nicht erreichbar"
    else -> "Wiedergabe nicht möglich"
}
