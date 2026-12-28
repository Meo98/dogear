package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.BackendArt
import app.liber.server.backendBauen
import app.liber.server.bibliothek.scan.WATCHER_THREAD
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Zusammenbau der eigenen Bibliothek aus den Einstellungen (Wurzeln, Extraktion, Watcher, Zeitplan, Backend). */
class NativeDienstTest {

    private val ordner: Path = Files.createTempDirectory("liber-dienst")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterTest
    fun aufraeumen() {
        scope.cancel()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun einst(
        buecher: Path = medien.resolve("buecher"),
        hoer: Path = medien.resolve("hoerbuecher"),
        backend: BackendArt = BackendArt.ABS,
    ) = Einstellungen(
        0, "http://abs.test", medien, ordner.resolve("cache"),
        stateDir = ordner.resolve("state"), backend = backend, buecherDir = buecher, hoerbuecherDir = hoer,
    )

    private fun dienst(e: Einstellungen = einst(), ffprobe: String = Werkzeuge.ffprobe) =
        NativeDienst(db, e, scope, istAdmin = { true }, ffprobe = ffprobe)

    @Test
    fun fehlendeWurzelWirdAusgelassen() {
        Files.createDirectories(medien.resolve("buecher"))
        val d = dienst()
        assertEquals(listOf(WurzelArt.BUECHER), d.wurzeln.map { it.art })
        assertEquals(medien.resolve("buecher").toRealPath(), d.wurzeln.single().pfad.toRealPath())
        // Nur die vorhandene Wurzel steht in der Datenbank; der Scan läuft ohne die fehlende durch.
        val bericht = runBlocking { d.scanner.vollscan() }
        assertTrue(bericht.uebersprungen.isEmpty(), "übersprungen: ${bericht.uebersprungen}")
    }

    @Test
    fun ohneFfprobeHoerbuchUngueltigAberEbooksDa() {
        val buecher = Files.createDirectories(medien.resolve("buecher"))
        val hoer = Files.createDirectories(medien.resolve("hoerbuecher"))
        TestMedien.epub(buecher.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
        val spur = Files.createDirectories(hoer.resolve("Erika Muster/Stilles Hoerbuch"))
        Files.write(spur.resolve("01.mp3"), ByteArray(2048) { 0x55 })
        val d = dienst(ffprobe = ordner.resolve("kein-ffprobe").toString())
        assertNull(d.extraktion.audio, "ohne ffprobe kein AudioLeser")
        runBlocking { d.scanner.vollscan() }
        val zeilen = db.zeilen()
        val epub = zeilen.single { it.buch.relPfad == "Leuchtfeuer.epub" }.buch
        assertEquals("Das Leuchtfeuer", epub.titel)
        assertFalse(epub.ungueltig)
        val hoerbuch = zeilen.single { it.buch.relPfad == "Erika Muster/Stilles Hoerbuch" }.buch
        assertTrue(hoerbuch.ungueltig, "Hörbuch ohne ffprobe ist ungültig")
    }

    @Test
    fun mitFfprobeGibtEsEinenAudioLeser() {
        braucht("ffprobe")
        assertNotNull(dienst().extraktion.audio)
    }

    @Test
    fun wurzelAusserhalbMedienDirBrichtAb() {
        val aussen = Files.createDirectories(ordner.resolve("anderswo"))
        Files.createDirectories(medien.resolve("hoerbuecher"))
        val fehler = assertFailsWith<IllegalStateException> { dienst(einst(buecher = aussen)) }
        assertTrue(fehler.message!!.contains("MEDIEN_DIR"), fehler.message)
        // Auch über einen Symlink hinaus nicht.
        val link = Files.createSymbolicLink(medien.resolve("buecher"), aussen)
        assertFailsWith<IllegalStateException> { dienst(einst(buecher = link)) }
    }

    @Test
    fun verschachtelteWurzelnBrechenAb() {
        Files.createDirectories(medien.resolve("buecher/hoeren"))
        val fehler = assertFailsWith<IllegalStateException> {
            dienst(einst(buecher = medien.resolve("buecher"), hoer = medien.resolve("buecher/hoeren")))
        }
        assertTrue(fehler.message!!.contains("verschachtelt"), fehler.message)
    }

    @Test
    fun startenUndStoppen() {
        Files.createDirectories(medien.resolve("buecher"))
        val d = dienst()
        d.starten()
        assertTrue(Thread.getAllStackTraces().keys.any { it.name == WATCHER_THREAD && it.isAlive })
        d.stoppen()
        assertFalse(Thread.getAllStackTraces().keys.any { it.name == WATCHER_THREAD && it.isAlive })
        // Ein zweites Stoppen schadet nicht.
        d.stoppen()
    }

    private val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }))

    @Test
    fun backendBauenNachArt() {
        Files.createDirectories(medien.resolve("buecher"))
        assertEquals(BackendArt.ABS, backendBauen(einst(), abs, null).art)
        val d = dienst()
        assertEquals(BackendArt.ABS, backendBauen(einst(), abs, d).art)
        val nativ = backendBauen(einst(backend = BackendArt.NATIV), abs, d)
        assertEquals(BackendArt.NATIV, nativ.art)
        assertSame(d.bibliothek, nativ.bibliothek)
        assertSame(d.fortschritte, nativ.fortschritte)
        val fehler = assertFailsWith<IllegalStateException> { backendBauen(einst(backend = BackendArt.NATIV), abs, null) }
        assertEquals("LIBER_BACKEND=nativ braucht liber.db", fehler.message)
    }

    @Test
    fun fortschrittUnterNativEinsetzbar() {
        Files.createDirectories(medien.resolve("buecher"))
        val d = dienst()
        val eigene = KeineFortschritte { true }
        val nativ = backendBauen(einst(backend = BackendArt.NATIV), abs, d) { eigene }
        assertSame(eigene, nativ.fortschritte)
        assertSame(d.bibliothek, nativ.bibliothek)
        // Unter abs bleibt alles bei Audiobookshelf, der eingesetzte Fortschritt zählt dort nicht.
        assertEquals(BackendArt.ABS, backendBauen(einst(backend = BackendArt.ABS), abs, d) { eigene }.art)
    }

    @Test
    fun stoppenBeendetPlanUndScope() {
        Files.createDirectories(medien.resolve("buecher"))
        val d = dienst()
        d.starten()
        d.stoppen()
        assertFalse(scope.isActive, "stoppen bricht den Scope ab")
        d.stoppen()
    }

    @Test
    fun wurzelNormalisiertGespeichert() {
        Files.createDirectories(medien.resolve("buecher"))
        val d = dienst(einst(buecher = medien.resolve("x/../buecher/.")))
        assertEquals(medien.resolve("buecher").toAbsolutePath().normalize(), d.wurzeln.single().pfad)
    }
}
