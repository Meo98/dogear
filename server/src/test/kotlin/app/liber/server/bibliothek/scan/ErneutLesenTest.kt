package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.lesen.Gelesen
import app.liber.server.bibliothek.lesen.Metadaten
import app.liber.server.bibliothek.lesen.PdfArbeiter
import app.liber.server.bibliothek.lesen.UngueltigeDatei
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fix-Welle C: Ein PDF, das nur wegen Zeitüberschreitung (oder Unterbrechung) nicht gelesen wurde, ist nicht
 * dauerhaft ungültig: Es trägt `erneut_lesen`, und der nächste Lauf liest es neu, auch ohne Dateiänderung.
 */
class ErneutLesenTest {
    private val ordner: Path = Files.createTempDirectory("liber-erneut")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private val arbeiter = PdfArbeiter(threads = 1)

    @AfterTest
    fun aufraeumen() {
        arbeiter.beenden()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private val aufrufe = AtomicInteger()

    /** Wie das PDF gerade «gelesen» wird. */
    private var pdf: (Path) -> Gelesen = { throw UngueltigeDatei("PDF-Zeitlimit von 30000 ms überschritten", voruebergehend = true) }

    private val scanner = Scanner(
        db, listOf(buecher),
        Extraktion(pdf = { p -> aufrufe.incrementAndGet(); pdf(p) }),
        ablage,
    )

    @Test
    fun zeitueberschreitungWirdErneutGelesen() = runBlocking {
        TestMedien.pdf(buecherPfad.resolve("Langsam.pdf"))
        scanner.vollscan()
        val z = db.zeilen().single()
        assertTrue(z.buch.ungueltig)
        assertTrue(z.erneutLesen, "nur vorläufig ungültig")
        assertEquals(1, aufrufe.get())

        // Nächster Lauf ohne Dateiänderung: wieder gelesen, jetzt mit Erfolg.
        pdf = { Gelesen(Metadaten(titel = "Endlich gelesen"), null) }
        scanner.vollscan()
        assertEquals(2, aufrufe.get())
        val danach = db.zeilen().single()
        assertFalse(danach.buch.ungueltig)
        assertFalse(danach.erneutLesen)
        assertEquals("Endlich gelesen", danach.buch.titel)
        assertEquals(z.buch.id, danach.buch.id)

        // Danach unverändert: nicht mehr gelesen.
        scanner.vollscan()
        assertEquals(2, aufrufe.get())
    }

    @Test
    fun kaputtesPdfBleibtUngueltigOhneNeuLesen() = runBlocking {
        TestMedien.pdf(buecherPfad.resolve("Kaputt.pdf"))
        pdf = { throw UngueltigeDatei("PDF nicht lesbar: kaputt") }
        scanner.vollscan()
        val z = db.zeilen().single()
        assertTrue(z.buch.ungueltig)
        assertFalse(z.erneutLesen)
        scanner.vollscan()
        assertEquals(1, aufrufe.get(), "kaputt heisst: erst bei Dateiänderung neu")
    }

    @Test
    fun pdfArbeiterMeldetZeitlimitAlsVoruebergehend() {
        val zeit = assertFailsWith<UngueltigeDatei> { arbeiter.ausfuehren(50) { Thread.sleep(500) } }
        assertTrue(zeit.voruebergehend)
        Thread.sleep(600) // Platz wird erst frei, wenn der Auftrag endet (E7)
        val kaputt = assertFailsWith<UngueltigeDatei> { arbeiter.ausfuehren(5_000) { throw IllegalStateException("kaputt") } }
        assertFalse(kaputt.voruebergehend)
    }
}
