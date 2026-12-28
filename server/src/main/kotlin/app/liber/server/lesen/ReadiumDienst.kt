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
 * Gestartet wird beim ersten [basis]-Aufruf und nach einem Absturz. Nach einem Fehlstart (Programm fehlt,
 * keine Antwort innert 10 s) gibt es frühestens nach 30 s einen neuen Versuch.
 */
class ReadiumDienst(
    private val programm: String,
    private val medienDir: Path,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    @Volatile private var prozess: Process? = null
    private var port = 0
    private var letzterFehlstart: Long? = null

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
            log.warn("Readium beendet (Code {}), starte neu", laufend.exitValue())
            prozess = null
        }
        letzterFehlstart?.let { if (uhr() - it < WARTEN_NACH_FEHLSTART_MS) return null }
        val ok = withContext(Dispatchers.IO) { starten() }
        if (ok) {
            letzterFehlstart = null
            "http://127.0.0.1:$port/webpub"
        } else {
            letzterFehlstart = uhr()
            null
        }
    }

    /** Beendet den Kindprozess (Shutdown-Hook); danach startet [basis] nicht mehr. */
    fun stoppen() {
        gestoppt = true
        prozess?.let { beenden(it) }
        prozess = null
    }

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
        val p = try {
            ProcessBuilder(befehl).redirectErrorStream(true).start()
        } catch (e: IOException) {
            log.warn("Readium nicht startbar ({}): {}", programm, e.message)
            return false
        }
        ausgabeLesen(p)
        val bis = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STARTZEIT_MS)
        while (System.nanoTime() < bis) {
            if (!p.isAlive) {
                log.warn("Readium beim Start beendet (Code {})", p.exitValue())
                return false
            }
            if (antwortet(frei)) {
                // stoppen() kam während des Starts: nicht als laufend übernehmen.
                if (gestoppt) {
                    beenden(p)
                    return false
                }
                port = frei
                prozess = p
                log.info("Readium läuft auf 127.0.0.1:{} (PID {})", frei, p.pid())
                return true
            }
            Thread.sleep(100)
        }
        log.warn("Readium antwortet nicht innert {} ms, wird beendet", STARTZEIT_MS)
        beenden(p)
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
        const val ZEILE_MAX = 300
    }
}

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
