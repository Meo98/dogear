package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdIndex
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AbsItemPfad
import app.liber.server.backend.absIdIndexLaden
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** E19: Neue Bücher übernehmen die ABS-Item-ID, wenn genau ein ABS-Item denselben absoluten Pfad hat. */
class AbsIdUebernahmeTest {
    private val ordner: Path = Files.createTempDirectory("liber-absid")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private val aufrufe = AtomicInteger()

    /** ABS-Items, wie die Fake-Quelle sie liefert; im Test änderbar. */
    private var items: List<AbsItemPfad> = emptyList()

    private val quelle = AbsIdQuelle {
        aufrufe.incrementAndGet()
        items
    }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    // Wartezeit 0 (Fix-Welle C): Ohne ABS-Treffer gibt es hier sofort eine eigene ID; das Warten prüft AbsWartenTest.
    private fun scanner(q: AbsIdQuelle? = quelle) = Scanner(db, listOf(buecher), Extraktion(), ablage, absIds = q, absWartenMs = 0)

    private fun id(rel: String): String = db.zeilen().single { it.buch.relPfad == rel }.buch.id

    private fun epub(rel: String): Path = TestMedien.epub(buecherPfad.resolve(rel), titel = rel.substringBeforeLast('.'))

    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    @Test
    fun eindeutigerPfadUebernimmtId() = runBlocking {
        epub("Leuchtfeuer.epub")
        epub("Bea Muster/Zweites Buch/buch.epub")
        epub("Ohne Gegenstueck.epub")
        items = listOf(
            AbsItemPfad("li_leuchtfeuer", buecherPfad.resolve("Leuchtfeuer.epub").toString()),
            // Ordner-Item mit abschliessendem Schrägstrich und «./» im Pfad: normalisiert gleich.
            AbsItemPfad("li_zweites", "$buecherPfad/./Bea Muster/Zweites Buch/"),
            AbsItemPfad("li_anderswo", "/gibt/es/nicht.epub"),
        )
        val b = scanner().vollscan()
        assertEquals(3, b.neu)
        assertEquals("li_leuchtfeuer", id("Leuchtfeuer.epub"))
        assertEquals("li_zweites", id("Bea Muster/Zweites Buch"))
        assertTrue(uuid.matches(id("Ohne Gegenstueck.epub")), "ohne ABS-Item eine neue ID")
        assertEquals(1, aufrufe.get(), "ABS einmal je Lauf")
    }

    @Test
    fun berichtZaehltUebernommene() = runBlocking {
        epub("Eins.epub")
        epub("Zwei.epub")
        items = listOf(AbsItemPfad("li_eins", buecherPfad.resolve("Eins.epub").toString()))
        val b = scanner().vollscan()
        assertEquals(2, b.neu)
        assertEquals(1, b.uebernommen)
        // Ohne Quelle: nichts übernommen.
        epub("Drei.epub")
        assertEquals(0, scanner(null).vollscan().uebernommen)
    }

    @Test
    fun absPfadUeberSymlinkWirdAufgeloest() = runBlocking {
        epub("Echt.epub")
        // ABS kennt die Bibliothek unter einem anderen Namen (Symlink auf denselben Ordner).
        val link = Files.createSymbolicLink(ordner.resolve("abs-sicht"), buecherPfad)
        items = listOf(AbsItemPfad("li_echt", link.resolve("Echt.epub").toString()))
        scanner().vollscan()
        assertEquals("li_echt", id("Echt.epub"))
    }

    @Test
    fun unicodeFormIstEgal() = runBlocking {
        val nfc = Normalizer.normalize("Kühlschrank.epub", Normalizer.Form.NFC)
        epub(nfc)
        val nfd = Normalizer.normalize("Kühlschrank.epub", Normalizer.Form.NFD)
        items = listOf(AbsItemPfad("li_kuehl", "$buecherPfad/$nfd"))
        scanner().vollscan()
        assertEquals("li_kuehl", id(nfc))
    }

    @Test
    fun doppelterPfadGibtNeueId() = runBlocking {
        epub("Doppelt.epub")
        val pfad = buecherPfad.resolve("Doppelt.epub").toString()
        items = listOf(AbsItemPfad("li_eins", pfad), AbsItemPfad("li_zwei", pfad))
        scanner().vollscan()
        val id = id("Doppelt.epub")
        assertTrue(uuid.matches(id), "mehrdeutig: neue ID statt $id")
    }

