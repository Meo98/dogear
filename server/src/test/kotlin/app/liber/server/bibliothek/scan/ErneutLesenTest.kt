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
    private var jetzt = 1_000_000L
    private val stunde = 60L * 60 * 1000

    /** Wie das PDF gerade «gelesen» wird. */
    private var pdf: (Path) -> Gelesen = { throw UngueltigeDatei("PDF-Zeitlimit von 30000 ms überschritten", voruebergehend = true) }

    private val scanner = Scanner(
        db, listOf(buecher),
        Extraktion(pdf = { p -> aufrufe.incrementAndGet(); pdf(p) }),
        ablage,
        uhr = { jetzt },
    )

    @Test
    fun zeitueberschreitungWirdErneutGelesen() = runBlocking {
        TestMedien.pdf(buecherPfad.resolve("Langsam.pdf"))
        scanner.vollscan()
        val z = db.zeilen().single()
        assertTrue(z.buch.ungueltig)
        assertTrue(z.erneutLesen, "nur vorläufig ungültig")
        assertEquals(1, aufrufe.get())

        // Vor Ablauf des Abstands (1 h) nicht erneut.
        scanner.vollscan()
        assertEquals(1, aufrufe.get())
        // Danach ohne Dateiänderung: wieder gelesen, jetzt mit Erfolg.
        jetzt += stunde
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
    fun hoechstensDreiVersucheDannDauerhaftBisDateiaenderung() = runBlocking {
        val datei = TestMedien.pdf(buecherPfad.resolve("Zaeh.pdf"))
        scanner.vollscan() // Versuch 1
        jetzt += stunde
        scanner.vollscan() // Versuch 2
        assertEquals(2, aufrufe.get())
        jetzt += stunde
        scanner.vollscan()
        assertEquals(2, aufrufe.get(), "Abstand wächst: nach 2 Versuchen noch nicht")
        jetzt += 6 * stunde
        scanner.vollscan() // Versuch 3
        assertEquals(3, aufrufe.get())
        val z = db.zeilen().single()
        assertTrue(z.buch.ungueltig)
        assertFalse(z.erneutLesen, "nach 3 Versuchen dauerhaft ungültig")
        jetzt += 100 * stunde
        scanner.vollscan()
        assertEquals(3, aufrufe.get(), "kein weiterer Versuch ohne Dateiänderung")

        // Die Datei ändert sich: wieder von vorn (ein Versuch, danach wieder mit Abstand).
        TestMedien.pdf(datei, titel = "Neu kopiert", seiten = 3)
        scanner.vollscan()
        assertEquals(4, aufrufe.get())
        assertTrue(db.zeilen().single().erneutLesen)
        assertEquals(1, db.zeilen().single().erneutVersuche)
    }

    @Test
    fun ffprobeZeitlimitWirdBegrenztErneutVersucht() = runBlocking {
        val proben = AtomicInteger()
        val audio = object : app.liber.server.bibliothek.lesen.AudioLeser() {
            override fun proben(pfad: Path): app.liber.server.bibliothek.lesen.AudioProbe {
                proben.incrementAndGet()
                throw UngueltigeDatei("ffprobe: Zeitlimit von 30000 ms überschritten", voruebergehend = true)
            }
        }
        val hoer = Files.createDirectories(ordner.resolve("hoer/Langes Hoerbuch"))
        Files.write(hoer.resolve("01.mp3"), ByteArray(64))
        val hoerWurzel = db.wurzel(ordner.resolve("hoer"), WurzelArt.HOERBUECHER)
        val s = Scanner(db, listOf(hoerWurzel), Extraktion(audio = audio), ablage, uhr = { jetzt })
        s.vollscan()
        assertTrue(db.zeilen().single().erneutLesen)
        jetzt += stunde
        s.vollscan()
        jetzt += 6 * stunde
        s.vollscan()
        assertEquals(3, proben.get())
        assertFalse(db.zeilen().single().erneutLesen)
        jetzt += 100 * stunde
        s.vollscan()
        assertEquals(3, proben.get())
    }

    @Test
    fun prozessZeitlimitIstVoruebergehend() {
        val fehler = assertFailsWith<UngueltigeDatei> {
            app.liber.server.bibliothek.lesen.ausfuehren(listOf("sleep", "5"), 200)
        }
        assertTrue(fehler.voruebergehend)
        val code = assertFailsWith<UngueltigeDatei> { app.liber.server.bibliothek.lesen.ausfuehren(listOf("false"), 5_000) }
        assertFalse(code.voruebergehend)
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
