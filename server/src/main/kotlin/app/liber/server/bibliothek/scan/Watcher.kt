package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.Wurzel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.StandardWatchEventKinds.OVERFLOW
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.scan.Watcher")

/** Name des Threads, der auf Ereignisse wartet (Tests prüfen, dass er nach [Watcher.stoppen] weg ist). */
internal const val WATCHER_THREAD = "liber-watcher"

/**
 * Beobachtet die [wurzeln] mit dem JDK-`WatchService` (inotify) und stösst Teilscans an (Ruling 18).
 *
 * - Jeder Ordner wird einzeln registriert; neue Ordner werden nachregistriert und dabei gelistet,
 *   damit nichts verloren geht, was vor der Registrierung hineinkam. Verschwundene fallen von selbst weg.
 * - Schmutz-Schlüssel ist der oberste Eintrag unter der Wurzel; der Teilscan läuft über dessen ganzen Teilbaum.
 * - Je Schlüssel wird [debounceMs] gewartet, jedes Ereignis setzt die Frist neu. Danach müssen Grösse und mtime
 *   aller Dateien im Teilbaum über [stabilMs] gleich bleiben (laufende Downloads), sonst wird neu gewartet.
 * - Je Stapel laufen zuerst die verschwundenen Schlüssel (fehlend markieren), dann die vorhandenen; so findet
 *   ein umbenannter Ordner seine ID über `ino` wieder.
 * - Ereignisse auf temporären Namen ([istTemporaer]) zählen nicht; `OVERFLOW` löst einen Vollscan aus.
 * - Ob eine Wurzel ausgehängt ist, entscheidet [Scanner.teilscan] (offline oder leer: nichts fehlend); der Watcher
 *   prüft das nicht selbst.
 */
