package app.liber.server.konten

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.geheimDateiLesen
import app.liber.server.geheimDateiWarnen
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `LIBER_ERSTER_ADMIN_DATEI` und die Rechte-Warnung für Geheimdateien (E22, E24). */
class ErsterAdminTest {

    private val ordner: Path = Files.createTempDirectory("liber-ea")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = KontenDb(anfrageDb)

    /** Eigener Logger je Test, mit Mitschnitt statt Ausgabe. */
    private val logger = (LoggerFactory.getLogger("test.ErsterAdmin.${System.nanoTime()}") as Logger).apply { isAdditive = false }
    private val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }.also { logger.addAppender(it) }

    private val meldungen get() = mitschnitt.list.map { it.formattedMessage }

    /** Kein `CREDENTIALS_DIRECTORY` (null): die Tests hängen nie von der Umgebung ab. */
    private val ohneCredentials: String? = null

    @AfterTest
    fun aufraeumen() {
        logger.detachAppender(mitschnitt)
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private var nummer = 0

    /** Jede Datei mit eigenem Namen, damit mehrere nebeneinander bestehen. */
    private fun datei(inhalt: String, rechte: String = "rw-------", unter: Path = ordner): Path {
        Files.createDirectories(unter)
        val p = unter.resolve("geheim-${nummer++}")
        Files.writeString(p, inhalt)
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(rechte))
        return p
    }

    @Test
    fun legtGenauEinenAdminAn() {
        val d = datei("admin1:geheim-admin1\n")
        ersterAdminAnlegen(db, d, logger, ohneCredentials)
        val konto = db.alle().single()
        assertEquals("admin1", konto.name)
        assertEquals(KontoTyp.ADMIN, konto.typ)
        assertTrue(konto.aktiv)
        assertTrue(Passwoerter.pruefen("geheim-admin1", db.nachName("admin1")!!.second))
        // Inhalt der Datei nie im Log.
        assertFalse(meldungen.any { "geheim-admin1" in it || "admin1" in it }, meldungen.toString())

        // Zweiter Start: bleibt bei einem Konto, Hinweis, dass die Datei noch gesetzt ist.
        ersterAdminAnlegen(db, d, logger, ohneCredentials)
        assertEquals(1, db.anzahl())
        assertTrue(meldungen.any { "LIBER_ERSTER_ADMIN_DATEI" in it && "ignoriert" in it }, meldungen.toString())
        // Ohne Datei: mit Konto einfach nichts.
        ersterAdminAnlegen(db, null, logger, ohneCredentials)
        assertEquals(1, db.anzahl())
    }

    @Test
    fun passwortDarfDoppelpunktEnthalten() {
        ersterAdminAnlegen(db, datei("admin1:geheim:admin1"), logger, ohneCredentials)
        assertTrue(Passwoerter.pruefen("geheim:admin1", db.nachName("admin1")!!.second))
    }

    @Test
    fun ohneKontoUndOhneGueltigeDateiBrichtAb() {
        val erwartet = "LIBER_KONTEN=eigen, aber kein Konto in liber.db: Übernahme (Etappe 3) oder LIBER_ERSTER_ADMIN_DATEI"
        for (d in listOf(
            null,
            ordner.resolve("gibt-es-nicht"),
            datei("admin1:kurz"),
            datei("admin1"),
            datei(":geheim-admin1"),
            datei("admin 1:geheim-admin1"),
            datei(" \n"),
        )) {
            val e = assertFailsWith<IllegalStateException>("Datei $d") { ersterAdminAnlegen(db, d, logger, ohneCredentials) }
            assertEquals(erwartet, e.message)
            assertEquals(0, db.anzahl())
        }
        // Weder Name noch Passwort im Log (nur die festen Regel-Meldungen).
        assertFalse(meldungen.any { "geheim-admin1" in it || "admin1" in it || "admin 1" in it }, meldungen.toString())
        assertTrue(meldungen.any { "Passwort zu kurz" in it }, meldungen.toString())
    }

    @Test
    fun keineRechteWarnungUnterCredentialsDirectory() {
        val credentials = ordner.resolve("credentials")
        val d = datei("admin1:geheim-admin1", "rw-r--r--", unter = credentials)
        assertEquals("admin1:geheim-admin1", geheimDateiLesen(d, "LIBER_ERSTER_ADMIN_DATEI", logger, credentials.toString()))
        assertTrue(meldungen.none { "lesbar" in it }, meldungen.toString())

        // Ausserhalb (anderer Ordner) warnt es; ohne CREDENTIALS_DIRECTORY ebenso.
        val draussen = datei("admin1:geheim-admin1", "rw-r--r--", unter = ordner.resolve("anderswo"))
        geheimDateiLesen(draussen, "LIBER_ERSTER_ADMIN_DATEI", logger, credentials.toString())
        assertEquals(1, meldungen.count { "LIBER_ERSTER_ADMIN_DATEI" in it && "lesbar" in it }, meldungen.toString())
        geheimDateiLesen(d, "LIBER_ERSTER_ADMIN_DATEI", logger, ohneCredentials)
        assertEquals(2, meldungen.count { "lesbar" in it }, meldungen.toString())

        // Ein Nachbarordner mit gleichem Präfix (`credentials-x`) liegt nicht darunter.
        val nachbar = datei("admin1:geheim-admin1", "rw-r--r--", unter = ordner.resolve("credentials-x"))
        geheimDateiLesen(nachbar, "LIBER_ERSTER_ADMIN_DATEI", logger, credentials.toString())
        assertEquals(3, meldungen.count { "lesbar" in it }, meldungen.toString())
    }

    @Test
    fun keineRechteWarnungUnterRunCredentials() {
        // Nur der Pfad zählt: `/run/credentials/…` gilt auch ohne gesetztes CREDENTIALS_DIRECTORY als geschützt.
        assertFalse(geheimDateiWarnen(Path.of("/run/credentials/liber.service/erster-admin"), ohneCredentials))
        assertTrue(geheimDateiWarnen(Path.of("/run/credentialsx/erster-admin"), ohneCredentials))
        assertTrue(geheimDateiWarnen(Path.of("/var/lib/liber/erster-admin"), ohneCredentials))
        assertFalse(geheimDateiWarnen(Path.of("/srv/creds/x"), "/srv/creds"))
    }

    @Test
    fun meldungNenntDieVariable() {
        // E24-Wortlaut: der Lese-Schlüssel heisst im Log nicht mehr «Admin-Token».
        geheimDateiLesen(datei("x".repeat(4097)), "ABS_ADMIN_TOKEN_FILE", logger, ohneCredentials)
        assertTrue(meldungen.any { "ABS_ADMIN_TOKEN_FILE" in it && "Bytes" in it }, meldungen.toString())
        assertTrue(meldungen.none { "Admin-Token" in it }, meldungen.toString())
    }
}
