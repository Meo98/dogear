package app.liber.server.bibliothek

import app.liber.server.anfrage.AnfrageDb
import app.liber.shared.BuchFormat
import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SucheTest {

    private val ordner: Path = Files.createTempDirectory("liber-suche")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val wurzel = db.wurzel(ordner.resolve("buecher"), WurzelArt.BUECHER)

    @AfterTest
    fun schliessen() = anfrageDb.close()

    private fun buch(
        id: String,
        titel: String,
        autoren: List<String> = emptyList(),
        beschreibung: String? = null,
        untertitel: String? = null,
        sprecher: List<String> = emptyList(),
        reihen: List<Reihe> = emptyList(),
    ) = Buch(
        id = id, titel = titel, untertitel = untertitel, autoren = autoren, sprecher = sprecher, reihen = reihen,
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

    /** Die Suche wie der Server sie macht: Ausdruck bauen, leer heisst kein Treffer. */
    private fun suche(q: String): List<String> = ftsAusdruck(q)?.let { db.suchen(it) } ?: emptyList()

    @Test
    fun strasseFindetStrasseMitEszett() {
        ablegen(buch("s", "Die große Straße"))
        assertEquals(listOf("s"), suche("strasse"))
        assertEquals(listOf("s"), suche("Straße"))
        assertEquals(listOf("s"), suche("GROSSE"))
        assertEquals("die grosse strasse", suchNormal("Die große Straße"))
        assertEquals("strasse", suchNormal("STRAẞE"))
    }

    @Test
    fun maerchenUndMarchenFindenMaerchen() {
        ablegen(buch("m", "Grimms Märchen"))
        ablegen(buch("x", "Anderes"))
        assertEquals(listOf("m"), suche("maerchen"))
        assertEquals(listOf("m"), suche("Marchen"))
        assertEquals(listOf("m"), suche("märchen"))
        assertEquals(listOf("m"), suche("MÄRCH"))
        assertEquals("grimms märchen maerchen", indexText("Grimms Märchen"))
        assertEquals("(\"maerchen\"* OR \"marchen\"*)", ftsAusdruck("maerchen"))
        assertEquals("(\"märchen\"* OR \"maerchen\"*)", ftsAusdruck("Märchen"))
    }

    @Test
    fun muellerFindetMueller() {
        ablegen(buch("ue", "Ein Buch", autoren = listOf("Hans Mueller")))
        ablegen(buch("u", "Noch eins", autoren = listOf("Eva Müller")))
        assertEquals(setOf("ue", "u"), suche("Müller").toSet(), "Abfrage mit Umlaut findet auch «Mueller»")
        assertEquals(setOf("ue", "u"), suche("mueller").toSet(), "Abfrage «mueller» findet auch «Müller»")
        assertEquals(listOf("u"), suche("muller"), "«muller» trifft nur «Müller» (FTS5 entfernt das Trema), nicht «Mueller»")
    }

    @Test
    fun praefixJedesWorts() {
        ablegen(buch("l", "Das Leuchtfeuer"))
        assertEquals(emptyList(), suche("leucht feu"), "«feu» ist kein Wortanfang")
        assertEquals(listOf("l"), suche("leucht das"))
        assertEquals(listOf("l"), suche("da leu"))
        assertEquals("\"leucht\"* AND \"das\"*", ftsAusdruck("leucht das"))
    }

    @Test
    fun wortUnd() {
        ablegen(buch("a", "Der rote Drache"))
        ablegen(buch("b", "Der blaue Drache"))
        ablegen(buch("c", "Der rote Mond"))
        assertEquals(listOf("a"), suche("rote drache"))
        assertEquals(setOf("a", "b"), suche("drache").toSet())
        assertEquals(emptyList(), suche("rote zebra"))
    }

    @Test
    fun operatorenNeutral() {
        ablegen(buch("a", "Not und Elend", autoren = listOf("Titel Mann")))
        ablegen(buch("b", "Ganz anderes"))
        val eingaben = listOf(
            "NOT", "not elend", "a OR b", "NEAR(a b)", "\"", "\"\"\"", "*", "**", "(", ")", "title:x", "titel:not",
            "^ganz", "-ganz", "+ganz", "a AND", "OR", "{titel}: not", "x:", "NEAR", "ganz NOT anderes", "'", "\\",
            "a\"b", "\u0000", "‮", "", "   ", "😀 not",
        )
        for (e in eingaben) {
            // Darf nie werfen (fts5: syntax error) – Treffer sind egal.
            suche(e)
        }
        // Operatoren wirken nicht: «ganz NOT anderes» sucht drei Wörter, also kein Ausschluss.
        assertEquals(emptyList(), suche("ganz NOT anderes"))
        assertEquals(listOf("a"), suche("not elend"))
        assertEquals(listOf("a"), suche("titel:not"), "Spaltenfilter wirkt nicht, «titel» ist ein Wort")
        assertEquals(emptyList(), suche("ganz OR elend"))
        // Grenzen: lange Eingaben und viele Wörter werden gekürzt.
        val viele = (1..500).joinToString(" ") { "w$it" }
        val ausdruck = ftsAusdruck(viele)!!
        assertTrue(ausdruck.split(" AND ").size <= MAX_SUCHWOERTER, ausdruck)
        assertTrue(ftsAusdruck("x".repeat(10_000))!!.length < MAX_SUCHLAENGE + 10)
        suche(viele)
    }

    @Test
    fun nfdDateinameFindbar() {
        val nfd = Normalizer.normalize("Bücherwürmer", Normalizer.Form.NFD)
        ablegen(buch("n", nfd))
        assertEquals(listOf("n"), suche("Bücherwürmer"))
        assertEquals(listOf("n"), suche("buecher"))
        assertEquals(listOf("n"), suche(Normalizer.normalize("bücher", Normalizer.Form.NFD)))
        assertEquals("bücherwürmer", suchNormal(nfd))
    }

    @Test
    fun leerNachNormalisierungNull() {
        assertNull(ftsAusdruck(""))
        assertNull(ftsAusdruck("   "))
        assertNull(ftsAusdruck("!?*()\":^-_"))
        assertEquals("", suchNormal("__--"))
    }

    @Test
    fun titelVorBeschreibung() {
        ablegen(buch("beschr", "Anderes", beschreibung = "Ein Drache fliegt"))
        ablegen(buch("titel", "Drachenzeit"))
        ablegen(buch("reihe", "Etwas", reihen = listOf(Reihe("Drachenreihe", "2"))))
        ablegen(buch("person", "Nichts", sprecher = listOf("Ernst Drachmann")))
        assertEquals(listOf("titel", "person", "reihe", "beschr"), suche("drach"))
    }

    @Test
    fun ftsTextFelder() {
        val lang = "ä".repeat(3000)
        val t = ftsText(
            buch(
                "f", "Der_Titel", untertitel = "Unter Ölung", autoren = listOf("A. Autor"), sprecher = listOf("S. Sprecher"),
                reihen = listOf(Reihe("Große Reihe", "1.5")), beschreibung = lang,
            ),
        )
        assertEquals("der titel unter ölung oelung", t.titel)
        assertEquals("a autor s sprecher", t.personen)
        assertEquals("grosse reihe 1 5", t.reihe)
        assertEquals(indexText(lang.take(2000)), t.beschreibung)
    }
}
