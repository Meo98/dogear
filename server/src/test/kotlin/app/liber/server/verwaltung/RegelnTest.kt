package app.liber.server.verwaltung

import app.liber.server.abs.AbsItem
import app.liber.server.abs.AbsMedia
import app.liber.server.abs.AbsMetadaten
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RegelnTest {

    /** Ein ausgedachtes ABS-Item; `format` ist die E-Book-Endung oder `"hoerbuch"`. */
    private fun item(
        id: String,
        titel: String,
        autor: String? = "Franz Kafka",
        format: String = "epub",
        isbn: String? = null,
        addedAt: Long = 0,
        fehlt: Boolean = false,
        ungueltig: Boolean = false,
    ) = AbsItem(
        id = id,
        addedAt = addedAt,
        relPath = "$titel.$format",
        isMissing = fehlt,
        isInvalid = ungueltig,
        media = AbsMedia(
            metadata = AbsMetadaten(title = titel, authorName = autor, isbn = isbn),
            numAudioFiles = if (format == "hoerbuch") 2 else 0,
            ebookFormat = format.takeIf { it != "hoerbuch" },
        ),
    )

    private fun ids(gruppen: List<List<AbsItem>>) = gruppen.map { g -> g.map { it.id } }

    @Test
    fun fehlendUndUngueltig() {
        val items = listOf(
            item("a", "Zauberberg", fehlt = true),
            item("b", "Amerika"),
            item("c", "Brief an den Vater", ungueltig = true),
        )
        assertEquals(listOf("c", "a"), fehlend(items).map { it.id })
    }

    @Test
    fun gleicherTitelAutorFormatIstDoppelt() {
        val items = listOf(item("neu", "Der Process", addedAt = 2), item("alt", "Der Process", addedAt = 1), item("x", "Amerika"))
        assertEquals(listOf(listOf("alt", "neu")), ids(doppelteGruppen(items)))
    }

    @Test
    fun unterstrichUndLeerzeichenGleich() {
        val items = listOf(item("a", "Die_Verwandlung", addedAt = 1), item("b", "Die Verwandlung", addedAt = 2))
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun grossKleinUndSatzzeichenEgal() {
        val items = listOf(
            item("a", "Das Schloss!", autor = "Franz Kafka", addedAt = 1),
            item("b", "das schloss", autor = "FRANZ KAFKA.", addedAt = 2),
        )
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun buchUndHoerbuchNichtDoppelt() {
        val items = listOf(item("a", "Der Process"), item("b", "Der Process", format = "hoerbuch"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun epubUndPdfNichtDoppelt() {
        val items = listOf(item("a", "Der Process", isbn = "9783150091524"), item("b", "Der Process", format = "pdf", isbn = "9783150091524"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun ohneAutorTrifftNurOhneAutor() {
        val items = listOf(
            item("a", "Der Process", autor = null, addedAt = 1),
            item("b", "Der Process", autor = "Franz Kafka", addedAt = 2),
            item("c", "Der Process", autor = "  ", addedAt = 3),
        )
        // Leerer Autor zählt wie kein Autor.
        assertEquals(listOf(listOf("a", "c")), ids(doppelteGruppen(items)))
    }

    @Test
    fun gleicheIsbnAndererTitelDoppelt() {
        val items = listOf(
            item("a", "Der Proceß", isbn = "978-3-15-009152-4", addedAt = 1),
            item("b", "Der Process (Reclam)", autor = "Kafka", isbn = "9783150091524", addedAt = 2),
        )
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun transitivUeberIsbnUndTitel() {
        val items = listOf(
            item("c", "Process, Der", autor = "Kafka", isbn = "315009152X", addedAt = 3),
            item("a", "Der Process", addedAt = 1),
            item("b", "Der_Process", isbn = "315009152x", addedAt = 2),
            item("z", "Amerika", addedAt = 0),
        )
        assertEquals(listOf(listOf("a", "b", "c")), ids(doppelteGruppen(items)))
    }

    @Test
    fun kurzerTitelZaehltNicht() {
        val items = listOf(item("a", "X"), item("b", "X"), item("c", "?"), item("d", "?"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun ungueltigeIsbnZaehltNicht() {
        val items = listOf(item("a", "Amerika", isbn = "123"), item("b", "Das Schloss", isbn = "123"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun gruppenNachTitelDesErsten() {
        val items = listOf(
            item("z1", "Zauberberg", addedAt = 1), item("z2", "Zauberberg", addedAt = 2),
            item("a1", "Amerika", addedAt = 3), item("a2", "Amerika", addedAt = 4),
        )
        assertEquals(listOf(listOf("a1", "a2"), listOf("z1", "z2")), ids(doppelteGruppen(items)))
    }

    @Test
    fun dateinameUnterstrich() {
        assertTrue(siehtWieDateinameAus("Die_Verwandlung"))
        assertFalse(siehtWieDateinameAus("Die_Verwandlung von Kafka"))
    }

    @Test
    fun dateinameEndung() {
        assertTrue(siehtWieDateinameAus("Der Process.epub"))
        assertTrue(siehtWieDateinameAus("Hörbuch Teil 1.M4B"))
        assertTrue(siehtWieDateinameAus("comic.cbz"))
        assertFalse(siehtWieDateinameAus("Das Leben auf dem Mars.de"))
    }

    @Test
    fun dateinameZweiTrenner() {
        assertTrue(siehtWieDateinameAus("Kafka-Der-Process"))
        assertTrue(siehtWieDateinameAus("kafka.der.process"))
        assertTrue(siehtWieDateinameAus("Kafka-Der.Process"))
    }

    @Test
    fun echterTitelMitBindestrichNicht() {
        assertFalse(siehtWieDateinameAus("Jean-Paul"))
        assertFalse(siehtWieDateinameAus("Der Process"))
        assertFalse(siehtWieDateinameAus("Harry Potter - Der Stein der Weisen"))
        assertFalse(siehtWieDateinameAus("Momo"))
    }
}
