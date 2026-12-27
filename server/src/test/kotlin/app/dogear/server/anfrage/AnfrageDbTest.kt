package app.dogear.server.anfrage

import app.dogear.shared.AnfrageStand
import app.dogear.shared.Art
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnfrageDbTest {

    private val pfad = Files.createTempDirectory("dogear-db").resolve("dogear.db")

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
                st.executeQuery("PRAGMA user_version").use { rs -> assertEquals(1, rs.getInt(1)) }
                val spalten = st.executeQuery("PRAGMA table_info(anfrage)").use { rs ->
                    buildList { while (rs.next()) add(rs.getString("name")) }
                }
                assertEquals(
                    listOf("id", "benutzer", "quelle_id", "titel", "autoren_json", "art", "stand", "fortschritt",
                        "meldung", "shelfmark_id", "buch_id", "erstellt", "aktualisiert"),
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
}
