package app.liber.server

import app.liber.server.anfrage.AnfrageDb
import app.liber.shared.Art
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Umzug der Anfragen-DB von `dogear.db` (bis 0.6.0) nach `liber.db`. */
class DatenbankUmzugTest {

    private fun inhalt(p: Path) = Files.readString(p)

    @Test
    fun alteDatenbankWirdSamtWalUndShmUmbenannt() {
        val dir = Files.createTempDirectory("liber-umzug")
        Files.writeString(dir.resolve("dogear.db"), "db")
        Files.writeString(dir.resolve("dogear.db-wal"), "wal")
        Files.writeString(dir.resolve("dogear.db-shm"), "shm")

        val pfad = anfragenDbPfad(dir)

        assertEquals(dir.resolve("liber.db"), pfad)
        assertEquals("db", inhalt(dir.resolve("liber.db")))
        assertEquals("wal", inhalt(dir.resolve("liber.db-wal")))
        assertEquals("shm", inhalt(dir.resolve("liber.db-shm")))
        assertFalse(Files.exists(dir.resolve("dogear.db")))
        assertFalse(Files.exists(dir.resolve("dogear.db-wal")))
        assertFalse(Files.exists(dir.resolve("dogear.db-shm")))
    }

    @Test
    fun vorhandeneLiberDbGewinntUndAltesBleibtLiegen() {
        val dir = Files.createTempDirectory("liber-umzug")
        Files.writeString(dir.resolve("dogear.db"), "alt")
        Files.writeString(dir.resolve("liber.db"), "neu")

        assertEquals(dir.resolve("liber.db"), anfragenDbPfad(dir))
        assertEquals("neu", inhalt(dir.resolve("liber.db")))
        assertEquals("alt", inhalt(dir.resolve("dogear.db")))
    }

    @Test
    fun ohneAlteDatenbankPassiertNichts() {
        val dir = Files.createTempDirectory("liber-umzug")
        assertEquals(dir.resolve("liber.db"), anfragenDbPfad(dir))
        assertFalse(Files.exists(dir.resolve("liber.db")))
    }

    @Test
    fun abgebrochenerUmzugWirdBeimNaechstenStartFertig() {
        // Absturz nach dem WAL, vor der Hauptdatei: WAL liegt schon unter neuem Namen.
        val dir = Files.createTempDirectory("liber-umzug")
        Files.writeString(dir.resolve("dogear.db"), "db")
        Files.writeString(dir.resolve("liber.db-wal"), "wal")

        anfragenDbPfad(dir)

        assertEquals("db", inhalt(dir.resolve("liber.db")))
        assertEquals("wal", inhalt(dir.resolve("liber.db-wal")))
        assertFalse(Files.exists(dir.resolve("dogear.db")))
    }

    @Test
    fun gescheiterterUmzugLegtKeineLeereDbAn() {
        // Ziel «liber.db-wal» ist ein nicht leerer Ordner: das Verschieben scheitert.
        val dir = Files.createTempDirectory("liber-umzug")
        Files.writeString(dir.resolve("dogear.db"), "db")
        Files.writeString(dir.resolve("dogear.db-wal"), "wal")
        Files.createDirectories(dir.resolve("liber.db-wal").resolve("voll"))

        assertEquals(null, anfragenDbPfad(dir))
        assertFalse(Files.exists(dir.resolve("liber.db")))
        assertEquals("db", inhalt(dir.resolve("dogear.db")))
        assertEquals("wal", inhalt(dir.resolve("dogear.db-wal")))
    }

    @Test
    fun anfragenNurImWalUeberstehenDenUmzug() {
        // Echte SQLite-Datei mit Daten nur im WAL (wie nach einem harten Stopp des alten Dienstes).
        val alt = Files.createTempDirectory("liber-umzug-alt")
        val db = AnfrageDb(alt.resolve("dogear.db"))
        db.verbindung.createStatement().use { it.execute("PRAGMA wal_autocheckpoint = 0") }
        db.anlegen("u1", "hardcover:1", "Momo", listOf("Michael Ende"), Art.BUCH, "sm1")
        val dir = Files.createTempDirectory("liber-umzug")
        for (endung in listOf("", "-wal", "-shm")) {
            val quelle = alt.resolve("dogear.db$endung")
            if (Files.exists(quelle)) Files.copy(quelle, dir.resolve("dogear.db$endung"))
        }
        db.close()
        assertTrue(Files.size(dir.resolve("dogear.db-wal")) > 0, "Testvoraussetzung: Daten liegen im WAL")

        AnfrageDb(anfragenDbPfad(dir)!!).use { neu ->
            assertEquals(listOf("Momo"), neu.fuerBenutzer("u1").map { it.titel })
        }
    }
}
