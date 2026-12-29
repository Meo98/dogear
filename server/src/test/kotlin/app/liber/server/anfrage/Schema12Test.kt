package app.liber.server.anfrage

import app.liber.server.bibliothek.BibliothekDb
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Schema 12 (Etappe 2, Task 1): Konten, Tokens, Fortschritt, Anbieter-Cache, Ignorierliste mit Wurzel und
 * `buch` mit Teilindex statt `UNIQUE (wurzel, relpfad)`. Die v11-Datei `/db/liber-v11.db` ist mit dem Stand
 * vor Schema 12 erzeugt (leer); die Tests füllen sie roh per JDBC wie eine echte Bestands-DB.
 */
class Schema12Test {

    private val ordner = Files.createTempDirectory("liber-schema12")
    private val frisch = ordner.resolve("frisch.db")

    private fun <T> AnfrageDb.mit(block: (Connection) -> T): T = synchronized(this) { block(verbindung) }

    private fun Connection.wert(sql: String): String? = createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
    }

    private fun Connection.zahl(sql: String): Long = wert(sql)!!.toLong()

    private fun Connection.los(vararg sql: String) = createStatement().use { st -> sql.forEach { st.execute(it) } }

    /** Kopie der leeren v11-Datei, roh befüllt mit [befuellen]. */
    private fun v11(befuellen: Connection.() -> Unit): Path {
        val pfad = ordner.resolve("liber-v11.db")
        javaClass.getResourceAsStream("/db/liber-v11.db")!!.use { Files.copy(it, pfad) }
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.los("PRAGMA foreign_keys = ON")
            assertEquals("11", c.wert("PRAGMA user_version"), "Testvoraussetzung: v11")
            c.befuellen()
        }
        return pfad
    }

    private fun Connection.buch(nr: Long, id: String, wurzel: Long, relpfad: String, fehltSeit: Long? = null) = los(
        "INSERT INTO buch (nr, id, wurzel, relpfad, ist_datei, format, titel, hinzugefuegt, geaendert, gescannt, fehlt_seit) " +
            "VALUES ($nr, '$id', $wurzel, '$relpfad', 1, 'epub', 'Titel $id', 1, 2, 3, ${fehltSeit ?: "NULL"})",
    )

    private fun Connection.benutzer(id: String, name: String) = los(
        "INSERT INTO benutzer (id, name, name_klein, pw_hash, typ, erstellt) VALUES ('$id', '$name', '${name.lowercase()}', 'x', 'normal', 1)",
    )

    @Test
    fun neueTabellenDa() {
        AnfrageDb(frisch).use { db ->
            db.mit { c ->
                assertEquals("12", c.wert("PRAGMA user_version"))
                assertEquals("1", c.wert("PRAGMA foreign_keys"), "nach dem Umbau wieder an")
                for (t in listOf("benutzer", "token", "fortschritt", "anbieter_cache")) {
                    assertEquals(t, c.wert("SELECT name FROM sqlite_master WHERE type = 'table' AND name = '$t'"), "Tabelle $t fehlt")
                }
            }
        }
        // Zweites Öffnen: Version bleibt, nichts scheitert.
        AnfrageDb(frisch).use { db -> db.mit { c -> assertEquals("12", c.wert("PRAGMA user_version")) } }
    }

    @Test
    fun tokenFolgtBenutzer() {
        AnfrageDb(frisch).use { db ->
            db.mit { c ->
                c.benutzer("u1", "Leser1")
                c.los(
                    "INSERT INTO token (hash, benutzer, geraet, erstellt) VALUES ('h1', 'u1', 'Testgerät', 1)",
                    "INSERT INTO web_sitzung (hash, abs_token, benutzer, erstellt, zuletzt, token_hash) VALUES ('s1', '', 'u1', 1, 1, 'h1')",
                )
                c.los("DELETE FROM benutzer WHERE id = 'u1'")
                assertEquals(0, c.zahl("SELECT count(*) FROM token"))
                assertEquals(0, c.zahl("SELECT count(*) FROM web_sitzung"))
            }
        }
    }

    @Test
    fun fortschrittFolgtBuch() {
        AnfrageDb(frisch).use { db ->
            db.mit { c ->
                c.los("INSERT INTO wurzel (id, pfad, art) VALUES (1, '/w/b', 'buecher')")
                c.buch(1, "alt", 1, "Autor/Buch")
                c.benutzer("u1", "Leser1")
                c.los(
                    "INSERT INTO fortschritt (benutzer, buch, anteil, begonnen, aktualisiert) VALUES ('u1', 'alt', 0.5, 1, 2)",
                    "UPDATE buch SET id = 'neu' WHERE id = 'alt'",
                )
                assertEquals("neu", c.wert("SELECT buch FROM fortschritt"))
                c.los("DELETE FROM buch WHERE id = 'neu'")
                assertEquals(0, c.zahl("SELECT count(*) FROM fortschritt"))
            }
        }
    }

    @Test
    fun ignoriertAltWirdAbgebildet() {
        val pfad = v11 {
            los(
                "INSERT INTO wurzel (id, pfad, art) VALUES (1, '/w/b', 'buecher'), (2, '/w/h', 'hoerbuecher')",
                "INSERT INTO ignoriert (pfad, dev, ino, grund, seit) VALUES ('/w/b/Autor/Buch', 2049, 77, 'entfernt', 10)",
                "INSERT INTO ignoriert (pfad, dev, ino, grund, seit) VALUES ('Datei.epub', NULL, NULL, 'doppelt', 11)",
                // Ohne passende Wurzel (auch kein Präfix-Treffer auf /w/b): fällt weg.
                "INSERT INTO ignoriert (pfad, dev, ino, grund, seit) VALUES ('/w/bb/Fremd.epub', NULL, NULL, 'entfernt', 12)",
                "INSERT INTO ignoriert (pfad, dev, ino, grund, seit) VALUES ('/anderswo/X.epub', NULL, NULL, 'entfernt', 13)",
            )
        }
        AnfrageDb(pfad).use { db ->
            db.mit { c ->
                val zeilen = c.createStatement().use { st ->
                    st.executeQuery("SELECT wurzel, relpfad, dev, ino, grund, seit FROM ignoriert ORDER BY wurzel, relpfad").use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(listOf(rs.getLong(1), rs.getString(2), rs.getObject(3), rs.getObject(4), rs.getString(5), rs.getLong(6)))
                            }
                        }
                    }
                }
                assertEquals(
                    listOf(
                        listOf(1L, "Autor/Buch", 2049, 77, "entfernt", 10L),
                        listOf(1L, "Datei.epub", null, null, "doppelt", 11L),
                        listOf(2L, "Datei.epub", null, null, "doppelt", 11L),
                    ),
                    zeilen,
                )
            }
        }
    }

    @Test
    fun nameKleinEindeutig() {
        AnfrageDb(frisch).use { db ->
            db.mit { c ->
                c.benutzer("u1", "Leser1")
                assertFailsWith<SQLException> { c.benutzer("u2", "leser1") }
            }
        }
    }

    @Test
    fun pfadNurFuerVorhandeneEindeutig() {
        AnfrageDb(frisch).use { db ->
            db.mit { c ->
                c.los("INSERT INTO wurzel (id, pfad, art) VALUES (1, '/w/b', 'buecher')")
                c.buch(1, "a", 1, "Gleich.epub")
                assertFailsWith<SQLException> { c.buch(2, "b", 1, "Gleich.epub") }
                c.buch(3, "c", 1, "Zwei.epub", fehltSeit = 5)
                c.buch(4, "d", 1, "Zwei.epub")
                assertEquals(2, c.zahl("SELECT count(*) FROM buch WHERE relpfad = 'Zwei.epub'"))
            }
        }
    }

    @Test
    fun umbauBehaeltAlles() {
        val tabellen = listOf("wurzel", "buch", "buch_person", "buch_reihe", "datei", "spur", "kapitel", "fortschritt_lokal", "buch_fts", "buch_tri")
        val vorher = HashMap<String, Long>()
        val pfad = v11 {
            los(
                "INSERT INTO wurzel (id, pfad, art) VALUES (1, '/w/b', 'buecher'), (2, '/w/h', 'hoerbuecher')",
                "INSERT INTO buch (nr, id, wurzel, relpfad, ist_datei, format, titel, hinzugefuegt, geaendert, gescannt, abs_id_offen, erneut_versuche, erneut_ab) " +
                    "VALUES (7, 'b7', 2, 'Autorin/Hoerbuch', 0, 'm4b', 'Mondlicht', 1, 2, 3, 2, 1, 99)",
                "INSERT INTO buch (nr, id, wurzel, relpfad, ist_datei, format, titel, hinzugefuegt, geaendert, gescannt, fehlt_seit) " +
                    "VALUES (3, 'b3', 1, 'Anders.epub', 1, 'epub', 'Anders', 1, 2, 3, 4)",
                "INSERT INTO buch_person (buch, name, rolle, pos) VALUES ('b7', 'Erika Muster', 'autor', 0), ('b7', 'Max Muster', 'sprecher', 0)",
                "INSERT INTO buch_reihe (buch, name, folge, pos) VALUES ('b7', 'Nachtreihe', '1', 0)",
                "INSERT INTO datei (buch, relpfad, groesse, mtime, art) VALUES ('b7', 'teil1.mp3', 10, 1, 'audio')",
                "INSERT INTO spur (buch, idx, datei, start, dauer, mime) VALUES ('b7', 0, 'teil1.mp3', 0, 60, 'audio/mpeg')",
                "INSERT INTO kapitel (buch, idx, start, ende, titel) VALUES ('b7', 0, 0, 60, 'Eins')",
                "INSERT INTO fortschritt_lokal (benutzer, buch, anteil, sekunden, aktualisiert) VALUES ('abs-u1', 'b7', 0.25, 15, 5)",
                "INSERT INTO buch_fts (rowid, buch, titel, personen, reihe, beschreibung) VALUES (7, 'b7', 'mondlicht', 'erika muster', 'nachtreihe', '')",
                "INSERT INTO buch_tri (rowid, titel, personen, reihe) VALUES (7, 'mondlicht', 'erika muster', 'nachtreihe')",
                "INSERT INTO buch_fts (rowid, buch, titel, personen, reihe, beschreibung) VALUES (3, 'b3', 'anders', '', '', '')",
                "INSERT INTO buch_tri (rowid, titel, personen, reihe) VALUES (3, 'anders', '', '')",
            )
            for (t in tabellen) vorher[t] = zahl("SELECT count(*) FROM $t")
        }
        AnfrageDb(pfad).use { db ->
            db.mit { c ->
                assertEquals("12", c.wert("PRAGMA user_version"))
                assertEquals("1", c.wert("PRAGMA foreign_keys"))
                assertEquals(null, c.wert("PRAGMA foreign_key_check"), "keine verwaisten Zeilen")
                for (t in tabellen) assertEquals(vorher[t], c.zahl("SELECT count(*) FROM $t"), "Zeilenzahl $t")
                assertEquals(7, c.zahl("SELECT nr FROM buch WHERE id = 'b7'"))
                assertEquals(3, c.zahl("SELECT nr FROM buch WHERE id = 'b3'"))
                assertEquals("2|1|99|4", c.wert("SELECT abs_id_offen || '|' || erneut_versuche || '|' || erneut_ab || '|' || (SELECT fehlt_seit FROM buch WHERE id = 'b3') FROM buch WHERE id = 'b7'"))
                assertFalse(c.wert("SELECT sql FROM sqlite_master WHERE name = 'buch'")!!.contains("UNIQUE (wurzel"), "Tabellen-UNIQUE ist weg")
                for (index in listOf("buch_pfad", "buch_dev_ino", "buch_fingerprint", "buch_fehlt_seit")) {
                    assertEquals(index, c.wert("SELECT name FROM sqlite_master WHERE type = 'index' AND name = '$index'"), "Index $index")
                }
                assertTrue(c.wert("SELECT sql FROM sqlite_master WHERE name = 'buch_pfad'")!!.contains("WHERE fehlt_seit IS NULL"))
            }
            val bib = BibliothekDb(db)
            assertEquals(listOf("b7"), bib.suchen("\"mondlicht\"*"))
            db.mit { c ->
                c.los("DELETE FROM buch WHERE id = 'b7'")
                for (t in listOf("buch_person", "buch_reihe", "datei", "spur", "kapitel", "fortschritt_lokal")) {
                    assertEquals(0, c.zahl("SELECT count(*) FROM $t"), "Kaskade $t")
                }
                assertEquals(1, c.zahl("SELECT count(*) FROM buch_fts"), "Trigger räumt die Suche")
                assertEquals(1, c.zahl("SELECT count(*) FROM buch_tri"))
            }
        }
    }

    @Test
    fun verwaisteZeileBrichtAbUndLaesstV11() {
        val pfad = v11 {
            // Verwaiste Kindzeile (nur mit ausgeschalteten Fremdschlüsseln möglich): Der Umbau darf nicht committen.
            los("PRAGMA foreign_keys = OFF", "INSERT INTO buch_person (buch, name, rolle, pos) VALUES ('weg', 'Niemand', 'autor', 0)")
        }
        assertTrue(runCatching { AnfrageDb(pfad) }.isFailure, "Migration muss scheitern")
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            assertEquals("11", c.wert("PRAGMA user_version"))
            assertEquals(null, c.wert("SELECT name FROM sqlite_master WHERE name = 'benutzer'"), "zurückgerollt")
            assertTrue(c.wert("SELECT sql FROM sqlite_master WHERE name = 'buch'")!!.contains("UNIQUE (wurzel, relpfad)"), "buch unverändert")
            assertEquals(1, c.zahl("SELECT count(*) FROM buch_person"))
        }
    }
}
