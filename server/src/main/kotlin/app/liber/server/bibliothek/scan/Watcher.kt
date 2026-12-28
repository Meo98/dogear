package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.Wurzel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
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
 * - Lässt sich ein Ordner nicht registrieren (z. B. `fs.inotify.max_user_watches` erschöpft), ist die Beobachtung
 *   [unvollstaendig]: Warnung (höchstens eine je Minute), und solange das gilt, alle [ersatzMs] ein neuer
 *   Registrierversuch und ein Vollscan als Ersatz. Wurzeln ohne gültigen WatchKey (ausgehängt, beim Start
 *   fehlend) werden alle [wiederholMs] neu versucht; kommt eine zurück, folgt ein Vollscan.
 *
 * Grenzen: Ein Download, der unter einem nicht temporären Namen geschrieben wird und länger als
 * [debounceMs] + [stabilMs] ohne Ereignis stockt, wird halb gelesen (meist `ungueltig`). Schreibt er weiter,
 * kommen neue Ereignisse und er wird danach richtig gescannt. `*.part` und andere temporäre Namen betrifft
 * das nicht: sie zählen erst nach dem Umbenennen. Ohne inotify-Ereignisse (manche FUSE-/Netz-Dateisysteme)
 * bleibt nur der nächtliche Vollscan.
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

    /** Abstand der Ersatzläufe, solange die Beobachtung [unvollstaendig] ist (vor [starten] setzen). */
    internal var ersatzMs: Long = 15 * 60_000L

    /** Abstand der Versuche, nicht beobachtete Wurzeln neu zu registrieren (vor [starten] setzen). */
    internal var wiederholMs: Long = 60_000L

    /** Test-Naht: läuft vor jeder Registrierung und darf eine [IOException] werfen. */
    internal var registrierNaht: (Path) -> Unit = {}

    /** Test-Naht: läuft in jeder Runde von Thread (`"horchen"`) und Abarbeitung (`"abarbeiten"`). */
    internal var stoerung: (String) -> Unit = {}

    /** true, solange mindestens ein Ordner nicht registriert werden konnte. */
    @Volatile
    internal var unvollstaendig: Boolean = false
        private set

    private data class Schluessel(val wurzel: Wurzel, val name: String)

    /** Ein registrierter Ordner; [pfad] wird beim Nachregistrieren nachgeführt (Umbenennen behält den WatchKey). */
    private class Ort(val wurzel: Wurzel, val pfad: Path)

    /** Zählt einen Registrierdurchgang. */
    private class Zaehler(var erwartet: Int = 0, var registriert: Int = 0, var fehler: Int = 0)

    private val sperre = Any()

    /** Schmutzige Schlüssel mit dem Zeitpunkt (ms, monoton) des letzten Ereignisses; unter [sperre]. */
    private val schmutzig = HashMap<Schluessel, Long>()
    private var vollscanNoetig = false

    private val orte = ConcurrentHashMap<WatchKey, Ort>()
    private val weck = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var dienst: WatchService? = null
    private var faden: Thread? = null
    private var arbeit: Job? = null

    /** Wurzeln, deren Fehlen schon gemeldet ist (nicht bei jedem Versuch neu warnen). */
    private val fehlendGemeldet = ConcurrentHashMap.newKeySet<Long>()
    private var letzteWarnung = Long.MIN_VALUE
    private var unterdrueckt = 0

    /** Registriert alle Ordner und beginnt zu beobachten. Ein zweiter Aufruf ohne [stoppen] tut nichts. */
    @Synchronized
    fun starten() {
        if (dienst != null) return
        val d = FileSystems.getDefault().newWatchService()
        dienst = d
        val z = alleRegistrieren(d)
        arbeit = scope.launch(CoroutineName("liber-watcher-stapel")) { abarbeiten() }
        faden = Thread({ horchen(d) }, WATCHER_THREAD).apply {
            isDaemon = true
            start()
        }
        if (z.fehler > 0) {
            log.warn("Watcher beobachtet nur {} von {} Ordnern; Ersatzscan alle {} s", z.registriert, z.erwartet, ersatzMs / 1000)
        } else {
            log.info("Watcher beobachtet {} von {} Ordnern", z.registriert, z.erwartet)
        }
    }

    /**
     * Beendet Thread und Abarbeitung und wartet darauf (ein laufender Teilscan wird abgebrochen, je höchstens 10 s).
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
        faden?.let { t ->
            t.join(10_000)
            if (t.isAlive) log.warn("Watcher-Thread endet nicht innert 10 s")
        }
        faden = null
        arbeit?.let { job ->
            val fertig = runBlocking { withTimeoutOrNull(10_000) { job.cancelAndJoin() } }
            if (fertig == null) log.warn("Watcher-Abarbeitung endet nicht innert 10 s (läuft ein Scan?)")
        }
        arbeit = null
        orte.clear()
        synchronized(sperre) {
            schmutzig.clear()
            vollscanNoetig = false
        }
    }

    /** Test-Naht: speist ein Ereignis ohne Ordner ein (nur `OVERFLOW` hat ohne Ordner eine Wirkung). */
    internal fun ereignis(e: WatchEvent<*>) = ereignis(e, null)

    /** true, wenn [w] selbst einen gültigen WatchKey hat. */
    internal fun wurzelBeobachtet(w: Wurzel): Boolean = orte.any { (k, o) -> k.isValid && o.wurzel.id == w.id && o.pfad == w.pfad }

    private fun horchen(d: WatchService) {
        while (true) {
            val key = try {
                d.take()
            } catch (e: ClosedWatchServiceException) {
                return
            } catch (e: InterruptedException) {
                log.info("Watcher-Thread unterbrochen; beendet")
                return
            }
            try {
                stoerung("horchen")
                val ort = orte[key]
                for (e in key.pollEvents()) {
                    try {
                        ereignis(e, ort)
                    } catch (e: ClosedWatchServiceException) {
                        throw e
                    } catch (e: Exception) {
                        log.warn("Ereignis nicht verarbeitet: {}", e.toString())
                    }
                }
            } catch (e: ClosedWatchServiceException) {
                return
            } catch (e: Exception) {
                // Der Thread lebt weiter; nicht abgeholte Ereignisse bleiben am Key und kommen nach reset() wieder.
                log.error("Fehler im Watcher-Thread; er läuft weiter", e)
            } finally {
                if (!key.reset()) ungueltig(key)
            }
        }
    }

    private fun ungueltig(key: WatchKey) {
        val ort = orte.remove(key) ?: return
        if (ort.pfad == ort.wurzel.pfad) {
            log.warn("Wurzel {} wird nicht mehr beobachtet (ausgehängt oder entfernt); neuer Versuch alle {} s", ort.pfad, wiederholMs / 1000)
            fehlendGemeldet += ort.wurzel.id
        } else {
            log.debug("Ordner {} wird nicht mehr beobachtet", ort.pfad)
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
        // Temp-Endungen gelten nur für Dateien. Ein gelöschter Eintrag ist nicht mehr bestimmbar und zählt als Datei:
        // Verschwindet ein Ordner «X.old», merkt das erst der nächste Vollscan (ein Ordner «X.part» ist selten).
        if (rel.isEmpty() || istTemporaer(rel, ordner = Files.isDirectory(pfad, LinkOption.NOFOLLOW_LINKS))) return
        if (e.kind() == ENTRY_CREATE && Files.isDirectory(pfad, LinkOption.NOFOLLOW_LINKS)) {
            dienst?.let { d ->
                val z = Zaehler()
                registrieren(d, ort.wurzel, pfad, z)
                if (z.fehler > 0) unvollstaendig = true
            }
        }
        markieren(Schluessel(ort.wurzel, rel.substringBefore('/')))
    }

    private fun markieren(s: Schluessel) {
        synchronized(sperre) { schmutzig[s] = jetztMs() }
        weck.trySend(Unit)
    }

    /** Ein ganzer Registrierdurchgang über alle Wurzeln; setzt [unvollstaendig] nach seinem Ergebnis. */
    private fun alleRegistrieren(d: WatchService): Zaehler {
        val z = Zaehler()
        for (w in wurzeln) {
            if (!Files.isDirectory(w.pfad)) {
                if (fehlendGemeldet.add(w.id)) log.warn("Wurzel {} ist kein Ordner; neuer Versuch alle {} s", w.pfad, wiederholMs / 1000)
                continue
            }
            registrieren(d, w, w.pfad, z)
        }
        unvollstaendig = z.fehler > 0
        return z
    }

    /** Registriert [ordner] und alle Unterordner (erst registrieren, dann listen: so fehlt nichts). */
    private fun registrieren(d: WatchService, wurzel: Wurzel, ordner: Path, z: Zaehler) {
        val rel = relativ(wurzel, ordner)
        if (rel.isNotEmpty() && istTemporaer(rel, ordner = true)) return
        z.erwartet++
        try {
            registrierNaht(ordner)
            val key = ordner.register(d, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
            orte[key] = Ort(wurzel, ordner)
            z.registriert++
        } catch (e: ClosedWatchServiceException) {
            throw e
        } catch (e: NoSuchFileException) {
            z.erwartet-- // inzwischen verschwunden: nichts zu beobachten
            return
        } catch (e: NotDirectoryException) {
            z.erwartet--
            return
        } catch (e: AccessDeniedException) {
            // Unlesbar: Wird er später lesbar, kommt dafür kein Ereignis. Darum zählt er als Lücke, und der
            // Ersatzscan holt ihn nach (der Scanner markiert aus einem unvollständigen Lauf nichts als fehlend).
            z.fehler++
            log.info("Ordner {} nicht lesbar; nicht beobachtet, Ersatzscan bis er lesbar ist", ordner)
            return
        } catch (e: IOException) {
            z.fehler++
            warnBegrenzt("Ordner $ordner nicht beobachtet: ${e.message}")
            return
        }
        try {
            Files.newDirectoryStream(ordner).use { inhalt ->
                for (kind in inhalt) {
                    if (Files.isDirectory(kind, LinkOption.NOFOLLOW_LINKS)) registrieren(d, wurzel, kind, z)
                }
            }
        } catch (e: ClosedWatchServiceException) {
            throw e
        } catch (e: IOException) {
            log.debug("Ordner {} nicht gelistet: {}", ordner, e.message)
        }
    }

    /** Höchstens eine Warnung je Minute; die übrigen werden gezählt und mit der nächsten gemeldet. */
    @Synchronized
    private fun warnBegrenzt(text: String) {
        val jetzt = jetztMs()
        if (letzteWarnung != Long.MIN_VALUE && jetzt - letzteWarnung < 60_000) {
            unterdrueckt++
            return
        }
        val dazu = if (unterdrueckt > 0) " (dazu $unterdrueckt weitere seit der letzten Meldung)" else ""
        log.warn("{}{}; Beobachtung unvollständig, Ersatzscan alle {} s", text, dazu, ersatzMs / 1000)
        letzteWarnung = jetzt
        unterdrueckt = 0
    }

    private suspend fun abarbeiten() {
        var naechsteWiederholung = jetztMs() + wiederholMs
        var naechsterErsatz = jetztMs() + ersatzMs
        while (true) {
            try {
                stoerung("abarbeiten")
                val jetzt = jetztMs()
                if (jetzt >= naechsteWiederholung) {
                    naechsteWiederholung = jetzt + wiederholMs
                    wurzelnNachholen()
                }
                if (jetzt >= naechsterErsatz) {
                    naechsterErsatz = jetzt + ersatzMs
                    if (unvollstaendig) ersatzLauf()
                }
                schritt(minOf(naechsteWiederholung, naechsterErsatz))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("Fehler in der Watcher-Abarbeitung; weiter in 1 s", e)
                delay(1_000)
            }
        }
    }

    /** Eine Runde: Vollscan nach Überlauf, fällige Stapel, sonst bis zum nächsten Ereignis oder [bis] schlafen. */
    private suspend fun schritt(bis: Long) {
        val voll = synchronized(sperre) { vollscanNoetig.also { vollscanNoetig = false } }
        if (voll) {
            sicher("Vollscan") { scanner.vollscan() }
            return
        }
        val jetzt = jetztMs()
        val faellig: List<Schluessel>
        val frist: Long?
        synchronized(sperre) {
            faellig = schmutzig.filterValues { jetzt - it >= debounceMs }.keys.toList()
            faellig.forEach { schmutzig.remove(it) }
            frist = schmutzig.values.minOrNull()?.let { it + debounceMs }
        }
        if (faellig.isEmpty()) {
            // Bis zur nächsten Frist (Debounce, Wiederholung, Ersatz) schlafen oder bis ein Ereignis weckt.
            val warten = maxOf(1, minOf(frist ?: bis, bis) - jetzt)
            withTimeoutOrNull(warten) { weck.receive() }
            return
        }
        try {
            val stapel = stabile(faellig)
            if (stapel.isNotEmpty()) stapelScannen(stapel)
        } catch (e: Exception) {
            // Schlüssel nicht verlieren: sie kommen nach dem Debounce wieder dran.
            if (e !is CancellationException) faellig.forEach { markieren(it) }
            throw e
        }
    }

    /** Wurzeln ohne gültigen WatchKey neu registrieren; kommt eine zurück, folgt ein Vollscan. */
    private suspend fun wurzelnNachholen() {
        val d = dienst ?: return
        for (w in wurzeln) {
            if (wurzelBeobachtet(w) || !Files.isDirectory(w.pfad)) continue
            val z = Zaehler()
            withContext(Dispatchers.IO) { registrieren(d, w, w.pfad, z) }
            if (z.fehler > 0) unvollstaendig = true
            if (wurzelBeobachtet(w)) {
                log.info("Wurzel {} wird wieder beobachtet ({} Ordner); Vollscan folgt", w.pfad, z.registriert)
                fehlendGemeldet -= w.id
                synchronized(sperre) { vollscanNoetig = true }
            }
        }
    }

    /** Solange die Beobachtung unvollständig ist: neu registrieren versuchen, dann ein Vollscan als Ersatz. */
    private suspend fun ersatzLauf() {
        val d = dienst ?: return
        val z = withContext(Dispatchers.IO) { alleRegistrieren(d) }
        if (z.fehler == 0) log.info("Watcher beobachtet wieder alle {} Ordner", z.registriert)
        sicher("Ersatz-Vollscan (Beobachtung unvollständig)") { scanner.vollscan() }
    }

    /** Die Schlüssel aus [faellig], deren Teilbaum über [stabilMs] gleich blieb; die übrigen warten neu. */
    private suspend fun stabile(faellig: List<Schluessel>): List<Schluessel> {
        val vorher = faellig.associateWith { schnappschuss(it) }
        delay(stabilMs)
        // Das Dateisystem ausserhalb der Sperre lesen; die Sperre nur für den Abgleich.
        val nachher = faellig.associateWith { schnappschuss(it) }
        val ergebnis = mutableListOf<Schluessel>()
        synchronized(sperre) {
            val jetzt = jetztMs()
            for (s in faellig) {
                when {
                    s in schmutzig -> Unit // neues Ereignis: Frist läuft schon neu
                    nachher[s] != vorher[s] -> schmutzig[s] = jetzt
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
