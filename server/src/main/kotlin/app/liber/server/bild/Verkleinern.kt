package app.liber.server.bild

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/** Bild nicht lesbar, unbekanntes Format oder zu viele Pixel. */
class UngueltigesBild(meldung: String) : Exception(meldung)

/** Höchstzahl Pixel (Breite × Höhe laut Kopf) eines Bildes, das überhaupt dekodiert wird. */
internal const val MAX_PIXEL = 40_000_000L

/**
 * Neu kodiertes JPEG aus [bytes] (JPEG inkl. CMYK, PNG, WebP, GIF): Breite höchstens [maxBreite],
 * längste Seite höchstens [maxLaenge], nie hochskaliert, Alpha auf Weiss. Metadaten (EXIF, ICC,
 * Kommentare) gehen dabei verloren. Die Abmessungen werden vor dem Dekodieren aus dem Kopf gelesen;
 * mehr als [maxPixel] Pixel → [UngueltigesBild]. Grosse Bilder werden schon beim Lesen unterabgetastet.
 */
internal fun jpegVerkleinert(
    bytes: ByteArray,
    maxBreite: Int = Int.MAX_VALUE,
    maxLaenge: Int = Int.MAX_VALUE,
    qualitaet: Float = 0.85f,
    maxPixel: Long = MAX_PIXEL,
): ByteArray {
    require(maxBreite > 0 && maxLaenge > 0) { "Grenzen müssen positiv sein" }
    val bild = lesen(bytes, maxBreite, maxLaenge, maxPixel)
    val faktor = minOf(1.0, maxBreite.toDouble() / bild.width, maxLaenge.toDouble() / maxOf(bild.width, bild.height))
    val b = minOf(maxBreite, maxOf(1, Math.round(bild.width * faktor).toInt()))
    val h = maxOf(1, Math.round(bild.height * faktor).toInt())
    // JPEG kennt kein Alpha: auf Weiss in RGB zeichnen.
    val ziel = BufferedImage(b, h, BufferedImage.TYPE_INT_RGB)
    val g = ziel.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.color = Color.WHITE
        g.fillRect(0, 0, b, h)
        g.drawImage(bild, 0, 0, b, h, null)
    } finally {
        g.dispose()
    }
    val schreiber = ImageIO.getImageWritersByFormatName("jpeg").next()
    val aus = ByteArrayOutputStream()
    try {
        ImageIO.createImageOutputStream(aus).use { os ->
            schreiber.output = os
            val p = schreiber.defaultWriteParam
            p.compressionMode = ImageWriteParam.MODE_EXPLICIT
            p.compressionQuality = qualitaet
            schreiber.write(null, IIOImage(ziel, null, null), p)
        }
    } finally {
        schreiber.dispose()
    }
    return aus.toByteArray()
}

private fun lesen(bytes: ByteArray, maxBreite: Int, maxLaenge: Int, maxPixel: Long): BufferedImage =
    ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { eingang ->
        val leser = ImageIO.getImageReaders(eingang).asSequence().firstOrNull()
            ?: throw UngueltigesBild("Bildformat nicht lesbar")
        try {
            leser.input = eingang
            val breite = leser.getWidth(0)
            val hoehe = leser.getHeight(0)
            if (breite <= 0 || hoehe <= 0) throw UngueltigesBild("Ungültige Abmessungen ${breite}×$hoehe")
            if (breite.toLong() * hoehe > maxPixel) throw UngueltigesBild("Bild zu gross: ${breite}×$hoehe")
            val param = leser.defaultReadParam
            val teiler = maxOf(1, breite / maxBreite, maxOf(breite, hoehe) / maxLaenge)
            if (teiler > 1) param.setSourceSubsampling(teiler, teiler, 0, 0)
            leser.read(0, param) ?: throw UngueltigesBild("Bild leer")
        } catch (e: UngueltigesBild) {
            throw e
        } catch (e: java.io.IOException) {
            throw UngueltigesBild("Bild nicht lesbar: ${e.message}")
        } catch (e: RuntimeException) {
            // Kaputte Dateien lassen manche Decoder mit Laufzeitfehlern abbrechen.
            throw UngueltigesBild("Bild nicht lesbar: ${e.message}")
        } finally {
            leser.dispose()
        }
    }
