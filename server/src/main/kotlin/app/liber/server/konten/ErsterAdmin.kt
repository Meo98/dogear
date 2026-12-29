package app.liber.server.konten

import app.liber.server.geheimDateiLesen
import org.slf4j.Logger
import java.nio.file.Path

private const val ERSTER_ADMIN_DATEI = "LIBER_ERSTER_ADMIN_DATEI"

private const val KEIN_KONTO =
    "LIBER_KONTEN=eigen, aber kein Konto in liber.db: Übernahme (Etappe 3) oder $ERSTER_ADMIN_DATEI"

/**
 * Start unter `LIBER_KONTEN=eigen` (E22): Gibt es schon Konten, passiert nichts (INFO, falls [datei] noch gesetzt
 * ist). Sonst legt es aus [datei] (`name:passwort`, getrennt am ersten `:`) einmalig ein Admin-Konto an; Name und
 * Passwort folgen denselben Regeln wie neue Konten. Ohne Konto und ohne gültige Datei bricht der Start mit
 * [IllegalStateException] ab. Der Inhalt der Datei steht nie im Log, auch nicht der Name.
 */
fun ersterAdminAnlegen(
    db: KontenDb,
    datei: Path?,
    log: Logger,
    credentialsDir: String? = System.getenv("CREDENTIALS_DIRECTORY"),
) {
    if (db.anzahl() > 0) {
        if (datei != null) log.info("{} ist gesetzt, aber es gibt schon Konten: ignoriert (kann weg)", ERSTER_ADMIN_DATEI)
        return
    }
    if (datei == null) throw IllegalStateException(KEIN_KONTO)
    val inhalt = geheimDateiLesen(datei, ERSTER_ADMIN_DATEI, log, credentialsDir) ?: throw IllegalStateException(KEIN_KONTO)
    val trenner = inhalt.indexOf(':')
    if (trenner < 0) {
        log.error("{} hat nicht die Form name:passwort", ERSTER_ADMIN_DATEI)
        throw IllegalStateException(KEIN_KONTO)
    }
    val name = inhalt.substring(0, trenner)
    val passwort = inhalt.substring(trenner + 1)
    // Nur die feste Regel-Meldung ins Log, nie Name oder Passwort.
    val fehler = nameFehler(name) ?: Passwoerter.passwortFehler(passwort)
    if (fehler != null) {
        log.error("{}: {}", ERSTER_ADMIN_DATEI, fehler)
        throw IllegalStateException(KEIN_KONTO)
    }
    db.anlegen(name, Passwoerter.hashen(passwort), KontoTyp.ADMIN, Rechte.ALLE)
    log.info("Erstes Admin-Konto aus {} angelegt; die Datei kann jetzt weg", ERSTER_ADMIN_DATEI)
}
