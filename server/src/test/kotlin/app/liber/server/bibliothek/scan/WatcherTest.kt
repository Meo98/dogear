package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Echter `WatchService` (inotify) auf Temp-Ordnern, kurze Zeiten; gewartet wird höchstens 10 s. */
class WatcherTest {
    private val ordner: Path = Files.createTempDirectory("liber-watcher")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val buecher = db.wurzel(buecherPfad, WurzelArt.BUECHER)
    private val ausserhalb: Path = Files.createDirectories(ordner.resolve("ausserhalb"))
    private val scanner = Scanner(db, listOf(buecher), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val watcher = Watcher(listOf(buecher), scanner, scope, debounceMs = 300, stabilMs = 200)
    private val stapel = Channel<List<String>>(Channel.UNLIMITED)

    init {
        // Vor dem Start abonnieren, damit kein Stapel verloren geht.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { watcher.stapel.collect { stapel.send(it) } }
    }

    @AfterTest
    fun aufraeumen() {
        watcher.stoppen()
        scope.cancel()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private suspend fun naechsterStapel(): List<String> = withTimeout(10_000) { stapel.receive() }

    /** Wartet, bis ein Stapel [schluessel] enthält; frühere Stapel (z. B. nur Ordner-mtime) zählen nicht. */
    private suspend fun stapelMit(schluessel: String): List<String> = withTimeout(10_000) {
        var s = stapel.receive()
        while (schluessel !in s) s = stapel.receive()
        s
    }

    private fun zeile(rel: String): BuchZeile? = db.zeilen().singleOrNull { it.buch.relPfad == rel }

    /** Ein gültiges EPUB ausserhalb der Wurzel, als Bytes. */
    private fun epubBytes(titel: String = "Das Leuchtfeuer"): ByteArray {
        val p = TestMedien.epub(ausserhalb.resolve("vorlage-${System.nanoTime()}.epub"), titel = titel)
        return Files.readAllBytes(p).also { Files.delete(p) }
    }

    @Test
    fun neueEpubErscheint() = runBlocking {
        watcher.starten()
        Files.write(buecherPfad.resolve("Neu.epub"), epubBytes("Neu"))

        assertEquals(listOf("Neu.epub"), naechsterStapel())
        assertEquals("Neu", zeile("Neu.epub")?.buch?.titel)
    }

    @Test
    fun wachsendeDateiWartetBisStabil() = runBlocking {
        watcher.starten()
        val bytes = epubBytes("Gross")
        val ziel = buecherPfad.resolve("Gross.epub")
        val fertigUm = AtomicLong()
        // 1,5 s lang alle 100 ms ein Stück anhängen, wie ein laufender Download.
        val schreiber = Thread {
            val stueck = (bytes.size + 14) / 15
            Files.newOutputStream(ziel, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
                var i = 0
                while (i < bytes.size) {
                    out.write(bytes, i, minOf(stueck, bytes.size - i))
                    out.flush()
                    i += stueck
                    Thread.sleep(100)
                }
            }
            fertigUm.set(System.nanoTime())
        }
        schreiber.start()

        val s = naechsterStapel()
        val angekommen = System.nanoTime()
        schreiber.join()

        assertEquals(listOf("Gross.epub"), s)
        assertTrue(fertigUm.get() in 1..angekommen, "Stapel erst nach dem letzten Schreiben")
        val z = zeile("Gross.epub")
        assertEquals("Gross", z?.buch?.titel)
        assertFalse(z!!.buch.ungueltig)
        assertEquals(bytes.size.toLong(), z.buch.groesse)
    }

    @Test
    fun partDateiWirdIgnoriertBisUmbenannt() = runBlocking {
        watcher.starten()
        val teil = buecherPfad.resolve("Laden.epub.part")
        Files.write(teil, epubBytes("Laden"))

        assertNull(withTimeoutOrNull(1_500) { stapel.receive() }, "Ereignisse auf .part zählen nicht")
        assertTrue(db.zeilen().isEmpty())

        Files.move(teil, buecherPfad.resolve("Laden.epub"))
        assertEquals(listOf("Laden.epub"), naechsterStapel())
        assertEquals("Laden", zeile("Laden.epub")?.buch?.titel)
    }

    @Test
    fun neuerUnterordnerWirdNachregistriert() = runBlocking {
        watcher.starten()
        val c = Files.createDirectories(buecherPfad.resolve("a/b/c"))
        // Erst die Ordner zur Ruhe kommen lassen, dann die Datei: sie kommt nur über die Nachregistrierung.
        assertEquals(listOf("a"), naechsterStapel())
        assertTrue(db.zeilen().isEmpty())

        Files.write(c.resolve("buch.epub"), epubBytes("Tief"))
        assertEquals(listOf("a"), naechsterStapel())
        assertEquals("Tief", zeile("a/b/c")?.buch?.titel)
    }

    @Test
    fun umbenennenBehaeltId() = runBlocking {
        watcher.starten()
        val a = Files.createDirectories(buecherPfad.resolve("Alt"))
        Files.write(a.resolve("buch.epub"), epubBytes("Wandernd"))
        stapelMit("Alt")
        val id = zeile("Alt")!!.buch.id

        Files.move(a, buecherPfad.resolve("Neu"))
        stapelMit("Neu")

        val z = zeile("Neu")
        assertEquals(id, z?.buch?.id, "Umbenennen behält die ID über ino")
        assertFalse(z!!.buch.fehlt)
        assertEquals(1, db.zeilen().size)

        // Der WatchKey des Ordners überlebt das Umbenennen; Ereignisse darin gehören zum neuen Namen.
        Files.write(buecherPfad.resolve("Neu/notiz.nfo"), "Titel: Wandernd".toByteArray())
        assertEquals(listOf("Neu"), naechsterStapel())
    }

    @Test
    fun loeschenMarkiertFehlt() = runBlocking {
        // Ein zweites Buch hält die Wurzel nicht leer; eine leere Wurzel gilt als ausgehängt (Ruling 13).
        Files.write(buecherPfad.resolve("Bleibt.epub"), epubBytes("Bleibt"))
        watcher.starten()
        val p = buecherPfad.resolve("Weg.epub")
        Files.write(p, epubBytes("Weg"))
        stapelMit("Weg.epub")
        assertFalse(zeile("Weg.epub")!!.buch.fehlt)

        Files.delete(p)
        assertEquals(listOf("Weg.epub"), naechsterStapel())
        assertTrue(zeile("Weg.epub")!!.buch.fehlt, "gelöscht wird nie, nur als fehlend markiert")
    }

    @Test
    fun ausgehaengteWurzelMarkiertNichtsFehlend() = runBlocking {
        watcher.starten()
        val p = buecherPfad.resolve("Einzig.epub")
        Files.write(p, epubBytes("Einzig"))
        stapelMit("Einzig.epub")

        // Wie ein ausgehängter Mountpoint: die Wurzel ist plötzlich leer.
        Files.delete(p)
        assertEquals(listOf("Einzig.epub"), naechsterStapel())
        assertFalse(zeile("Einzig.epub")!!.buch.fehlt, "leere Wurzel mit gespeicherten Büchern: nichts fehlend")
    }

    @Test
    fun vieleEreignisseEinStapel() = runBlocking {
        watcher.starten()
        val s = Files.createDirectories(buecherPfad.resolve("Sammlung"))
        val bytes = epubBytes("Sammelband")
        repeat(20) { i -> Files.write(s.resolve("teil-%02d.epub".format(i)), bytes) }

        assertEquals(listOf("Sammlung"), naechsterStapel())
        assertNull(withTimeoutOrNull(1_000) { stapel.receive() }, "20 Dateien ergeben genau einen Teilscan")
        assertEquals(1, db.zeilen().size)
    }

    @Test
    fun overflowLoestVollscanAus() = runBlocking {
        // Liegt schon vor dem Start da: nur ein Vollscan findet es.
        Files.write(buecherPfad.resolve("Vorher.epub"), epubBytes("Vorher"))
        watcher.starten()
        delay(800)
        assertTrue(db.zeilen().isEmpty(), "der Watcher scannt beim Start nicht")

        watcher.ereignis(object : WatchEvent<Any> {
            override fun kind(): WatchEvent.Kind<Any> = StandardWatchEventKinds.OVERFLOW
            override fun count() = 1
            override fun context(): Any? = null
        })

        withTimeout(10_000) { while (zeile("Vorher.epub") == null) delay(50) }
        assertEquals("Vorher", zeile("Vorher.epub")?.buch?.titel)
    }

    @Test
    fun stoppenBeendetDenThread() = runBlocking {
        watcher.starten()
        assertTrue(Thread.getAllStackTraces().keys.any { it.name == WATCHER_THREAD && it.isAlive })
        watcher.stoppen()
        assertFalse(Thread.getAllStackTraces().keys.any { it.name == WATCHER_THREAD && it.isAlive }, "kein Thread-Leck")
        // Nach dem Stoppen kommt nichts mehr an.
        Files.write(buecherPfad.resolve("Spaet.epub"), epubBytes("Spaet"))
        assertNull(withTimeoutOrNull(1_000) { stapel.receive() })
    }

    @Test
    fun registrierFehlerMachtUnvollstaendigMitErsatzscan() = runBlocking {
        // Wie ein erschöpftes inotify-Limit: dieser eine Ordner lässt sich nicht beobachten.
        val tief = Files.createDirectories(buecherPfad.resolve("Tief"))
        val limit = java.util.concurrent.atomic.AtomicBoolean(true)
        watcher.registrierNaht = { p ->
            if (limit.get() && p == tief) throw java.io.IOException("User limit of inotify watches reached")
        }
        watcher.ersatzMs = 400
        watcher.starten()
        assertTrue(watcher.unvollstaendig, "Registrierfehler setzt das Flag")

        // Kein Ereignis kommt an; nur der Ersatzscan findet das Buch.
        Files.write(tief.resolve("buch.epub"), epubBytes("Ersatz"))
        withTimeout(10_000) { while (zeile("Tief") == null) delay(50) }
        assertEquals("Ersatz", zeile("Tief")?.buch?.titel)

        // Geht das Registrieren wieder, löscht der nächste Ersatzlauf das Flag.
        limit.set(false)
        withTimeout(10_000) { while (watcher.unvollstaendig) delay(50) }
    }

    @Test
    fun unlesbarerOrdnerMachtUnvollstaendig() = runBlocking {
        // AccessDenied beim Registrieren: Wird der Ordner später lesbar, kommt kein Ereignis; nur der Ersatzscan hilft.
        val gesperrt = Files.createDirectories(buecherPfad.resolve("Gesperrt"))
        watcher.registrierNaht = { p -> if (p == gesperrt) throw java.nio.file.AccessDeniedException(p.toString()) }
        watcher.starten()
        assertTrue(watcher.unvollstaendig, "AccessDenied setzt das Flag")
    }

    @Test
    fun ordnerMitTempEndungWirdBeobachtet() = runBlocking {
        // «Notizen.old» ist ein Ordner, kein halb geladenes File: Ereignisse darin zählen.
        watcher.starten()
        val alt = Files.createDirectories(buecherPfad.resolve("Notizen.old"))
        delay(300)
        Files.write(alt.resolve("buch.epub"), epubBytes("Alt"))
        stapelMit("Notizen.old")
        withTimeout(10_000) { while (zeile("Notizen.old") == null) delay(50) }
        assertEquals("Alt", zeile("Notizen.old")?.buch?.titel)
    }

    @Test
    fun entfernteUndNeuAngelegteWurzelWirdWiederBeobachtet() = runBlocking {
        watcher.wiederholMs = 200
        watcher.starten()
        assertTrue(watcher.wurzelBeobachtet(buecher))

        Files.delete(buecherPfad)
        withTimeout(10_000) { while (watcher.wurzelBeobachtet(buecher)) delay(20) }
        Files.createDirectories(buecherPfad)
        withTimeout(10_000) { while (!watcher.wurzelBeobachtet(buecher)) delay(20) }

        Files.write(buecherPfad.resolve("Zurueck.epub"), epubBytes("Zurueck"))
        stapelMit("Zurueck.epub")
        assertEquals("Zurueck", zeile("Zurueck.epub")?.buch?.titel)
    }

    @Test
    fun fehlendeWurzelBeimStartWirdNachgeholt() = runBlocking {
        Files.delete(buecherPfad)
        watcher.wiederholMs = 200
        watcher.starten()
        assertFalse(watcher.wurzelBeobachtet(buecher))

        Files.createDirectories(buecherPfad)
        withTimeout(10_000) { while (!watcher.wurzelBeobachtet(buecher)) delay(20) }
        Files.write(buecherPfad.resolve("Spaet.epub"), epubBytes("Spaet"))
        stapelMit("Spaet.epub")
        Unit
    }

    @Test
    fun stoerungImAbarbeitenWirdUeberstanden() = runBlocking {
        val einmal = java.util.concurrent.atomic.AtomicBoolean(true)
        watcher.stoerung = { wo -> if (wo == "abarbeiten" && einmal.getAndSet(false)) throw IllegalStateException("Test-Störung") }
        watcher.starten()
        Files.write(buecherPfad.resolve("Trotzdem.epub"), epubBytes("Trotzdem"))
        assertEquals(listOf("Trotzdem.epub"), naechsterStapel())
        assertFalse(einmal.get(), "die Störung wurde ausgelöst")
    }

    @Test
    fun stoerungImHorchenWirdUeberstanden() = runBlocking {
        val einmal = java.util.concurrent.atomic.AtomicBoolean(true)
        watcher.stoerung = { wo -> if (wo == "horchen" && einmal.getAndSet(false)) throw IllegalStateException("Test-Störung") }
        watcher.starten()
        Files.write(buecherPfad.resolve("Erstes.epub"), epubBytes("Erstes"))
        // Das erste Ereignis-Bündel kann verloren gehen; der Thread muss aber weiterleben.
        withTimeoutOrNull(2_000) { stapel.receive() }
        assertFalse(einmal.get(), "die Störung wurde ausgelöst")
        assertTrue(Thread.getAllStackTraces().keys.any { it.name == WATCHER_THREAD && it.isAlive }, "Thread lebt weiter")
        Files.write(buecherPfad.resolve("Zweites.epub"), epubBytes("Zweites"))
        stapelMit("Zweites.epub")
        Unit
    }
}
