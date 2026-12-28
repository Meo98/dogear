package app.liber.server.backend

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.nativBereitFuer
import app.liber.shared.BuchFormat
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.server.application.ApplicationCall
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fix-Welle C, I3: Unter `nativ` ohne Admin-Token oder solange `buch` leer ist, bekommen auch Admins den ABS-Weg
 * (Hybrid-Weiche), mit einer WARN im Log.
 */
class HybridBereitTest {
    private val ordner: Path = Files.createTempDirectory("liber-hybrid-bereit")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    /** Liefert nur [buecher] und den eigenen Namen als Fortschritt; alles andere wird hier nicht gebraucht. */
    private class Fake(val name: String) : Bibliothek, Fortschritte {
        override suspend fun buecher(a: Aufrufer): List<Buch> = listOf(
            Buch(name, name, null, emptyList(), emptyList(), emptyList(), BuchFormat.EPUB, 0, 0, null, null, null, null, emptyList(), "g", name, false, false),
        )
        override suspend fun buch(a: Aufrufer, id: String): Buch = TODO()
        override suspend fun suchen(a: Aufrufer, q: String): List<Buch> = TODO()
        override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt = TODO()
        override suspend fun dateipfad(a: Aufrufer, id: String): Path = TODO()
        override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = TODO()
        override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = TODO()
        override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) = TODO()
        override suspend fun loeschen(a: Aufrufer, id: String): Boolean = TODO()
        var scans = 0
        var scanFehler = false
        override suspend fun scanAnstossen(a: Aufrufer) {
            scans++
            if (scanFehler) throw java.io.IOException("ABS weg")
        }
        override suspend fun alle(a: Aufrufer): List<Lesestand> = listOf(Lesestand(name, 0.0, null, false, null, null, 0))
        override suspend fun weiter(a: Aufrufer): List<Buch> = TODO()
        override suspend fun von(a: Aufrufer, id: String): Fortschritt? = TODO()
        override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = TODO()
        override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = TODO()
    }

    private val admin = Aufrufer("TOKEN-ADMIN") { Ich("usr_admin", "admin") }

    @Test
    fun nichtBereitAdminUeberAbsMitWarnung() = runBlocking {
        var bereit = false
        val bib = HybridBibliothek(Fake("nativ"), Fake("abs"), istAdmin = { true }, nativBereit = { bereit })
        val fort = HybridFortschritte(Fake("nativ"), Fake("abs"), istAdmin = { true }, nativBereit = { bereit })
        val log = LoggerFactory.getLogger("app.liber.server.backend.Hybrid") as Logger
        val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }
        log.addAppender(mitschnitt)
        try {
            assertEquals(listOf("abs"), bib.buecher(admin).map { it.id })
            assertEquals(listOf("abs"), bib.buecher(admin).map { it.id })
            assertEquals(listOf("abs"), fort.alle(admin).map { it.buchId })
            val warnungen = mitschnitt.list.filter { it.level == Level.WARN }
            assertTrue(warnungen.isNotEmpty(), "WARN im Log")
            assertTrue(warnungen.size <= 2, "nicht bei jeder Anfrage: ${warnungen.size}")
            bereit = true
            assertEquals(listOf("nativ"), bib.buecher(admin).map { it.id })
            assertEquals(listOf("nativ"), fort.alle(admin).map { it.buchId })
        } finally {
            log.detachAppender(mitschnitt)
        }
    }

    @Test
    fun bereitErstNachErstemVollstaendigemVollscan() = runBlocking {
        assertFalse(nativBereitFuer(mitToken = true, db = db)(), "noch kein Vollscan")
        assertFalse(nativBereitFuer(mitToken = true, db = null)())
        val pfad = Files.createDirectories(ordner.resolve("buecher"))
        TestMedien.epub(pfad.resolve("Eins.epub"), titel = "Eins")
        val wurzel = db.wurzel(pfad, WurzelArt.BUECHER)
        val cover = CoverAblage(ordner.resolve("s"), ordner.resolve("c"))
        // Ein Teilscan legt Bücher an, ist aber kein erster Vollscan: Admins bleiben über ABS.
        Scanner(db, listOf(wurzel), Extraktion(), cover).teilscan(wurzel, "Eins.epub", weg = false)
        assertTrue(db.zeilen().isNotEmpty(), "Buch ist da")
        assertFalse(nativBereitFuer(mitToken = true, db = db)(), "Erstscan noch nicht fertig")
        // Ein Vollscan mit offline wirkender Wurzel zählt nicht.
        val offline = db.wurzel(ordner.resolve("gibt-es-nicht"), WurzelArt.HOERBUECHER)
        Scanner(db, listOf(wurzel, offline), Extraktion(), cover).vollscan()
        assertFalse(nativBereitFuer(mitToken = true, db = db)(), "unvollständiger Vollscan")
        Scanner(db, listOf(wurzel), Extraktion(), cover).vollscan()
        assertTrue(nativBereitFuer(mitToken = true, db = db)())
        assertFalse(nativBereitFuer(mitToken = false, db = db)(), "ohne Token")
    }

    @Test
    fun adminScanStoesstAuchAbsAn() = runBlocking {
        val nativ = Fake("nativ")
        val abs = Fake("abs")
        val bib = HybridBibliothek(nativ, abs, istAdmin = { it == "TOKEN-ADMIN" })
        bib.scanAnstossen(admin)
        assertEquals(1, nativ.scans)
        assertEquals(1, abs.scans, "ABS legt das Item an, damit die ID-Übernahme greift")
        // Fällt der ABS-Scan aus, läuft der eigene trotzdem.
        abs.scanFehler = true
        bib.scanAnstossen(admin)
        assertEquals(2, nativ.scans)
        // Leser: nur ABS.
        abs.scanFehler = false
        bib.scanAnstossen(Aufrufer("TOKEN-LESER") { Ich("usr_l", "leser1") })
        assertEquals(2, nativ.scans)
        assertEquals(3, abs.scans)
    }
}
