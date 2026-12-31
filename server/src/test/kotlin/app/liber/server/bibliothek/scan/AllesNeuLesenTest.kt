package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.braucht
import app.liber.server.bibliothek.ftsText
import app.liber.server.bibliothek.lesen.Extraktion
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Etappe 3, Task 2: [Scanner.allesNeuLesen] liest jedes vorhandene Buch neu, auch ohne Dateiänderung (damit die
 * neue Namensaufteilung überall gilt). Felder in `von_hand` und die gespeicherte Spurfolge (Ruling 8) bleiben,
 * und ohne ABS-IDs entsteht kein neues Buch.
 */
class AllesNeuLesenTest {
    private val ordner: Path = Files.createTempDirectory("liber-neu-lesen")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val hoerPfad: Path = Files.createDirectories(ordner.resolve("hoerbuecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val hoer = db.wurzel(hoerPfad, WurzelArt.HOERBUECHER)
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private var jetzt = 1_000_000L

    /** Wie im Übernahme-Werkzeug: Die Quelle wirft, also legt kein Lauf ein neues Buch an. */
    private val werfend = AbsIdQuelle { throw IllegalStateException("Übernahme-Werkzeug legt keine neuen Bücher an") }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun scanner(absIds: AbsIdQuelle? = null) =
        Scanner(db, listOf(buecher, hoer), Extraktion(), ablage, uhr = { jetzt }, absIds = absIds)

    private fun zeile(rel: String): BuchZeile = db.zeilen().single { it.buch.relPfad == rel }

    /** Speichert [z] mit unveränderten Dateien, wie eine frühere Fassung des Scanners oder eine Änderung von Hand. */
    private fun speichern(z: BuchZeile, spuren: List<SpurZeile>? = null) =
        db.speichern(z, db.dateien(z.buch.id), spuren, null, ftsText(z.buch))

    @Test
    fun liestAlleNeuMitVonHand() = runBlocking {
        TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer", autor = "Ada Beispiel")
        scanner().vollscan()
        val z = zeile("Leuchtfeuer.epub")
        assertEquals(listOf("Ada Beispiel"), z.buch.autoren)

        // Veraltete Autoren (nicht gesperrt) und ein von Hand gesetzter Titel.
        speichern(
            z.copy(
                buch = z.buch.copy(titel = "Von Hand", autoren = listOf("Veraltet")),
                vonHand = setOf(Feld.TITEL),
            ),
        )
        // Ein gewöhnlicher Vollscan liest die unveränderte Datei nicht neu.
        scanner().vollscan()
        assertEquals(listOf("Veraltet"), zeile("Leuchtfeuer.epub").buch.autoren)

        jetzt += 1_000
        val bericht = scanner(werfend).allesNeuLesen()
        val danach = zeile("Leuchtfeuer.epub")
        assertEquals(listOf("Ada Beispiel"), danach.buch.autoren, "aus der Datei neu gelesen")
        assertEquals("Von Hand", danach.buch.titel, "von Hand gesetzt bleibt")
        assertEquals(setOf(Feld.TITEL), danach.vonHand)
        assertEquals(z.buch.id, danach.buch.id)
        assertEquals(1, bericht.geaendert)
        assertEquals(0, bericht.unveraendert)
        assertEquals(0, bericht.neu)
    }

    @Test
    fun keineNeuenBuecherOhneAbsIds() = runBlocking {
        TestMedien.epub(buecherPfad.resolve("Vorhanden.epub"), titel = "Vorhanden")
        scanner().vollscan()
        TestMedien.epub(buecherPfad.resolve("Dazu.epub"), titel = "Dazu")

        val bericht = scanner(werfend).allesNeuLesen()
        assertEquals(0, bericht.neu)
        assertEquals(1, bericht.zurueckgestellt, "der Kandidat wartet (F18)")
        assertEquals(1, bericht.geaendert, "das vorhandene Buch wurde neu gelesen")
        assertEquals(listOf("Vorhanden.epub"), db.zeilen().map { it.buch.relPfad })
        assertNull(db.zeilen().firstOrNull { it.buch.relPfad == "Dazu.epub" })
    }

    @Test
    fun spurenBleiben() = runBlocking {
        braucht("ffmpeg")
        braucht("ffprobe")
        val buch = hoerPfad.resolve("Hoerspiel")
        TestMedien.audio(buch.resolve("a.mp3"), sekunden = 1.0)
        TestMedien.audio(buch.resolve("b.mp3"), sekunden = 2.0)
        scanner().vollscan()
        val z = db.zeilen().single { it.wurzelId == hoer.id }
        assertEquals(listOf("a.mp3", "b.mp3"), db.spuren(z.buch.id).map { it.datei })

        // Gespeicherte Folge [b, a] (wie später eine übernommene ABS-Folge).
        val umgedreht = db.spuren(z.buch.id).reversed().mapIndexed { i, sp -> sp.copy(idx = i) }
        speichern(z, umgedreht)

        val bericht = scanner(werfend).allesNeuLesen()
        assertEquals(1, bericht.geaendert, "neu gelesen")
        assertEquals(listOf("b.mp3", "a.mp3"), db.spuren(z.buch.id).map { it.datei }, "gleiche Audiodateien: Folge bleibt")
        assertEquals(listOf(0, 1), db.spuren(z.buch.id).map { it.idx })
    }
}
