package app.liber.server.comic

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.liber
import app.liber.shared.LiberJson
import app.liber.shared.ComicInhalt
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class ComicTest {

    private fun pngBytes(b: Int, h: Int): ByteArray {
        val bild = BufferedImage(b, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until b) bild.setRGB(x, y, ((x * 255 / b) shl 16) or ((y * 255 / h) shl 8))
        return ByteArrayOutputStream().also { ImageIO.write(bild, "png", it) }.toByteArray()
    }

    private fun zip(ziel: Path, eintraege: List<Pair<String, ByteArray>>) {
        ZipOutputStream(Files.newOutputStream(ziel)).use { z ->
            for ((name, inhalt) in eintraege) {
                z.putNextEntry(ZipEntry(name)); z.write(inhalt); z.closeEntry()
            }
        }
    }

    private fun cbz(ordner: Path, name: String = "test.cbz"): Path {
        val png = pngBytes(3000, 4000)
        return ordner.resolve(name).also {
            zip(it, listOf("s_3.png" to png, "s_1.png" to png, "s_2.png" to png, "info.txt" to "x".toByteArray()))
        }
    }

    private fun tmp(): Path = Files.createTempDirectory("comictest")

    @Test
    fun natuerlicheReihenfolge() {
        assertEquals(listOf("s_1.jpg", "s_2.jpg", "s_10.jpg"), seitenSortieren(listOf("s_10.jpg", "s_2.jpg", "s_1.jpg")))
        assertEquals(listOf("a.jpg", "B.jpg", "c.PNG"), seitenSortieren(listOf("c.PNG", "B.jpg", "a.jpg")))
    }

    @Test
    fun macosxUndXmlFallenWeg() {
        val namen = listOf("__MACOSX/x/._1.jpg", "ComicInfo.xml", ".versteckt.jpg", "ordner/.2.png", "ordner/1.jpg", "Thumbs.db")
        assertEquals(listOf("ordner/1.jpg"), seitenSortieren(namen))
    }

    @Test
    fun cbzSeitenGeneriert() = runBlocking<Unit> {
        val dir = tmp()
        val pfad = cbz(dir)
        val dienst = ComicDienst(dir.resolve("cache"))
        val inhalt = dienst.inhalt("b1", pfad)
        assertEquals(3, inhalt.seiten.size)
        assertEquals(listOf("s_1.png", "s_2.png", "s_3.png"), inhalt.seiten.map { it.name })
        val gross = ImageIO.read(dienst.seite("b1", pfad, 0, Groesse.GROSS).toFile())
        assertEquals(1500, gross.width)
        assertEquals(2000, gross.height)
        val klein = ImageIO.read(dienst.seite("b1", pfad, 0, Groesse.KLEIN).toFile())
        assertEquals(300, klein.width)
        assertEquals(400, klein.height)
        assertFailsWith<SeiteNichtGefunden> { dienst.seite("b1", pfad, 3, Groesse.GROSS) }
    }

    @Test
    fun webpSeiteWirdAlsJpegGeliefert() = runBlocking<Unit> {
        val dir = tmp()
        val webp = checkNotNull(javaClass.getResource("/comic/seite.webp")).readBytes()
        val pfad = dir.resolve("webp.cbz")
        zip(pfad, listOf("1.webp" to webp))
        val dienst = ComicDienst(dir.resolve("cache"))
        assertEquals(1, dienst.inhalt("w", pfad).seiten.size)
        val bild = ImageIO.read(dienst.seite("w", pfad, 0, Groesse.GROSS).toFile())
        assertEquals(64, bild.width)
        assertEquals(48, bild.height)
    }

    @Test
    fun umlautPfadFunktioniert() = runBlocking<Unit> {
        val dir = tmp()
        val pfad = cbz(dir, "Die Träumenden Bücher 01.cbz")
        val dienst = ComicDienst(dir.resolve("cache"))
        assertEquals(3, dienst.inhalt("b2", pfad).seiten.size)
        assertNotNull(ImageIO.read(dienst.seite("b2", pfad, 2, Groesse.KLEIN).toFile()))
    }

    @Test
    fun parallelerAbrufLiefertGanzesBild() = runBlocking<Unit> {
        val dir = tmp()
        val pfad = cbz(dir)
        val dienst = ComicDienst(dir.resolve("cache"))
        val dateien = (1..20).map { async(Dispatchers.Default) { dienst.seite("b3", pfad, 1, Groesse.GROSS) } }.awaitAll()
        val bytes = dateien.map { Files.readAllBytes(it) }
        bytes.forEach { assertContentEquals(bytes[0], it) }
        assertNotNull(ImageIO.read(ByteArrayInputStream(bytes[0])))
        assertEquals(1, Files.list(dir.resolve("cache/comics/b3")).use { it.count() })
    }

    @Test
    fun seiteUeberGrenzeWirdAbgelehnt() = runBlocking<Unit> {
        val dir = tmp()
        val pfad = dir.resolve("gross.cbz").also { zip(it, listOf("s1.png" to pngBytes(50, 50))) }
        val knapp = ComicDienst(dir.resolve("cache1"), maxSeitenBytes = 100)
        assertFailsWith<UngueltigesArchiv> { knapp.seite("g1", pfad, 0, Groesse.KLEIN) }
        // Mit der Vorgabegrenze geht dieselbe Seite durch.
        val normal = ComicDienst(dir.resolve("cache2"))
        assertNotNull(ImageIO.read(normal.seite("g2", pfad, 0, Groesse.KLEIN).toFile()))
    }

    @Test
    fun archivOhneBilderGibt422() {
        val medien = tmp()
        val pfad = medien.resolve("leer.cbz")
        zip(pfad, listOf("info.txt" to "x".toByteArray()))
        mitComic(medien, pfad) {
            val r = client.get("/api/buch/li_cbr/comic") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
            assertTrue(r.bodyAsText().contains("Comic lässt sich nicht öffnen"))
        }
    }

    @Test
    fun pfadAusserhalbMedienGibt403() {
        val medien = tmp()
        val draussen = cbz(tmp())
        mitComic(medien, draussen) {
            assertEquals(HttpStatusCode.Forbidden, client.get("/api/buch/li_cbr/comic") { bearerAuth("TEST-TOKEN") }.status)
        }
    }

    @Test
    fun punktPunktUndSymlinkKommenNichtHinaus() {
        val medien = tmp()
        val draussen = cbz(tmp())
        val link = medien.resolve("link.cbz")
        Files.createSymbolicLink(link, draussen)
        val umweg = Paths.get(medien.toString(), "..", draussen.parent.fileName.toString(), draussen.fileName.toString())
        for (p in listOf(link, umweg)) {
            mitComic(medien, p) {
                assertEquals(HttpStatusCode.Forbidden, client.get("/api/buch/li_cbr/comic") { bearerAuth("TEST-TOKEN") }.status)
            }
        }
    }

    @Test
    fun seitenRouteLiefertJpegMitCacheHeader() {
        val medien = tmp()
        val pfad = cbz(medien)
        mitComic(medien, pfad) {
            val inhalt = LiberJson.decodeFromString(
                ComicInhalt.serializer(), client.get("/api/buch/li_cbr/comic") { bearerAuth("TEST-TOKEN") }.bodyAsText(),
            )
            assertEquals(3, inhalt.seiten.size)
            val r = client.get("/api/buch/li_cbr/comic/seite/0?groesse=klein") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("image/jpeg", r.headers[HttpHeaders.ContentType])
            assertEquals("max-age=31536000, immutable", r.headers[HttpHeaders.CacheControl])
            assertEquals(400, ImageIO.read(ByteArrayInputStream(r.bodyAsBytes())).height)
            assertEquals(HttpStatusCode.NotFound, client.get("/api/buch/li_cbr/comic/seite/7") { bearerAuth("TEST-TOKEN") }.status)
        }
    }

    @Test
    fun echteCbrOeffnen() = runBlocking<Unit> {
        val buecher = Paths.get("/srv/medien/buecher")
        assumeTrue(Files.isReadable(buecher))
        val band = Files.list(buecher).use { s -> s.filter { it.fileName.toString().contains("_01_") }.findFirst().orElse(null) }
        assumeTrue(band != null && Files.isReadable(band))
        val dienst = ComicDienst(tmp())
        val inhalt = dienst.inhalt("echt", band)
        assertEquals(108, inhalt.seiten.size)
        assertEquals("Mythenmetz_001.jpg", inhalt.seiten[0].name)
        val bild = ImageIO.read(dienst.seite("echt", band, 0, Groesse.GROSS).toFile())
        assertTrue(maxOf(bild.width, bild.height) <= 2000)
    }

    private fun mitComic(medien: Path, archiv: Path, test: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) =
        testApplication {
            val item = checkNotNull(javaClass.getResource("/abs/item-cbr.json")).readText()
                .replace("/srv/medien/buecher/Die Stadt der Träumenden Bücher 01 - Buchhaim.cbr", archiv.toString().replace("\\", "\\\\"))
            val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine {
                respond(item, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }))
            val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }))
            val db = AnfrageDb(Files.createTempDirectory("liber-comic").resolve("liber.db"))
            val einst = Einstellungen(0, "http://abs.test", medien, medien.resolve("cache"))
            application {
                liber(abs, einst, sm, db, Abgleich(db, sm, Backend.abs(abs, einst).bibliothek, hintergrund = null))
            }
            test()
        }
}
