package app.liber.server.bibliothek

import app.liber.server.anfrage.AnfrageDb
import app.liber.shared.BuchFormat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BibliothekDbTest {

    private val ordner: Path = Files.createTempDirectory("liber-bibliothek-db")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)

    @AfterTest
    fun schliessen() = anfrageDb.close()

    private fun buch(id: String, wurzel: Wurzel, relPfad: String = id, hinzugefuegt: Long = 1000, titel: String = "Titel $id") = Buch(
        id = id,
        titel = titel,
        untertitel = "Untertitel",
        autoren = listOf("Erika Muster", "Max Beispiel"),
        sprecher = listOf("Sprecherin"),
        reihen = listOf(Reihe("Reihe A", "1.5"), Reihe("Reihe B", null)),
        format = BuchFormat.HOERBUCH,
        hinzugefuegt = hinzugefuegt,
        geaendert = hinzugefuegt + 1,
        dauer = 3600.5,
        groesse = 12345,
        beschreibung = "Reiner Text",
        isbn = "9783000000000",
        genres = listOf("Fantasy", "Kinder"),
        gruppe = wurzel.id.toString(),
        relPfad = relPfad,
        fehlt = false,
        ungueltig = false,
    )

    private fun zeile(b: Buch, fehltSeit: Long? = null) = BuchZeile(
        buch = b.copy(fehlt = fehltSeit != null),
        wurzelId = b.gruppe.toLong(),
        istDatei = false,
        dev = 2049,
        ino = 77,
        fingerprint = "12345:abcd",
        beschreibungHtml = "<p>Reiner Text</p>",
        asin = "B000",
        sprache = "de",
        verlag = "Verlag",
        jahr = "1973",
        tags = listOf("t1"),
        cover = "extrahiert.jpg",
        coverHash = "ffee",
        gescannt = 5000,
        fehltSeit = fehltSeit,
        vonHand = setOf("titel", "autoren"),
    )

    private val dateien = listOf(
        DateiZeile("01.mp3", 2049, 78, 6000, 111, "audio"),
        DateiZeile("02.mp3", 2049, 79, 6345, 112, "audio"),
    )
    private val spuren = listOf(
        SpurZeile(0, "01.mp3", 0.0, 1800.0, "audio/mpeg"),
        SpurZeile(1, "02.mp3", 1800.0, 1800.5, "audio/mpeg"),
    )
    private val kapitel = listOf(KapitelZeile(0, 0.0, 1800.0, "Eins"), KapitelZeile(1, 1800.0, 3600.5, "Zwei"))
    private val fts = FtsText("titel", "personen", "reihe", "beschreibung")

    private fun hoerbuecher() = db.wurzel(ordner.resolve("hoerbuecher"), WurzelArt.HOERBUECHER)

    @Test
    fun speichernUndLesenRundweg() {
        val w = hoerbuecher()
        assertEquals(w, db.wurzel(ordner.resolve("hoerbuecher"), WurzelArt.HOERBUECHER), "zweiter Aufruf liefert dieselbe Wurzel")
        val z = zeile(buch("b1", w, relPfad = "Autor/Buch"))
        db.speichern(z, dateien, spuren, kapitel, fts)

        assertEquals(z, db.zeile("b1"))
        assertEquals(listOf(z), db.zeilen())
        assertEquals(listOf(z), db.zeilen(w.id))
        assertEquals(emptyList(), db.zeilen(w.id + 1))
        assertEquals(listOf(z.buch), db.alle())
        assertEquals(dateien, db.dateien("b1"))
        assertEquals(spuren, db.spuren("b1"))
        assertEquals(kapitel, db.kapitel("b1"))
        assertNull(db.zeile("fehlt"))

        // Zweites Speichern ersetzt Personen, Reihen und Dateien statt sie anzuhängen.
        val neu = z.copy(
            buch = z.buch.copy(autoren = listOf("Neu"), sprecher = emptyList(), reihen = emptyList(), untertitel = null),
            dev = null, ino = null, fingerprint = null, vonHand = emptySet(), tags = emptyList(),
        )
        db.speichern(neu, dateien.take(1), spuren.take(1), emptyList(), fts)
        assertEquals(neu, db.zeile("b1"))
        assertEquals(dateien.take(1), db.dateien("b1"))
        assertEquals(spuren.take(1), db.spuren("b1"))
        assertEquals(emptyList(), db.kapitel("b1"))
    }

    @Test
    fun kindzeilenFolgenIdUmschreibung() {
        val w = hoerbuecher()
        db.speichern(zeile(buch("alt", w)), dateien, spuren, kapitel, fts)

        synchronized(anfrageDb) {
            anfrageDb.verbindung.createStatement().use { it.executeUpdate("UPDATE buch SET id = 'neu' WHERE id = 'alt'") }
        }

        assertEquals(spuren, db.spuren("neu"))
        assertEquals(kapitel, db.kapitel("neu"))
        assertEquals(dateien, db.dateien("neu"))
        assertEquals(listOf("Erika Muster", "Max Beispiel"), db.zeile("neu")?.buch?.autoren)
        assertEquals(emptyList(), db.spuren("alt"))
        // Die Suche folgt mit (FTS-Zeile hängt an der stabilen Zeilennummer, nicht an der ID).
        assertEquals(listOf("neu"), db.suchen("\"titel\"*"))
    }

    @Test
    fun spurenNullBleibenStehen() {
        val w = hoerbuecher()
        val z = zeile(buch("b1", w))
        db.speichern(z, dateien, spuren, kapitel, fts)
        db.speichern(z.copy(buch = z.buch.copy(titel = "Anders")), dateien, null, null, fts)

        assertEquals("Anders", db.zeile("b1")?.buch?.titel)
        assertEquals(spuren, db.spuren("b1"))
        assertEquals(kapitel, db.kapitel("b1"))
    }

    @Test
    fun fehltSetzenNurEinmal() {
        val w = hoerbuecher()
        db.speichern(zeile(buch("b1", w)), dateien, spuren, kapitel, fts)
        db.speichern(zeile(buch("b2", w)), emptyList(), null, null, fts)

        db.fehltSetzen(listOf("b1"), 100)
        db.fehltSetzen(listOf("b1", "b2"), 200)

        val b1 = db.zeile("b1")!!
        assertEquals(100L, b1.fehltSeit)
        assertTrue(b1.buch.fehlt)
        assertEquals(200L, db.zeile("b2")?.fehltSeit)
        db.fehltSetzen(emptyList(), 300)
    }

    @Test
    fun alleSortiertNachHinzugefuegt() {
        val w = hoerbuecher()
        val b = db.wurzel(ordner.resolve("buecher"), WurzelArt.BUECHER)
        db.speichern(zeile(buch("mitte", w, hinzugefuegt = 2000)), emptyList(), null, null, fts)
        db.speichern(zeile(buch("alt", b, hinzugefuegt = 1000)), emptyList(), null, null, fts)
        db.speichern(zeile(buch("neu", w, hinzugefuegt = 3000)), emptyList(), null, null, fts)
        db.fehltSetzen(listOf("neu"), 10)

        val alle = db.alle()
        assertEquals(listOf("neu", "mitte", "alt"), alle.map { it.id })
        assertTrue(alle.first().fehlt, "auch fehlende Bücher kommen mit")
        assertFalse(alle.last().fehlt)
        assertEquals(b.id.toString(), alle.last().gruppe)
        assertEquals(listOf(Reihe("Reihe A", "1.5"), Reihe("Reihe B", null)), alle.last().reihen)
        assertEquals(listOf("Sprecherin"), alle.last().sprecher)
    }

    @Test
    fun ftsFindetUndRankt() {
        val w = hoerbuecher()
        db.speichern(zeile(buch("beschreibung", w)), emptyList(), null, null, FtsText("anderes", "niemand", "", "ein drache fliegt"))
        db.speichern(zeile(buch("titel", w)), emptyList(), null, null, FtsText("der drache", "niemand", "", "nichts"))
        db.speichern(zeile(buch("person", w)), emptyList(), null, null, FtsText("anderes", "drache ernst", "", "nichts"))
        db.speichern(zeile(buch("ohne", w)), emptyList(), null, null, FtsText("leer", "niemand", "", "nichts"))

        assertEquals(listOf("titel", "person", "beschreibung"), db.suchen("\"drache\"*"))
        assertEquals(listOf("titel"), db.suchen("\"drache\"*", max = 1))
        assertEquals(emptyList(), db.suchen("\"zebra\"*"))

        // Neu speichern ersetzt den Suchtext statt einen zweiten anzulegen.
        db.speichern(zeile(buch("titel", w)), emptyList(), null, null, FtsText("zebra", "niemand", "", "nichts"))
        assertEquals(listOf("person", "beschreibung"), db.suchen("\"drache\"*"))
        assertEquals(listOf("titel"), db.suchen("\"zebra\"*"))
    }

    @Test
    fun zweitesOeffnenIdempotent() {
        val w = hoerbuecher()
        val z = zeile(buch("b1", w))
        db.speichern(z, dateien, spuren, kapitel, fts)
        anfrageDb.close()

        AnfrageDb(ordner.resolve("liber.db")).use { wieder ->
            val version = wieder.verbindung.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { it.getInt(1) }
            }
            assertEquals(12, version)
            val zweite = BibliothekDb(wieder)
            assertEquals(z, zweite.zeile("b1"))
            assertEquals(spuren, zweite.spuren("b1"))
            assertEquals(listOf("b1"), zweite.suchen("\"titel\"*"))
            assertEquals(w, zweite.wurzel(ordner.resolve("hoerbuecher"), WurzelArt.HOERBUECHER))
        }
    }

    @Test
    fun ignorierListe() {
        // Ab Schema 12 gehört jeder Eintrag zu einer Wurzel; ein relativer Pfad gilt für jede vorhandene.
        val w = hoerbuecher()
        val autorBuch = zeile(buch("b1", w, relPfad = "Autor/Buch"))
        val datei = zeile(buch("b2", w, relPfad = "Datei.epub")).copy(dev = null, ino = null, fingerprint = null)
        db.ignorieren(autorBuch, "entfernt", 10)
        db.ignorieren(datei, "doppelt", 11)
        // Derselbe Pfad nochmals: ersetzt den Eintrag statt einen zweiten anzulegen.
        db.ignorieren(autorBuch.copy(dev = 2050, ino = 88), "entfernt", 12)
        assertEquals(
            listOf(
                Ignoriert(1, w.id, "Autor/Buch", 2050, 88, 12345, "12345:abcd", "Titel b1", "entfernt", 12),
                Ignoriert(2, w.id, "Datei.epub", null, null, 12345, null, "Titel b2", "doppelt", 11),
            ),
            db.ignoriert(),
        )
    }

    @Test
    fun indexeFuerFehlendeUndNamen() {
        val indexe = synchronized(anfrageDb) {
            anfrageDb.verbindung.createStatement().use { st ->
                st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'index'").use { rs ->
                    buildSet { while (rs.next()) add(rs.getString(1)) }
                }
            }
        }
        assertTrue(indexe.containsAll(listOf("buch_fehlt_seit", "buch_person_name", "buch_reihe_name")), "Indexe: $indexe")
    }

    @Test
    fun ftsBleibtBeiVielenBuechernStimmig() {
        val w = hoerbuecher()
        val n = 5000
        // Nur diese Test-Verbindung: ohne fsync je Commit misst die Zeit den Aufwand der Abfragen, nicht die Platte.
        synchronized(anfrageDb) { anfrageDb.verbindung.createStatement().use { it.execute("PRAGMA synchronous = OFF") } }
        val start = System.nanoTime()
        repeat(2) { runde ->
            for (i in 0 until n) {
                db.speichern(zeile(buch("b$i", w)), emptyList(), null, null, FtsText("wort$i runde$runde", "", "", ""))
            }
        }
        val sekunden = (System.nanoTime() - start) / 1e9
        val fts = synchronized(anfrageDb) {
            anfrageDb.verbindung.createStatement().use { st -> st.executeQuery("SELECT count(*) FROM buch_fts").use { it.getInt(1) } }
        }
        assertEquals(n, fts, "eine FTS-Zeile je Buch")
        assertEquals(listOf("b4242"), db.suchen("\"wort4242\""))
        assertEquals(emptyList(), db.suchen("\"runde0\""), "alter Suchtext ist ersetzt")
        assertEquals(n, db.suchen("\"runde1\"", max = n + 1).size)
        // Grob: zweimal 5000 Speicherungen brauchen hier ~4 s; mit Tabellenscan je Speichern (quadratisch) waren es ~15 s.
        assertTrue(sekunden < 10, "2×$n Speicherungen dauerten $sekunden s")
    }
}
