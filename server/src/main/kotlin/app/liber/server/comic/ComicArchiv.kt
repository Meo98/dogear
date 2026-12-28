package app.liber.server.comic

import app.liber.server.bibliothek.Werkzeuge
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/** Archiv ist weder RAR noch ZIP oder enthält keine lesbaren Seiten. */
open class UngueltigesArchiv(meldung: String) : Exception(meldung)

/** `unrar` lief länger als erlaubt und wurde beendet. */
class ArchivZeitlimit(meldung: String) : UngueltigesArchiv(meldung)

interface ComicArchiv {
    fun eintraege(): List<String>
    fun lesen(eintrag: String): ByteArray

    /**
     * Liest [eintrag] höchstens bis [grenze] Bytes; ist er grösser, null. Die Grösse, die das
     * Archiv behauptet, zählt nicht (Schutz gegen Archivbomben).
     */
    fun lesenBegrenzt(eintrag: String, grenze: Int): ByteArray?
}

/** Wählt nach Magic Bytes (nicht nach Endung): `Rar!` oder `PK`. */
fun oeffneArchiv(pfad: Path): ComicArchiv {
    val kopf = ByteArray(4)
    val n = Files.newInputStream(pfad).use { it.readNBytes(kopf, 0, 4) }
    return when {
        n >= 4 && kopf[0] == 'R'.code.toByte() && kopf[1] == 'a'.code.toByte() &&
            kopf[2] == 'r'.code.toByte() && kopf[3] == '!'.code.toByte() -> RarArchiv(pfad)
        n >= 2 && kopf[0] == 'P'.code.toByte() && kopf[1] == 'K'.code.toByte() -> ZipArchiv(pfad)
        else -> throw UngueltigesArchiv("Weder RAR noch ZIP: $pfad")
    }
}

class ZipArchiv(private val pfad: Path) : ComicArchiv {
    override fun eintraege(): List<String> = try {
        ZipFile(pfad.toFile()).use { z -> z.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList() }
    } catch (e: java.util.zip.ZipException) {
        throw UngueltigesArchiv("ZIP nicht lesbar: ${e.message}")
    }

    override fun lesen(eintrag: String): ByteArray = try {
        ZipFile(pfad.toFile()).use { z ->
            val e = z.getEntry(eintrag) ?: throw UngueltigesArchiv("Eintrag fehlt: $eintrag")
            z.getInputStream(e).use { it.readAllBytes() }
        }
    } catch (e: java.util.zip.ZipException) {
        throw UngueltigesArchiv("ZIP nicht lesbar: ${e.message}")
    }

    override fun lesenBegrenzt(eintrag: String, grenze: Int): ByteArray? = try {
        ZipFile(pfad.toFile()).use { z ->
            val e = z.getEntry(eintrag) ?: throw UngueltigesArchiv("Eintrag fehlt: $eintrag")
            z.getInputStream(e).use { it.readNBytes(grenze + 1) }.takeIf { it.size <= grenze }
        }
    } catch (e: java.util.zip.ZipException) {
        throw UngueltigesArchiv("ZIP nicht lesbar: ${e.message}")
    }
}

/**
 * RAR über das Programm `unrar` (Pfad aus `UNRAR`, leer oder fehlend: `unrar`); ohne Shell.
 *
 * Jeder Aufruf hat ein Zeitlimit ([zeitlimitMs]); danach wird unrar samt Kindprozessen beendet
 * und [ArchivZeitlimit] geworfen. Die Namensliste ist auf [MAX_LISTE_BYTES] begrenzt. Namen mit
 * Platzhaltern (`*`, `?`, `[`) werden abgelehnt, weil unrar sie als Maske auslegen würde.
 */
