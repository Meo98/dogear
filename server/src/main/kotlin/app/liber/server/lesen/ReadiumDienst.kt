package app.liber.server.lesen

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * `readium serve` als lokaler Kindprozess: liefert EPUB/PDF aus `medienDir` als Readium-Web-Publikation
 * (RWPM-Manifest, Ressourcen, Positionen). Er lauscht nur auf 127.0.0.1 und sieht nur `medienDir`;
 * nach aussen geht er nie direkt, sondern über den Pub-Proxy des Servers.
 *
 * Gestartet wird beim ersten [basis]-Aufruf und nach einem Absturz. Nach einem Fehlstart (Programm oder
 * Ordner fehlt, keine Antwort innert 10 s) gibt es frühestens nach 30 s einen neuen Versuch. Stürzt der
 * Prozess innert 30 s nach dem Start ab, wartet der Neustart 5 s, damit nicht jede Anfrage einen Start
 * bezahlt; nach längerem Lauf wird sofort neu gestartet.
 */
class ReadiumDienst(
    private val programm: String,
    private val medienDir: Path,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    @Volatile private var prozess: Process? = null
    private var port = 0
    /** Zeitpunkt des letzten erfolgreichen Starts (nach [uhr]). */
    private var gestartetUm = 0L

    /** Vorher kein Startversuch (nach [uhr]); null = sofort. */
    private var naechsterVersuchAb: Long? = null

    @Volatile private var gestoppt = false

    /** Anzahl Startversuche (für Tests). */
    @Volatile internal var startVersuche = 0
        private set

    /** PID des laufenden Kindprozesses (für Tests). */
    internal fun pid(): Long? = prozess?.takeIf { it.isAlive }?.pid()

    /** `http://127.0.0.1:<port>/webpub`, oder null, wenn der Dienst nicht läuft und gerade nicht startbar ist. */
    suspend fun basis(): String? = mutex.withLock {
        if (gestoppt) return null
        val laufend = prozess
        if (laufend != null) {
            if (laufend.isAlive) return "http://127.0.0.1:$port/webpub"
            prozess = null
            if (uhr() - gestartetUm < FRUEHER_ABSTURZ_MS) {
                log.warn("Readium kurz nach dem Start beendet (Code {}), Neustart in 5 s", laufend.exitValue())
                naechsterVersuchAb = uhr() + WARTEN_NACH_ABSTURZ_MS
            } else {
                log.warn("Readium beendet (Code {}), starte neu", laufend.exitValue())
            }
        }
        naechsterVersuchAb?.let { if (uhr() < it) return null }
        val ok = withContext(Dispatchers.IO) { startenOderFalse() }
        if (ok) {
            gestartetUm = uhr()
            naechsterVersuchAb = null
            "http://127.0.0.1:$port/webpub"
        } else {
            naechsterVersuchAb = uhr() + WARTEN_NACH_FEHLSTART_MS
            null
        }
    }

    /** Beendet den Kindprozess (Shutdown-Hook); danach startet [basis] nicht mehr. */
    fun stoppen() {
        gestoppt = true
        prozess?.let { beenden(it) }
        prozess = null
    }

    /**
     * Kennung des Programms für ETags ([PubProxy]): erste Zeile von `<programm> --version`; scheitert das, der
     * echte Pfad des Programms (unter Nix mit Store-Hash, ändert sich also mit jedem Update). Einmal ermittelt,
     * blockierend (höchstens [VERSION_ZEIT_MS]).
     */
    fun fassung(): String = fassungWert

    private val fassungWert: String by lazy { versionLesen() ?: echterPfad() }

    private fun versionLesen(): String? = try {
        val p = ProcessBuilder(programm, "--version").redirectErrorStream(true).start()
        p.outputStream.close()
        if (!p.waitFor(VERSION_ZEIT_MS, TimeUnit.MILLISECONDS)) {
            beenden(p)
            null
        } else if (p.exitValue() != 0) {
            null
        } else {
            p.inputStream.bufferedReader().use { it.readLine() }?.trim()?.take(ZEILE_MAX)?.takeIf { it.isNotEmpty() }
        }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (e: IOException) {
        null
    }

    private fun echterPfad(): String = runCatching { Path.of(programm).toRealPath().toString() }.getOrDefault(programm)

    /** [starten], aber jeder Fehler ist ein Fehlstart (false) statt einer Ausnahme. Blockierend. */
    internal fun startenOderFalse(): Boolean = try {
        starten()
    } catch (e: InterruptedException) {
        // Unterbrochen (z. B. beim Herunterfahren): Fehlstart, aber das Interrupt-Flag bleibt für den Aufrufer.
        Thread.currentThread().interrupt()
        log.warn("Readium-Start unterbrochen")
        false
    } catch (e: Exception) {
        // z. B. MEDIEN_DIR fehlt oder kein freier Port: Fehlstart, nicht nach aussen werfen.
        log.warn("Readium nicht startbar: {}", e.toString())
        false
    }

    /** Startet den Prozess und wartet, bis er antwortet; wirft z. B. bei fehlendem Programm oder Ordner. */
    private fun starten(): Boolean {
        startVersuche++
        val frei = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val befehl = listOf(
            programm, "serve",
            "--file-directory", medienDir.toRealPath().toString(),
            "--address", "127.0.0.1",
            "--port", frei.toString(),
            "--cors-allowed-origin", "https://liber.invalid",
        )
        val p = ProcessBuilder(befehl).redirectErrorStream(true).start()
        try {
            ausgabeLesen(p)
            if (aufAntwortWarten(p, frei)) return true
        } catch (e: Exception) {
            // Kein halb gestarteter Prozess bleibt zurück.
            beenden(p)
            throw e
        }
        beenden(p)
        return false
    }

    /** true = läuft und ist übernommen; false = Fehlstart (der Aufrufer beendet [p]). */
    private fun aufAntwortWarten(p: Process, frei: Int): Boolean {
        val bis = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STARTZEIT_MS)
        while (System.nanoTime() < bis) {
            if (!p.isAlive) {
                log.warn("Readium beim Start beendet (Code {})", p.exitValue())
                return false
            }
            if (antwortet(frei)) {
                // stoppen() kam während des Starts: nicht als laufend übernehmen.
                if (gestoppt) return false
                port = frei
                prozess = p
                log.info("Readium läuft auf 127.0.0.1:{} (PID {})", frei, p.pid())
                return true
            }
            Thread.sleep(100)
        }
        log.warn("Readium antwortet nicht innert {} ms, wird beendet", STARTZEIT_MS)
        return false
    }

    /** Jede HTTP-Antwort auf `GET /` zählt als bereit. */
    private fun antwortet(port: Int): Boolean = try {
        val v = URI("http://127.0.0.1:$port/").toURL().openConnection() as HttpURLConnection
        v.connectTimeout = 500
        v.readTimeout = 1000
        try {
            v.responseCode > 0
        } finally {
            v.disconnect()
        }
    } catch (e: IOException) {
        false
    }

    /** Ausgabe des Kindprozesses Zeile für Zeile ins Log, gekürzt. */
    private fun ausgabeLesen(p: Process) {
        thread(isDaemon = true, name = "readium-ausgabe-${p.pid()}") {
            try {
                p.inputStream.bufferedReader().useLines { zeilen ->
                    zeilen.forEach { ausgabeLog.info(it.take(ZEILE_MAX)) }
                }
            } catch (e: IOException) {
                // Strom geschlossen, Prozess weg.
            }
        }
    }

    private fun beenden(p: Process) {
        p.descendants().forEach { it.destroy() }
        p.destroy()
        if (!p.waitFor(5, TimeUnit.SECONDS)) {
            p.descendants().forEach { it.destroyForcibly() }
            p.destroyForcibly()
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(ReadiumDienst::class.java)
        val ausgabeLog = LoggerFactory.getLogger("app.liber.server.lesen.Readium")
        const val STARTZEIT_MS = 10_000L
        const val WARTEN_NACH_FEHLSTART_MS = 30_000L
        const val FRUEHER_ABSTURZ_MS = 30_000L
        const val WARTEN_NACH_ABSTURZ_MS = 5_000L
        const val ZEILE_MAX = 300
        const val VERSION_ZEIT_MS = 5_000L
    }
}

/** Pfad ausserhalb von `medienDir` (nach Auflösen von `..` und Symlinks). */
class PfadVerboten : Exception("Pfad ausserhalb von medienDir")

/**
 * Pfadsegment einer Datei für `readium serve`: base64url ohne Padding (UTF-8) des Pfads relativ zu
 * `medienDir` (beide real aufgelöst). Wirft [PfadVerboten], wenn die Datei nicht unter `medienDir` liegt.
 */
fun pubPfad(medienDir: Path, datei: Path): String {
    val wurzel = medienDir.toRealPath()
    val real = datei.toRealPath()
    if (!real.startsWith(wurzel) || real == wurzel) throw PfadVerboten()
    val relativ = wurzel.relativize(real).joinToString("/")
    return Base64.getUrlEncoder().withoutPadding().encodeToString(relativ.toByteArray(Charsets.UTF_8))
}
