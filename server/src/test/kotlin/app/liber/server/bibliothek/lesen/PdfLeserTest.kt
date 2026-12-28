package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.TestMedien
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PdfLeserTest {
    private val ordner: Path = Files.createTempDirectory("liber-pdf")
    private val arbeiter = PdfArbeiter(threads = 2)
    private val leser = PdfLeser(arbeiter = arbeiter)

    @AfterTest
    fun aufraeumen() {
        arbeiter.beenden()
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

    /** Wartet, bis alle Plätze des Arbeiters frei sind (abgelaufene Aufträge laufen im Hintergrund zu Ende). */
    private fun warteBisFrei(a: PdfArbeiter) {
        val ende = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (a.belegt > 0 && System.nanoTime() < ende) Thread.sleep(10)
        assertEquals(0, a.belegt, "Arbeiter nach 20 s noch belegt")
    }

    @Test
    fun abgelaufenerAuftragHinterlaesstNichtsOffen() {
        val gross = TestMedien.pdf(ordner.resolve("gross.pdf"), seiten = 200)
        val temp = Files.createDirectories(ordner.resolve("temp"))
        val eigen = PdfLeser(zeitlimitMs = 1, arbeiter = arbeiter, tempOrdner = temp)
        // Abgelaufene Aufträge halten ihren Platz, darum kommt ab dem dritten auch «ausgelastet» (E10).
        repeat(5) {
            val fehler = assertFails { eigen.lesen(gross) }
            assertTrue(fehler is UngueltigeDatei || fehler is LeserAusgelastet, fehler.toString())
        }
        warteBisFrei(arbeiter)
        assertEquals(0, arbeiter.offeneDokumente, "Dokument nach Zeitablauf nicht geschlossen")
        Files.list(temp).use { assertEquals(emptyList(), it.toList(), "Temp-Dateien übrig") }
        // Auch ein normaler Lauf schliesst alles.
        PdfLeser(arbeiter = arbeiter, tempOrdner = temp).lesen(gross)
        assertEquals(0, arbeiter.offeneDokumente)
        Files.list(temp).use { assertEquals(emptyList(), it.toList()) }
    }

    @Test
    fun vollerArbeiterLehntSofortAb() {
        val frei = CountDownLatch(1)
        // Zwei Aufträge blockieren, laufen über ihr Zeitlimit und halten ihren Platz weiter.
        repeat(2) {
            assertFailsWith<UngueltigeDatei> { arbeiter.ausfuehren(zeitlimitMs = 50) { frei.await() } }
        }
        assertEquals(2, arbeiter.belegt)
        val datei = TestMedien.pdf(ordner.resolve("e.pdf"))
        val start = System.nanoTime()
        val fehler = assertFailsWith<LeserAusgelastet> { leser.lesen(datei) }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 1_000, "nicht sofort abgelehnt")
        assertTrue("später erneut" in fehler.meldung, fehler.meldung)
        frei.countDown()
        warteBisFrei(arbeiter)
        assertEquals("Ein Bericht", leser.lesen(datei).meta.titel)
    }

    @Test
    fun verschluesseltesPdf() {
        fun verschluesselt(name: String, benutzerPasswort: String): Path {
            val ziel = ordner.resolve(name)
            Loader.loadPDF(TestMedien.pdf(ordner.resolve("roh-$name")).toFile()).use { doc ->
                doc.protect(StandardProtectionPolicy("eigner", benutzerPasswort, AccessPermission()).apply { encryptionKeyLength = 256 })
                doc.save(ziel.toFile())
            }
            return ziel
        }
        // Mit Benutzerpasswort: nicht lesbar.
        assertFailsWith<UngueltigeDatei> { leser.lesen(verschluesselt("zu.pdf", "geheim")) }
        // Ohne Benutzerpasswort (nur Rechte eingeschränkt): normal lesbar.
        val offen = leser.lesen(verschluesselt("offen.pdf", ""))
        assertEquals("Ein Bericht", offen.meta.titel)
        assertNotNull(offen.cover)
    }

    @Test
    fun riesigeSeiteWirdBegrenzt() {
        val ziel = ordner.resolve("riesig.pdf")
        PDDocument().use { doc ->
            // 14400 pt = 200 Zoll, das PDF-Maximum; bei 100 dpi wären das 20000 px.
            doc.addPage(PDPage(PDRectangle(14_400f, 7_200f)))
            doc.save(ziel.toFile())
        }
        val bild = assertNotNull(ImageIO.read(ByteArrayInputStream(assertNotNull(leser.lesen(ziel).cover))))
        assertTrue(bild.width <= 2000 && bild.height <= 2000, "${bild.width}×${bild.height}")
        assertTrue(bild.width >= 1990, "Breite ${bild.width}")
    }
}
