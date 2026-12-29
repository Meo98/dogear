package app.liber.server.bibliothek

import app.liber.server.anfrage.AnfrageDb
import app.liber.shared.BuchFormat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Teilwort-Suche über `buch_tri` (E13): «feuer» findet «Leuchtfeuer», Wortanfang-Treffer zuerst. */
class TeilwortSucheTest {

    private val ordner: Path = Files.createTempDirectory("liber-teilwort")
    private val pfad: Path = ordner.resolve("liber.db")
    private var anfrageDb = AnfrageDb(pfad)
    private var db = BibliothekDb(anfrageDb)
    private val wurzel = db.wurzel(ordner.resolve("buecher"), WurzelArt.BUECHER)

    @AfterTest
    fun schliessen() = anfrageDb.close()

    private fun buch(
        id: String,
        titel: String,
        autoren: List<String> = emptyList(),
        beschreibung: String? = null,
        reihen: List<Reihe> = emptyList(),
    ) = Buch(
        id = id, titel = titel, untertitel = null, autoren = autoren, sprecher = emptyList(), reihen = reihen,
        format = BuchFormat.EPUB, hinzugefuegt = 1000, geaendert = 1001, dauer = null, groesse = 1,
        beschreibung = beschreibung, isbn = null, genres = emptyList(), gruppe = wurzel.id.toString(),
        relPfad = id, fehlt = false, ungueltig = false,
    )

    private fun ablegen(b: Buch) {
        val z = BuchZeile(
            buch = b, wurzelId = wurzel.id, istDatei = true, dev = null, ino = null, fingerprint = null,
            beschreibungHtml = null, asin = null, sprache = null, verlag = null, jahr = null, tags = emptyList(),
            cover = null, coverHash = null, gescannt = 1, fehltSeit = null, vonHand = emptySet(),
        )
        db.speichern(z, emptyList(), null, null, ftsText(b))
    }

    /** Die Suche wie der Server sie macht (NativeBibliothek): Ausdruck bauen, leer heisst kein Treffer. */
    private fun suche(q: String, max: Int = 200): List<String> = suchausdruck(q)?.let { db.suchen(it, max) } ?: emptyList()

