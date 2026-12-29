package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.braucht
import app.liber.server.bibliothek.ftsAusdruck
import app.liber.server.bibliothek.ftsText
import app.liber.server.bibliothek.lesen.EpubLeser
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.lesen.LeserAusgelastet
import app.liber.shared.BuchFormat
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class ScannerTest {
    private val ordner: Path = Files.createTempDirectory("liber-scanner")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val hoerPfad: Path = Files.createDirectories(ordner.resolve("hoerbuecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val hoer = db.wurzel(hoerPfad, WurzelArt.HOERBUECHER)
    private val stateDir: Path = ordner.resolve("state")
    private val ablage = CoverAblage(stateDir, ordner.resolve("cache"))
    private var jetzt = 1_000_000L

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        // Rechte zurück, falls ein Test einen Ordner gesperrt hat.
        ordner.toFile().walkTopDown().forEach { it.setReadable(true); it.setExecutable(true) }
        ordner.toFile().deleteRecursively()
    }

    private fun scanner(extraktion: Extraktion = Extraktion(), grenzeMs: Long = 60_000) =
        Scanner(db, listOf(buecher, hoer), extraktion, ablage, uhr = { jetzt }, ausgelastetGrenzeMs = grenzeMs)

    private fun zaehlend(n: AtomicInteger) = Extraktion(epub = { n.incrementAndGet(); EpubLeser.lesen(it) })

    private fun zeile(rel: String): BuchZeile = db.zeilen().single { it.buch.relPfad == rel }

    private fun epub(rel: String, titel: String = rel.substringBeforeLast('.'), autor: String = "Ada Beispiel"): Path =
        TestMedien.epub(buecherPfad.resolve(rel), titel = titel, autor = autor)

    /** Schiebt die mtime vor, damit die Änderung sicher sichtbar ist (Dateisysteme mit grober Zeit). */
    private fun spaeter(p: Path, ms: Long = 10_000) {
        Files.setLastModifiedTime(p, FileTime.fromMillis(Files.getLastModifiedTime(p).toMillis() + ms))
    }

    /** Speichert [z] (mit unveränderten Dateien) wie eine Änderung von Hand. */
    private fun vonHandSpeichern(z: BuchZeile, spuren: List<SpurZeile>? = null) =
        db.speichern(z, db.dateien(z.buch.id), spuren, null, ftsText(z.buch))

    /** Eine Buchzeile nur für die Ignorierliste (ohne Grösse, dev/ino): Etappe-1-Regel nach Pfad. */
    private fun ignorierZeile(rel: String) = BuchZeile(
        buch = Buch(
            id = "x", titel = rel, untertitel = null, autoren = emptyList(), sprecher = emptyList(), reihen = emptyList(),
            format = BuchFormat.EPUB, hinzugefuegt = 0, geaendert = 0, dauer = null, groesse = null, beschreibung = null,
            isbn = null, genres = emptyList(), gruppe = buecher.id.toString(), relPfad = rel, fehlt = false, ungueltig = false,
        ),
        wurzelId = buecher.id, istDatei = true, dev = null, ino = null, fingerprint = null, beschreibungHtml = null,
        asin = null, sprache = null, verlag = null, jahr = null, tags = emptyList(), cover = null, coverHash = null,
        gescannt = 0, fehltSeit = null, vonHand = emptySet(),
    )

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun erstscanLegtAlleAn() = runBlocking {
        epub("Leuchtfeuer.epub", titel = "Das Leuchtfeuer")
        TestMedien.pdf(buecherPfad.resolve("Bericht.pdf"), titel = "Ein Bericht")
        TestMedien.cbz(buecherPfad.resolve("Heft.cbz"))
        epub("Bea Muster/Zweites Buch/buch.epub", titel = "Zweites Buch", autor = "Bea Muster")

        val b = scanner().vollscan()

        assertEquals(ScanBericht(neu = 4), b)
        val zeilen = db.zeilen()
        assertEquals(4, zeilen.size)
        assertEquals(BuchFormat.EPUB, zeile("Leuchtfeuer.epub").buch.format)
        assertEquals("Das Leuchtfeuer", zeile("Leuchtfeuer.epub").buch.titel)
        assertEquals(listOf("Ada Beispiel"), zeile("Leuchtfeuer.epub").buch.autoren)
        assertEquals(BuchFormat.PDF, zeile("Bericht.pdf").buch.format)
        assertEquals(BuchFormat.CBZ, zeile("Heft.cbz").buch.format)
        val ordnerBuch = zeile("Bea Muster/Zweites Buch")
        assertFalse(ordnerBuch.istDatei)
        assertEquals(listOf("Bea Muster"), ordnerBuch.buch.autoren)
        assertEquals("Ein kurzer Text.", zeile("Leuchtfeuer.epub").buch.beschreibung, "Klartext, nicht HTML (E17)")
        assertEquals("<p>Ein <b>kurzer</b> Text.</p>", zeile("Leuchtfeuer.epub").beschreibungHtml)
        for (z in zeilen) {
            assertEquals(jetzt, z.buch.hinzugefuegt)
            assertEquals(jetzt, z.buch.geaendert)
            assertEquals(jetzt, z.gescannt)
            assertFalse(z.buch.fehlt)
            assertFalse(z.buch.ungueltig)
            assertEquals(buecher.id, z.wurzelId)
            assertNotNull(z.ino)
            assertTrue(z.fingerprint!!.startsWith("${z.buch.groesse}:"), "Fingerprint mit Grössensumme gespeichert")
        }
        val dateien = db.dateien(ordnerBuch.buch.id)
        assertEquals(listOf("buch.epub" to "ebook"), dateien.map { it.relPfad to it.art })
    }

    @Test
    fun zweiterScanUnveraendertOhneExtraktion() = runBlocking {
        epub("Eins.epub")
        epub("Ordner/Zwei/buch.epub")
        val n = AtomicInteger()
        val s = scanner(zaehlend(n))
        assertEquals(2, s.vollscan().neu)
        assertEquals(2, n.get())
        val vorher = db.zeilen()

        jetzt += 5_000
        val b = s.vollscan()

        assertEquals(ScanBericht(unveraendert = 2), b)
        assertEquals(2, n.get(), "kein Leser beim zweiten Scan")
        val nachher = db.zeilen()
        assertEquals(vorher.map { it.buch }, nachher.map { it.buch }, "Inhalt und geaendert bleiben")
        assertEquals(vorher.map { it.gescannt }, nachher.map { it.gescannt }, "ohne Änderung kein Schreiben, auch nicht gescannt")
    }

    @Test
    fun geaenderteDateiNeuExtrahiert() = runBlocking {
        val p = epub("Eins.epub", titel = "Alter Titel")
        val n = AtomicInteger()
        val s = scanner(zaehlend(n))
        s.vollscan()
        val alt = zeile("Eins.epub")

        epub("Eins.epub", titel = "Neuer Titel mit mehr Text")
        spaeter(p)
        jetzt += 5_000
        val b = s.vollscan()

        assertEquals(ScanBericht(geaendert = 1), b)
        assertEquals(2, n.get())
        val neu = zeile("Eins.epub")
        assertEquals(alt.buch.id, neu.buch.id)
        assertEquals("Neuer Titel mit mehr Text", neu.buch.titel)
        assertEquals(alt.buch.hinzugefuegt, neu.buch.hinzugefuegt)
        assertEquals(jetzt, neu.buch.geaendert)
        assertNotEquals(alt.fingerprint, neu.fingerprint)
    }

    @Test
    fun vonHandFeldBleibt() = runBlocking {
        val p = epub("Eins.epub", titel = "Titel aus Datei", autor = "Ada Beispiel")
        val s = scanner()
        s.vollscan()
        val z = zeile("Eins.epub")
        vonHandSpeichern(z.copy(buch = z.buch.copy(titel = "Titel von Hand"), vonHand = setOf("titel")))

        epub("Eins.epub", titel = "Anderer Titel aus Datei", autor = "Bea Muster")
        spaeter(p)
        s.vollscan()

        val neu = zeile("Eins.epub")
        assertEquals("Titel von Hand", neu.buch.titel)
        assertEquals(listOf("Bea Muster"), neu.buch.autoren)
        assertEquals(setOf("titel"), neu.vonHand)
    }

    @Test
    fun ordnerUmbenanntBehaeltId() = runBlocking {
        epub("Ada/Titel/buch.epub")
        epub("Einzeln.epub")
        val n = AtomicInteger()
        val s = scanner(zaehlend(n))
        s.vollscan()
        val ordnerId = zeile("Ada/Titel").buch.id
        val dateiId = zeile("Einzeln.epub").buch.id

        Files.move(buecherPfad.resolve("Ada/Titel"), buecherPfad.resolve("Ada/Neuer Name"))
        Files.move(buecherPfad.resolve("Einzeln.epub"), buecherPfad.resolve("Umbenannt.epub"))
        jetzt += 5_000
        val b = s.vollscan()

        assertEquals(ScanBericht(verschoben = 2), b)
        assertEquals(2, n.get(), "Umbenennen extrahiert nicht neu")
        assertEquals(ordnerId, zeile("Ada/Neuer Name").buch.id)
        assertEquals(dateiId, zeile("Umbenannt.epub").buch.id)
        assertEquals(2, db.zeilen().size)
        assertTrue(db.zeilen().none { it.buch.fehlt })
    }

    @Test
    fun kopiertUndAltGeloeschtBehaeltId() = runBlocking {
        epub("Alt.epub", titel = "Gleicher Inhalt")
        val s = scanner()
        s.vollscan()
        val id = zeile("Alt.epub").buch.id

        // Kopie ohne Attribute: neue ino, neue mtime, gleicher Inhalt.
        Files.copy(buecherPfad.resolve("Alt.epub"), buecherPfad.resolve("Kopie.epub"))
        Files.delete(buecherPfad.resolve("Alt.epub"))
        jetzt += 5_000
        val b = s.vollscan()

        assertEquals(1, b.verschoben)
        assertEquals(0, b.neu)
        assertEquals(0, b.fehlt)
        assertEquals(id, zeile("Kopie.epub").buch.id)
        assertEquals(1, db.zeilen().size)
    }

    @Test
    fun geloeschtWirdFehltNieEntfernt() = runBlocking {
        epub("Bleibt.epub")
        epub("Weg.epub")
        val s = scanner()
        s.vollscan()
        val id = zeile("Weg.epub").buch.id

        Files.delete(buecherPfad.resolve("Weg.epub"))
        jetzt += 5_000
        val seit = jetzt
        assertEquals(ScanBericht(unveraendert = 1, fehlt = 1), s.vollscan())

        jetzt += 5_000
        assertEquals(ScanBericht(unveraendert = 1), s.vollscan(), "schon fehlend zählt nicht nochmals")
        val z = db.zeile(id)
        assertNotNull(z, "nie gelöscht")
        assertTrue(z.buch.fehlt)
        assertEquals(seit, z.fehltSeit, "fehlt_seit bleibt beim ersten Mal")
        assertFalse(zeile("Bleibt.epub").buch.fehlt)
    }

    @Test
    fun zurueckGekommenFehltWeg() = runBlocking {
        epub("Bleibt.epub")
        epub("Kommt.epub")
        val s = scanner()
        s.vollscan()
        val id = zeile("Kommt.epub").buch.id
        val draussen = ordner.resolve("Kommt.epub")

        Files.move(buecherPfad.resolve("Kommt.epub"), draussen)
        s.vollscan()
        assertTrue(db.zeile(id)!!.buch.fehlt)

        Files.move(draussen, buecherPfad.resolve("Kommt.epub"))
        val b = s.vollscan()

        assertEquals(ScanBericht(unveraendert = 2), b)
        val z = db.zeile(id)!!
        assertFalse(z.buch.fehlt)
        assertNull(z.fehltSeit)
    }

    @Test
    fun ignoriertWirdNichtAngelegt() = runBlocking {
        epub("Gewollt.epub")
        epub("Ungewollt.epub")
        db.ignorieren(ignorierZeile("Ungewollt.epub"), "entfernt", 1)

        val b = scanner().vollscan()

        assertEquals(ScanBericht(neu = 1), b)
        assertEquals(listOf("Gewollt.epub"), db.zeilen().map { it.buch.relPfad })
    }

    @Test
    fun wurzelWegMarkiertNichts() = runBlocking {
        epub("Eins.epub")
        epub("Ordner/Zwei/buch.epub")
        val s = scanner()
        s.vollscan()
        val ids = db.zeilen().map { it.buch.id }.toSet()
        val woanders = ordner.resolve("buecher-ausgehaengt")

        Files.move(buecherPfad, woanders)
        val b = s.vollscan()
        assertEquals(ScanBericht(uebersprungen = listOf(buecher.pfad.toString())), b)
        assertTrue(db.zeilen().none { it.buch.fehlt })

        Files.move(woanders, buecherPfad)
        assertEquals(ScanBericht(unveraendert = 2), s.vollscan())
        assertEquals(ids, db.zeilen().map { it.buch.id }.toSet())
    }

    @Test
    fun wurzelLeerMarkiertNichts() = runBlocking {
        epub("Eins.epub")
        val s = scanner()
        s.vollscan()
        Files.move(buecherPfad.resolve("Eins.epub"), ordner.resolve("Eins.epub"))

        val b = s.vollscan()

        assertEquals(ScanBericht(uebersprungen = listOf(buecher.pfad.toString())), b)
        assertFalse(zeile("Eins.epub").buch.fehlt)
    }

    @Test
    fun einKaputtesBuchStopptScanNicht() = runBlocking {
        epub("Gut1.epub")
        Files.write(buecherPfad.resolve("Kaputt.epub"), "kein ZIP".toByteArray())
        epub("Gut2.epub")

        val b = scanner().vollscan()

        assertEquals(ScanBericht(neu = 3, ungueltig = 1), b)
        val kaputt = zeile("Kaputt.epub")
        assertTrue(kaputt.buch.ungueltig)
        assertEquals("Kaputt", kaputt.buch.titel)
        assertFalse(zeile("Gut1.epub").buch.ungueltig)
        assertFalse(zeile("Gut2.epub").buch.ungueltig)
    }

    @Test
    fun ungueltigVerschwindetNachErfolgreichemScan() = runBlocking {
        val p = buecherPfad.resolve("Spaeter.epub")
        Files.write(p, "halb kopiert".toByteArray())
        val s = scanner()
        s.vollscan()
        assertTrue(zeile("Spaeter.epub").buch.ungueltig)

        epub("Spaeter.epub", titel = "Jetzt ganz")
        spaeter(p)
        val b = s.vollscan()

        assertEquals(ScanBericht(geaendert = 1), b)
        assertFalse(zeile("Spaeter.epub").buch.ungueltig)
        assertEquals("Jetzt ganz", zeile("Spaeter.epub").buch.titel)
    }

    @Test
    fun spurIndexBleibtOhneDateiaenderung() = runBlocking {
        braucht("ffmpeg")
        braucht("ffprobe")
        val buch = hoerPfad.resolve("Hoerspiel")
        TestMedien.audio(buch.resolve("01.mp3"), sekunden = 1.0)
        TestMedien.audio(buch.resolve("02.mp3"), sekunden = 2.0)
        val s = scanner()
        s.vollscan()
        val z = db.zeilen().single { it.wurzelId == hoer.id }
        assertEquals(BuchFormat.HOERBUCH, z.buch.format)
        assertEquals(listOf("01.mp3", "02.mp3"), db.spuren(z.buch.id).map { it.datei })

        // Reihenfolge von Hand umdrehen (wie später eine übernommene ABS-Folge).
        val umgedreht = db.spuren(z.buch.id).reversed().mapIndexed { i, sp -> sp.copy(idx = i) }
        vonHandSpeichern(z, umgedreht)
        s.vollscan()
        assertEquals(listOf("02.mp3", "01.mp3"), db.spuren(z.buch.id).map { it.datei }, "ohne Dateiänderung")

        // Nur die mtime ändert sich: neu extrahiert, aber dieselbe Menge Audiodateien.
        spaeter(buch.resolve("01.mp3"))
        assertEquals(1, s.vollscan().geaendert)
        assertEquals(listOf("02.mp3", "01.mp3"), db.spuren(z.buch.id).map { it.datei }, "gleiche Menge, Index bleibt")

        TestMedien.audio(buch.resolve("03.mp3"), sekunden = 1.0)
        s.vollscan()
        val spuren = db.spuren(z.buch.id)
        assertEquals(listOf("01.mp3", "02.mp3", "03.mp3"), spuren.map { it.datei }, "neue Datei: neu nummeriert")
        assertEquals(listOf(0, 1, 2), spuren.map { it.idx })
    }

    @Test
    fun coverGespeichertUndVonHandCoverBleibt() = runBlocking {
        epub("A/Buch/buch.epub")
        epub("B/Buch/buch.epub")
        val s = scanner()
        s.vollscan()
        val a = zeile("A/Buch")
        val b = zeile("B/Buch")
        val epubHash = sha256(TestMedien.coverBytes)
        assertEquals(epubHash, a.coverHash)
        assertEquals("extrahiert.png", a.cover)
        assertTrue(Files.exists(stateDir.resolve("cover").resolve(a.buch.id).resolve("extrahiert.png")))
        vonHandSpeichern(b.copy(vonHand = setOf("cover")))

        val ordnerbild = TestMedien.pngBytes(40, 60, 0x119944)
        Files.write(buecherPfad.resolve("A/Buch/cover.png"), ordnerbild)
        Files.write(buecherPfad.resolve("B/Buch/cover.png"), ordnerbild)
        assertEquals(2, s.vollscan().geaendert)

        assertEquals(sha256(ordnerbild), zeile("A/Buch").coverHash, "Ordnerbild gewinnt ohne von_hand")
        assertEquals(epubHash, zeile("B/Buch").coverHash, "von_hand cover bleibt")
        assertEquals("extrahiert.png", zeile("B/Buch").cover)
    }

    @Test
    fun ftsNachScanFindbar() = runBlocking {
        epub("Turm.epub", titel = "Das Leuchtfeuer", autor = "Ada Beispiel")
        epub("Anders.epub", titel = "Etwas anderes", autor = "Bea Muster")
        scanner().vollscan()
        val id = zeile("Turm.epub").buch.id

        assertEquals(listOf(id), db.suchen(ftsAusdruck("leucht")!!))
        assertEquals(listOf(id), db.suchen(ftsAusdruck("beispiel")!!))
    }

    @Test
    fun teilscanNurTeilbaum() = runBlocking {
        epub("A/Eins/buch.epub", titel = "Eins")
        epub("B/Zwei/buch.epub", titel = "Zwei")
        val s = scanner()
        s.vollscan()
        val zwei = zeile("B/Zwei").buch.id

        buecherPfad.resolve("B/Zwei").toFile().deleteRecursively()
        epub("A/Drei/buch.epub", titel = "Drei neu")
        epub("B/Vier/buch.epub", titel = "Vier neu")
        val b = s.teilscan(buecher, "A", weg = false)

        assertEquals(ScanBericht(neu = 1, unveraendert = 1), b)
        assertEquals(setOf("A/Eins", "A/Drei", "B/Zwei"), db.zeilen().map { it.buch.relPfad }.toSet())
        assertFalse(db.zeile(zwei)!!.buch.fehlt, "ausserhalb des Teilbaums nichts markiert")

        assertEquals(ScanBericht(fehlt = 1), s.teilscan(buecher, "B", weg = true))
        assertTrue(db.zeile(zwei)!!.buch.fehlt)
        assertFalse(zeile("A/Eins").buch.fehlt)
        assertTrue(db.zeilen().none { it.buch.relPfad == "B/Vier" }, "weg listet nichts")
    }

    @Test
    fun teilscanVerschwundenerTeilbaumMarkiertFehlend() = runBlocking {
        epub("A/Eins/buch.epub", titel = "Eins")
        epub("B/Zwei/buch.epub", titel = "Zwei")
        val s = scanner()
        s.vollscan()

        buecherPfad.resolve("A").toFile().deleteRecursively()
        assertEquals(ScanBericht(fehlt = 1), s.teilscan(buecher, "A", weg = false))
        assertTrue(zeile("A/Eins").buch.fehlt)
        assertFalse(zeile("B/Zwei").buch.fehlt)
    }

    @Test
    fun unlesbarerUnterordnerMarkiertNichts() = runBlocking {
        epub("A/Eins/buch.epub", titel = "Eins")
        epub("B/Zwei/buch.epub", titel = "Zwei")
        epub("Weg.epub")
        val s = scanner()
        s.vollscan()

        val gesperrt = buecherPfad.resolve("B")
        Files.setPosixFilePermissions(gesperrt, PosixFilePermissions.fromString("---------"))
        assumeTrue("läuft als root, Sperre wirkt nicht", !Files.isReadable(gesperrt))
        Files.delete(buecherPfad.resolve("Weg.epub"))
        val b = s.vollscan()
        Files.setPosixFilePermissions(gesperrt, PosixFilePermissions.fromString("rwx------"))

        assertEquals(0, b.fehlt, "unvollständiger Lauf markiert nichts (E11)")
        assertTrue(db.zeilen().none { it.buch.fehlt })
    }

    @Test
    fun offlineWurzelWirdNichtBestohlen() = runBlocking {
        TestMedien.epub(hoerPfad.resolve("Buch/buch.epub"), titel = "Wandert")
        val s = scanner()
        s.vollscan()
        val alt = db.zeilen().single { it.wurzelId == hoer.id }

        // Kopie in die andere Wurzel, dann hängt die erste aus: gleicher Fingerprint, aber kein Treffer (E15).
        hoerPfad.resolve("Buch").toFile().copyRecursively(buecherPfad.resolve("Buch").toFile())
        val woanders = ordner.resolve("hoer-ausgehaengt")
        Files.move(hoerPfad, woanders)
        val b = s.vollscan()

        assertEquals(1, b.neu)
        assertEquals(listOf(hoer.pfad.toString()), b.uebersprungen)
        val bleibt = db.zeile(alt.buch.id)!!
        assertEquals(hoer.id, bleibt.wurzelId)
        assertFalse(bleibt.buch.fehlt)
        val kopie = db.zeilen().single { it.wurzelId == buecher.id }
        assertNotEquals(alt.buch.id, kopie.buch.id)
    }

    @Test
    fun ausgelastetBleibtLiegenOhneUngueltig() = runBlocking {
        val p = epub("Eins.epub", titel = "Alt")
        scanner().vollscan()
        val id = zeile("Eins.epub").buch.id
        epub("Neu.epub")
        epub("Eins.epub", titel = "Geändert")
        spaeter(p)

        val voll = Extraktion(epub = { throw LeserAusgelastet("voll") })
        val b = scanner(voll, grenzeMs = 300).vollscan()

        assertEquals(ScanBericht(), b, "nichts angelegt, nichts ungültig, nichts fehlend")
        assertEquals(listOf("Eins.epub"), db.zeilen().map { it.buch.relPfad })
        assertEquals("Alt", db.zeile(id)!!.buch.titel)
        assertFalse(db.zeile(id)!!.buch.ungueltig)

        assertEquals(ScanBericht(neu = 1, geaendert = 1), scanner().vollscan(), "nächster Lauf holt es nach")
        assertEquals("Geändert", db.zeile(id)!!.buch.titel)
    }

    @Test
    fun ausgelastetWirdImLaufErneutVersucht() = runBlocking {
        epub("Eins.epub")
        val versuche = AtomicInteger()
        val erstVoll = Extraktion(epub = { if (versuche.incrementAndGet() < 3) throw LeserAusgelastet("voll") else EpubLeser.lesen(it) })

        assertEquals(ScanBericht(neu = 1), scanner(erstVoll).vollscan())
        assertEquals(3, versuche.get())
    }

    @Test
    fun mehrAlsEinStapel() = runBlocking {
        val anzahl = STAPEL + 30
        repeat(anzahl) { i -> epub("Buch $i.epub", titel = "Buch Nummer $i") }

        assertEquals(ScanBericht(neu = anzahl), scanner().vollscan())
        assertEquals(anzahl, db.zeilen().size)
        assertEquals(ScanBericht(unveraendert = anzahl), scanner().vollscan())
    }

    @Test
    fun laeuftNurWaehrendDesLaufs() = runBlocking {
        epub("Eins.epub")
        val werte = mutableListOf<Boolean>()
        lateinit var s: Scanner
        s = Scanner(db, listOf(buecher, hoer), Extraktion(epub = { werte += s.laeuft.value; EpubLeser.lesen(it) }), ablage, uhr = { jetzt })
        assertFalse(s.laeuft.value)

        s.anstossen(this).join()

        assertEquals(listOf(true), werte)
        assertFalse(s.laeuft.value)
    }

    @Test
    fun laeufeNacheinander() = runBlocking {
        epub("Eins.epub")
        val n = AtomicInteger()
        val langsam = Extraktion(epub = { n.incrementAndGet(); Thread.sleep(300); EpubLeser.lesen(it) })
        val s = scanner(langsam)

        // Liefen beide gleichzeitig, sähen beide das Buch als neu und extrahierten es zweimal.
        listOf(s.anstossen(this), s.anstossen(this)).forEach { it.join() }

        assertEquals(1, n.get())
        assertEquals(1, db.zeilen().size)
    }

    private fun aenderungen(): Long = synchronized(anfrageDb) {
        anfrageDb.verbindung.createStatement().use { st -> st.executeQuery("SELECT total_changes()").use { it.getLong(1) } }
    }

    @Test
    fun zweiterScanOhneAenderungSchreibtNichts() = runBlocking {
        epub("Eins.epub")
        epub("Ordner/Zwei/buch.epub")
        val s = scanner()
        s.vollscan()
        val vorher = aenderungen()

        jetzt += 5_000
        assertEquals(ScanBericht(unveraendert = 2), s.vollscan())

        assertEquals(vorher, aenderungen(), "kein einziges geschriebenes Feld")
    }

    @Test
    fun dateiWirdOrdnerBehaeltIdUndArt() = runBlocking {
        val p = epub("Buch.epub")
        val s = scanner()
        s.vollscan()
        val id = zeile("Buch.epub").buch.id
        assertTrue(zeile("Buch.epub").istDatei)

        // Gleicher Name, jetzt als Ordner mit der (verschobenen, also gleichen) Datei darin.
        val draussen = Files.move(p, ordner.resolve("zwischen.epub"))
        Files.createDirectories(p)
        Files.move(draussen, p.resolve("Buch.epub"))
        s.vollscan()

        val z = zeile("Buch.epub")
        assertEquals(id, z.buch.id)
        assertFalse(z.istDatei, "ist jetzt ein Ordner")
        assertEquals(BuchFormat.EPUB, z.buch.format)
        assertEquals(listOf("Buch.epub" to "ebook"), db.dateien(id).map { it.relPfad to it.art })
    }

    @Test
    fun ordnerWirdDateiBehaeltIdUndArt() = runBlocking {
        epub("Buch.epub/innen.epub", titel = "Innen")
        val s = scanner()
        s.vollscan()
        val id = zeile("Buch.epub").buch.id
        assertFalse(zeile("Buch.epub").istDatei)

        val draussen = Files.move(buecherPfad.resolve("Buch.epub/innen.epub"), ordner.resolve("innen.epub"))
        Files.delete(buecherPfad.resolve("Buch.epub"))
        Files.move(draussen, buecherPfad.resolve("Buch.epub"))
        s.vollscan()

        val z = zeile("Buch.epub")
        assertEquals(id, z.buch.id)
        assertTrue(z.istDatei, "ist jetzt eine Einzeldatei")
        assertEquals(listOf("Buch.epub"), db.dateien(id).map { it.relPfad })
    }

    @Test
    fun teilscanLeereWurzelMarkiertNichts() = runBlocking {
        epub("A/Eins/buch.epub")
        val s = scanner()
        s.vollscan()
        // Ausgehängter Mountpoint: die Wurzel ist ein leerer, lesbarer Ordner.
        Files.move(buecherPfad.resolve("A"), ordner.resolve("A"))

        val uebersprungen = ScanBericht(uebersprungen = listOf(buecher.pfad.toString()))
        assertEquals(uebersprungen, s.teilscan(buecher, "A", weg = false))
        assertEquals(uebersprungen, s.teilscan(buecher, "A", weg = true))
        assertFalse(zeile("A/Eins").buch.fehlt)
    }

    @Test
    fun vonHandWaehrendDesScansBleibt() = runBlocking {
        val p = epub("Eins.epub", titel = "Aus Datei")
        scanner().vollscan()
        val id = zeile("Eins.epub").buch.id
        epub("Eins.epub", titel = "Neu aus Datei", autor = "Bea Muster")
        spaeter(p)

        // Während der Extraktion setzt jemand den Titel von Hand (spätere Verwaltung).
        val mitBearbeitung = Extraktion(epub = { pfad ->
            val z = db.zeile(id)!!
            vonHandSpeichern(z.copy(buch = z.buch.copy(titel = "Von Hand"), vonHand = setOf("titel")))
            EpubLeser.lesen(pfad)
        })
        scanner(mitBearbeitung).vollscan()

        val z = db.zeile(id)!!
        assertEquals("Von Hand", z.buch.titel)
        assertEquals(setOf("titel"), z.vonHand)
        assertEquals(listOf("Bea Muster"), z.buch.autoren, "übrige Felder aus der Datei")
    }

    @Test
    fun anstossenStautNichtAuf() = runBlocking {
        epub("Eins.epub")
        val laeufe = AtomicInteger()
        val langsam = Extraktion(epub = { Thread.sleep(400); EpubLeser.lesen(it) })
        val s = Scanner(db, listOf(buecher, hoer), langsam, ablage, uhr = { laeufe.incrementAndGet(); jetzt })

        val erster = s.anstossen(this)
        while (!s.laeuft.value) kotlinx.coroutines.delay(10)
        val weitere = List(3) { s.anstossen(this) }
        (weitere + erster).forEach { it.join() }

        assertEquals(1, weitere.toSet().size, "weitere Anstösse warten als ein einziger Scan")
        assertEquals(2, laeufe.get(), "der laufende und höchstens einer danach")
    }
}
