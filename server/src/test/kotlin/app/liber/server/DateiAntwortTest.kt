package app.liber.server

import app.liber.server.backend.NichtGefunden
import app.liber.server.lesen.PfadVerboten
import app.liber.shared.LiberJson
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Eigene Range-Auslieferung lokaler Dateien ([lokalAusliefern]) über einen Ktor-Testhost. */
class DateiAntwortTest {

    // Real aufgelöst: lokalAusliefern verlangt einen realen Pfad.
    private val ordner: Path = Files.createTempDirectory("liber-datei").toRealPath()
    private val inhalt = ByteArray(1000) { (it * 7 + 3).toByte() }
    private val datei: Path = Files.write(ordner.resolve("buch.epub"), inhalt)
    private val mtime = 1_700_000_000_000L

    init {
        Files.setLastModifiedTime(datei, FileTime.fromMillis(mtime))
    }

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().walkTopDown().forEach { it.setReadable(true) }
        ordner.toFile().deleteRecursively()
    }

    /** Pfad und Test-Haken für die Route `/frei` (Tausch zwischen Prüfung und Öffnen). */
    private var freierPfad: Path = datei
    private var vorOeffnen: () -> Unit = {}

    private fun mitDatei(test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            install(ContentNegotiation) { json(LiberJson) }
            install(StatusPages) {
                exception<PfadVerboten> { call, _ -> call.respond(HttpStatusCode.Forbidden, "verboten") }
                exception<NichtGefunden> { call, _ -> call.respond(HttpStatusCode.NotFound, "fehlt") }
                exception<java.io.IOException> { call, _ -> call.respond(HttpStatusCode.BadGateway, "abs") }
            }
            routing {
                get("/frei") { call.lokalAusliefern(freierPfad, ContentType.Application.Pdf, Durchreiche.BUCH, vorOeffnen = vorOeffnen) }
                get("/etag") { call.lokalAusliefern(datei, ContentType.Application.Pdf, Durchreiche.BUCH, etag = "\"eigen\"") }
                get("/epub") { call.lokalAusliefern(datei, ContentType.parse("application/epub+zip"), Durchreiche.BUCH) }
                get("/pdf") { call.lokalAusliefern(datei, ContentType.Application.Pdf, Durchreiche.BUCH) }
                get("/svg") { call.lokalAusliefern(datei, ContentType.parse("image/svg+xml"), Durchreiche.BILD) }
                get("/html") { call.lokalAusliefern(datei, ContentType.Text.Html, Durchreiche.BUCH) }
                get("/audio") { call.lokalAusliefern(datei, ContentType.parse("audio/mpeg"), Durchreiche.AUDIO) }
            }
        }
        test()
    }

    private suspend fun ApplicationTestBuilder.holen(range: String?, pfad: String = "/epub"): HttpResponse =
        client.get(pfad) { if (range != null) header(HttpHeaders.Range, range) }

    @Test
    fun rangeFaelle() = mitDatei {
        // Kein Range: ganze Datei.
        holen(null).let { r ->
            assertEquals(HttpStatusCode.OK, r.status)
            assertContentEquals(inhalt, r.bodyAsBytes())
            assertEquals("1000", r.headers[HttpHeaders.ContentLength])
            assertEquals("bytes", r.headers[HttpHeaders.AcceptRanges])
            assertNull(r.headers[HttpHeaders.ContentRange])
        }
        // Erfüllbare Bereiche: (Header, erwartetes Stück von..bis einschliesslich).
        for ((range, stueck) in listOf(
            "bytes=0-99" to (0..99),
            "bytes=900-" to (900..999),
            "bytes=-50" to (950..999),
            "bytes=990-5000" to (990..999),
            "bytes=-5000" to (0..999),
            "bytes=999-999" to (999..999),
            "bytes=0-99999999999999999999999" to (0..999),
        )) {
            val r = holen(range)
            assertEquals(HttpStatusCode.PartialContent, r.status, range)
            assertEquals("bytes ${stueck.first}-${stueck.last}/1000", r.headers[HttpHeaders.ContentRange], range)
            assertEquals(stueck.count().toString(), r.headers[HttpHeaders.ContentLength], range)
            assertContentEquals(inhalt.copyOfRange(stueck.first, stueck.last + 1), r.bodyAsBytes(), range)
        }
        // Nicht erfüllbar oder nicht unterstützt: 416 mit der Länge.
        for (range in listOf(
            "bytes=5-2", "bytes=-0", "bytes=1000-", "bytes=0-1,5-6", "bytes=-", "bytes=abc", "items=0-5",
            "bytes=99999999999999999999999-", "bytes=+5-9", "bytes=-5-9",
        )) {
            val r = holen(range)
            assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, r.status, range)
            assertEquals("bytes */1000", r.headers[HttpHeaders.ContentRange], range)
        }
    }

    @Test
    fun cspUndAttachmentAusserPdf() = mitDatei {
        val epub = holen(null)
        assertTrue(epub.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox;") })
        assertEquals("attachment", epub.headers[HttpHeaders.ContentDisposition])
        assertEquals("application/epub+zip", epub.headers[HttpHeaders.ContentType])
        val pdf = holen("bytes=0-9", "/pdf")
        assertEquals(HttpStatusCode.PartialContent, pdf.status)
        assertTrue(pdf.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox;") })
        assertNull(pdf.headers[HttpHeaders.ContentDisposition], "PDF bleibt inline")
        assertEquals("application/pdf", pdf.headers[HttpHeaders.ContentType])
        val audio = holen(null, "/audio")
        assertNull(audio.headers[HttpHeaders.ContentDisposition])
        assertEquals("audio/mpeg", audio.headers[HttpHeaders.ContentType])
        // Typen ausserhalb der Liste werden zu octet-stream (kein SVG, kein HTML vom eigenen Ursprung).
        assertEquals("application/octet-stream", holen(null, "/svg").headers[HttpHeaders.ContentType])
        assertEquals("application/octet-stream", holen(null, "/html").headers[HttpHeaders.ContentType])
        // Auch die 416-Antwort trägt die Datei-CSP.
        val ungueltig = holen("bytes=5-2")
        assertTrue(ungueltig.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox;") })
    }

    @Test
    fun leereDatei() {
        Files.write(datei, ByteArray(0))
        mitDatei {
            val ganz = holen(null)
            assertEquals(HttpStatusCode.OK, ganz.status)
            assertEquals("0", ganz.headers[HttpHeaders.ContentLength])
            val r = holen("bytes=0-")
            assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, r.status)
            assertEquals("bytes */0", r.headers[HttpHeaders.ContentRange])
        }
    }

    @Test
    fun bereichAusOhneUeberlauf() {
        assertEquals(Bereich.Teil(0, Long.MAX_VALUE - 1), bereichAus("bytes=0-", Long.MAX_VALUE))
        assertEquals(Bereich.Teil(Long.MAX_VALUE - 10, Long.MAX_VALUE - 1), bereichAus("bytes=-10", Long.MAX_VALUE))
        assertEquals(Bereich.Ungueltig, bereichAus("bytes=${Long.MAX_VALUE}-", Long.MAX_VALUE))
        assertEquals(Bereich.Ganz, bereichAus(null, 10))
    }

    private fun httpDatum(ms: Long): String =
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US).format(ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), ZoneOffset.UTC))

    @Test
    fun validatorenUndIfRange() = mitDatei {
        val ganz = holen(null)
        val etag = ganz.headers[HttpHeaders.ETag]!!
        assertTrue(etag.startsWith("\"") && etag.endsWith("\""), etag)
        assertEquals(httpDatum(mtime), ganz.headers[HttpHeaders.LastModified])
        suspend fun mitIfRange(wert: String): HttpResponse = client.get("/epub") {
            header(HttpHeaders.Range, "bytes=0-9")
            header(HttpHeaders.IfRange, wert)
        }
        // Passender Validator: Teilstück.
        assertEquals(HttpStatusCode.PartialContent, mitIfRange(etag).status)
        assertEquals(HttpStatusCode.PartialContent, mitIfRange(httpDatum(mtime)).status)
        // Nicht passend, schwach oder unlesbar: ganze Datei mit 200.
        for (wert in listOf("\"anders\"", "W/$etag", httpDatum(mtime - 60_000), httpDatum(mtime + 60_000), "kein datum")) {
            val r = mitIfRange(wert)
            assertEquals(HttpStatusCode.OK, r.status, wert)
            assertContentEquals(inhalt, r.bodyAsBytes(), wert)
            assertNull(r.headers[HttpHeaders.ContentRange], wert)
        }
        // Ein mitgegebenes ETag (Cover) ersetzt das berechnete und zählt für If-Range.
        val eigen = client.get("/etag") { header(HttpHeaders.Range, "bytes=0-9"); header(HttpHeaders.IfRange, "\"eigen\"") }
        assertEquals(HttpStatusCode.PartialContent, eigen.status)
        assertEquals(listOf("\"eigen\""), eigen.headers.getAll(HttpHeaders.ETag))
        // Datei geändert: altes ETag passt nicht mehr.
        Files.setLastModifiedTime(datei, FileTime.fromMillis(mtime + 5_000))
        assertEquals(HttpStatusCode.OK, mitIfRange(etag).status)
    }

    @Test
    fun zwischenordnerGetauschtZwischenPruefungUndOeffnen() {
        val aussen = Files.createDirectories(ordner.resolve("aussen"))
        Files.write(aussen.resolve("buch.pdf"), "geheim".toByteArray())
        val buchOrdner = Files.createDirectories(ordner.resolve("wurzel/buch"))
        freierPfad = Files.write(buchOrdner.resolve("buch.pdf"), inhalt)
        // Nach der Prüfung, vor dem Öffnen: Zwischenordner durch einen Symlink nach aussen ersetzen.
        vorOeffnen = {
            Files.move(buchOrdner, ordner.resolve("wurzel/alt"))
            Files.createSymbolicLink(buchOrdner, aussen)
        }
        mitDatei {
            val r = holen(null, "/frei")
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertTrue("geheim" !in String(r.bodyAsBytes()))
        }
    }

    @Test
    fun nichtRealerPfadOderUnlesbar() {
        val link = Files.createSymbolicLink(ordner.resolve("link.pdf"), datei)
        mitDatei {
            freierPfad = link
            assertEquals(HttpStatusCode.Forbidden, holen(null, "/frei").status, "Symlink statt realem Pfad")
            freierPfad = ordner.resolve("fehlt.pdf")
            assertEquals(HttpStatusCode.NotFound, holen(null, "/frei").status)
            // Kein Zugriff (EACCES): 403, nie die globale 502 «Audiobookshelf antwortet nicht».
            Files.setPosixFilePermissions(datei, PosixFilePermissions.fromString("---------"))
            freierPfad = datei
            assertEquals(HttpStatusCode.Forbidden, holen(null, "/frei").status)
            // Symlink-Schleife (ELOOP) im Pfad: 403.
            val schleife = ordner.resolve("schleife")
            Files.createSymbolicLink(schleife, schleife)
            freierPfad = schleife.resolve("x.pdf")
            assertEquals(HttpStatusCode.Forbidden, holen(null, "/frei").status)
        }
    }
}
