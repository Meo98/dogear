package app.liber.server.bibliothek

import app.liber.server.bild.UngueltigesBild
import app.liber.server.bild.jpegVerkleinert
import java.awt.image.BufferedImage
import java.awt.image.DataBuffer
import com.twelvemonkeys.imageio.color.ColorSpaces
import java.awt.Transparency
import java.awt.image.ComponentColorModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoverAblageTest {

    private val wurzel: Path = createTempDirectory("cover-ablage")
    private val state = wurzel.resolve("state")
    private val cache = wurzel.resolve("cache")
    private val ablage = CoverAblage(state, cache)

    @AfterTest
    fun aufraeumen() {
        wurzel.toFile().deleteRecursively()
    }

    private fun bild(breite: Int, hoehe: Int, format: String, typ: Int = BufferedImage.TYPE_INT_RGB): ByteArray {
        val b = BufferedImage(breite, hoehe, typ)
        val g = b.createGraphics()
        g.color = java.awt.Color(200, 40, 40)
        g.fillRect(0, 0, breite / 2, hoehe)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(b, format, it) }.toByteArray()
    }

    private fun lies(pfad: Path): BufferedImage = assertNotNull(ImageIO.read(pfad.toFile()))

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun speichertOriginalUndVorschau400() {
        val png = bild(1200, 1800, "png")
        val info = assertNotNull(ablage.speichern("b1", png))
        assertEquals("extrahiert.png", info.datei)
        assertEquals(sha256(png), info.hash)
        val original = state.resolve("cover/b1/extrahiert.png")
        assertContentEquals(png, Files.readAllBytes(original))

        val vorschau = ablage.vorschau("b1", info)
        assertEquals(cache.resolve("cover/b1/${info.hash.take(16)}-400.jpg"), vorschau)
        val kopf = Files.readAllBytes(vorschau).copyOf(3)
        assertContentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), kopf)
        val gelesen = lies(vorschau)
        assertEquals(400, gelesen.width)
        assertEquals(600, gelesen.height)
        // Keine Temp-Dateien liegen herum.
        assertEquals(listOf(vorschau.name), vorschau.parent.listDirectoryEntries().map { it.name })
        assertEquals(listOf("extrahiert.png"), original.parent.listDirectoryEntries().map { it.name })
    }

    @Test
    fun kleinesBildWirdNichtHochskaliert() {
        val info = assertNotNull(ablage.speichern("klein", bild(120, 80, "png", BufferedImage.TYPE_INT_ARGB)))
        val gelesen = lies(ablage.vorschau("klein", info))
        assertEquals(120, gelesen.width)
        assertEquals(80, gelesen.height)
        // Transparenz wird auf Weiss gelegt (rechte Hälfte war leer/transparent).
        assertEquals(0xFFFFFF, gelesen.getRGB(110, 40) and 0xFFFFFF)
    }

    @Test
    fun vorschauAusCacheOhneNeuesSchreiben() {
        val info = assertNotNull(ablage.speichern("c1", bild(800, 800, "jpg")))
        val erste = ablage.vorschau("c1", info)
        val alt = java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L)
        Files.setLastModifiedTime(erste, alt)
        val zweite = ablage.vorschau("c1", info)
        assertEquals(erste, zweite)
        assertEquals(alt, Files.getLastModifiedTime(zweite))
    }

    @Test
    fun neuesOriginalNeuerHash() {
        val erst = assertNotNull(ablage.speichern("n1", bild(500, 500, "png")))
        val alteVorschau = ablage.vorschau("n1", erst)
        val zweit = assertNotNull(ablage.speichern("n1", bild(640, 480, "jpg")))
        assertNotEquals(erst.hash, zweit.hash)
        assertEquals("extrahiert.jpg", zweit.datei)
        // Die PNG-Datei derselben Quelle ist weg, die alte Vorschau auch.
        assertEquals(listOf("extrahiert.jpg"), state.resolve("cover/n1").listDirectoryEntries().map { it.name })
        assertFalse(alteVorschau.exists())
        val neue = ablage.vorschau("n1", zweit)
        assertNotEquals(alteVorschau, neue)
        assertEquals(400, lies(neue).width)
    }

    @Test
    fun gifUndWebpWerdenAngenommen() {
        val gif = assertNotNull(ablage.speichern("g1", bild(300, 200, "gif")))
        assertEquals("extrahiert.gif", gif.datei)
        assertEquals(300, lies(ablage.vorschau("g1", gif)).width)
        val webpKopf = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)
        assertEquals("extrahiert.webp", ablage.speichern("w1", webpKopf)?.datei)
    }

    @Test
    fun svgUndUnbekanntAbgelehnt() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()
        assertNull(ablage.speichern("s1", svg))
        assertNull(ablage.speichern("s1", "Hallo Welt, kein Bild".toByteArray()))
        assertNull(ablage.speichern("s1", ByteArray(0)))
        assertFalse(state.resolve("cover/s1").exists())
    }

    @Test
    fun zuGrossAbgelehnt() {
        val gross = ByteArray(10 * 1024 * 1024 + 1).also {
            it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte()
        }
        assertNull(ablage.speichern("z1", gross))
        assertFalse(state.resolve("cover/z1").exists())
        // Genau 10 MiB geht noch.
        assertNotNull(ablage.speichern("z1", gross.copyOf(10 * 1024 * 1024)))
    }

    @Test
    fun cmykJpegLesbar() {
        // Echtes CMYK-JPEG (4 Komponenten, Adobe-Marker) über TwelveMonkeys schreiben.
        val farbraum = ColorSpaces.getColorSpace(ColorSpaces.CS_GENERIC_CMYK)
        val modell = ComponentColorModel(farbraum, false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE)
        val raster = modell.createCompatibleWritableRaster(640, 480)
        for (y in 0 until 480) for (x in 0 until 640) raster.setPixel(x, y, intArrayOf(0, 200, 200, 0))
        val quelle = BufferedImage(modell, raster, false, null)
        val schreiber = ImageIO.getImageWritersByFormatName("jpeg").asSequence()
            .first { it.javaClass.name.startsWith("com.twelvemonkeys") }
        val cmyk = ByteArrayOutputStream().also { aus ->
            ImageIO.createImageOutputStream(aus).use { os ->
                schreiber.output = os
                schreiber.write(null, IIOImage(quelle, null, null), schreiber.defaultWriteParam)
            }
            schreiber.dispose()
        }.toByteArray()
        val info = assertNotNull(ablage.speichern("k1", cmyk))
        assertEquals("extrahiert.jpg", info.datei)
        val gelesen = lies(ablage.vorschau("k1", info))
        assertEquals(400, gelesen.width)
        assertEquals(300, gelesen.height)
        // C 0, M 200, Y 200, K 0 ist ein Rot; ein Leser ohne CMYK-Umrechnung liefert andere Farben.
        val farbe = java.awt.Color(gelesen.getRGB(200, 150))
        assertTrue(farbe.red > 200 && farbe.green < 120 && farbe.blue < 120, "Farbe $farbe")
    }

    @Test
    fun pfadAngriffMitIdAbgelehnt() {
        val png = bild(10, 10, "png")
        for (id in listOf("../x", "a/b", "", "x\u0000", "..", "a.b")) {
            assertFailsWith<IllegalArgumentException>(id) { ablage.speichern(id, png) }
            assertFailsWith<IllegalArgumentException>(id) { ablage.vorschau(id, CoverInfo("extrahiert.png", "0".repeat(64))) }
            assertFailsWith<IllegalArgumentException>(id) { ablage.entfernen(id) }
        }
        assertFalse(wurzel.resolve("x").exists())
        // Auch ein manipulierter Dateiname in CoverInfo führt aus keinem Ordner heraus.
        assertFailsWith<IllegalArgumentException> { ablage.vorschau("b", CoverInfo("../../etc/passwd", "0".repeat(64))) }
        assertFailsWith<IllegalArgumentException> { ablage.vorschau("b", CoverInfo("extrahiert.png", "../zz")) }
    }

    @Test
    fun entfernenLoeschtOriginalUndVorschau() {
        val info = assertNotNull(ablage.speichern("e1", bild(100, 100, "png")))
        ablage.vorschau("e1", info)
        ablage.entfernen("e1")
        assertFalse(state.resolve("cover/e1").exists())
        assertFalse(cache.resolve("cover/e1").exists())
        ablage.entfernen("e1") // zweimal schadet nicht
    }

    @Test
    fun riesigeAbmessungenVorDemDekodierenAbgelehnt() {
        // 10000×5000 = 50 MP: PNG mit nur einer Farbe ist klein, entpackt wäre es 200 MB.
        val png = bild(10000, 5000, "png", BufferedImage.TYPE_BYTE_BINARY)
        assertTrue(png.size < 10 * 1024 * 1024)
        assertFailsWith<UngueltigesBild> { jpegVerkleinert(png, maxBreite = 400) }
        val info = assertNotNull(ablage.speichern("r1", png))
        assertFailsWith<UngueltigesBild> { ablage.vorschau("r1", info) }
        assertFalse(cache.resolve("cover/r1/${info.hash.take(16)}-400.jpg").exists())
    }

    @Test
    fun kaputtesBildIstUngueltig() {
        assertFailsWith<UngueltigesBild> { jpegVerkleinert(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)) }
        assertFailsWith<UngueltigesBild> { jpegVerkleinert("kein bild".toByteArray()) }
    }

    @Test
    fun beideGrenzenGelten() {
        val jpeg = jpegVerkleinert(bild(1000, 3000, "png"), maxBreite = 400, maxLaenge = 600)
        val b = assertNotNull(ImageIO.read(ByteArrayInputStream(jpeg)))
        assertEquals(200, b.width)
        assertEquals(600, b.height)
    }

    @Test
    fun fehlendesOriginalIstUngueltigesBild() {
        val info = assertNotNull(ablage.speichern("f1", bild(100, 100, "png")))
        Files.delete(state.resolve("cover/f1/${info.datei}"))
        assertFailsWith<UngueltigesBild> { ablage.vorschau("f1", info) }
    }

    @Test
    fun speichernLaesstFremdeTempDateienImCacheStehen() {
        val info = assertNotNull(ablage.speichern("t1", bild(100, 100, "png")))
        val vorschau = ablage.vorschau("t1", info)
        // Eine gerade laufende Vorschau schreibt in eine versteckte Temp-Datei; die darf nicht verschwinden.
        val temp = Files.createFile(vorschau.parent.resolve(".cover123.tmp"))
        val fremd = Files.createFile(vorschau.parent.resolve("notiz.txt"))
        assertNotNull(ablage.speichern("t1", bild(200, 100, "png")))
        assertTrue(temp.exists())
        assertTrue(fremd.exists())
        assertFalse(vorschau.exists())
    }

    @Test
    fun coverGrenzeBleibt40Megapixel() {
        // 7000×6000 = 42 MP: als Comicseite erlaubt, als Cover nicht.
        val png = bild(7000, 6000, "png", BufferedImage.TYPE_BYTE_BINARY)
        val info = assertNotNull(ablage.speichern("m1", png))
        assertFailsWith<UngueltigesBild> { ablage.vorschau("m1", info) }
    }
}
