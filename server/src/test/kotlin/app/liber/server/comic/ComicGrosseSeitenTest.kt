package app.liber.server.comic

import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/** Comicseiten haben eine eigene, höhere Pixelgrenze als Cover (grosse Scans liefen schon in 0.8.0). */
class ComicGrosseSeitenTest {

    private val ordner: Path = createTempDirectory("comic-gross")

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    private fun cbz(seite: ByteArray): Path {
        val ziel = ordner.resolve("gross.cbz")
        ZipOutputStream(Files.newOutputStream(ziel)).use { z ->
            z.putNextEntry(ZipEntry("001.png")); z.write(seite); z.closeEntry()
        }
        return ziel
    }

    /** PNG, das nur aus Signatur und IHDR mit den angegebenen Abmessungen besteht. */
    private fun pngKopf(breite: Int, hoehe: Int): ByteArray {
        val ihdr = ByteBuffer.allocate(17).put("IHDR".toByteArray()).putInt(breite).putInt(hoehe)
            .put(8).put(2).put(0).put(0).put(0).array()
        val crc = CRC32().also { it.update(ihdr) }.value.toInt()
        return ByteBuffer.allocate(8 + 4 + 17 + 4)
            .put(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            .putInt(13).put(ihdr).putInt(crc).array()
    }

    @Test
    fun seiteMit50MegapixelWirdAuf2000Verkleinert() = runBlocking {
        val bild = BufferedImage(5000, 10000, BufferedImage.TYPE_BYTE_BINARY)
        val png = ByteArrayOutputStream().also { ImageIO.write(bild, "png", it) }.toByteArray()
        val dienst = ComicDienst(ordner.resolve("cache"))
        val pfad = dienst.seite("g1", cbz(png), 0, Groesse.GROSS)
        val gelesen = assertNotNull(ImageIO.read(pfad.toFile()))
        assertEquals(2000, gelesen.height)
        assertEquals(1000, gelesen.width)
    }

    @Test
    fun riesigerKopfWirdAbgelehnt() = runBlocking {
        val dienst = ComicDienst(ordner.resolve("cache"))
        assertFailsWith<UngueltigesArchiv> { dienst.seite("g2", cbz(pngKopf(65535, 65535)), 0, Groesse.GROSS) }
        Unit
    }
}
