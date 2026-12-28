package app.liber.server.comic

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/** Archiv ist weder RAR noch ZIP oder enthält keine lesbaren Seiten. */
class UngueltigesArchiv(meldung: String) : Exception(meldung)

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

/** RAR über das Programm `unrar` (Pfad aus `UNRAR`, Vorgabe `unrar`); ohne Shell. */
class RarArchiv(
    private val pfad: Path,
    private val unrar: String = System.getenv("UNRAR") ?: "unrar",
) : ComicArchiv {

    override fun eintraege(): List<String> =
        aufrufen(listOf(unrar, "lb", "--", pfad.toString())).toString(Charsets.UTF_8)
            .lines().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }

    override fun lesen(eintrag: String): ByteArray =
        aufrufen(listOf(unrar, "p", "-inul", "--", pfad.toString(), eintrag))

    override fun lesenBegrenzt(eintrag: String, grenze: Int): ByteArray? {
        val prozess = starten(listOf(unrar, "p", "-inul", "--", pfad.toString(), eintrag))
        val ausgabe = prozess.inputStream.use { it.readNBytes(grenze + 1) }
        if (ausgabe.size > grenze) {
            // Zu gross: unrar nicht fertig entpacken lassen.
            prozess.destroyForcibly()
            prozess.waitFor()
            return null
        }
        val code = prozess.waitFor()
        if (code != 0) throw UngueltigesArchiv("unrar endete mit Code $code")
        return ausgabe
    }

    private fun aufrufen(befehl: List<String>): ByteArray {
        val prozess = starten(befehl)
        // Stdout vollständig lesen (sonst blockiert unrar bei vollem Pipe-Puffer), dann Exit-Code prüfen.
        val ausgabe = prozess.inputStream.readAllBytes()
        val code = prozess.waitFor()
        if (code != 0) throw UngueltigesArchiv("unrar endete mit Code $code")
        return ausgabe
    }

    private fun starten(befehl: List<String>): Process {
        val pb = ProcessBuilder(befehl).redirectError(ProcessBuilder.Redirect.DISCARD)
        // Umlaute in Namen: unrar soll UTF-8 ausgeben, unabhängig vom Dienst-Locale.
        pb.environment()["LC_ALL"] = "C.UTF-8"
        val prozess = pb.start()
        prozess.outputStream.close()
        return prozess
    }
}
