package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AbsItemPfad
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Review Fix-Welle C, I1: Wartet ein neuer Kandidat auf ABS, laufen begrenzte Nach-Teilscans seines Teilbaums
 * (im Betrieb nach 2, 5, 15 und 60 min), damit ein angefordertes Buch nicht bis zum Nachtscan fehlt.
 */
class NachlaufTest {
    private val ordner: Path = Files.createTempDirectory("liber-nachlauf")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val aufrufe = AtomicInteger()

    @Volatile
    private var items: List<AbsItemPfad> = emptyList()

    private val scanner = Scanner(
        db, listOf(buecher), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")),
        absIds = AbsIdQuelle { aufrufe.incrementAndGet(); items },
        nachlaufScope = scope, nachlaufMs = listOf(150, 150, 150, 150),
    )

    @AfterTest
    fun aufraeumen() {
        scope.cancel()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun idVon(rel: String): String? = db.zeilen().singleOrNull { it.buch.relPfad == rel }?.buch?.id

    private fun warteBis(ms: Long, bedingung: () -> Boolean) {
        val ende = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < ende && !bedingung()) Thread.sleep(20)
    }

    @Test
    fun nachlaufUebernimmtOhneNachtscan() = runBlocking {
        TestMedien.epub(buecherPfad.resolve("Angefordert/buch.epub"), titel = "Angefordert")
        TestMedien.epub(buecherPfad.resolve("Bekannt.epub"), titel = "Bekannt")
        items = listOf(AbsItemPfad("li_bekannt", buecherPfad.resolve("Bekannt.epub").toString()))
        assertEquals(1, scanner.vollscan().zurueckgestellt)
        assertNull(idVon("Angefordert"))
        // ABS hat das Item inzwischen angelegt; kein weiterer Vollscan.
        items = items + AbsItemPfad("li_angefordert", buecherPfad.resolve("Angefordert").toString())
        warteBis(5_000) { idVon("Angefordert") != null }
        assertEquals("li_angefordert", idVon("Angefordert"))
    }

    @Test
    fun nachlaufIstBegrenzt() = runBlocking {
        TestMedien.epub(buecherPfad.resolve("Nie.epub"), titel = "Nie")
        assertEquals(1, scanner.vollscan().zurueckgestellt)
        Thread.sleep(1_500)
        assertEquals(5, aufrufe.get(), "ein Vollscan und vier Nachläufe, dann Ruhe")
        Thread.sleep(500)
        assertEquals(5, aufrufe.get())
        assertNull(idVon("Nie.epub"))
    }
}