class RarArchiv(
    private val pfad: Path,
    private val unrar: String = Werkzeuge.programm(System.getenv("UNRAR"), "unrar"),
    private val zeitlimitMs: Long = 30_000,
) : ComicArchiv {

    override fun eintraege(): List<String> {
        val liste = aufrufen(listOf(unrar, "lb", "--", pfad.toString()), MAX_LISTE_BYTES)
            ?: throw UngueltigesArchiv("Namensliste grösser als $MAX_LISTE_BYTES Bytes")
        return liste.toString(Charsets.UTF_8).lines().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
    }

    override fun lesen(eintrag: String): ByteArray =
        aufrufen(entpackBefehl(eintrag), MAX_ARRAY) ?: throw UngueltigesArchiv("Eintrag zu gross: $eintrag")

    override fun lesenBegrenzt(eintrag: String, grenze: Int): ByteArray? =
        aufrufen(entpackBefehl(eintrag), minOf(grenze, MAX_ARRAY))

    private fun entpackBefehl(eintrag: String): List<String> {
        if (eintrag.any { it in PLATZHALTER }) throw UngueltigesArchiv("Platzhalter im Eintragsnamen: $eintrag")
        return listOf(unrar, "p", "-inul", "--", pfad.toString(), eintrag)
    }

    /**
     * Startet [befehl] und liest Stdout bis höchstens [grenze] Bytes. Mehr → null (unrar wird
     * beendet). Zeitablauf → [ArchivZeitlimit]; Exit-Code ≠ 0 oder Startfehler → [UngueltigesArchiv].
     * Der Prozess lebt nach der Rückkehr nie weiter.
     */
    private fun aufrufen(befehl: List<String>, grenze: Int): ByteArray? {
        val pb = ProcessBuilder(befehl).redirectError(ProcessBuilder.Redirect.DISCARD)
        // Umlaute in Namen: unrar soll UTF-8 ausgeben, unabhängig vom Dienst-Locale.
        pb.environment()["LC_ALL"] = "C.UTF-8"
        val prozess = try {
            pb.start()
        } catch (e: IOException) {
            throw UngueltigesArchiv("unrar nicht startbar: ${e.message}")
        }
        val abgelaufen = AtomicBoolean(false)
        // Wächter: beendet unrar nach dem Zeitlimit; das blockierte Lesen endet dann mit EOF.
        val waechter = thread(isDaemon = true, name = "liber-unrar-waechter") {
            try {
                if (!prozess.waitFor(zeitlimitMs, TimeUnit.MILLISECONDS)) {
                    abgelaufen.set(true)
                    beenden(prozess)
                }
            } catch (e: InterruptedException) {
                // Aufruf ist fertig; nichts zu tun.
            }
        }
        try {
            prozess.outputStream.close()
            // Stdout lesen (sonst blockiert unrar bei vollem Pipe-Puffer), dann Exit-Code prüfen.
            val ausgabe = try {
                prozess.inputStream.use { it.readNBytes(grenze + 1) }
            } catch (e: IOException) {
                if (abgelaufen.get()) throw ArchivZeitlimit("unrar nach $zeitlimitMs ms beendet")
                throw UngueltigesArchiv("unrar-Ausgabe nicht lesbar: ${e.message}")
            }
            if (abgelaufen.get()) throw ArchivZeitlimit("unrar nach $zeitlimitMs ms beendet")
            if (ausgabe.size > grenze) return null
            val code = prozess.waitFor()
            if (abgelaufen.get()) throw ArchivZeitlimit("unrar nach $zeitlimitMs ms beendet")
            if (code != 0) throw UngueltigesArchiv("unrar endete mit Code $code")
            return ausgabe
        } finally {
            beenden(prozess)
            waechter.interrupt()
        }
    }

    private fun beenden(prozess: Process) {
        prozess.descendants().forEach { it.destroyForcibly() }
        prozess.destroyForcibly()
    }

    companion object {
        /** Höchstgrösse der Ausgabe von `unrar lb`. */
        const val MAX_LISTE_BYTES = 2 * 1024 * 1024

        private const val MAX_ARRAY = Int.MAX_VALUE - 16
        private val PLATZHALTER = setOf('*', '?', '[')
    }
}
