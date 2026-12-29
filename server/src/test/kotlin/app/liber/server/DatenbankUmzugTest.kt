package app.liber.server

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.web.WebSitzung
import app.liber.server.web.WebSitzungen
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

    @Test
    fun version6Auf7BehaeltAnfragen() {
        // Echte v6-Datei, erzeugt mit dem Stand vor Schema 7 (AnfrageDb + WebSitzungen + Rohdaten in allen Tabellen).
        val dir = Files.createTempDirectory("liber-v6")
        val pfad = dir.resolve("liber.db")
        javaClass.getResourceAsStream("/db/liber-v6.db")!!.use { Files.copy(it, pfad) }

        AnfrageDb(pfad).use { db ->
            fun wert(sql: String): String? = db.verbindung.createStatement().use { st ->
                st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
            }
            assertEquals("12", wert("PRAGMA user_version"))
            assertEquals("1", wert("PRAGMA foreign_keys"))
            assertEquals(listOf("Momo"), db.fuerBenutzer("u1").map { it.titel })
            val sitzungen = WebSitzungen(db, uhr = { 1_766_000_000_000 })
            assertEquals(WebSitzung("TEST-TOKEN", "u1"), sitzungen.aufloesen("vbQ1rRkWzjHeThGqhJgeKuLUhXul_w6Es4YNddf1uOo"))
            assertEquals(setOf("src1"), db.gesperrte("u1", "hardcover:1"))
            assertEquals("fantasy", wert("SELECT schluessel FROM lieblingsgenre WHERE benutzer = 'u1'"))
            assertEquals("{}", wert("SELECT json FROM vorschlag_cache WHERE benutzer = 'u1'"))
            assertEquals("k1", wert("SELECT schluessel FROM aufloesung"))
            assertEquals("/x/cover.jpg", wert("SELECT pfad FROM cover WHERE id = 'c1'"))
            for (tabelle in listOf("wurzel", "buch", "buch_person", "buch_reihe", "datei", "spur", "kapitel", "ignoriert", "buch_fts")) {
                assertEquals(tabelle, wert("SELECT name FROM sqlite_master WHERE name = '$tabelle'"), "Tabelle $tabelle fehlt")
            }
        }
        // Zweites Öffnen: nichts doppelt, Version bleibt.
        AnfrageDb(pfad).use { db ->
            assertEquals(1, db.fuerBenutzer("u1").size)
            assertEquals(12, db.verbindung.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { it.getInt(1) } })
        }
    }

    @Test
    fun abgebrochenerUmzugAuf7LaesstVersion6Stehen() {
        // Eine fremde Tabelle «buch» ohne fehlt_seit lässt die Migration mittendrin scheitern (Index auf fehlt_seit).
        val dir = Files.createTempDirectory("liber-v6-kaputt")
        val pfad = dir.resolve("liber.db")
        javaClass.getResourceAsStream("/db/liber-v6.db")!!.use { Files.copy(it, pfad) }
        java.sql.DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { it.execute("CREATE TABLE buch (id TEXT PRIMARY KEY)") }
        }

        assertTrue(runCatching { AnfrageDb(pfad) }.isFailure, "Migration muss scheitern")

        java.sql.DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            fun wert(sql: String): String? = c.createStatement().use { st ->
                st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
            }
            assertEquals("6", wert("PRAGMA user_version"))
            assertEquals(null, wert("SELECT name FROM sqlite_master WHERE name = 'wurzel'"), "wurzel kam vor dem Fehler und ist zurückgerollt")
            assertEquals("Momo", wert("SELECT titel FROM anfrage"))
        }
    }
}
