package app.liber.server.anfrage

import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnfrageDbTest {

    private val pfad = Files.createTempDirectory("liber-db").resolve("liber.db")

    @Test
    fun anlegenUndLesen() {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("usr_a", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, "task-1", jetzt = 1000)
        assertTrue(a.id > 0)
        assertEquals(AnfrageStand.WARTET, a.stand)
        val gelesen = db.fuerBenutzer("usr_a").single()
        assertEquals(a, gelesen)
        assertEquals(listOf("Franz Kafka"), gelesen.autoren)
        assertEquals(1000L, gelesen.erstellt)
        assertNull(gelesen.buchId)

        db.aktualisieren(a.id, AnfrageStand.LAEDT, 0.42, "lädt", null, jetzt = 2000)
        val neu = db.fuerBenutzer("usr_a").single()
        assertEquals(AnfrageStand.LAEDT, neu.stand)
        assertEquals(0.42, neu.fortschritt)
        assertEquals("lädt", neu.meldung)
        assertEquals("task-1", db.offene(seit = 0).single().shelfmarkId)
        db.close()
    }

    @Test
    fun anfragenProBenutzerGetrennt() {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("usr_a", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, "task-1")
        val b = db.anlegen("usr_b", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, "task-1")
        assertTrue(a.id != b.id)
        assertEquals(listOf(a.id), db.fuerBenutzer("usr_a").map { it.id })
        assertEquals(listOf(b.id), db.fuerBenutzer("usr_b").map { it.id })
        assertNull(db.eigene("usr_a", b.id))
        assertEquals(b.id, db.eigene("usr_b", b.id)?.id)
        db.close()
    }

    @Test
    fun schemaVersionGesetzt() {
        AnfrageDb(pfad).close()
        // Zweites Öffnen darf das Schema nicht neu anlegen oder brechen.
        AnfrageDb(pfad).close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> assertEquals(12, rs.getInt(1)) }
                val spalten = st.executeQuery("PRAGMA table_info(anfrage)").use { rs ->
                    buildList { while (rs.next()) add(rs.getString("name")) }
                }
                assertEquals(
                    listOf("id", "benutzer", "quelle_id", "titel", "autoren_json", "art", "stand", "fortschritt",
                        "meldung", "shelfmark_id", "buch_id", "erstellt", "aktualisiert", "ursache"),
                    spalten,
                )
            }
        }
    }

    @Test
    fun offeneOhneAbgeschlosseneUndAlteFertige() {
        val db = AnfrageDb(pfad)
        val wartet = db.anlegen("u", "p:1", "A", emptyList(), Art.BUCH, "t1", jetzt = 0)
        val fertigAlt = db.anlegen("u", "p:2", "B", emptyList(), Art.BUCH, "t2", jetzt = 0)
        val fertigNeu = db.anlegen("u", "p:3", "C", emptyList(), Art.BUCH, "t3", jetzt = 0)
        val drin = db.anlegen("u", "p:4", "D", emptyList(), Art.BUCH, "t4", jetzt = 0)
        val kaputt = db.anlegen("u", "p:5", "E", emptyList(), Art.BUCH, "t5", jetzt = 0)
        db.aktualisieren(fertigAlt.id, AnfrageStand.FERTIG, null, null, null, jetzt = 100)
        db.aktualisieren(fertigNeu.id, AnfrageStand.FERTIG, null, null, null, jetzt = 500)
        db.aktualisieren(drin.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_1", jetzt = 500)
        db.aktualisieren(kaputt.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null, jetzt = 500)
        // Fertige nur, wenn sie nach `seit` fertig wurden; Wartende immer.
        assertEquals(listOf(wartet.id, fertigNeu.id), db.offene(seit = 200).map { it.anfrage.id })
        db.close()
    }

    @Test
    fun nochmalsNurBeiShelfmarkFehler() {
        val db = AnfrageDb(pfad)
        val fehler = db.anlegen("u", "p:1", "A", emptyList(), Art.BUCH, "t1")
        val weg = db.anlegen("u", "p:2", "B", emptyList(), Art.BUCH, "t2")
        val ohneAufgabe = db.anlegen("u", "p:3", "C", emptyList(), Art.BUCH, null)
        db.aktualisieren(fehler.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null, ursache = Ursache.SHELFMARK_FEHLER)
        db.aktualisieren(weg.id, AnfrageStand.FEHLGESCHLAGEN, null, "weg", null, ursache = Ursache.VERSCHWUNDEN)
        db.aktualisieren(ohneAufgabe.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null, ursache = Ursache.SHELFMARK_FEHLER)
        assertTrue(db.eigene("u", fehler.id)!!.nochmalsMoeglich)
        assertFalse(db.eigene("u", weg.id)!!.nochmalsMoeglich)
        assertFalse(db.eigene("u", ohneAufgabe.id)!!.nochmalsMoeglich)
        assertEquals(Ursache.VERSCHWUNDEN, db.eigeneZeile("u", weg.id)!!.ursache)
        // Zurück auf «wartet»: Ursache weg.
        db.aktualisieren(fehler.id, AnfrageStand.WARTET, null, null, null)
        assertNull(db.eigeneZeile("u", fehler.id)!!.ursache)
        assertFalse(db.eigene("u", fehler.id)!!.nochmalsMoeglich)
        db.close()
    }

    @Test
    fun migrationVonVersion1() {
        // Datenbank im Stand von Teil 3 vor dem Review (user_version 1, ohne Spalte ursache).
        Files.createDirectories(pfad.parent)
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE anfrage (
                        id INTEGER PRIMARY KEY AUTOINCREMENT, benutzer TEXT NOT NULL, quelle_id TEXT NOT NULL,
                        titel TEXT NOT NULL, autoren_json TEXT NOT NULL, art TEXT NOT NULL, stand TEXT NOT NULL,
                        fortschritt REAL, meldung TEXT, shelfmark_id TEXT, buch_id TEXT,
                        erstellt INTEGER NOT NULL, aktualisiert INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute("PRAGMA user_version = 1")
                for ((meldung, stand) in listOf(
                    "No book files found" to "FEHLGESCHLAGEN",
                    "In Shelfmark nicht mehr gefunden" to "FEHLGESCHLAGEN",
                    "Nicht in der Bibliothek gefunden" to "FEHLGESCHLAGEN",
                    null to "WARTET",
                )) {
                    st.execute(
                        "INSERT INTO anfrage (benutzer, quelle_id, titel, autoren_json, art, stand, meldung, shelfmark_id, erstellt, aktualisiert) " +
                            "VALUES ('u', 'p:1', 'A', '[]', 'BUCH', '$stand', ${meldung?.let { "'$it'" } ?: "NULL"}, 't', 0, 0)",
                    )
                }
            }
        }
        val db = AnfrageDb(pfad)
        val zeilen = (1L..4L).map { db.eigeneZeile("u", it)!! }
        assertEquals(listOf(Ursache.SHELFMARK_FEHLER, Ursache.VERSCHWUNDEN, Ursache.NICHT_ZUGEORDNET, null), zeilen.map { it.ursache })
        assertEquals(listOf(true, false, false, false), zeilen.map { it.anfrage.nochmalsMoeglich })
        // «Nicht in der Bibliothek gefunden» war kein Fehlschlag: jetzt fertig mit Hinweis.
        assertEquals(AnfrageStand.FERTIG, zeilen[2].anfrage.stand)
        assertEquals(NICHT_ZUGEORDNET_MELDUNG, zeilen[2].anfrage.meldung)
        db.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { rs -> assertEquals(12, rs.getInt(1)) } }
        }
    }

    @Test
    fun migrationAuf3BehaeltAnfragen() {
        // Datenbank im Stand von Teil 5 (user_version 2), mit einer Anfrage.
        val alt = AnfrageDb(pfad)
        val a = alt.anlegen("usr_a", "hardcover:1", "Mort", listOf("Terry Pratchett"), Art.BUCH, "t1", jetzt = 1000)
        alt.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                for (t in listOf("lieblingsgenre", "vorschlag_cache", "aufloesung")) st.execute("DROP TABLE IF EXISTS $t")
                st.execute("PRAGMA user_version = 2")
            }
        }
        val db = AnfrageDb(pfad)
        assertEquals(listOf(a), db.fuerBenutzer("usr_a"))
        db.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> assertEquals(12, rs.getInt(1)) }
                val tabellen = st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { rs ->
                    buildSet { while (rs.next()) add(rs.getString(1)) }
                }
                assertTrue(tabellen.containsAll(setOf("anfrage", "lieblingsgenre", "vorschlag_cache", "aufloesung")))
            }
        }
    }

    @Test
    fun meldungOhneLinks() {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "p:1", "A", emptyList(), Art.BUCH, "t1")
        db.aktualisieren(a.id, AnfrageStand.FEHLGESCHLAGEN, null, "Fehler bei https://indexer.test/api?apikey=GEHEIM, bitte prüfen", null)
        assertEquals("Fehler bei [Link entfernt] bitte prüfen", db.eigene("u", a.id)!!.meldung)
        assertEquals("ok", ohneLinks("ok"))
        assertEquals("a [Link entfernt] b [Link entfernt]", ohneLinks("a http://x.test/1 b https://y.test"))
        db.close()
    }

    @Test
    fun offeneMitAufgabeFindetNurOffeneEigene() {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "p:1", "A", emptyList(), Art.BUCH, "t1")
        assertEquals(a.id, db.offeneMitAufgabe("u", "t1")?.id)
        assertNull(db.offeneMitAufgabe("andere", "t1"))
        assertNull(db.offeneMitAufgabe("u", "t2"))
        db.aktualisieren(a.id, AnfrageStand.FEHLGESCHLAGEN, null, "kaputt", null, ursache = Ursache.SHELFMARK_FEHLER)
        assertNull(db.offeneMitAufgabe("u", "t1"))
        // anlegenFallsNeu: dieselbe offene Aufgabe gibt die vorhandene Zeile zurück.
        val b = db.anlegenFallsNeu("u", "p:1", "A", emptyList(), Art.BUCH, "t3")
        assertEquals(b, db.anlegenFallsNeu("u", "p:1", "A", emptyList(), Art.BUCH, "t3"))
        assertEquals(2, db.fuerBenutzer("u").size)
        db.close()
    }

    @Test
    fun migrationAuf4BehaeltDatenUndLegtSperrenAn() {
        // Datenbank im Stand von Teil 5b vor «Falsches Buch» (user_version 3), mit Anfrage und Lieblingsgenre.
        val alt = AnfrageDb(pfad)
        val a = alt.anlegen("usr_a", "hardcover:1", "Mort", listOf("Terry Pratchett"), Art.BUCH, "t1", jetzt = 1000)
        alt.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS gesperrt")
                st.execute("INSERT INTO lieblingsgenre (benutzer, schluessel, rang) VALUES ('usr_a', 'fantasy', 0)")
                st.execute("PRAGMA user_version = 3")
            }
        }
        val db = AnfrageDb(pfad)
        assertEquals(listOf(a), db.fuerBenutzer("usr_a"))
        db.sperren("usr_a", "hardcover:1", "t1")
        assertEquals(setOf("t1"), db.gesperrte("usr_a", "hardcover:1"))
        db.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> assertEquals(12, rs.getInt(1)) }
                st.executeQuery("SELECT COUNT(*) FROM lieblingsgenre").use { rs -> assertEquals(1, rs.getInt(1)) }
            }
        }
    }

    @Test
    fun sperrenJeBenutzerUndFund() {
        val db = AnfrageDb(pfad)
        db.sperren("u", "p:1", "t1")
        db.sperren("u", "p:1", "t1") // doppelt schadet nicht
        db.sperren("u", "p:1", "t2")
        assertEquals(setOf("t1", "t2"), db.gesperrte("u", "p:1"))
        assertEquals(emptySet(), db.gesperrte("u", "p:2"))
        assertEquals(emptySet(), db.gesperrte("andere", "p:1"))
        db.close()
    }

    @Test
    fun buchGeloeschtTrifftNurEigeneAnfragenZumBuch() {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "p:1", "A", emptyList(), Art.BUCH, "t1")
        db.aktualisieren(a.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_1")
        val fremd = db.anlegen("andere", "p:1", "A", emptyList(), Art.BUCH, "t1")
        db.aktualisieren(fremd.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_1")
        val anderesBuch = db.anlegen("u", "p:2", "B", emptyList(), Art.BUCH, "t2")
        db.aktualisieren(anderesBuch.id, AnfrageStand.IN_BIBLIOTHEK, null, null, "li_2")

        assertEquals(a.id, db.mitBuch("u", "li_1")?.anfrage?.id)
        assertNull(db.mitBuch("u", "li_9"))
        assertEquals(1, db.buchGeloescht("u", "li_1", GELOESCHT_MELDUNG))

        val z = checkNotNull(db.eigeneZeile("u", a.id))
        assertEquals(AnfrageStand.FEHLGESCHLAGEN, z.anfrage.stand)
        assertEquals(GELOESCHT_MELDUNG, z.anfrage.meldung)
        assertEquals(Ursache.GELOESCHT, z.ursache)
        assertFalse(z.anfrage.nochmalsMoeglich)
        assertNull(z.anfrage.buchId)
        assertNull(db.mitBuch("u", "li_1"))
        // Der Abgleich verfolgt sie nicht mehr.
        assertTrue(db.offene(seit = 0).none { it.anfrage.id == a.id })
        assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("andere", fremd.id)?.stand)
        assertEquals(AnfrageStand.IN_BIBLIOTHEK, db.eigene("u", anderesBuch.id)?.stand)
        db.close()
    }

    @Test
    fun migrationAuf6BehaeltAnfragen() {
        // Datenbank im Stand von 0.6.1 (user_version 5), mit Anfrage und Cover-Zuordnung, ohne Web-Sitzungen.
        val alt = AnfrageDb(pfad)
        val a = alt.anlegen("usr_a", "hardcover:1", "Mort", listOf("Terry Pratchett"), Art.BUCH, "t1", jetzt = 1000)
        alt.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS web_sitzung")
                st.execute("INSERT INTO cover (id, pfad, zuletzt) VALUES ('c1', '/x', 1)")
                st.execute("PRAGMA user_version = 5")
            }
        }
        val db = AnfrageDb(pfad)
        assertEquals(listOf(a), db.fuerBenutzer("usr_a"))
        db.close()
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> assertEquals(12, rs.getInt(1)) }
                st.executeQuery("SELECT COUNT(*) FROM cover").use { rs -> assertEquals(1, rs.getInt(1)) }
                val spalten = st.executeQuery("PRAGMA table_info(web_sitzung)").use { rs ->
                    buildList { while (rs.next()) add(rs.getString("name")) }
                }
                // Schema 12 hängt token_hash an (Verweis der Web-Sitzung auf einen eigenen Token).
                assertEquals(listOf("hash", "abs_token", "benutzer", "erstellt", "zuletzt", "token_hash"), spalten)
            }
        }
    }
}
