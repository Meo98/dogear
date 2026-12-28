package app.liber.server.verwaltung

import app.liber.server.DATEI_CSP
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.verwaltung.VerwaltungTestHilfe.fixture
import app.liber.server.verwaltung.VerwaltungTestHilfe.mitAbs
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.Treffer
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Cover-Vorschau der Treffer (Ruling 7): nur feste Anbieter-Hosts, nur https/443, Weiterleitungen von Hand
 * und je neu geprüft, nur Rasterbilder bis 5 MiB. Kein echtes Netz: Anbieter als MockEngine, DNS als Funktion.
 */
private const val OEFFENTLICH = "151.101.0.1"

class CoverVorschauTest {

    /** Kleinstes «JPEG», das die Magic-Bytes-Prüfung besteht. */
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(60) { 7 }
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(40) { 3 }

    /** Öffentliche Adresse (ein CDN), nie wirklich angesprochen: alle Abrufe gehen an die MockEngine. */
    private val oeffentlich: suspend (String) -> List<InetAddress> = { listOf(InetAddress.getByName(OEFFENTLICH)) }

    private fun bild(bytes: ByteArray = jpeg, typ: String = "image/jpeg"): suspend MockRequestHandleScope.() -> HttpResponseData =
        { respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, typ)) }

    private fun weiter(ziel: String, status: HttpStatusCode = HttpStatusCode.Found): suspend MockRequestHandleScope.() -> HttpResponseData =
        { respond("", status, headersOf(HttpHeaders.Location, ziel)) }

    /** Vorschau gegen eine MockEngine mit festen Antworten je URL; [abrufe] zählt jede Anfrage mit. */
    private fun vorschau(
        abrufe: MutableList<String>,
        aufloesen: suspend (String) -> List<InetAddress> = oeffentlich,
        antworten: Map<String, suspend MockRequestHandleScope.() -> HttpResponseData>,
    ): CoverVorschau {
        val engine = MockEngine { req ->
            val url = req.url.toString()
            abrufe += url
            val a = antworten[url] ?: return@MockEngine respond("", HttpStatusCode.NotFound)
            a()
        }
        return CoverVorschau(CoverVorschau.httpClient(engine), aufloesen)
    }

    /** Holt [url] und gibt Typ und Bytes zurück, null wenn die Vorschau ablehnt. */
    private fun CoverVorschau.probe(url: String): Pair<ContentType, ByteArray>? =
        runBlocking { holen(url) { typ, bytes -> typ to bytes } }

    @Test
    fun erlaubteHosts() {
        listOf(
            "https://books.google.com/books/content?id=x&printsec=frontcover&img=1",
            "https://books.googleusercontent.com/books/content?id=x",
            "https://covers.openlibrary.org/b/id/123-L.jpg",
            "https://archive.org/download/foo/bar.jpg",
            "https://ia800100.us.archive.org/view_archive.php?archive=x",
            "https://m.media-amazon.com/images/I/51verwandlung.jpg",
            "https://is1-ssl.mzstatic.com/image/thumb/x/600x600bb.jpg",
            "https://covers.openlibrary.org:443/b/id/1-M.jpg",
            "https://Books.Google.COM/books/content?id=x",
        ).forEach { assertTrue(vorschauErlaubt(it), it) }
    }

    @Test
    fun verboteneUrls() {
        listOf(
            "http://books.google.com/books/content?id=x",
            "https://127.0.0.1/cover.jpg",
            "https://[::1]/",
            "https://books.google.com.evil.test/",
            "https://user@covers.openlibrary.org/",
            "https://covers.openlibrary.org:8443/",
            "file:///etc/passwd",
            "https://localhost/",
            // Ohne Teilbereich, fremde Endung, Punkt am Ende, IP, andere Ports und Kaputtes.
            "https://mzstatic.com/x.jpg",
            "https://evilmzstatic.com/x.jpg",
            "https://us.archive.org/x.jpg",
            "https://books.google.com./x",
            "https://192.0.2.10/x.jpg",
            "https://covers.openlibrary.org:80/",
            "https://books.google.com@evil.test/",
            "https://books.google.com\\@evil.test/",
            "https://evil.test#@books.google.com/",
            "//books.google.com/x",
            "https:///x",
            "",
            "kein url",
        ).forEach { assertFalse(vorschauErlaubt(it), it) }
    }

    @Test
    fun direktesBild() {
        val abrufe = mutableListOf<String>()
        val url = "https://covers.openlibrary.org/b/id/1-L.jpg"
        val v = vorschau(abrufe, antworten = mapOf(url to bild(png, "image/png")))
        val (typ, bytes) = assertNotNull(v.probe(url))
        assertEquals(ContentType.Image.PNG, typ)
        assertContentEquals(png, bytes)
        assertEquals(listOf(url), abrufe)
    }

    @Test
    fun weiterleitungZuArchiveOk() {
        val abrufe = mutableListOf<String>()
        val start = "https://covers.openlibrary.org/b/id/1-L.jpg"
        val v = vorschau(
            abrufe,
            antworten = mapOf(
                start to weiter("https://archive.org/download/m_covers/1-L.jpg"),
                // Relatives Ziel: gegen den aktuellen Host aufgelöst und ebenfalls geprüft.
                "https://archive.org/download/m_covers/1-L.jpg" to weiter("/view/1-L.jpg", HttpStatusCode.MovedPermanently),
                "https://archive.org/view/1-L.jpg" to weiter("https://ia800100.us.archive.org/view_archive.php?f=1-L.jpg", HttpStatusCode.TemporaryRedirect),
                "https://ia800100.us.archive.org/view_archive.php?f=1-L.jpg" to bild(),
            ),
        )
        val (typ, bytes) = assertNotNull(v.probe(start))
        assertEquals(ContentType.Image.JPEG, typ)
        assertContentEquals(jpeg, bytes)
        assertEquals(4, abrufe.size)
    }

    @Test
    fun weiterleitungNachInnenAbgelehnt() {
        val abrufe = mutableListOf<String>()
        val start = "https://covers.openlibrary.org/b/id/1-L.jpg"
        val v = vorschau(
            abrufe,
            antworten = mapOf(
                start to weiter("http://127.0.0.1:13378/api/items"),
                "http://127.0.0.1:13378/api/items" to bild(),
            ),
        )
        assertNull(v.probe(start))
        assertEquals(listOf(start), abrufe)

        // Auch ohne Ziel oder mit fremdem Host: kein zweiter Abruf.
        val abrufe2 = mutableListOf<String>()
        val v2 = vorschau(
            abrufe2,
            antworten = mapOf(
                start to { respond("", HttpStatusCode.Found) },
                "https://archive.org/x.jpg" to weiter("https://evil.test/x.jpg"),
            ),
        )
        assertNull(v2.probe(start))
        assertNull(v2.probe("https://archive.org/x.jpg"))
        assertEquals(listOf(start, "https://archive.org/x.jpg"), abrufe2)
    }

    @Test
    fun vierWeiterleitungenAbgelehnt() {
        fun kette(n: Int): Map<String, suspend MockRequestHandleScope.() -> HttpResponseData> {
            val urls = (0..n).map { "https://archive.org/schritt/$it.jpg" }
            return urls.zipWithNext { a, b -> a to weiter(b) }.toMap() + (urls.last() to bild())
        }
        // Drei Weiterleitungen gehen noch.
        val abrufe3 = mutableListOf<String>()
        assertNotNull(vorschau(abrufe3, antworten = kette(3)).probe("https://archive.org/schritt/0.jpg"))
        assertEquals(4, abrufe3.size)
        // Die vierte nicht: ihr Ziel wird nicht mehr abgerufen.
        val abrufe4 = mutableListOf<String>()
        assertNull(vorschau(abrufe4, antworten = kette(4)).probe("https://archive.org/schritt/0.jpg"))
        assertEquals(4, abrufe4.size)
    }

    @Test
    fun svgAbgelehnt() {
        val abrufe = mutableListOf<String>()
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()
        val v = vorschau(
            abrufe,
            antworten = mapOf(
                "https://archive.org/a.svg" to bild(svg, "image/svg+xml"),
                // Typ gelogen: Inhalt zählt (Magic Bytes).
                "https://archive.org/b.jpg" to bild(svg, "image/jpeg"),
                // Richtiges Bild, aber kein Bildtyp gemeldet.
                "https://archive.org/c.jpg" to bild(jpeg, "text/html"),
                // JPEG-Kopf mit HTML dahinter (Polyglot).
                "https://archive.org/d.jpg" to bild(jpeg + "<html><script>x</script>".toByteArray(), "image/jpeg"),
                "https://archive.org/e.jpg" to { respond(jpeg, HttpStatusCode.OK) },
            ),
        )
        listOf("a.svg", "b.jpg", "c.jpg", "d.jpg", "e.jpg").forEach { assertNull(v.probe("https://archive.org/$it"), it) }
    }

    @Test
    fun zuGrossAbgelehnt() {
        val abrufe = mutableListOf<String>()
        val genau = jpeg + ByteArray(MAX_VORSCHAU_BYTES.toInt() - jpeg.size)
        val zuViel = genau + byteArrayOf(0)
        val v = vorschau(
            abrufe,
            antworten = mapOf(
                "https://archive.org/genau.jpg" to bild(genau),
                "https://archive.org/gross.jpg" to bild(zuViel),
                // Ohne Content-Length: gezählt wird beim Lesen.
                "https://archive.org/strom.jpg" to {
                    respond(ByteReadChannel(zuViel), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
                },
                // Content-Length lügt klein: trotzdem nur bis zur Grenze gelesen.
                "https://archive.org/luege.jpg" to {
                    respond(
                        ByteReadChannel(zuViel),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType to listOf("image/jpeg"), HttpHeaders.ContentLength to listOf("100")),
                    )
                },
            ),
        )
        assertEquals(genau.size, assertNotNull(v.probe("https://archive.org/genau.jpg")).second.size)
        assertNull(v.probe("https://archive.org/gross.jpg"))
        assertNull(v.probe("https://archive.org/strom.jpg"))
        assertNull(v.probe("https://archive.org/luege.jpg"))
    }

    @Test
    fun privateAdressenAbgelehnt() {
        val url = "https://covers.openlibrary.org/b/id/1-L.jpg"
        listOf("127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.10", "169.254.1.1", "100.64.1.2", "0.0.0.0", "::1", "fd00::1", "fe80::1", "::ffff:127.0.0.1")
            .forEach { ip ->
                val abrufe = mutableListOf<String>()
                // Eine öffentliche und eine private Adresse: schon eine private reicht zum Ablehnen.
                val dns: suspend (String) -> List<InetAddress> = { listOf(InetAddress.getByName(OEFFENTLICH), InetAddress.getByName(ip)) }
                assertNull(vorschau(abrufe, dns, mapOf(url to bild())).probe(url), ip)
                assertEquals(emptyList(), abrufe, ip)
            }
        // Name nicht auflösbar: keine Vorschau, kein Abruf.
        val abrufe = mutableListOf<String>()
        assertNull(vorschau(abrufe, { throw UnknownHostException(it) }, mapOf(url to bild())).probe(url))
        assertEquals(emptyList(), abrufe)
        // Auch das Ziel einer Weiterleitung wird aufgelöst und geprüft.
        val abrufe2 = mutableListOf<String>()
        val dns2: suspend (String) -> List<InetAddress> = { host ->
            listOf(InetAddress.getByName(if (host == "archive.org") "127.0.0.1" else OEFFENTLICH))
        }
        val v = vorschau(abrufe2, dns2, mapOf(url to weiter("https://archive.org/x.jpg"), "https://archive.org/x.jpg" to bild()))
        assertNull(v.probe(url))
        assertEquals(listOf(url), abrufe2)
    }

    @Test
    fun besondereAdressbereicheAbgelehnt() {
        listOf(
            "2001:0:4136:e378:8000:63bf:3fff:fdd2", // Teredo 2001::/32
            "64:ff9b:1::a00:1", // lokales NAT64 64:ff9b:1::/48
            "::ffff:0:a00:1", // SIIT ::ffff:0:0:0/96
            "192.0.0.8", // IETF-Protokollzuweisungen 192.0.0.0/24
            "192.0.2.10", // TEST-NET-1
            "198.51.100.7", // TEST-NET-2
            "203.0.113.9", // TEST-NET-3
            "198.18.0.1", // Benchmark 198.18.0.0/15
            "198.19.255.1",
        ).forEach { ip -> assertTrue(nichtOeffentlich(InetAddress.getByName(ip)), ip) }
        // IPv4-gemappt (::ffff:0:0/96) als echte IPv6-Adresse, auch mit öffentlicher IPv4 dahinter.
        val gemappt = ByteArray(10) + byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 8, 8, 8, 8)
        assertTrue(nichtOeffentlich(java.net.Inet6Address.getByAddress(null, gemappt, -1)))
        // Öffentliche Nachbarn bleiben öffentlich.
        listOf(OEFFENTLICH, "192.0.3.1", "198.20.0.1", "203.0.114.1", "2001:4860::8888", "2a00:1450::1")
            .forEach { ip -> assertFalse(nichtOeffentlich(InetAddress.getByName(ip)), ip) }
    }

    @Test
    fun gesamtzeitBegrenzt() {
        val url = "https://archive.org/x.jpg"
        // Hängende DNS-Auflösung: nach dem Zeitlimit null statt ewig warten.
        val abrufe = mutableListOf<String>()
        val langsamesDns: suspend (String) -> List<InetAddress> = { delay(30_000); oeffentlich(it) }
        val v = CoverVorschau(CoverVorschau.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), langsamesDns, zeitlimitMs = 200)
        val start = System.nanoTime()
        assertNull(v.probe(url))
        assertTrue(System.nanoTime() - start < 5_000_000_000L, "Zeitlimit greift nicht")
        // Hängender Anbieter, über mehrere Weiterleitungen verteilt: die Gesamtzeit zählt, nicht die je Abruf.
        val engine = MockEngine { req ->
            abrufe += req.url.toString()
            delay(150)
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://archive.org/weiter${abrufe.size}.jpg"))
        }
        val v2 = CoverVorschau(CoverVorschau.httpClient(engine), oeffentlich, zeitlimitMs = 250)
        assertNull(v2.probe(url))
        assertTrue(abrufe.size <= 2, abrufe.toString())
    }

    @Test
    fun fehlerDesAnbietersGebenNull() {
        val abrufe = mutableListOf<String>()
        val v = vorschau(
            abrufe,
            antworten = mapOf(
                "https://archive.org/500.jpg" to { respond("", HttpStatusCode.InternalServerError) },
                "https://archive.org/io.jpg" to { throw java.io.IOException("Verbindung weg") },
            ),
        )
        assertNull(v.probe("https://archive.org/500.jpg"))
        assertNull(v.probe("https://archive.org/io.jpg"))
        assertNull(v.probe("https://archive.org/404.jpg"))
        // Nicht erlaubte Start-URL: gar kein Abruf.
        assertNull(v.probe("https://evil.test/x.jpg"))
        assertFalse("https://evil.test/x.jpg" in abrufe)
    }

    // --- Route ---------------------------------------------------------------------------------------

    private val admin = fixture("authorize-admin.json")
    private val leser = fixture("authorize-leser.json")
    private val anderer = admin.replace("usr_admin0001", "usr_anderer01")
    private val googleCover = "https://books.google.com/books/content?id=gb_verw1&printsec=frontcover&img=1&zoom=1&source=gbs_api"

    private fun abs(): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        val pfad = req.url.encodedPath
        when {
            pfad == "/api/authorize" && req.method == HttpMethod.Post -> antwortJson(
                when (req.headers[HttpHeaders.Authorization]) {
                    "Bearer ANDERER-TOKEN" -> anderer
                    "Bearer LESER-TOKEN" -> leser
                    else -> admin
                },
            )
            pfad == "/api/items/li_reihen" -> antwortJson(fixture("item-expanded-reihen.json"))
            pfad == "/api/search/books" -> antwortJson(fixture("search-books-google.json"))
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private suspend fun ApplicationTestBuilder.trefferMitCover(): String {
        val r = client.get("/api/verwaltung/buch/li_reihen/treffer") {
            bearerAuth("TEST-TOKEN")
            parameter("anbieter", "google")
            parameter("titel", "Die Verwandlung")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(ListSerializer(Treffer.serializer()), r.bodyAsText()).first { it.hatCover }.trefferId
    }

    private suspend fun ApplicationTestBuilder.cover(id: String, token: String = "TEST-TOKEN"): HttpResponse =
        client.get("/api/verwaltung/treffer/$id/cover") { bearerAuth(token) }

    private fun fehler(r: String) = LiberJson.decodeFromString(Fehler.serializer(), r)

    @Test
    fun vorschauLiefertBild() {
        val abrufe = mutableListOf<String>()
        val v = vorschau(abrufe, antworten = mapOf(googleCover to bild()))
        mitAbs(abs(), coverVorschau = v) {
            val r = cover(trefferMitCover())
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertEquals(ContentType.Image.JPEG, ContentType.parse(r.headers[HttpHeaders.ContentType]!!).withoutParameters())
            assertEquals("private, max-age=1800", r.headers[HttpHeaders.CacheControl])
            assertTrue(DATEI_CSP in r.headers.getAll("Content-Security-Policy").orEmpty())
            assertEquals("nosniff", r.headers["X-Content-Type-Options"])
            assertContentEquals(jpeg, r.bodyAsBytes())
            assertEquals(listOf(googleCover), abrufe)
        }
    }

    @Test
    fun vorschauFremderTreffer404() {
        val abrufe = mutableListOf<String>()
        val v = vorschau(abrufe, antworten = mapOf(googleCover to bild()))
        mitAbs(abs(), coverVorschau = v) {
            val id = trefferMitCover()
            val fremd = cover(id, token = "ANDERER-TOKEN")
            assertEquals(HttpStatusCode.NotFound, fremd.status)
            assertEquals(Fehler(TREFFER_ABGELAUFEN), fehler(fremd.bodyAsText()))
            val unbekannt = cover("AAAAAAAAAAAAAAAAAAAAAA")
            assertEquals(HttpStatusCode.NotFound, unbekannt.status)
            assertEquals(Fehler(TREFFER_ABGELAUFEN), fehler(unbekannt.bodyAsText()))
            assertEquals(emptyList(), abrufe)
        }
    }

    @Test
    fun vorschauOhneRecht403() {
        val abrufe = mutableListOf<String>()
        val v = vorschau(abrufe, antworten = mapOf(googleCover to bild()))
        mitAbs(abs(), coverVorschau = v) {
            val id = trefferMitCover()
            val r = cover(id, token = "LESER-TOKEN")
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(Fehler(KEINE_BERECHTIGUNG), fehler(r.bodyAsText()))
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verwaltung/treffer/$id/cover").status)
            assertEquals(emptyList(), abrufe)
        }
    }

    @Test
    fun vorschauAbgelehnt404KeineVorschau() {
        val abrufe = mutableListOf<String>()
        // Anbieter liefert SVG: «Keine Vorschau», nie das SVG.
        val v = vorschau(abrufe, antworten = mapOf(googleCover to bild("<svg/>".toByteArray(), "image/svg+xml")))
        mitAbs(abs(), coverVorschau = v) {
            val r = cover(trefferMitCover())
            assertEquals(HttpStatusCode.NotFound, r.status)
            assertEquals(Fehler(KEINE_VORSCHAU), fehler(r.bodyAsText()))
        }
        // Ohne Vorschau-Dienst ebenso.
        mitAbs(abs()) {
            val r = cover(trefferMitCover())
            assertEquals(HttpStatusCode.NotFound, r.status)
            assertEquals(Fehler(KEINE_VORSCHAU), fehler(r.bodyAsText()))
        }
    }
}