class Watcher(
    private val wurzeln: List<Wurzel>,
    private val scanner: Scanner,
    private val scope: CoroutineScope,
    private val debounceMs: Long = 10_000,
    private val stabilMs: Long = 2_000,
) {
    private val stapelIntern = MutableSharedFlow<List<String>>(extraBufferCapacity = 64)

    /** Die Schlüssel jedes abgearbeiteten Stapels, verschwundene zuerst (für Tests). */
    internal val stapel: SharedFlow<List<String>> = stapelIntern.asSharedFlow()

    private data class Schluessel(val wurzel: Wurzel, val name: String)

    /** Ein registrierter Ordner; [pfad] wird beim Nachregistrieren nachgeführt (Umbenennen behält den WatchKey). */
    private class Ort(val wurzel: Wurzel, val pfad: Path)

    private val sperre = Any()

    /** Schmutzige Schlüssel mit dem Zeitpunkt (ms, monoton) des letzten Ereignisses; unter [sperre]. */
    private val schmutzig = HashMap<Schluessel, Long>()
    private var vollscanNoetig = false

    private val orte = ConcurrentHashMap<WatchKey, Ort>()
    private val weck = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var dienst: WatchService? = null
    private var faden: Thread? = null
    private var arbeit: Job? = null

    /** Registriert alle Ordner und beginnt zu beobachten. Ein zweiter Aufruf ohne [stoppen] tut nichts. */
    @Synchronized
    fun starten() {
        if (dienst != null) return
        val d = FileSystems.getDefault().newWatchService()
        dienst = d
        alleRegistrieren(d)
        arbeit = scope.launch(CoroutineName("liber-watcher-stapel")) { abarbeiten() }
        faden = Thread({ horchen(d) }, WATCHER_THREAD).apply {
            isDaemon = true
            start()
        }
        log.info("Watcher beobachtet {} Ordner", orte.size)
    }

    /**
     * Beendet Thread und Abarbeitung und wartet darauf (ein laufender Teilscan wird abgebrochen, höchstens 10 s).
     * Nicht aus einer Coroutine aufrufen.
     */
    @Synchronized
    fun stoppen() {
        val d = dienst ?: return
        dienst = null
        try {
            d.close()
        } catch (e: IOException) {
            log.warn("WatchService liess sich nicht schliessen: {}", e.message)
        }
        faden?.join(10_000)
        faden = null
        arbeit?.let { job -> runBlocking { withTimeoutOrNull(10_000) { job.cancelAndJoin() } } }
        arbeit = null
        orte.clear()
        synchronized(sperre) {
            schmutzig.clear()
            vollscanNoetig = false
        }
    }

    /** Test-Naht: speist ein Ereignis ohne Ordner ein (nur `OVERFLOW` hat ohne Ordner eine Wirkung). */
    internal fun ereignis(e: WatchEvent<*>) = ereignis(e, null)

    private fun horchen(d: WatchService) {
        while (true) {
            val key = try {
                d.take()
            } catch (e: ClosedWatchServiceException) {
                return
            } catch (e: InterruptedException) {
                return
            }
            val ort = orte[key]
            for (e in key.pollEvents()) {
                try {
                    ereignis(e, ort)
                } catch (e: ClosedWatchServiceException) {
                    return
                } catch (e: Exception) {
                    log.warn("Ereignis nicht verarbeitet: {}", e.toString())
                }
            }
            if (!key.reset()) orte.remove(key)
        }
    }

    private fun ereignis(e: WatchEvent<*>, ort: Ort?) {
        if (e.kind() == OVERFLOW) {
            log.warn("Watcher-Überlauf: Ereignisse verloren, Vollscan folgt")
            // Verpasste Ordner nachholen, bevor der Vollscan läuft.
            dienst?.let { alleRegistrieren(it) }
            synchronized(sperre) { vollscanNoetig = true }
            weck.trySend(Unit)
            return
        }
        if (ort == null) return
        val name = e.context() as? Path ?: return
        val pfad = ort.pfad.resolve(name)
        val rel = relativ(ort.wurzel, pfad)
        if (rel.isEmpty() || istTemporaer(rel)) return
        if (e.kind() == ENTRY_CREATE && Files.isDirectory(pfad, LinkOption.NOFOLLOW_LINKS)) {
            dienst?.let { registrieren(it, ort.wurzel, pfad) }
        }
        markieren(Schluessel(ort.wurzel, rel.substringBefore('/')))
    }

    private fun markieren(s: Schluessel) {
        synchronized(sperre) { schmutzig[s] = jetztMs() }
        weck.trySend(Unit)
    }

    private fun alleRegistrieren(d: WatchService) {
        for (w in wurzeln) {
            if (!Files.isDirectory(w.pfad)) {
                log.warn("Wurzel {} ist kein Ordner; nicht beobachtet", w.pfad)
                continue
            }
            registrieren(d, w, w.pfad)
        }
    }

    /** Registriert [ordner] und alle Unterordner (erst registrieren, dann listen: so fehlt nichts). */
    private fun registrieren(d: WatchService, wurzel: Wurzel, ordner: Path) {
        val rel = relativ(wurzel, ordner)
        if (rel.isNotEmpty() && istTemporaer(rel)) return
        try {
            val key = ordner.register(d, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
            orte[key] = Ort(wurzel, ordner)
            Files.newDirectoryStream(ordner).use { inhalt ->
                for (kind in inhalt) {
                    if (Files.isDirectory(kind, LinkOption.NOFOLLOW_LINKS)) registrieren(d, wurzel, kind)
                }
            }
        } catch (e: ClosedWatchServiceException) {
            throw e
        } catch (e: IOException) {
            // Inzwischen verschwunden oder unlesbar; der nächtliche Vollscan holt es nach.
            log.debug("Ordner {} nicht registriert: {}", ordner, e.message)
        }
    }

    private suspend fun abarbeiten() {
        while (true) {
            val voll = synchronized(sperre) { vollscanNoetig.also { vollscanNoetig = false } }
            if (voll) {
                sicher("Vollscan nach Überlauf") { scanner.vollscan() }
                continue
            }
            val jetzt = jetztMs()
            val faellig: List<Schluessel>
            val warten: Long?
            synchronized(sperre) {
                faellig = schmutzig.filterValues { jetzt - it >= debounceMs }.keys.toList()
                faellig.forEach { schmutzig.remove(it) }
                warten = schmutzig.values.minOrNull()?.let { maxOf(1, it + debounceMs - jetzt) }
            }
            if (faellig.isEmpty()) {
                // Bis zur nächsten Frist schlafen oder bis ein Ereignis weckt.
                if (warten == null) weck.receive() else withTimeoutOrNull(warten) { weck.receive() }
                continue
            }
            val stapel = stabile(faellig)
            if (stapel.isNotEmpty()) stapelScannen(stapel)
        }
    }

    /** Die Schlüssel aus [faellig], deren Teilbaum über [stabilMs] gleich blieb; die übrigen warten neu. */
    private suspend fun stabile(faellig: List<Schluessel>): List<Schluessel> {
        val vorher = faellig.associateWith { schnappschuss(it) }
        delay(stabilMs)
        val ergebnis = mutableListOf<Schluessel>()
        synchronized(sperre) {
            val jetzt = jetztMs()
            for (s in faellig) {
                when {
                    s in schmutzig -> Unit // neues Ereignis: Frist läuft schon neu
                    schnappschuss(s) != vorher[s] -> schmutzig[s] = jetzt
                    else -> ergebnis += s
                }
            }
        }
        return ergebnis
    }

    private suspend fun stapelScannen(stapel: List<Schluessel>) {
        val (weg, da) = stapel.partition { !Files.exists(it.wurzel.pfad.resolve(it.name), LinkOption.NOFOLLOW_LINKS) }
        for (s in weg) sicher("Teilscan ${s.name} (weg)") { scanner.teilscan(s.wurzel, s.name, weg = true) }
        for (s in da) sicher("Teilscan ${s.name}") { scanner.teilscan(s.wurzel, s.name, weg = false) }
        log.info("Watcher-Stapel: {} verschwunden, {} vorhanden", weg.size, da.size)
        stapelIntern.emit((weg + da).map { it.name })
    }

    private suspend fun sicher(was: String, block: suspend () -> ScanBericht) {
        try {
            val bericht = block()
            // Offline oder leer wirkende Wurzeln lässt der Scanner selbst aus (Ruling 13); hier nur sichtbar machen.
            if (bericht.uebersprungen.isNotEmpty()) log.info("{}: Wurzel übersprungen {}", was, bericht.uebersprungen)
            else log.debug("{}: {}", was, bericht)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("$was fehlgeschlagen", e)
        }
    }

    /** relpfad → (Grösse, mtime) aller Dateien im Teilbaum; Lesefehler werden übergangen. */
    private fun schnappschuss(s: Schluessel): Map<String, Pair<Long, FileTime>> {
        val start = s.wurzel.pfad.resolve(s.name)
        val bild = HashMap<String, Pair<Long, FileTime>>()
        if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS)) return bild
        try {
            Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) bild[start.relativize(file).toString()] = attrs.size() to attrs.lastModifiedTime()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (e: IOException) {
            log.debug("Schnappschuss {} unvollständig: {}", start, e.message)
        }
        return bild
    }

    private fun relativ(wurzel: Wurzel, pfad: Path): String = wurzel.pfad.relativize(pfad).joinToString("/")

    private fun jetztMs(): Long = System.nanoTime() / 1_000_000
}
