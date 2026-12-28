package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BeigabenTest {

    @Test
    fun nfoFelder() {
        val nfo = """
            General Information
            ===================
            Title:                  Das Leuchtfeuer: Ein Roman
            Author:                 Ada Beispiel, Bert Muster
            Narrator:               Carla Stimme
            Series Name:            Leuchtturm
            Position in Series:     2
            Genre:                  Roman, Abenteuer
            Release Date:           03.05.2019
            Language:               Deutsch
            Unbekannt:              wird übergangen

            Book Description
            ================
            Ein kurzer Text.
            Zweite Zeile.
        """.trimIndent()
        val m = nfoLesen(nfo)
        assertEquals("Das Leuchtfeuer", m.titel)
        assertEquals("Ein Roman", m.untertitel)
        assertEquals(listOf("Ada Beispiel", "Bert Muster"), m.autoren)
        assertEquals(listOf("Carla Stimme"), m.sprecher)
        assertEquals(listOf(Reihe("Leuchtturm", "2")), m.reihen)
        assertEquals(listOf("Roman", "Abenteuer"), m.genres)
        assertEquals("2019", m.jahr)
        assertEquals("Deutsch", m.sprache)
        assertEquals("Ein kurzer Text.\nZweite Zeile.", m.beschreibungHtml)
        // Leere Eingabe gibt leere Metadaten.
        assertEquals(Metadaten(), nfoLesen(""))
    }

    @Test
    fun absMetadatenJson() {
        val json = """
            {
              "tags": ["Lieblinge"], "title": "Das Leuchtfeuer", "subtitle": "Ein Roman",
              "authors": ["Ada Beispiel", " ", "Bert Muster"], "narrators": ["Carla Stimme"],
              "series": ["Leuchtturm #2", "Sammlung"], "genres": ["Roman"],
              "publishedYear": 2019, "publisher": "Beispielverlag",
              "description": "<p>Ein <b>kurzer</b> Text.</p>", "isbn": "9783000000001",
              "asin": "B0015T963C", "language": "de", "explicit": false, "chapters": []
            }
        """.trimIndent()
        val m = absMetadatenLesen(json)
        assertEquals("Das Leuchtfeuer", m.titel)
        assertEquals("Ein Roman", m.untertitel)
        assertEquals(listOf("Ada Beispiel", "Bert Muster"), m.autoren)
        assertEquals(listOf("Carla Stimme"), m.sprecher)
        assertEquals(listOf(Reihe("Leuchtturm", "2"), Reihe("Sammlung", null)), m.reihen)
        assertEquals(listOf("Roman"), m.genres)
        assertEquals(listOf("Lieblinge"), m.tags)
        assertEquals("<p>Ein <b>kurzer</b> Text.</p>", m.beschreibungHtml)
        assertEquals("9783000000001", m.isbn)
        assertEquals("B0015T963C", m.asin)
        assertEquals("de", m.sprache)
        assertEquals("Beispielverlag", m.verlag)
        assertEquals("2019", m.jahr)

        // Altes Format mit verschachteltem «metadata»; falsche Typen fallen weg.
        val alt = absMetadatenLesen("""{"metadata": {"title": "Alt", "authors": "kein Array", "genres": [1, "Krimi"]}}""")
        assertEquals("Alt", alt.titel)
        assertEquals(emptyList(), alt.autoren)
        assertEquals(listOf("Krimi"), alt.genres)

        // Kaputtes oder fremdes JSON gibt leere Metadaten statt eines Fehlers.
        for (kaputt in listOf("", "nicht json", "[1,2]", "{\"title\": ", "[".repeat(100_000))) {
            assertEquals(Metadaten(), absMetadatenLesen(kaputt), kaputt.take(20))
        }
    }

    @Test
    fun zusammenfuehrenErsterNichtLeerer() {
        val eingebettet = Metadaten(titel = "  ", autoren = emptyList(), sprache = "de")
        val beigabe = Metadaten(titel = "Aus der Beigabe", autoren = listOf("Ada Beispiel"), genres = listOf("Roman"), sprache = "en")
        val ordner = Metadaten(titel = "Aus dem Ordner", autoren = listOf("Ordner Autor"), reihen = listOf(Reihe("Leuchtturm", "1")))
        val m = zusammenfuehren(listOf(eingebettet, beigabe, ordner))
        assertEquals("Aus der Beigabe", m.titel)
        assertEquals(listOf("Ada Beispiel"), m.autoren)
        assertEquals(listOf("Roman"), m.genres)
        assertEquals(listOf(Reihe("Leuchtturm", "1")), m.reihen)
        assertEquals("de", m.sprache)
        assertEquals(Metadaten(), zusammenfuehren(emptyList()))
    }

    @Test
    fun zusammenfuehrenBereinigtUndBegrenzt() {
        val bidi = "‮"
        val roh = Metadaten(
            titel = "Das\u0000 Leucht${bidi}feuer\u0007" + "x".repeat(600),
            untertitel = "u".repeat(600),
            autoren = (1..30).map { "Autor $it" } + "Autor 1",
            sprecher = listOf("s".repeat(300)),
            reihen = listOf(Reihe("r".repeat(300), "1")),
            beschreibungHtml = "<p>Ein <b>kurzer</b>\u0000 Text.</p><script>böse()</script>" + "<p>${"w".repeat(30_000)}</p>",
            isbn = "978-3-00-000000-1" + "9".repeat(100),
            sprache = "de".repeat(50),
        )
        val m = zusammenfuehren(listOf(roh))
        assertTrue(m.titel!!.startsWith("Das Leuchtfeuer"), m.titel)
        assertEquals(500, m.titel!!.length)
        assertEquals(500, m.untertitel!!.length)
        assertEquals(20, m.autoren.size)
        assertEquals("Autor 1", m.autoren.first())
        assertEquals(200, m.sprecher.single().length)
        assertEquals(200, m.reihen.single().name.length)
        // Beschreibung: Klartext (E4), Steuerzeichen weg, höchstens 20000 Zeichen (E8).
        val text = m.beschreibung!!
        assertTrue(text.startsWith("Ein kurzer Text."), text.take(40))
        assertTrue('<' !in text && "böse" !in text)
        assertEquals(20_000, text.length)
        assertTrue(m.isbn!!.length <= 32)
        assertTrue(m.sprache!!.length <= 35)
        for (feld in listOf(m.titel!!, m.beschreibung!!, m.beschreibungHtml!!)) {
            assertTrue(feld.none { it == '\u0000' || it == '\u0007' || it == '‮' }, feld.take(40))
        }
        // Ein Feld, das nach der Bereinigung leer ist, zählt als leer.
        val leer = zusammenfuehren(listOf(Metadaten(titel = "\u0000‮ "), Metadaten(titel = "Zweiter")))
        assertEquals("Zweiter", leer.titel)
        assertNull(zusammenfuehren(listOf(Metadaten(beschreibungHtml = "<br/>"))).beschreibung)
    }
}