    @Test
    fun belegteIdGibtNeueId() = runBlocking {
        epub("Erstes.epub")
        items = listOf(AbsItemPfad("li_belegt", buecherPfad.resolve("Erstes.epub").toString()))
        scanner().vollscan()
        assertEquals("li_belegt", id("Erstes.epub"))
        // ABS meldet dieselbe ID jetzt für ein anderes neues Buch: in liber.db schon vergeben.
        epub("Zweites.epub")
        items = listOf(AbsItemPfad("li_belegt", buecherPfad.resolve("Zweites.epub").toString()))
        scanner().vollscan()
        assertEquals("li_belegt", id("Erstes.epub"))
        assertTrue(uuid.matches(id("Zweites.epub")))
    }

    @Test
    fun gleicheIdImSelbenLaufNurEinmal() = runBlocking {
        epub("A.epub")
        epub("B.epub")
        items = listOf(
            AbsItemPfad("li_gleich", buecherPfad.resolve("A.epub").toString()),
            AbsItemPfad("li_gleich", buecherPfad.resolve("B.epub").toString()),
        )
        scanner().vollscan()
        val ids = listOf(id("A.epub"), id("B.epub"))
        assertEquals(1, ids.count { it == "li_gleich" }, "$ids")
        assertNotEquals(ids[0], ids[1])
    }

    @Test
    fun absWegLegtNichtsAnUndScanLaeuft() = runBlocking {
        // Fix-Welle C, I1: Fällt ABS aus, entsteht kein neues Buch mit eigener ID (es kommt im nächsten Lauf).
        epub("Eins.epub")
        epub("Zwei.epub")
        val b = scanner(AbsIdQuelle { throw IOException("Connection refused") }).vollscan()
        assertEquals(0, b.neu)
        assertEquals(2, b.zurueckgestellt)
        assertTrue(db.zeilen().isEmpty())
    }

    @Test
    fun absHaengtGibtLeerenIndex() = runBlocking {
        val index = absIdIndexLaden(AbsIdQuelle { awaitCancellation() }, zeitMs = 50)
        assertEquals(0, index.groesse)
        assertEquals(AbsIdIndex.LEER, absIdIndexLaden(null))
    }

    @Test
    fun uebernommeneIdBleibt() = runBlocking {
        epub("Bleibt.epub")
        items = listOf(AbsItemPfad("li_alt", buecherPfad.resolve("Bleibt.epub").toString()))
        scanner().vollscan()
        assertEquals(1, aufrufe.get())
        // Ändert ABS später die ID oder verschwindet das Item: die gespeicherte ID bleibt.
        items = listOf(AbsItemPfad("li_neu", buecherPfad.resolve("Bleibt.epub").toString()))
        scanner().vollscan()
        assertEquals("li_alt", id("Bleibt.epub"))
        assertEquals(1, aufrufe.get(), "ohne neue Bücher kein ABS-Aufruf")
        // Auch verschoben (Wiedererkennung über ino/Fingerprint, Task 13) behält das Buch seine ID.
        Files.move(buecherPfad.resolve("Bleibt.epub"), buecherPfad.resolve("Verschoben.epub"))
        items = listOf(AbsItemPfad("li_verschoben", buecherPfad.resolve("Verschoben.epub").toString()))
        scanner().vollscan()
        assertEquals("li_alt", id("Verschoben.epub"))
    }

    @Test
    fun ungueltigeIdOderRelativerPfadZaehltNicht() = runBlocking {
        epub("Pfad.epub")
        epub("Relativ.epub")
        items = listOf(
            AbsItemPfad("../../boese", buecherPfad.resolve("Pfad.epub").toString()),
            AbsItemPfad("li_relativ", "Relativ.epub"),
        )
        scanner().vollscan()
        assertTrue(uuid.matches(id("Pfad.epub")))
        assertTrue(uuid.matches(id("Relativ.epub")))
    }

    @Test
    fun indexNurBeiGenauEinemTreffer() {
        val p = buecherPfad.resolve("x.epub")
        val index = AbsIdIndex.aus(listOf(AbsItemPfad("li_x", p.toString())))
        assertEquals("li_x", index.idFuer(listOf(p, p)))
        assertNull(index.idFuer(listOf(buecherPfad.resolve("y.epub"))))
        val zwei = AbsIdIndex.aus(listOf(AbsItemPfad("li_x", p.toString()), AbsItemPfad("li_y", "$p/")))
        assertNull(zwei.idFuer(listOf(p)))
    }
}
