package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Rechte
import app.liber.server.verwaltung.fehlend
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Ignorierliste mit Wurzel und Grösse und Pfad-Wiederverwendung (Entscheid 14, E24), nur unter eigenen Regeln
 * (`eigeneRegeln`); unter `nativ`+`abs` gilt die Etappe-1-Regel unverändert ([hybridUnveraendert]).
 */
class IgnorierlisteTest {
    private val ordner: Path = Files.createTempDirectory("liber-ignorierliste")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val draussen: Path = Files.createDirectories(ordner.resolve("draussen"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private val fortschritte = FortschrittDb(anfrageDb)
    private val leser = KontenDb(anfrageDb).anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte.KEINE)
    private var jetzt = 1_000_000L

    private val scanLog = LoggerFactory.getLogger("app.liber.server.bibliothek.scan.Scanner") as Logger
    private val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }

    init {
        scanLog.addAppender(mitschnitt)
        // Eine leere Wurzel mit gespeicherten Büchern gälte als offline (Ruling 13): ein Buch bleibt immer liegen.
        TestMedien.epub(buecherPfad.resolve("Anker.epub"), titel = "Ein Anker")
    }

    @AfterTest
    fun aufraeumen() {
        scanLog.detachAppender(mitschnitt)
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun scanner(eigeneRegeln: Boolean) =
        Scanner(db, listOf(buecher), Extraktion(), ablage, uhr = { jetzt }, eigeneRegeln = eigeneRegeln)

    private suspend fun scan(s: Scanner): ScanBericht {
        jetzt += 1000
        return s.vollscan()
    }

    private fun epub(ziel: Path, titel: String): Path = TestMedien.epub(ziel, titel = titel)

    private fun amPfad(rel: String): List<BuchZeile> = db.zeilen().filter { it.buch.relPfad == rel }

    private fun vorhanden(rel: String): BuchZeile = amPfad(rel).single { it.fehltSeit == null }

    private fun fortschrittSetzen(id: String) {
        fortschritte.aendern(leser.id, id, null) { Lesestand(id, 0.4, "kap-3", false, null, null, jetzt) }
    }

    private fun warnungen() = mitschnitt.list.filter { it.level == Level.WARN }

    private fun fehler() = mitschnitt.list.filter { it.level == Level.ERROR }

    @Test
    fun entferntBleibtNachRescanWeg() = runBlocking {
        epub(buecherPfad.resolve("Weg.epub"), "Das entfernte Buch")
        epub(buecherPfad.resolve("Bleibt.epub"), "Das bleibende Buch")
        val s = scanner(eigeneRegeln = true)
        scan(s)
        val z = vorhanden("Weg.epub")

        db.ignorieren(z, "doppelt", jetzt)
        db.buchLoeschen(z.buch.id)
        val b = scan(s)

        assertEquals(ScanBericht(unveraendert = 2), b)
        assertEquals(listOf("Anker.epub", "Bleibt.epub"), db.alle().map { it.relPfad }.sorted())
        assertEquals(listOf("Weg.epub"), db.ignoriert().map { it.relPfad }, "Eintrag bleibt, das Buch ist dasselbe")
    }

    @Test
    fun anderesBuchAmIgnoriertenPfad() = runBlocking {
        val datei = epub(buecherPfad.resolve("Platz.epub"), "Kurz")
        val s = scanner(eigeneRegeln = true)
        scan(s)
        val alt = vorhanden("Platz.epub")
        db.ignorieren(alt, "fehlt", jetzt)
        db.buchLoeschen(alt.buch.id)

        Files.delete(datei)
        epub(datei, "Ein ganz anderes, viel längeres Buch am selben Platz")
        assertNotEquals(alt.buch.groesse, Files.size(datei), "Testaufbau: andere Grösse")
        val b = scan(s)

        assertEquals(1, b.neu)
        val neu = vorhanden("Platz.epub")
        assertNotEquals(alt.buch.id, neu.buch.id)
        assertTrue(db.ignoriert().isEmpty(), "veralteter Eintrag ist gelöscht")
    }

    @Test
    fun inodeNurMitGleicherGroesse() = runBlocking {
        val datei = epub(buecherPfad.resolve("Wandert.epub"), "Ein wanderndes Buch")
        val s = scanner(eigeneRegeln = true)
        scan(s)
        val z = vorhanden("Wandert.epub")
        assertNotNull(z.ino, "Testaufbau: Dateisystem mit ino")
        db.ignorieren(z, "doppelt", jetzt)
        db.buchLoeschen(z.buch.id)

        // Gleiche ino, gleiche Grösse, anderer Pfad: ignoriert.
        val woanders = buecherPfad.resolve("Woanders.epub")
        Files.move(datei, woanders)
        assertEquals(ScanBericht(unveraendert = 1), scan(s))
        assertEquals(listOf("Anker.epub"), db.alle().map { it.relPfad })

        // Gleiche ino (in place überschrieben), andere Grösse: nicht mehr ignoriert.
        val ino = Files.getAttribute(woanders, "unix:ino")
        Files.write(woanders, Files.readAllBytes(woanders) + ByteArray(1000))
        assertEquals(ino, Files.getAttribute(woanders, "unix:ino"), "Testaufbau: ino bleibt")
        val b = scan(s)
        assertEquals(1, b.neu)
        assertEquals(listOf("Anker.epub", "Woanders.epub"), db.alle().map { it.relPfad }.sorted())
    }

    @Test
    fun wiederverwendeterPfadNachFehlen() = runBlocking {
        val datei = epub(buecherPfad.resolve("Platz.epub"), "Kurz")
        val s = scanner(eigeneRegeln = true)
        scan(s)
        val a = vorhanden("Platz.epub")
        fortschrittSetzen(a.buch.id)

        Files.delete(datei)
        assertEquals(1, scan(s).fehlt)
        epub(datei, "Ein ganz anderes, viel längeres Buch am selben Platz")
        assertNotEquals(a.buch.groesse, Files.size(datei), "Testaufbau: andere Grösse")
        mitschnitt.list.clear()
        val b = scan(s)

        assertEquals(1, b.neu)
        val neu = vorhanden("Platz.epub")
        assertNotEquals(a.buch.id, neu.buch.id, "B bekommt eine neue ID")
        val altZeile = db.zeile(a.buch.id)
        assertNotNull(altZeile)
        assertNotNull(altZeile.fehltSeit, "A bleibt fehlend")
        assertEquals(0.4, fortschritte.von(leser.id, a.buch.id)?.anteil, "A behält den Fortschritt")
        assertTrue(fehlend(db.alle()).any { it.id == a.buch.id }, "A steht unter «fehlend»")
        assertTrue(fehler().isEmpty(), "Stapel ohne Fehler: ${fehler().map { it.formattedMessage }}")
        val w = warnungen()
        assertEquals(1, w.size, "eine WARN: ${w.map { it.formattedMessage }}")
        assertFalse(w.single().formattedMessage.contains("Platz"), "kein Pfad im Log")

        // Der nächste Lauf bleibt still und ändert nichts.
        mitschnitt.list.clear()
        assertEquals(ScanBericht(unveraendert = 2), scan(s))
        assertTrue(warnungen().isEmpty())
        assertEquals(neu.buch.id, vorhanden("Platz.epub").buch.id)
    }

    @Test
    fun verdraengtesBuchAnderswoWiedererkannt() = runBlocking {
        // A fehlt, B belegt seinen Pfad; taucht A woanders auf, behält es ID und Fortschritt.
        val datei = epub(buecherPfad.resolve("Platz.epub"), "Kurz")
        val s = scanner(eigeneRegeln = true)
        scan(s)
        val a = vorhanden("Platz.epub")
        fortschrittSetzen(a.buch.id)
        val weg = draussen.resolve("Platz.epub")
        Files.move(datei, weg)
        scan(s)
        epub(datei, "Ein ganz anderes, viel längeres Buch am selben Platz")
        scan(s)

        Files.move(weg, buecherPfad.resolve("Zurueck.epub"))
        val b = scan(s)

        assertEquals(1, b.verschoben)
        assertEquals(a.buch.id, vorhanden("Zurueck.epub").buch.id)
        assertEquals(0.4, fortschritte.von(leser.id, a.buch.id)?.anteil)
        assertEquals(1, amPfad("Platz.epub").size, "nur noch B am alten Pfad")
    }

    @Test
    fun hybridUnveraendert() = runBlocking {
        val s = scanner(eigeneRegeln = false)
        // Pfad-Wiederverwendung: B übernimmt A per Pfad, ohne WARN.
        val datei = epub(buecherPfad.resolve("Platz.epub"), "Kurz")
        scan(s)
        val a = vorhanden("Platz.epub")
        Files.delete(datei)
        assertEquals(1, scan(s).fehlt)
        epub(datei, "Ein ganz anderes, viel längeres Buch am selben Platz")
        mitschnitt.list.clear()
        val b = scan(s)
        assertEquals(1, b.geaendert)
        assertEquals(a.buch.id, vorhanden("Platz.epub").buch.id)
        assertEquals(1, amPfad("Platz.epub").size)
        assertTrue(warnungen().isEmpty())

        // Ignorieren nur nach Pfad: ein anderes Buch am ignorierten Pfad bleibt ignoriert, der Eintrag bleibt.
        val z = vorhanden("Platz.epub")
        db.ignorieren(z, "fehlt", jetzt)
        db.buchLoeschen(z.buch.id)
        Files.delete(datei)
        epub(datei, "Noch ein anderes Buch")
        assertEquals(ScanBericht(unveraendert = 1), scan(s))
        assertEquals(listOf("Anker.epub"), db.alle().map { it.relPfad })
        assertEquals(1, db.ignoriert().size)

        // Nach ino auch bei anderer Grösse (die ignorierte Datei bleibt liegen, damit ihre ino nicht frei wird).
        val zweite = epub(buecherPfad.resolve("Zweite.epub"), "Zweites Buch")
        scan(s)
        val zz = vorhanden("Zweite.epub")
        db.ignorieren(zz, "doppelt", jetzt)
        db.buchLoeschen(zz.buch.id)
        val woanders = buecherPfad.resolve("Woanders.epub")
        Files.move(zweite, woanders)
        Files.write(woanders, Files.readAllBytes(woanders) + ByteArray(1000))
        assertEquals(ScanBericht(unveraendert = 1), scan(s))
        assertEquals(listOf("Anker.epub"), db.alle().map { it.relPfad })
    }

    @Test
    fun ersetzteDateiBehaeltId() = runBlocking {
        val datei = epub(buecherPfad.resolve("Platz.epub"), "Kurz")
        val s = scanner(eigeneRegeln = true)
        scan(s)
        val a = vorhanden("Platz.epub")

        // Ohne Scan dazwischen ersetzt: kein Unterbruch, gleiche ID.
        Files.delete(datei)
        epub(datei, "Ein ganz anderes, viel längeres Buch am selben Platz")
        val b = scan(s)

        assertEquals(1, b.geaendert)
        assertEquals(a.buch.id, vorhanden("Platz.epub").buch.id)
        assertEquals("Ein ganz anderes, viel längeres Buch am selben Platz", vorhanden("Platz.epub").buch.titel)
    }
}
