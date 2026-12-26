package app.dogear.app.ui

import app.dogear.app.daten.ApiFehler
import kotlin.coroutines.cancellation.CancellationException

/** Ladezustand eines Bildschirms. */
sealed interface Laden<out T> {
    object Laeuft : Laden<Nothing>
    data class Fertig<T>(val wert: T) : Laden<T>
    data class Fehler(val text: String) : Laden<Nothing>
}

/** Führt den Aufruf aus; Api-Fehler werden zur Meldung, alles andere läuft weiter nach oben. */
suspend fun <T> ladeAls(block: suspend () -> T): Laden<T> =
    try {
        Laden.Fertig(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiFehler) {
        Laden.Fehler(e.message ?: "Unbekannter Fehler")
    }
