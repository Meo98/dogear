package app.liber.server.bibliothek.scan

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AbsItemPfad
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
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

/**
 * Fix-Welle C, I1: Die ID-Übernahme aus ABS geht nie dauerhaft verloren. Fällt ABS aus, entsteht kein neues Buch;
 * kennt ABS einen Kandidaten noch nicht, wartet er bis zur Wartezeit; eine spätere Übernahme schlüsselt um.
 */
class AbsWartenTest {
    private val ordner: Path = Files.createTempDirectory("liber-abswarten")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val state: Path = ordner.resolve("state")
    private val cache: Path = ordner.resolve("cache")
    private val ablage = CoverAblage(state, cache)
    private val aufrufe = AtomicInteger()
    private var jetzt = 1_000_000L
    private val stunde = 60L * 60 * 1000

    /** ABS-Items, wie die Fake-Quelle sie liefert; null = ABS nicht erreichbar. */
    private var items: List<AbsItemPfad>? = emptyList()

    private val quelle = AbsIdQuelle {
        aufrufe.incrementAndGet()
        items ?: throw IOException("Connection refused")
    }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun scanner(warten: Long = 24 * stunde) =
        Scanner(db, listOf(buecher), Extraktion(), ablage, uhr = { jetzt }, absIds = quelle, absWartenMs = warten)

    private fun idVon(rel: String): String? = db.zeilen().singleOrNull { it.buch.relPfad == rel }?.buch?.id

    private fun epub(rel: String): Path = TestMedien.epub(buecherPfad.resolve(rel), titel = rel.substringBeforeLast('.'))

    private fun item(id: String, rel: String) = AbsItemPfad(id, buecherPfad.resolve(rel).toString())

    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    @Test
    fun absWegLegtKeineNeuenBuecherAn() = runBlocking {
        epub("Bekannt.epub")
        items = listOf(item("li_bekannt", "Bekannt.epub"))
        scanner().vollscan()
        assertEquals("li_bekannt", idVon("Bekannt.epub"))

        // ABS fällt aus: das neue Buch wird nicht angelegt, das bekannte läuft normal weiter (Änderung erkannt).
        items = null
        epub("Neu.epub")
        TestMedien.epub(buecherPfad.resolve("Bekannt.epub"), titel = "Bekannt geändert")
        val b = scanner().vollscan()
        assertEquals(0, b.neu)
        assertEquals(1, b.zurueckgestellt)
        assertEquals(1, b.geaendert)
        assertNull(idVon("Neu.epub"), "ohne ABS kein neues Buch")
        assertEquals("Bekannt geändert", db.zeile("li_bekannt")!!.buch.titel)

        // Auch nach Ablauf der Wartezeit entsteht ohne ABS keine eigene ID.
        jetzt += 48 * stunde
        assertEquals(0, scanner().vollscan().neu)
        assertNull(idVon("Neu.epub"))

        // ABS ist zurück und kennt das Buch: Es übernimmt die ABS-ID.
        items = listOf(item("li_bekannt", "Bekannt.epub"), item("li_neu", "Neu.epub"))
        val c = scanner().vollscan()
        assertEquals(1, c.neu)
        assertEquals("li_neu", idVon("Neu.epub"))
        assertTrue(db.wartende().isEmpty(), "Warteliste geleert")
    }

    @Test
    fun ohneAbsTrefferWartenBisZurFrist() = runBlocking {
        epub("Spaet.epub")
        epub("Nie.epub")
        val b = scanner().vollscan()
        assertEquals(0, b.neu)
        assertEquals(2, b.zurueckgestellt)
        assertEquals(setOf(buecher.id to "Nie.epub", buecher.id to "Spaet.epub"), db.wartende().toSet())

        // 23 h später kennt ABS «Spaet» noch immer nicht: weiter warten.
        jetzt += 23 * stunde
        assertEquals(0, scanner().vollscan().neu)

        // Dann meldet ABS «Spaet»: ABS-ID. «Nie» wartet weiter (erst 23,5 h).
        jetzt += stunde / 2
        items = listOf(item("li_spaet", "Spaet.epub"))
        val c = scanner().vollscan()
        assertEquals(1, c.neu)
        assertEquals(1, c.uebernommen)
        assertEquals("li_spaet", idVon("Spaet.epub"))
        assertNull(idVon("Nie.epub"))

        // Nach 24 h ab erstem Sehen: eigene ID.
        jetzt += stunde
        val d = scanner().vollscan()
        assertEquals(1, d.neu)
        val eigen = assertNotNull(idVon("Nie.epub"))
        assertTrue(uuid.matches(eigen))
        assertTrue(db.zeile(eigen)!!.absIdOffen, "eigene ID gilt als nicht übernommen")
        assertFalse(db.zeile("li_spaet")!!.absIdOffen)
        assertTrue(db.wartende().isEmpty())
    }

