package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.TestMedien
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PdfLeserTest {
    private val ordner: Path = Files.createTempDirectory("liber-pdf")
    private val leser = PdfLeser()

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    @Test
    fun infoTitelUndAutor() {
        val g = leser.lesen(TestMedien.pdf(ordner.resolve("a.pdf")))
        assertEquals("Ein Bericht", g.meta.titel)
        assertEquals(listOf("Bea Muster"), g.meta.autoren)
    }

    @Test
    fun xmpGewinntVorInfo() {
        val g = leser.lesen(TestMedien.pdf(ordner.resolve("b.pdf"), titel = "Info-Titel", xmpTitel = "Der XMP-Titel"))
        assertEquals("Der XMP-Titel", g.meta.titel)
        // Ohne dc:creator kommt der Autor aus /Info.
        assertEquals(listOf("Bea Muster"), g.meta.autoren)
    }

    @Test
    fun dateinameAlsTitelZaehltNicht() {
        val mitEndung = leser.lesen(TestMedien.pdf(ordner.resolve("scan_0042.pdf"), titel = "scan_0042.pdf"))
        assertNull(mitEndung.meta.titel)
        val ohneEndung = leser.lesen(TestMedien.pdf(ordner.resolve("scan_0043.pdf"), titel = "scan_0043"))
        assertNull(ohneEndung.meta.titel)
        val ohneInfo = leser.lesen(TestMedien.pdf(ordner.resolve("c.pdf"), titel = null, autor = null))
        assertNull(ohneInfo.meta.titel)
        assertEquals(emptyList(), ohneInfo.meta.autoren)
    }

    @Test
    fun coverIstSeiteEins() {
        val g = leser.lesen(TestMedien.pdf(ordner.resolve("d.pdf")))
        val bytes = assertNotNull(g.cover)
        // JPEG-Signatur FF D8 FF
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        assertEquals(0xFF.toByte(), bytes[2])
        val bild = assertNotNull(ImageIO.read(ByteArrayInputStream(bytes)))
        assertTrue(bild.width > 0)
        // A5 = 420 × 595 pt; bei 100 dpi rund 583 × 827 px, hochkant.
        assertTrue(bild.width in 570..600, "Breite ${bild.width}")
        assertTrue(bild.height > bild.width)
    }

    @Test
    fun kaputtesPdfUngueltig() {
        val muell = ordner.resolve("muell.pdf")
        Files.write(muell, "%PDF-1.7\n".toByteArray() + ByteArray(4000) { (it * 31 % 251).toByte() })
        assertFailsWith<UngueltigeDatei> { leser.lesen(muell) }

        val echt = Files.readAllBytes(TestMedien.pdf(ordner.resolve("echt.pdf")))
        val abgeschnitten = ordner.resolve("abgeschnitten.pdf")
        Files.write(abgeschnitten, echt.copyOf(echt.size / 3))
        assertFailsWith<UngueltigeDatei> { leser.lesen(abgeschnitten) }

        assertFailsWith<UngueltigeDatei> { leser.lesen(ordner.resolve("gibtsnicht.pdf")) }
    }

    @Test
    fun zeitlimitGreift() {
        val gross = TestMedien.pdf(ordner.resolve("gross.pdf"), seiten = 200)
        val start = System.nanoTime()
        assertFailsWith<UngueltigeDatei> { PdfLeser(zeitlimitMs = 1).lesen(gross) }
        val dauerMs = (System.nanoTime() - start) / 1_000_000
        assertTrue(dauerMs < 5_000, "dauerte $dauerMs ms")
    }
}
