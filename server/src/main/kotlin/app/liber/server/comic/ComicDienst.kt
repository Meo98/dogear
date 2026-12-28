package app.liber.server.comic

import app.liber.server.bild.UngueltigesBild
import app.liber.server.bild.jpegVerkleinert
import app.liber.shared.ComicInhalt
import app.liber.shared.ComicSeite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

enum class Groesse(val langeSeite: Int) { GROSS(2000), KLEIN(400) }

/** Seitenindex ausserhalb der Seitenliste. */
class SeiteNichtGefunden(index: Int) : Exception("Seite $index gibt es nicht")

/**
 * [maxSeitenBytes]: grössere Seiten werden nicht entpackt (Schutz gegen Archivbomben); die
 * Vorgabe 100 MiB liegt weit über echten Comicseiten.
 */
class ComicDienst(private val cacheDir: Path, private val maxSeitenBytes: Int = MAX_SEITEN_BYTES) {

    private class Seitenliste(val pfad: Path, val geaendert: Long, val groesse: Long, val eintraege: List<String>)

    private val listen = ConcurrentHashMap<String, Seitenliste>()
    private val sperren = ConcurrentHashMap<String, Mutex>()

    suspend fun inhalt(buchId: String, pfad: Path): ComicInhalt =
        ComicInhalt(buchId, seitenliste(buchId, pfad).eintraege.mapIndexed { i, e ->
            ComicSeite(i, e.replace('\\', '/').substringAfterLast('/'))
        })

    /** Pfad der fertigen Seitendatei im Cache; erzeugt sie bei Bedarf (einmal, auch bei parallelen Abrufen). */
    suspend fun seite(buchId: String, pfad: Path, index: Int, groesse: Groesse): Path {
        val eintraege = seitenliste(buchId, pfad).eintraege
        if (index !in eintraege.indices) throw SeiteNichtGefunden(index)
        val ordner = cacheDir.resolve("comics").resolve(buchId)
        val ziel = ordner.resolve("$index-${groesse.name.lowercase()}.jpg")
        sperren.computeIfAbsent(ziel.toString()) { Mutex() }.withLock {
            if (Files.exists(ziel)) return ziel
            withContext(Dispatchers.IO) {
                val bytes = oeffneArchiv(pfad).lesenBegrenzt(eintraege[index], maxSeitenBytes)
                    ?: throw UngueltigesArchiv("Seite $index grösser als $maxSeitenBytes Bytes")
                val jpeg = verkleinern(bytes, groesse.langeSeite)
                Files.createDirectories(ordner)
                val temp = Files.createTempFile(ordner, "seite", ".tmp")
                try {
                    Files.write(temp, jpeg)
                    Files.move(temp, ziel, StandardCopyOption.ATOMIC_MOVE)
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
        }
        return ziel
    }

    private suspend fun seitenliste(buchId: String, pfad: Path): Seitenliste = withContext(Dispatchers.IO) {
        val geaendert = Files.getLastModifiedTime(pfad).toMillis()
        val groesse = Files.size(pfad)
        listen[buchId]?.takeIf { it.pfad == pfad && it.geaendert == geaendert && it.groesse == groesse }
            ?: run {
                val namen = seitenSortieren(oeffneArchiv(pfad).eintraege())
                if (namen.isEmpty()) throw UngueltigesArchiv("Keine Bilder im Archiv")
                Seitenliste(pfad, geaendert, groesse, namen).also { listen[buchId] = it }
            }
    }

    /**
     * Längste Seite höchstens [maximal] px, JPEG 0.85 ([jpegVerkleinert]). Seiten dürfen mehr Pixel haben
     * als Cover ([MAX_SEITEN_PIXEL], z. B. 600-dpi-Scans); gelesen wird unterabgetastet.
     */
    private fun verkleinern(bytes: ByteArray, maximal: Int): ByteArray = try {
        jpegVerkleinert(bytes, maxLaenge = maximal, maxPixel = MAX_SEITEN_PIXEL)
    } catch (e: UngueltigesBild) {
        throw UngueltigesArchiv(e.message ?: "Bild nicht lesbar")
    }

    companion object {
        const val MAX_SEITEN_BYTES = 100 * 1024 * 1024

        /** Höchstzahl Pixel einer Comicseite laut Kopf; 600-dpi-Tabloid-Scans haben rund 70 MP. */
        const val MAX_SEITEN_PIXEL = 250_000_000L
    }
}
