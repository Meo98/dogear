package app.liber.server.backend

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsBibliothek
import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFortschritte
import app.liber.server.abs.AbsKonten
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import io.ktor.server.application.ApplicationCall
import java.nio.file.Path

/** Woher Bibliothek und Fortschritt kommen: Audiobookshelf oder Libers eigene Bibliothek. */
enum class BackendArt { ABS, NATIV }

/**
 * Woher Konten und Fortschritt unter `LIBER_BACKEND=nativ` kommen (LIBER_KONTEN, E22): [ABS] ist der Hybrid
 * wie 0.9.0, [EIGEN] nimmt Konten, Tokens und Fortschritt aus `liber.db`. Unter `abs` ohne Wirkung.
 */
enum class KontenArt { ABS, EIGEN }

/** Benutzername oder Passwort falsch (nicht: Anmeldung abgelaufen). */
class AnmeldungAbgelehnt : Exception()

/** Funktion gerade nicht verfügbar (503, mit [meldung] für den Nutzer). */
class NichtVerfuegbar(meldung: String) : Exception(meldung)

/** Angemeldet, aber für diese Funktion nicht freigegeben (403, mit [meldung] für den Nutzer). */
class KeinZugriff(meldung: String) : Exception(meldung)

/** Eingabe des Clients unbrauchbar, z. B. ein zu langer Locator (422, mit [meldung] für den Nutzer). */
class UngueltigeEingabe(meldung: String) : Exception(meldung)

internal const val ZU_VIELE_VERSUCHE = "Zu viele Versuche – bitte später noch einmal"

/** Anmeldebremse greift (429 mit `Retry-After`); [bisMs] ist das Ende der Sperre in Serverzeit (ms). */
class ZuVieleVersuche(val bisMs: Long) : Exception(ZU_VIELE_VERSUCHE)

/** Die Aktion passt nicht mehr zum aktuellen Stand, z. B. ein Eintrag fehlt doch nicht (409, mit [meldung] für den Nutzer). */
class Konflikt(meldung: String) : Exception(meldung)

/** Buch, Datei oder Spur gibt es nicht (404). */
class NichtGefunden(meldung: String = "Nicht gefunden") : Exception(meldung)

/** Token unbekannt, widerrufen, im falschen Format oder Konto gesperrt (401 «Anmeldung abgelaufen»). */
class NichtAngemeldet : Exception("Anmeldung abgelaufen")

/**
 * Woher eine Anmeldung kommt: [ip] für die Anmeldebremse (siehe `clientIp()`), [geraet] als Name des Tokens
 * (User-Agent, Entscheid 4). Unter ABS ohne Wirkung.
 */
data class Herkunft(val ip: String, val geraet: String) {
    companion object {
        val UNBEKANNT = Herkunft("", "Unbekanntes Gerät")
    }
}

/** Anmeldung und Benutzer zum Token. */
interface Konten {
    /** Wirft [AnmeldungAbgelehnt] bei falschen Zugangsdaten. */
    suspend fun anmelden(benutzer: String, passwort: String, herkunft: Herkunft = Herkunft.UNBEKANNT): AnmeldeAntwort

    suspend fun ich(token: String): Ich

    /** true, wenn Liber die Tokens selbst ausgibt und widerruft (eigene Konten), false unter ABS. */
    val eigeneTokens: Boolean get() = false

    /** Widerruft den Token des Aufrufers; unter ABS ohne Wirkung. */
    suspend fun abmelden(a: Aufrufer) {}

    /** Benutzer zum Token-Hash einer Web-Sitzung (Entscheid 3); ohne eigene Tokens nie angemeldet. */
    suspend fun ichAusVerweis(hash: String): Ich = throw NichtAngemeldet()
}

/** Bücher, Dateien und Streams; jede Methode nur im Namen des [Aufrufer]s. */
interface Bibliothek {
    suspend fun buecher(a: Aufrufer): List<Buch>

    suspend fun buch(a: Aufrufer, id: String): Buch

    /** Jedes Wort muss vorkommen, Reihenfolge egal. */
    suspend fun suchen(a: Aufrufer, q: String): List<Buch>

    suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt

    /** Realer Pfad der Buchdatei, geprüft: liegt unter `medienDir`. */
    suspend fun dateipfad(a: Aufrufer, id: String): Path

    suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall)

    /** E-Book-Datei; `Range` kommt aus [call]. */
    suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall)

    /** Audiodatei der Spur [index]; `Range` kommt aus [call]. */
    suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall)

    /** Löscht das Buch samt Dateien; false = keine Berechtigung. */
    suspend fun loeschen(a: Aufrufer, id: String): Boolean

    suspend fun scanAnstossen(a: Aufrufer)
}

/** Lesestände des Aufrufers. */
interface Fortschritte {
    suspend fun alle(a: Aufrufer): List<Lesestand>

    /** «Weiterlesen», schon sortiert. */
    suspend fun weiter(a: Aufrufer): List<Buch>

    suspend fun von(a: Aufrufer, id: String): Fortschritt?

    /** Anteil für die Detailansicht: Nur Anmeldefehler gehen weiter, alles andere heisst null. */
    suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double?

    suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen)
}

/** Die drei Teile, mit denen die Routen sprechen. */
class Backend(
    val art: BackendArt,
    val konten: Konten,
    val bibliothek: Bibliothek,
    val fortschritte: Fortschritte,
) {
    companion object {
        /** Alles über Audiobookshelf, wie bis 0.8.0. */
        fun abs(abs: AbsClient, einst: Einstellungen): Backend =
            Backend(BackendArt.ABS, AbsKonten(abs), AbsBibliothek(abs, einst), AbsFortschritte(abs))
    }
}