    @Test
    fun teilscanUndAnstossenLegenNichtVorzeitigAn() = runBlocking {
        val s = scanner()
        epub("Ordner/buch.epub")
        assertEquals(0, s.teilscan(buecher, "Ordner", weg = false).neu)
        s.anstossen(this).join()
        assertNull(idVon("Ordner"))
        assertEquals(listOf(buecher.id to "Ordner"), db.wartende())
        // Ein verschwundener Kandidat fällt in einem vollständigen Lauf aus der Warteliste.
        buecherPfad.resolve("Ordner").toFile().deleteRecursively()
        epub("Anderes.epub")
        s.vollscan()
        assertEquals(listOf(buecher.id to "Anderes.epub"), db.wartende())
    }

    @Test
    fun wartezeitAusEinstellungen() {
        assertEquals(24 * stunde, Einstellungen.ausUmgebung(emptyMap()).absWartenMs)
        assertEquals(2 * stunde, Einstellungen.ausUmgebung(mapOf("LIBER_ABS_WARTEN_H" to "2")).absWartenMs)
        assertEquals(0, Einstellungen.ausUmgebung(mapOf("LIBER_ABS_WARTEN_H" to "0")).absWartenMs)
        assertEquals(24 * stunde, Einstellungen.ausUmgebung(mapOf("LIBER_ABS_WARTEN_H" to "-3")).absWartenMs)
        assertEquals(24 * stunde, Einstellungen.ausUmgebung(mapOf("LIBER_ABS_WARTEN_H" to "viel")).absWartenMs)
    }

    @Test
    fun spaeterUebernahmeSchluesseltUm() = runBlocking {
        epub("Spaeter.epub")
        scanner(warten = 0).vollscan()
        val alt = assertNotNull(idVon("Spaeter.epub"))
        assertTrue(uuid.matches(alt))
        val vorher = db.zeile(alt)!!
        assertNotNull(vorher.cover, "Testbuch hat ein Cover")
        assertTrue(Files.isDirectory(state.resolve("cover").resolve(alt)))
        val nr = nr(alt)
        val anfrage = anfrageDb.anlegen("usr_leser1", "hardcover:1", "Spaeter", emptyList(), Art.BUCH, null)
        anfrageDb.aktualisieren(anfrage.id, AnfrageStand.IN_BIBLIOTHEK, null, null, alt)

        // Jetzt meldet ABS den Pfad: Der nächste Vollscan schlüsselt auf die ABS-ID um.
        items = listOf(item("li_spaeter", "Spaeter.epub"))
        val b = scanner().vollscan()
        assertEquals(1, b.umgeschluesselt)
        assertNull(db.zeile(alt))
        val neu = assertNotNull(db.zeile("li_spaeter"))
        assertFalse(neu.absIdOffen)
        assertEquals(nr, nr("li_spaeter"), "buch.nr bleibt")
        assertEquals(vorher.buch.copy(id = "li_spaeter"), neu.buch)
        assertEquals(listOf("li_spaeter"), db.suchen("\"spaeter\"*"))
        assertEquals("li_spaeter", wert("SELECT buch FROM buch_fts WHERE rowid = $nr"))
        assertTrue(db.dateien("li_spaeter").isNotEmpty(), "Kindtabellen folgen")
        assertFalse(Files.exists(state.resolve("cover").resolve(alt)))
        assertTrue(Files.isDirectory(state.resolve("cover").resolve("li_spaeter")))
        assertNotNull(ablage.vorschau("li_spaeter", app.liber.server.bibliothek.CoverInfo(neu.cover!!, neu.coverHash!!)))
        assertEquals("li_spaeter", anfrageDb.eigene("usr_leser1", anfrage.id)!!.buchId)
        // Ein weiterer Lauf ändert nichts mehr.
        assertEquals(0, scanner().vollscan().umgeschluesselt)
    }

