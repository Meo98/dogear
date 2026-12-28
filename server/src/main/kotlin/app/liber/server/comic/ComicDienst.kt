package app.liber.server.comic

import app.liber.shared.ComicInhalt
import app.liber.shared.ComicSeite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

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

    /** Längste Seite höchstens [maximal] px, JPEG 0.85; grosse Bilder werden schon beim Lesen unterabgetastet. */
    private fun verkleinern(bytes: ByteArray, maximal: Int): ByteArray {
        val bild = ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { eingang ->
            val leser = ImageIO.getImageReaders(eingang).asSequence().firstOrNull()
                ?: throw UngueltigesArchiv("Bildformat nicht lesbar")
            try {
                leser.input = eingang
                val laenge = maxOf(leser.getWidth(0), leser.getHeight(0))
                val param = leser.defaultReadParam
                val teiler = maxOf(1, laenge / maximal)
                if (teiler > 1) param.setSourceSubsampling(teiler, teiler, 0, 0)
                leser.read(0, param)
            } catch (e: java.io.IOException) {
                throw UngueltigesArchiv("Bild nicht lesbar: ${e.message}")
            } finally {
                leser.dispose()
            }
        }
        val lang = maxOf(bild.width, bild.height)
        val faktor = if (lang > maximal) maximal.toDouble() / lang else 1.0
        val b = maxOf(1, Math.round(bild.width * faktor).toInt())
        val h = maxOf(1, Math.round(bild.height * faktor).toInt())
        // JPEG kennt kein Alpha: auf Weiss in RGB zeichnen.
        val ziel = BufferedImage(b, h, BufferedImage.TYPE_INT_RGB)
        val g = ziel.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.color = java.awt.Color.WHITE
            g.fillRect(0, 0, b, h)
            g.drawImage(bild, 0, 0, b, h, null)
        } finally {
            g.dispose()
        }
        val schreiber = ImageIO.getImageWritersByFormatName("jpeg").next()
        val aus = java.io.ByteArrayOutputStream()
        try {
            ImageIO.createImageOutputStream(aus).use { os ->
                schreiber.output = os
                val p = schreiber.defaultWriteParam
                p.compressionMode = ImageWriteParam.MODE_EXPLICIT
                p.compressionQuality = 0.85f
                schreiber.write(null, IIOImage(ziel, null, null), p)
            }
        } finally {
            schreiber.dispose()
        }
        return aus.toByteArray()
    }

    companion object {
        const val MAX_SEITEN_BYTES = 100 * 1024 * 1024
    }
}
