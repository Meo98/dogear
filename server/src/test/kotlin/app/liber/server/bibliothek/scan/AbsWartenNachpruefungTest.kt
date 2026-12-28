package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AbsItemPfad
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Review Fix-Welle C (Minors): Wartezeit pausiert bei ABS-Ausfall, geprüfte IDs, verwaister Cover-Ordner. */
class AbsWartenNachpruefungTest {
    private val ordner: Path = Files.createTempDirectory("liber-abswarten2")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val state: Path = ordner.resolve("state")
    private val ablage = CoverAblage(state, ordner.resolve("cache"))
    private val aufrufe = AtomicInteger()
    private var jetzt = 1_000_000L
    private val stunde = 60L * 60 * 1000

    /** null = ABS nicht erreichbar. */
    private var items: List<AbsItemPfad>? = emptyList()

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun scanner(warten: Long = 24 * stunde) = Scanner(
        db, listOf(buecher), Extraktion(), ablage, uhr = { jetzt },
        absIds = AbsIdQuelle { aufrufe.incrementAndGet(); items ?: throw IOException("weg") }, absWartenMs = warten,
    )

    private fun idVon(rel: String): String? = db.zeilen().singleOrNull { it.buch.relPfad == rel }?.buch?.id

    private fun epub(rel: String) = TestMedien.epub(buecherPfad.resolve(rel), titel = rel.substringBeforeLast('.'))

    private fun item(id: String, rel: String) = AbsItemPfad(id, buecherPfad.resolve(rel).toString())

    @Test
    fun wartezeitLaeuftNichtWaehrendAbsWeg() = runBlocking {
        epub("Buch.epub")
        scanner().vollscan() // gesehen, ABS erreichbar: Uhr läuft ab hier
        jetzt += 2 * stunde
        items = null
        scanner().vollscan() // ABS weg: Uhr pausiert
        jetzt += 30 * stunde
        items = emptyList()
        assertEquals(0, scanner().vollscan().neu, "die 30 h ohne ABS zählen nicht")
        assertNull(idVon("Buch.epub"))
        // Die 2 h vor dem Ausfall zählen auch nicht (unbekannt, seit wann ABS weg war): 24 h ab der Rückkehr.
        jetzt += 23 * stunde
        assertEquals(0, scanner().vollscan().neu)
        jetzt += stunde
        assertEquals(1, scanner().vollscan().neu, "nach 24 h mit erreichbarem ABS: eigene ID")
    }

    @Test
    fun mehrdeutigOderVergebenWirdGeprueftOhneNaechtlichenAufruf() = runBlocking {
        for (rel in listOf("Halter.epub", "Doppelt.epub", "Vergeben.epub", "Gelesen.epub", "Unbekannt.epub")) epub(rel)
        // Erster Lauf: nur «Halter» kennt ABS (li_x); die anderen bekommen eigene IDs (Wartezeit 0).
        items = listOf(item("li_x", "Halter.epub"))
        scanner(warten = 0).vollscan()
        val gelesen = idVon("Gelesen.epub")!!
        db.lokalSetzen("usr_leser1", Lesestand(gelesen, 0.2, null, false, null, null, jetzt))

        // ABS meldet: Doppelt mehrdeutig, Vergeben mit belegter ID, Gelesen frei (aber lokaler Fortschritt).
        items = listOf(
            item("li_x", "Halter.epub"), item("li_a", "Doppelt.epub"), item("li_b", "Doppelt.epub"),
            item("li_x", "Vergeben.epub"), item("li_g", "Gelesen.epub"),
        )
        val vorher = aufrufe.get()
        assertEquals(0, scanner().vollscan().umgeschluesselt)
        assertEquals(vorher + 1, aufrufe.get())
        for (rel in listOf("Doppelt.epub", "Vergeben.epub", "Gelesen.epub")) {
            assertTrue(db.zeilen().single { it.buch.relPfad == rel }.absIdGeprueft, rel)
        }
        assertFalse(db.zeilen().single { it.buch.relPfad == "Unbekannt.epub" }.absIdGeprueft, "ABS kennt es nicht: offen")
        // «Unbekannt» ist noch offen: der nächste Vollscan fragt ABS noch.
        scanner().vollscan()
        assertEquals(vorher + 2, aufrufe.get())
        // Kennt ABS auch «Unbekannt», wird es übernommen; danach ist nichts mehr offen.
        items = items!! + item("li_u", "Unbekannt.epub")
        assertEquals(1, scanner().vollscan().umgeschluesselt)
        assertEquals(vorher + 3, aufrufe.get())
        scanner().vollscan()
        assertEquals(vorher + 3, aufrufe.get(), "alles geprüft oder übernommen: kein nächtlicher ABS-Aufruf")
    }

    @Test
    fun neuMitVergebenerIdGiltGleichAlsGeprueft() = runBlocking {
        epub("Erstes.epub")
        items = listOf(item("li_belegt", "Erstes.epub"))
        scanner().vollscan()
        epub("Zweites.epub")
        items = listOf(item("li_belegt", "Zweites.epub"))
        // Teilscan: ohne nachträgliche Prüfung, die Marke kommt also schon beim Anlegen.
        scanner().teilscan(buecher, "Zweites.epub", weg = false)
        val z = db.zeilen().single { it.buch.relPfad == "Zweites.epub" }
        assertTrue(z.absIdOffen)
        assertTrue(z.absIdGeprueft)
    }

    @Test
    fun verwaisterZielordnerWirdErsetzt() = runBlocking {
        epub("Cover.epub")
        scanner(warten = 0).vollscan()
        val alt = idVon("Cover.epub")!!
        // Rest eines abgebrochenen Laufs: Zielordner mit fremder Datei, die DB zeigt noch alt.
        val ziel = Files.createDirectories(state.resolve("cover").resolve("li_cover"))
        Files.writeString(ziel.resolve("fremd.jpg"), "verwaist")
        items = listOf(item("li_cover", "Cover.epub"))
        assertEquals(1, scanner().vollscan().umgeschluesselt)
        val neu = assertNotNull(db.zeile("li_cover"))
        assertFalse(Files.exists(ziel.resolve("fremd.jpg")), "verwaiste Datei weg")
        assertTrue(Files.isRegularFile(ziel.resolve(neu.cover!!)))
        assertFalse(Files.exists(state.resolve("cover").resolve(alt)))
    }

    @Test
    fun schonUmgezogenerOrdnerNachAbsturz() = runBlocking {
        epub("Halb.epub")
        scanner(warten = 0).vollscan()
        val alt = idVon("Halb.epub")!!
        val zeile = db.zeile(alt)!!
        // Absturz nach dem Ordner-Umzug, vor dem DB-Commit: Ordner liegt schon unter der ABS-ID.
        Files.move(state.resolve("cover").resolve(alt), state.resolve("cover").resolve("li_halb"))
        items = listOf(item("li_halb", "Halb.epub"))
        assertEquals(1, scanner().vollscan().umgeschluesselt)
        assertTrue(Files.isRegularFile(state.resolve("cover").resolve("li_halb").resolve(zeile.cover!!)))
    }
}
