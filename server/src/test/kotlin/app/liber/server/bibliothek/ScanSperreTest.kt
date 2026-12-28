package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.BackendArt
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.bibliothek.scan.WATCHER_THREAD
import app.liber.server.nativOeffnen
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Review 19b, I1: Ohne Admin-Token (ABS_ADMIN_TOKEN_FILE) kann der Scanner keine ABS-IDs übernehmen. Dann
 * läuft kein Scan (Scanner, Watcher, Zeitplan, Anstossen), damit `buch` nicht mit eigenen IDs gefüllt wird;
 * Lesen geht weiter.
 */
class ScanSperreTest {
    private val ordner: Path = Files.createTempDirectory("liber-sperre")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecher: Path = Files.createDirectories(medien.resolve("buecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val einst = Einstellungen(
        0, "http://abs.test", medien, ordner.resolve("cache"),
        stateDir = ordner.resolve("state"), backend = BackendArt.NATIV,
        // Wartezeit 0 (Fix-Welle C): ABS meldet hier nichts, das Buch soll trotzdem gleich entstehen.
        absWartenMs = 0,
    )
    private var dienst: NativeDienst? = null

    init {
        TestMedien.epub(buecher.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
    }

    @AfterTest
    fun aufraeumen() {
        dienst?.stoppen()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private val admin = Aufrufer("TEST-TOKEN") { Ich("usr_1", "admin") }

    @Test
    fun ohneTokenKeinScan() = runBlocking {
        val d = assertNotNull(nativOeffnen(einst, anfrageDb, { true }, absIds = null)).also { dienst = it }
        val fehler = assertFailsWith<NichtVerfuegbar> { d.scanner.vollscan() }
        assertEquals(ERSTSCAN_BRAUCHT_TOKEN, fehler.message)
        assertEquals("Erstscan braucht ABS_ADMIN_TOKEN_FILE", fehler.message)
        assertFailsWith<NichtVerfuegbar> { d.scanner.teilscan(d.wurzeln.single(), "Leuchtfeuer.epub", weg = false) }
        // Anstossen (App, Abgleich) antwortet 503 mit derselben Meldung.
        assertEquals(ERSTSCAN_BRAUCHT_TOKEN, assertFailsWith<NichtVerfuegbar> { d.bibliothek.scanAnstossen(admin) }.message)
        // Watcher und Zeitplan starten nicht.
        d.starten()
        Thread.sleep(300)
        assertFalse(Thread.getAllStackTraces().keys.any { it.name == WATCHER_THREAD && it.isAlive })
        assertTrue(d.db.zeilen().isEmpty(), "nichts gescannt")
        // Lesen geht weiter.
        assertEquals(emptyList(), d.bibliothek.buecher(admin))
    }

    @Test
    fun ohneTokenAuchImSchatten() = runBlocking {
        // Dieselbe liber.db dient später unter `nativ`: auch im Schatten nicht ohne ABS-IDs füllen.
        val d = assertNotNull(nativOeffnen(einst.copy(backend = BackendArt.ABS, schatten = true), anfrageDb, { true }, null))
        dienst = d
        assertFailsWith<NichtVerfuegbar> { d.scanner.vollscan() }
        Unit
    }

    @Test
    fun mitTokenScanLaeuft() = runBlocking {
        val d = assertNotNull(nativOeffnen(einst, anfrageDb, { true }, absIds = AbsIdQuelle { emptyList() })).also { dienst = it }
        assertEquals(1, d.scanner.vollscan().neu)
        assertEquals(listOf("Das Leuchtfeuer"), d.bibliothek.buecher(admin).map { it.titel })
    }

    @Test
    fun schattenFaengtJedenFehler() {
        // Kaputte Datenbank (geschlossen): im Schatten nur geloggt, unter `nativ` bricht der Start ab.
        anfrageDb.close()
        assertNull(nativOeffnen(einst.copy(backend = BackendArt.ABS, schatten = true), anfrageDb, { true }, null))
        assertFailsWith<Exception> { nativOeffnen(einst, anfrageDb, { true }, null) }
    }
}