    @Test
    fun keineUmschluesselungMitLokalemFortschrittOderBelegterId() = runBlocking {
        epub("Gelesen.epub")
        epub("Belegt.epub")
        epub("Schon.epub")
        items = listOf(item("li_schon", "Schon.epub"))
        scanner(warten = 0).vollscan()
        val gelesen = idVon("Gelesen.epub")!!
        val belegt = idVon("Belegt.epub")!!
        db.lokalSetzen("usr_leser1", Lesestand(gelesen, 0.3, null, false, null, null, jetzt))

        // ABS meldet beide Pfade; «Belegt» bekäme eine ID, die in liber.db schon vergeben ist.
        items = listOf(item("li_gelesen", "Gelesen.epub"), item("li_schon", "Belegt.epub"), item("li_schon", "Schon.epub"))
        val b = scanner().vollscan()
        assertEquals(0, b.umgeschluesselt)
        assertEquals(gelesen, idVon("Gelesen.epub"), "lokaler Fortschritt hält die eigene ID")
        assertEquals(belegt, idVon("Belegt.epub"))
        assertEquals("li_schon", idVon("Schon.epub"))
    }

    @Test
    fun bestaetigteIdBrauchtKeinenAbsAufruf() = runBlocking {
        epub("Ok.epub")
        items = listOf(item("li_ok", "Ok.epub"))
        scanner().vollscan()
        assertEquals(1, aufrufe.get())
        scanner().vollscan()
        assertEquals(1, aufrufe.get(), "nichts offen: ABS wird nicht gefragt")
    }

    @Test
    fun migrierteBuecherWerdenBestaetigt() = runBlocking {
        epub("Alt.epub")
        items = listOf(item("li_alt", "Alt.epub"))
        scanner().vollscan()
        // Stand einer migrierten Zeile (Herkunft unbekannt): offen.
        sql("UPDATE buch SET abs_id_offen = 1")
        assertTrue(db.zeile("li_alt")!!.absIdOffen)
        scanner().vollscan()
        assertFalse(db.zeile("li_alt")!!.absIdOffen, "ABS meldet dieselbe ID: bestätigt")
        assertEquals("li_alt", idVon("Alt.epub"))
    }

    @Test
    fun migrationAuf10Und11() {
        epub("M.epub")
        runBlocking { scanner().vollscan() }
        items = listOf(item("li_m", "M.epub"))
        runBlocking { scanner().vollscan() }
        assertEquals("11", wert("PRAGMA user_version"))
        // Stand vor Schema 10 herstellen.
        sql("DROP TABLE wartet_auf_abs")
        sql("ALTER TABLE buch DROP COLUMN abs_id_offen")
        sql("ALTER TABLE buch DROP COLUMN erneut_lesen")
        sql("PRAGMA user_version = 9")
        anfrageDb.close()
        AnfrageDb(ordner.resolve("liber.db")).use { wieder ->
            val zweite = BibliothekDb(wieder)
            assertEquals("11", wieder.verbindung.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { it.getString(1) } })
            assertTrue(zweite.zeile("li_m")!!.absIdOffen, "bestehende Bücher: Herkunft unbekannt")
            assertFalse(zweite.zeile("li_m")!!.erneutLesen)
            assertTrue(zweite.wartende().isEmpty())
        }
    }

    private fun nr(id: String): Long = wert("SELECT nr FROM buch WHERE id = '$id'").toLong()

    private fun sql(s: String) = anfrageDb.verbindung.createStatement().use { it.execute(s) }

    private fun wert(s: String): String =
        anfrageDb.verbindung.createStatement().use { st -> st.executeQuery(s).use { it.next(); it.getString(1) } }
}