    private fun wert(sql: String): String? = synchronized(anfrageDb) {
        anfrageDb.verbindung.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null } }
    }

    private fun sql(sql: String) = synchronized(anfrageDb) {
        anfrageDb.verbindung.createStatement().use { it.executeUpdate(sql) }
    }

    @Test
    fun treiberKannTrigramm() {
        // tokenize='trigram' gibt es ab SQLite 3.34, remove_diacritics für trigram ab 3.45.
        val (haupt, neben) = wert("SELECT sqlite_version()")!!.split('.').map { it.toInt() }
        assertTrue(haupt > 3 || (haupt == 3 && neben >= 45), "SQLite ${wert("SELECT sqlite_version()")} zu alt")
        assertTrue(wert("SELECT sql FROM sqlite_master WHERE name = 'buch_tri'")!!.contains("trigram"))
        // Echte Abfrage: Teilzeichenkette mitten im Wort, ohne Akzent-Unterschied.
        sql("CREATE VIRTUAL TABLE temp.probe USING fts5(t, tokenize='trigram remove_diacritics 1')")
        sql("INSERT INTO temp.probe (t) VALUES ('wintermärchen')")
        assertEquals("1", wert("SELECT count(*) FROM temp.probe WHERE probe MATCH '\"marchen\"'"))
        assertEquals("0", wert("SELECT count(*) FROM temp.probe WHERE probe MATCH '\"zebra\"'"))
    }

    @Test
    fun kompositumFindetTeilwort() {
        ablegen(buch("l", "Das Leuchtfeuer"))
        ablegen(buch("h", "Am Hauptbahnhof"))
        ablegen(buch("x", "Anderes"))
        assertEquals(listOf("l"), suche("feuer"))
        assertEquals(listOf("l"), suche("leucht feu"), "«feu» trifft jetzt als Teilwort")
        assertEquals(listOf("h"), suche("bahnhof"))
        assertEquals(listOf("h"), suche("BAHN"))
    }

    @Test
    fun umlauteUndEszettImTeilwort() {
        ablegen(buch("m", "Ein Wintermärchen"))
        ablegen(buch("s", "Die Hauptstraße"))
        ablegen(buch("u", "Krimi", autoren = listOf("Hans Obermueller")))
        ablegen(buch("v", "Roman", autoren = listOf("Eva Gartenmüller")))
        for (q in listOf("marchen", "maerchen", "märchen", "MÄRCHEN")) assertEquals(listOf("m"), suche(q), q)
        for (q in listOf("strasse", "straße", "STRASSE")) assertEquals(listOf("s"), suche(q), q)
        assertEquals(setOf("u", "v"), suche("müller").toSet(), "«müller» trifft «Obermueller» und «Gartenmüller»")
        assertEquals(setOf("u", "v"), suche("mueller").toSet(), "«mueller» trifft «Obermueller» und «Gartenmüller»")
    }

    @Test
    fun wortanfangVorTeilwort() {
        // Titel wiegt mehr als Beschreibung, trotzdem kommt der Wortanfang-Treffer (Beschreibung) zuerst.
        ablegen(buch("teil", "Leuchtfeuer"))
        ablegen(buch("anfang", "Anderes", beschreibung = "Ein Feuer brennt"))
        ablegen(buch("teil2", "Lagerfeuer", autoren = listOf("Lagerfeuer Autor")))
        val treffer = suche("feuer")
        assertEquals("anfang", treffer.first())
        assertEquals(setOf("teil", "teil2"), treffer.drop(1).toSet())
    }

    @Test
    fun keinDuplikat() {
        ablegen(buch("d", "Feuer und Leuchtfeuer", autoren = listOf("Feuermann")))
        assertEquals(listOf("d"), suche("feuer"))
    }

    @Test
    fun undUeberAlleWoerter() {
        ablegen(buch("a", "Leuchtturm im Feuersturm"))
        ablegen(buch("b", "Leuchtfeuer"))
        assertEquals(listOf("a"), suche("turm feuer"))
        assertEquals(emptyList(), suche("turm zebra"))
    }

    @Test
    fun kurzeWoerterNurWortanfang() {
        ablegen(buch("abend", "Abendrot"))
        ablegen(buch("grab", "Das Grab"))
        ablegen(buch("af", "Abendfeuer"))
        ablegen(buch("lf", "Leuchtfeuer"))
        assertEquals(setOf("abend", "af"), suche("ab").toSet(), "«ab» nur als Wortanfang, nicht in «Grab»")
        assertEquals(listOf("af"), suche("ab feuer"), "kurzes Wort bleibt Pflicht, als Wortanfang")
        assertNull(suchausdruck("ab")!!.teilwort, "ohne Wort ab 3 Zeichen keine Teilwort-Suche")
    }

    @Test
    fun beschreibungNichtImTeilwort() {
        // Wie 0.8.0: Teilwörter nur in Titel, Personen und Reihe; die Beschreibung trifft nur am Wortanfang.
        ablegen(buch("b", "Anderes", beschreibung = "Am Leuchtfeuer"))
        ablegen(buch("r", "Band 1", reihen = listOf(Reihe("Die Leuchtfeuer-Saga", "1"))))
        assertEquals(listOf("r"), suche("feuer"))
        assertEquals(setOf("b", "r"), suche("leuchtfeuer").toSet())
    }

    @Test
    fun grenzeGiltFuerVereinigung() {
        for (i in 1..5) ablegen(buch("anfang$i", "Feuer $i"))
        for (i in 1..5) ablegen(buch("teil$i", "Leuchtfeuer $i"))
        assertEquals(7, suche("feuer", max = 7).size)
        assertTrue(suche("feuer", max = 7).take(5).all { it.startsWith("anfang") })
        assertEquals(10, suche("feuer").size)
    }

    @Test
    fun ersetzenUndLoeschenTreffenBeideTabellen() {
        ablegen(buch("e", "Leuchtfeuer"))
        ablegen(buch("e", "Sternwarte"))
        assertEquals("1", wert("SELECT count(*) FROM buch_tri"), "eine Trigramm-Zeile je Buch")
        assertEquals(emptyList(), suche("feuer"), "alter Text ist ersetzt")
        assertEquals(listOf("e"), suche("warte"))

        sql("DELETE FROM buch WHERE id = 'e'")
        assertEquals("0", wert("SELECT count(*) FROM buch_fts"))
        assertEquals("0", wert("SELECT count(*) FROM buch_tri"))
        assertEquals(emptyList(), suche("warte"))
    }

    @Test
    fun folgtIdUmschreibung() {
        ablegen(buch("alt", "Leuchtfeuer"))
        sql("UPDATE buch SET id = 'neu' WHERE id = 'alt'")
        assertEquals(listOf("neu"), suche("feuer"))
    }

    @Test
    fun operatorenNeutral() {
        ablegen(buch("a", "Not und Elend"))
        val eingaben = listOf(
            "NOT", "not elend", "a OR b", "NEAR(a b)", "\"", "\"\"\"", "*", "(", ")", "title:x", "titel:not",
            "^ganz", "-ganz", "a AND", "OR", "{titel}: not", "'", "\\", "a\"b", "\u0000", "‮", "", "   ", "😀 not",
            "lend OR x", "NEAR(lend)", "(lend", "lend*",
        )
        for (e in eingaben) suche(e) // darf nie werfen (fts5: syntax error)
        assertEquals(listOf("a"), suche("lend"), "Teilwort aus «Elend»")
        assertEquals(emptyList(), suche("lend OR zebra"), "OR wirkt nicht, alle Wörter müssen treffen")
        val viele = (1..500).joinToString(" ") { "wort$it" }
        assertTrue(suchausdruck(viele)!!.teilwort!!.split(" AND ").size <= MAX_SUCHWOERTER)
        suche(viele)
    }

    @Test
    fun migrationBefuelltBestehendeDb() {
        ablegen(buch("l", "Das Leuchtfeuer", autoren = listOf("Gartenmüller")))
        ablegen(buch("x", "Anderes"))
        // Stand vor Schema 9 herstellen: ohne buch_tri und Trigger, Version 8.
        sql("DROP TRIGGER buch_suche_loeschen")
        sql("DROP TABLE buch_tri")
        sql("PRAGMA user_version = 8")
        anfrageDb.close()

        anfrageDb = AnfrageDb(pfad)
        db = BibliothekDb(anfrageDb)
        assertEquals("12", wert("PRAGMA user_version"))
        assertEquals("2", wert("SELECT count(*) FROM buch_tri"))
        assertEquals(listOf("l"), suche("feuer"))
        assertEquals(listOf("l"), suche("mueller"))
        sql("DELETE FROM buch WHERE id = 'l'")
        assertEquals("1", wert("SELECT count(*) FROM buch_tri"), "Trigger ist angelegt")
    }
}
