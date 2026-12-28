package app.liber.server.verwaltung

import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.server.web.SITZUNG_COOKIE
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Cover hochladen: roher Body, Grösse beim Lesen gezählt, Typ nach Magic Bytes, Multipart an ABS. Nur MockEngine. */
class CoverTest {

    private val admin = fixture("authorize-admin.json")
    private val leser = fixture("authorize-leser.json")
    private val ohneUpload = admin.replace("\"upload\":true", "\"upload\":false")
    private val coverImOrdner = admin.replace("\"storeCoverWithItem\":false", "\"storeCoverWithItem\":true")

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(60) { it.toByte() }
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(60) { (it * 3).toByte() }
    private val webp = "RIFF".toByteArray() + byteArrayOf(0x24, 0, 0, 0) + "WEBPVP8 ".toByteArray() + ByteArray(40) { 7 }

    /**
     * ABS-Mock: authorize mit [authorize] (bei jedem Aufruf neu gelesen), `POST /api/items/li_reihen/cover`
     * wartet auf [coverFrei] und antwortet dann 200.
     */
    private fun abs(
        anfragen: MutableList<HttpRequestData>,
        authorize: String = admin,
        aktuell: () -> String = { authorize },
        coverFrei: CompletableDeferred<Unit>? = null,
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        anfragen += req
        val pfad = req.url.encodedPath
        when {
            pfad == "/api/authorize" && req.method == HttpMethod.Post -> antwortJson(aktuell())
            pfad == "/api/items/li_reihen/cover" && req.method == HttpMethod.Post -> {
                coverFrei?.await()
                antwortJson("""{"success":true,"cover":"/metadata/items/li_reihen/cover.png"}""")
            }
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private fun List<HttpRequestData>.coverAufrufe() = filter { it.url.encodedPath.endsWith("/cover") }

    private fun fehler(text: String) = LiberJson.decodeFromString(Fehler.serializer(), text)

    private suspend fun ApplicationTestBuilder.hochladen(bytes: ByteArray, typ: ContentType = ContentType.Image.PNG): HttpResponse =
        client.put("/api/verwaltung/buch/li_reihen/cover") {
            bearerAuth("TEST-TOKEN")
            header(HttpHeaders.ContentType, typ.toString())
            setBody(bytes)
        }

    /** Body mit frei wählbarem `Content-Length` (null = ohne, also chunked); schreibt [bytes] wirklich ganz. */
    private class Roh(private val bytes: ByteArray, override val contentLength: Long?) : OutgoingContent.WriteChannelContent() {
        override val contentType = ContentType.Image.JPEG
        override suspend fun writeTo(channel: ByteWriteChannel) {
            channel.writeFully(bytes)
        }
    }

    private suspend fun ApplicationTestBuilder.hochladenRoh(body: Roh): HttpResponse =
        client.put("/api/verwaltung/buch/li_reihen/cover") {
            bearerAuth("TEST-TOKEN")
            setBody(body)
        }

    @Test
    fun jpegPngWebpErkannt() {
        assertEquals("jpg", bildEndung(jpeg))
        assertEquals("png", bildEndung(png))
        assertEquals("webp", bildEndung(webp))
        assertNull(bildEndung(ByteArray(0)))
        assertNull(bildEndung(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertNull(bildEndung("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()))
        // RIFF ohne WEBP (z. B. WAV) ist kein Bild.
        assertNull(bildEndung("RIFF".toByteArray() + byteArrayOf(0x24, 0, 0, 0) + "WAVEfmt ".toByteArray()))
        // GIF, HEIC u. a. kennt ABS nicht.
        assertNull(bildEndung("GIF89a".toByteArray() + ByteArray(20)))
        assertNull(bildEndung(byteArrayOf(0, 0, 0, 0x18) + "ftypheic".toByteArray() + ByteArray(20)))
    }

    @Test
    fun zuGross413OhneAbs() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            val r = hochladen(png + ByteArray((MAX_COVER_BYTES - png.size + 1).toInt()))
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(Fehler(COVER_ZU_GROSS), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.coverAufrufe())
            // Genau an der Grenze geht es durch.
            val genau = hochladen(png + ByteArray((MAX_COVER_BYTES - png.size).toInt()))
            assertEquals(HttpStatusCode.NoContent, genau.status, genau.bodyAsText())
        }
    }

    @Test
    fun laengeGelogen413() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            val r = hochladenRoh(Roh(jpeg + ByteArray(11 * 1024 * 1024), contentLength = 100))
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(Fehler(COVER_ZU_GROSS), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun ohneLaenge411() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            val r = hochladenRoh(Roh(jpeg, contentLength = null))
            assertEquals(HttpStatusCode.LengthRequired, r.status)
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun svgAlsJpeg415() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()
            val r = hochladen(svg, ContentType.Image.JPEG)
            assertEquals(HttpStatusCode.UnsupportedMediaType, r.status)
            assertEquals(Fehler(NUR_BILDER), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun polyglotMitHtml415() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            // Gültiger JPEG-Kopf, dahinter HTML: wäre als Datei mit falscher Endung ausführbar.
            val r = hochladen(jpeg + "<HTML><body onload=alert(1)>".toByteArray(), ContentType.Image.JPEG)
            assertEquals(HttpStatusCode.UnsupportedMediaType, r.status)
            val svg = hochladen(png + "<svg onload=alert(1)>".toByteArray())
            assertEquals(HttpStatusCode.UnsupportedMediaType, svg.status)
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun multipartAnAbs() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            // Client-Typ und -Name zählen nicht: Endung kommt allein aus den Bytes.
            val r = hochladen(png, ContentType.Image.JPEG)
            assertEquals(HttpStatusCode.NoContent, r.status, r.bodyAsText())
            val post = anfragen.coverAufrufe().single()
            assertEquals(HttpMethod.Post, post.method)
            assertEquals("Bearer TEST-TOKEN", post.headers[HttpHeaders.Authorization])
            assertTrue(post.body.contentType?.match(ContentType.MultiPart.FormData) == true, "${post.body.contentType}")
            val body = post.body.toByteArray()
            val text = String(body, Charsets.ISO_8859_1)
            // Ktor schreibt den Feldnamen als Token ohne Anführungszeichen; beides ist gültig.
            assertTrue(Regex("form-data; name=\"?cover\"?;").containsMatchIn(text), text.take(400))
            assertTrue(text.contains("filename=\"cover.png\""), text.take(400))
            assertTrue(text.contains("Content-Type: image/png"), text.take(400))
            // Genau einmal und unverändert enthalten.
            val start = text.indexOf(String(png, Charsets.ISO_8859_1))
            assertTrue(start >= 0, "Bytes fehlen")
            assertTrue(body.copyOfRange(start, start + png.size).contentEquals(png))
            assertEquals(start, text.lastIndexOf(String(png, Charsets.ISO_8859_1)))
        }
    }

    @Test
    fun ohneUploadrecht403() {
        for (konto in listOf(ohneUpload, leser)) {
            val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
            mitAbs(abs(anfragen, konto)) {
                val r = hochladen(png)
                assertEquals(HttpStatusCode.Forbidden, r.status)
                assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
                assertEquals(emptyList(), anfragen.coverAufrufe())
            }
        }
    }

    @Test
    fun coverImBuchordner409OhneAbs() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen, coverImOrdner)) {
            val r = hochladen(png)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(COVER_IM_BUCHORDNER), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun nurLesen503() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen), einst = VerwaltungTestHilfe.einst.copy(verwaltungNurLesen = true)) {
            val r = hochladen(png)
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Fehler(NUR_LESEN), fehler(r.bodyAsText()))
            // Vor jedem ABS-Aufruf (V1), auch vor authorize.
            assertEquals(emptyList(), anfragen)
        }
    }

    @Test
    fun webOhneCsrfHeader403() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            val r = client.put("/api/verwaltung/buch/li_reihen/cover") {
                header(HttpHeaders.Cookie, "$SITZUNG_COOKIE=abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ")
                header(HttpHeaders.ContentType, "image/png")
                setBody(png)
            }
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(emptyList(), anfragen)
        }
    }

    @Test
    fun ungueltigeIdOhneAbs() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen)) {
            val r = client.put("/api/verwaltung/buch/li%2Freihen/cover") {
                bearerAuth("TEST-TOKEN")
                setBody(png)
            }
            assertEquals(HttpStatusCode.BadRequest, r.status)
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }
    @Test
    fun coverImBuchordnerFrischGeprueft() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        var konto = admin
        // Uhr steht: der Rechte-Cache hielte «storeCoverWithItem: false» ewig.
        mitAbs(abs(anfragen, aktuell = { konto }), uhr = { 1_000L }) {
            assertEquals(HttpStatusCode.OK, client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }.status)
            konto = coverImOrdner
            val r = hochladen(png)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals(Fehler(COVER_IM_BUCHORDNER), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun uploadrechtFrischEntzogen403() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        var konto = admin
        mitAbs(abs(anfragen, aktuell = { konto }), uhr = { 1_000L }) {
            assertEquals(HttpStatusCode.OK, client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }.status)
            konto = ohneUpload
            val r = hochladen(png)
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(emptyList(), anfragen.coverAufrufe())
        }
    }

    @Test
    fun hoechstensZweiUploadsGleichzeitig() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        val frei = CompletableDeferred<Unit>()
        mitAbs(abs(anfragen, coverFrei = frei)) {
            coroutineScope {
                val erste = (1..2).map { async { hochladen(png) } }
                // Warten, bis beide bei ABS hängen.
                withTimeout(10_000) { while (anfragen.coverAufrufe().size < 2) delay(10) }
                val dritte = hochladen(png)
                assertEquals(HttpStatusCode.TooManyRequests, dritte.status)
                assertEquals(Fehler(COVER_UPLOADS_BELEGT), fehler(dritte.bodyAsText()))
                frei.complete(Unit)
                erste.forEach { assertEquals(HttpStatusCode.NoContent, it.await().status) }
            }
            // Danach ist wieder Platz.
            assertEquals(HttpStatusCode.NoContent, hochladen(png).status)
            assertEquals(3, anfragen.coverAufrufe().size)
        }
    }

    /** Schreibt erst [kopf], dann lange nichts: ein Client, der den Upload hängen lässt. */
    private class Haengt(private val kopf: ByteArray, override val contentLength: Long) : OutgoingContent.WriteChannelContent() {
        override val contentType = ContentType.Image.PNG
        override suspend fun writeTo(channel: ByteWriteChannel) {
            channel.writeFully(kopf)
            channel.flush()
            delay(5_000)
        }
    }

    @Test
    fun langsamerUpload408() {
        val anfragen = Collections.synchronizedList(mutableListOf<HttpRequestData>())
        mitAbs(abs(anfragen), coverUploads = CoverUploads(leseZeitMs = 200)) {
            val r = client.put("/api/verwaltung/buch/li_reihen/cover") {
                bearerAuth("TEST-TOKEN")
                setBody(Haengt(png, contentLength = png.size + 1_000L))
            }
            assertEquals(HttpStatusCode.RequestTimeout, r.status)
            assertEquals(Fehler(UPLOAD_ZU_LANGSAM), fehler(r.bodyAsText()))
            assertEquals(emptyList(), anfragen.coverAufrufe())
            // Der Platz ist wieder frei.
            assertEquals(HttpStatusCode.NoContent, hochladen(png).status)
        }
    }
}
