package app.liber.server.lesen

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.net.ConnectException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PubProxyTest {

    private val medien: Path = Files.createTempDirectory("liber-pub")
    private val dienste = mutableListOf<ReadiumDienst>()

    @AfterTest
    fun aufraeumen() {
        dienste.forEach { it.stoppen() }
        medien.toFile().deleteRecursively()
    }

    private val basisUrl = "http://127.0.0.1:15080/webpub"

    /** Anfragen an das Readium-Mock (Pfad wie gesendet und Range). */
    private val anReadium = CopyOnWriteArrayList<HttpRequestData>()
    private val absAufrufe = AtomicInteger()

    private fun epub(name: String = "Laterne.epub"): Path = TestEpub.schreiben(medien.resolve(name))

    /** ABS-Mock: ein Buch `li_cbr` mit [datei] (Format aus der Endung) und `/api/me/progress` 404. */
    private fun abs(datei: Path): AbsClient {
        val endung = datei.fileName.toString().substringAfterLast('.')
        val item = checkNotNull(javaClass.getResource("/abs/item-cbr.json")).readText()
            .replace("/srv/medien/buecher/Die Stadt der Träumenden Bücher 01 - Buchhaim.cbr", datei.toString().replace("\\", "\\\\"))
            .replace("\"ebookFormat\":\"cbr\"", "\"ebookFormat\":\"$endung\"")
        return AbsClient("http://abs.test", AbsClient.httpClient(MockEngine { anfrage ->
            absAufrufe.incrementAndGet()
            if (anfrage.headers[HttpHeaders.Authorization] != "Bearer TEST-TOKEN" && anfrage.headers[HttpHeaders.Authorization] != "Bearer ANDERES") {
                return@MockEngine respond("", HttpStatusCode.Unauthorized)
            }
            if (anfrage.url.encodedPath.startsWith("/api/items/")) {
                respond(item, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respond("", HttpStatusCode.NotFound)
            }
        }))
    }

    private fun readiumMock(antwort: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient =
        HttpClient(MockEngine { anfrage ->
            anReadium += anfrage
            antwort(anfrage)
        }) { followRedirects = false }

    private fun mitPub(
        datei: Path,
        proxy: PubProxy?,
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }))
        application {
            liber(abs(datei), Einstellungen(0, "http://abs.test", medien, medien.resolve("cache")), sm, null, null, pubProxy = proxy)
        }
        test()
    }

    private fun proxy(antwort: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        PubProxy({ basisUrl }, readiumMock(antwort))

    private suspend fun ApplicationTestBuilder.holen(pfad: String, token: String? = "TEST-TOKEN", range: String? = null): HttpResponse =
        client.get("/api/buch/li_cbr/pub/$pfad") {
            if (token != null) bearerAuth(token)
            if (range != null) header(HttpHeaders.Range, range)
        }

    private val kapitelXhtml: String by lazy {
        // Das Kapitel aus dem Test-EPUB, wie readium es ausliefert (roh aus dem ZIP).
        java.util.zip.ZipFile(epub("roh.epub").toFile()).use { z ->
            z.getInputStream(z.getEntry(KAPITEL_DATEI)).readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun MockRequestHandleScope.xhtml(text: String, typ: String = "application/xhtml+xml") =
        respond(text, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, typ))

    // --- Manifest -------------------------------------------------------------------------------------

    @Test
    fun manifestRelativOhneSelf() {
        val datei = epub()
        val pp = pubPfad(medien, datei)
        val fixture = Files.readString(Paths.get("../web/test/fixtures/manifest-verwandlung.json"))
        // Wie live: readium setzt im self-Link den Host aus der Anfrage, also 127.0.0.1:<port>.
        val upstream = fixture
            .replace("…/webpub/RGllX1ZlcndhbmRsdW5nLmVwdWI/manifest.json", "$basisUrl/$pp/manifest.json")
            .replace("\"OEBPS/pgepub.css\"", "\"$basisUrl/$pp/OEBPS/pgepub.css\"")
        assertTrue("127.0.0.1" in upstream && "/webpub/" in upstream)
        mitPub(datei, proxy { respond(upstream, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/webpub+json")) }) {
            val r = holen("manifest.json")
            assertEquals(HttpStatusCode.OK, r.status)
            val text = r.bodyAsText()
            assertFalse("127.0.0.1" in text, text)
            assertFalse("/webpub/" in text, text)
            assertEquals("private, no-cache", r.headers[HttpHeaders.CacheControl])
            assertNotNull(r.headers[HttpHeaders.ETag])
            assertEquals("application/webpub+json", r.headers[HttpHeaders.ContentType])
            val m = Json.parseToJsonElement(text).jsonObject
            val links = m["links"]!!.jsonArray
            assertTrue(links.none { it.jsonObject["rel"]?.jsonPrimitive?.content == "self" }, links.toString())
            assertEquals(2, links.size, "die relativen Links bleiben")
            val vorher = Json.parseToJsonElement(fixture).jsonObject["readingOrder"]!!.jsonArray.map { it.jsonObject["href"]!!.jsonPrimitive.content }
            val nachher = m["readingOrder"]!!.jsonArray.map { it.jsonObject["href"]!!.jsonPrimitive.content }
            assertEquals(vorher, nachher)
            assertTrue(m["resources"]!!.jsonArray.any { it.jsonObject["href"]!!.jsonPrimitive.content == "OEBPS/pgepub.css" }, "absolute Href relativ")
            assertEquals("/webpub/$pp/manifest.json", anReadium.single().url.encodedPath)
        }
    }

    // --- Ressourcen -----------------------------------------------------------------------------------

    @Test
    fun ressourceGestreamtMitRange() {
        val datei = epub()
        val bild = ByteArray(10) { it.toByte() }
        mitPub(datei, proxy { anfrage ->
            assertEquals("bytes=2-5", anfrage.headers[HttpHeaders.Range])
            respond(
                bild.copyOfRange(2, 6), HttpStatusCode.PartialContent,
                headersOf(
                    HttpHeaders.ContentType to listOf("image/jpeg"),
                    HttpHeaders.ContentRange to listOf("bytes 2-5/10"),
                    HttpHeaders.AcceptRanges to listOf("bytes"),
                    HttpHeaders.ContentLength to listOf("4"),
                ),
            )
        }) {
            val r = holen("OEBPS/Bild%20%C3%A4.jpg", range = "bytes=2-5")
            assertEquals(HttpStatusCode.PartialContent, r.status)
            assertContentEquals(bild.copyOfRange(2, 6), r.bodyAsBytes())
            assertEquals("bytes 2-5/10", r.headers[HttpHeaders.ContentRange])
            assertEquals("bytes", r.headers[HttpHeaders.AcceptRanges])
            assertEquals("4", r.headers[HttpHeaders.ContentLength])
            assertEquals("image/jpeg", r.headers[HttpHeaders.ContentType])
            assertEquals("private, no-cache", r.headers[HttpHeaders.CacheControl])
            assertNotNull(r.headers[HttpHeaders.ETag])
            assertEquals("nosniff", r.headers["X-Content-Type-Options"])
            assertEquals("/webpub/${pubPfad(medien, datei)}/OEBPS/Bild%20%C3%A4.jpg", anReadium.single().url.encodedPath)
        }
    }

    @Test
    fun zweiteCspMitScriptSrcNone() {
        val datei = epub()
        mitPub(datei, proxy { xhtml(kapitelXhtml) }) {
            for (r in listOf(holen("OEBPS/a.xhtml"), holen("OEBPS/boese.js"), holen("OEBPS/a.xhtml", token = null))) {
                val csp = r.headers.getAll("Content-Security-Policy").orEmpty()
                assertEquals(2, csp.size, csp.toString())
                assertTrue(csp.any { it.startsWith("default-src 'self'") }, csp.toString())
                assertTrue(PUB_CSP in csp, csp.toString())
            }
            assertTrue("script-src 'none'" in PUB_CSP && PUB_CSP.startsWith("sandbox"))
        }
    }

    @Test
    fun skriptRessourceGesperrt() {
        val datei = epub()
        var typ = "text/javascript"
        mitPub(datei, proxy { respond("document.title='x'", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, typ)) }) {
            // Per Endung: readium wird gar nicht erst gefragt.
            for (p in listOf("OEBPS/boese.js", "OEBPS/BOESE.JS", "OEBPS/modul.mjs", "OEBPS/x%2Ejs")) {
                val r = holen(p)
                assertEquals(HttpStatusCode.NotFound, r.status, p)
                assertTrue(SKRIPT_GESPERRT in r.bodyAsText(), p)
            }
            assertTrue(anReadium.isEmpty())
            // Per Content-Type, auch hinter harmloser Endung.
            for (t in listOf(
                "text/javascript", "application/javascript; charset=utf-8", "Application/ECMAScript", "module",
                "text/ecmascript", "application/x-javascript",
            )) {
                typ = t
                val r = holen("OEBPS/harmlos.png")
                assertEquals(HttpStatusCode.NotFound, r.status, t)
                assertTrue(SKRIPT_GESPERRT in r.bodyAsText(), t)
                assertFalse("document.title" in r.bodyAsText(), t)
            }
            // Nicht auf der Liste: auch 404, nie durchgereicht.
            for (t in listOf("text/plain", "application/octet-stream", "application/xml", "text/xsl", "")) {
                typ = t
                val r = holen("OEBPS/harmlos.png")
                assertEquals(HttpStatusCode.NotFound, r.status, t)
                assertFalse("document.title" in r.bodyAsText(), t)
            }
        }
    }

    @Test
    fun skripteAusXhtmlEntfernt() {
        val datei = epub()
        mitPub(datei, proxy { xhtml(kapitelXhtml) }) {
            val r = holen("OEBPS/Kapitel%201%20%E2%80%93%20%C3%84%23.xhtml", range = "bytes=0-10")
            assertEquals(HttpStatusCode.OK, r.status)
            assertNull(anReadium.single().headers[HttpHeaders.Range], "Markup nur ganz")
            assertEquals("application/xhtml+xml; charset=utf-8", r.headers[HttpHeaders.ContentType])
            val text = r.bodyAsText()
            assertTrue(KAPITEL_SATZ in text, text)
            assertFalse(Regex("<\\s*/?\\s*script", RegexOption.IGNORE_CASE).containsMatchIn(text), text)
            assertFalse(EREIGNIS_ATTRIBUT.containsMatchIn(text), text)
            // Die Vorlage hatte alle drei Wege.
            assertTrue("src=\"boese.js\"" in kapitelXhtml && "<script type=\"text/javascript\">" in kapitelXhtml && "onload=" in kapitelXhtml)
        }
    }

    /** Jeder gefährliche Teil trägt `BOESE`; danach darf es nirgends mehr stehen, der Text «Gut» aber schon. */
    private fun sauber(koerper: String, xml: Boolean = true): String {
        val ein = if (xml) {
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Gut</p>$koerper</body></html>"
        } else {
            "<!DOCTYPE html><html><body><p>Gut</p>$koerper</body></html>"
        }
        val aus = assertNotNull(entschaerfen(ein.toByteArray(Charsets.UTF_8), xml)).toString(Charsets.UTF_8)
        assertTrue("Gut" in aus, aus)
        assertEquals(emptyList(), aktiv(aus, xml), "xml=$xml: $koerper → $aus")
        // XHTML-Ausgabe muss auch als HTML gelesen harmlos sein (Parser-Unterschiede).
        if (xml) assertEquals(emptyList(), aktiv(aus, false), "als HTML: $koerper → $aus")
        // Stabil: ein zweiter Durchgang ändert nichts mehr.
        assertEquals(aus, entschaerfen(aus.toByteArray(Charsets.UTF_8), xml)!!.toString(Charsets.UTF_8), "nicht stabil: $koerper")
        return aus
    }

    /**
     * Liest [text] wie der Browser (XML: JDK-Parser mit Namensräumen; HTML: jsoup) und meldet alles Wirksame:
     * verbotene Elemente (lokaler Name), `on…`-Attribute und Attribute mit `BOESE` im Wert. `BOESE` als blosser
     * Text (escaped) ist harmlos.
     */
    private fun aktiv(text: String, xml: Boolean): List<String> {
        val funde = mutableListOf<String>()
        val verboten = setOf("script", "iframe", "frame", "frameset", "object", "embed", "applet", "portal", "fencedframe", "base")
        fun pruefe(name: String, attribute: List<Pair<String, String>>) {
            val lokal = name.substringAfterLast(':').lowercase()
            if (lokal in verboten || (lokal == "meta" && attribute.any { it.first.lowercase() == "http-equiv" })) funde += "<$name>"
            for ((k, v) in attribute) {
                val kl = k.substringAfterLast(':').lowercase()
                if (kl.startsWith("on") || kl == "srcdoc" || kl == "formaction" || "BOESE" in v) funde += "$name@$k=$v"
            }
        }
        if (xml) {
            val f = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = f.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(text)))
            val alle = doc.getElementsByTagName("*")
            for (i in 0 until alle.length) {
                val el = alle.item(i) as org.w3c.dom.Element
                val attr = el.attributes
                pruefe(el.tagName, (0 until attr.length).map { attr.item(it).nodeName to attr.item(it).nodeValue })
            }
        } else {
            for (el in org.jsoup.Jsoup.parse(text).getAllElements()) pruefe(el.tagName(), el.attributes().map { it.key to it.value })
        }
        return funde
    }

    @Test
    fun entschaerfenFaengtVarianten() {
        for (xml in listOf(true, false)) {
            for (f in listOf(
                // Gemeldete Umgehungen der früheren Regex-Fassung.
                "<img title=\" on\"onerror=\"BOESE()\"/>",
                "<é:script xmlns:é=\"http://www.w3.org/1999/xhtml\">BOESE()</é:script>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>BOESE()</script></svg>",
                "<SCRIPT>BOESE()</SCRIPT>",
                "<a href=\"&#106;ava&#x73;cript:BOESE()\">x</a>",
                "<a href=\" java&#9;script:BOESE()\">x</a>",
                // Weitere Wege.
                "<script src=\"BOESE.js\"></script>",
                "<svg:script xmlns:svg=\"http://www.w3.org/2000/svg\" href=\"BOESE.js\"/>",
                "<img src=\"x\" onerror=\"BOESE()\"/>",
                "<p ONMOUSEOVER=\"BOESE()\">x</p>",
                "<iframe srcdoc=\"&lt;script&gt;BOESE()&lt;/script&gt;\"></iframe>",
                "<iframe src=\"/BOESE\"></iframe>",
                "<object data=\"BOESE\"></object>",
                "<embed src=\"BOESE\"/>",
                "<frame src=\"BOESE\"/>",
                "<base href=\"/BOESE/\"/>",
                "<meta http-equiv=\"refresh\" content=\"0;url=/BOESE\"/>",
                "<a href=\"data:text/html,BOESE\">x</a>",
                "<form><button formaction=\"/BOESE\">x</button></form>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><set attributeName=\"href\" to=\"javascript:BOESE()\"/></svg>",
            )) sauber(f, xml)
        }
        // DOCTYPE mit Entity und XSLT-Hinweis fallen weg.
        val mitDtd = "<?xml version=\"1.0\"?><?xml-stylesheet type=\"text/xsl\" href=\"BOESE.xsl\"?>" +
            "<!DOCTYPE html [<!ENTITY s \"&#60;script&#62;BOESE()&#60;/script&#62;\">]><html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Gut</p></body></html>"
        val aus = entschaerfen(mitDtd.toByteArray(Charsets.UTF_8), xml = true)!!.toString(Charsets.UTF_8)
        assertFalse("BOESE" in aus || "ENTITY" in aus || "xml-stylesheet" in aus, aus)
        assertEquals(emptyList(), aktiv(aus, xml = true))
        // Harmloses bleibt: Umlaute, Rasterbild-data:, Gross-/Kleinschreibung in SVG.
        val gut = sauber(
            "<p class=\"one\">Über den Fluss</p><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"><foreignObject/></svg>" +
                "<img src=\"data:image/png;base64,AA==\"/>",
        )
        assertTrue("Über den Fluss" in gut && "viewBox" in gut && "foreignObject" in gut && "data:image/png" in gut, gut)
        assertTrue("p{color:red}" in sauber("<style>p{color:red}</style>", xml = false))
        assertTrue("p{color:red}" in sauber("<style>p{color:red}</style>"))
    }

    @Test
    fun mxssImHtmlModus() {
        // Gemeldete mXSS-Vektoren: jsoup liest <style> als Rohtext, der Browser legt es in MathML ab.
        for (f in listOf(
            "<math><mtext><table><mglyph><style><img src=x onerror=BOESE()>",
            "<form><math><mtext></form><form><mglyph><style></math><img src onerror=BOESE()>",
            "<svg><style><img src=x onerror=BOESE()></style></svg>",
            "<math><style><img src=x onerror=BOESE()></style></math>",
        )) {
            val aus = sauber(f, xml = false)
            assertFalse("onerror" in aus.lowercase(), "$f → $aus")
            assertFalse(Regex("<(math|svg)\\b", RegexOption.IGNORE_CASE).containsMatchIn(aus), "$f → $aus")
            assertFalse(Regex("<style[^>]*>[^<]*<img", RegexOption.IGNORE_CASE).containsMatchIn(aus), "$f → $aus")
        }
    }

    @Test
    fun entschaerfenBisStabil() {
        // Schritt, der erst nach zwei Runden stabil wird: Ergebnis ist der stabile Stand.
        val kuerzen: (ByteArray) -> ByteArray? = { b -> if (b.size > 3) b.copyOf(b.size - 1) else b }
        assertContentEquals("abc".toByteArray(), bisStabil("abcde".toByteArray(), schritt = kuerzen))
        // Schritt, der nie stabil wird: null (also 404) statt einer halb entschärften Datei.
        assertNull(bisStabil("a".toByteArray()) { it + 'x'.code.toByte() })
        assertNull(bisStabil("a".toByteArray()) { null })
    }

    @Test
    fun cdataUndKommentareImXmlModus() {
        // CDATA wird escapter Text: als HTML gelesen entsteht kein <img>.
        for (f in listOf(
            "<p><![CDATA[</p><img src=x onerror=BOESE()>]]></p>",
            "<style><![CDATA[</style><img src=x onerror=BOESE()>]]></style>",
            // Escapter Attributwert (kein BOESE, Attribute mit BOESE gelten in aktiv() als wirksam).
            "<style><b title=\"&lt;/style&gt;&lt;img src=x onerror=alert(1)&gt;\"/></style>",
        )) {
            val aus = sauber(f, xml = true)
            assertFalse("<img" in aus || "CDATA" in aus, "$f → $aus")
        }
        // Kommentare fallen weg; was jsoup (wie HTML) nach `--!>` als Element liest, verliert seine Handler.
        for (f in listOf(
            "<p><!-- x --!><img src=x onerror=BOESE()> --></p>",
            "<p><!--</p><img src=x onerror=BOESE()>--></p>",
        )) {
            val aus = sauber(f, xml = true)
            assertFalse("<!--" in aus || Regex("<img[^>]*onerror").containsMatchIn(aus), "$f → $aus")
        }
    }

    @Test
    fun smilAufHrefEntfernt() {
        for (f in listOf(
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><a><animate attributeName=\"href\" values=\"x;javascript:alert(1)\"/><text>Gut</text></a></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\"><a><set attributeName=\"xlink:href\" to=\"x\"/></a></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><a><animateMotion href=\"#a\" attributeName=\"HREF\" values=\"y\"/></a></svg>",
        )) {
            val aus = sauber(f, xml = true)
            assertFalse(Regex("<(animate|set|animateMotion)\\b").containsMatchIn(aus), "$f → $aus")
        }
        // Andere Animationen bleiben.
        assertTrue("<animate" in sauber("<svg xmlns=\"http://www.w3.org/2000/svg\"><rect><animate attributeName=\"x\" values=\"0;1\"/></rect></svg>"))
    }

    @Test
    fun readiumZeitlimit() {
        // Ein «readium», das annimmt, aber nie antwortet: nach dem Zeitlimit 502 statt einer hängenden Anfrage.
        java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress()).use { stumm ->
            val datei = epub()
            val p = PubProxy({ "http://127.0.0.1:${stumm.localPort}/webpub" }, PubProxy.httpClient(zeitlimitMs = 500))
            mitPub(datei, p) {
                val start = System.nanoTime()
                val r = holen("OEBPS/a.css")
                assertEquals(HttpStatusCode.BadGateway, r.status)
                assertTrue(System.nanoTime() - start < 10_000_000_000L)
            }
        }
        assertEquals(30_000L, PUB_ZEITLIMIT_MS)
    }

    @Test
    fun etagStattMaxAge() {
        val datei = epub()
        var jetzt = 1_000_000L
        val p = PubProxy({ basisUrl }, readiumMock { respond("body{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/css")) }) { jetzt }
        mitPub(datei, p) {
            val r = holen("OEBPS/stil.css")
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("private, no-cache", r.headers[HttpHeaders.CacheControl])
            val etag = assertNotNull(r.headers[HttpHeaders.ETag])
            assertNotNull(r.headers[HttpHeaders.LastModified])
            assertEquals(1, anReadium.size)
            val wieder = client.get("/api/buch/li_cbr/pub/OEBPS/stil.css") { bearerAuth("TEST-TOKEN"); header(HttpHeaders.IfNoneMatch, etag) }
            assertEquals(HttpStatusCode.NotModified, wieder.status)
            assertEquals(1, anReadium.size, "304 ohne readium")
            // Andere Ressource: anderes ETag.
            assertTrue(holen("OEBPS/anders.css").headers[HttpHeaders.ETag] != etag)
            // Buchdatei geändert (nach Ablauf der Zuordnung): neues ETag, kein 304.
            Files.setLastModifiedTime(datei, java.nio.file.attribute.FileTime.fromMillis(Files.getLastModifiedTime(datei).toMillis() + 60_000))
            jetzt += 6 * 60_000
            val neu = client.get("/api/buch/li_cbr/pub/OEBPS/stil.css") { bearerAuth("TEST-TOKEN"); header(HttpHeaders.IfNoneMatch, etag) }
            assertEquals(HttpStatusCode.OK, neu.status)
            assertTrue(neu.headers[HttpHeaders.ETag] != etag)
        }
    }

    @Test
    fun etagHaengtAnReadiumFassung() {
        val datei = epub()
        val css: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData =
            { respond("body{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/css")) }
        var etagAlt = ""
        mitPub(datei, PubProxy({ basisUrl }, readiumMock(css), readiumFassung = "readium version v0.11.0")) {
            etagAlt = assertNotNull(holen("OEBPS/stil.css").headers[HttpHeaders.ETag])
        }
        // Anderes readium (Update): neues ETag, das alte gibt kein 304 mehr.
        mitPub(datei, PubProxy({ basisUrl }, readiumMock(css), readiumFassung = "readium version v0.12.0")) {
            val r = client.get("/api/buch/li_cbr/pub/OEBPS/stil.css") { bearerAuth("TEST-TOKEN"); header(HttpHeaders.IfNoneMatch, etagAlt) }
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue(r.headers[HttpHeaders.ETag] != etagAlt)
        }
    }

    @Test
    fun ifNoneMatchSternNurBeiVorhandenerRessource() {
        val datei = epub()
        val p = proxy { anfrage ->
            if (anfrage.url.encodedPath.endsWith("/fehlt.css")) respond("", HttpStatusCode.NotFound)
            else respond("body{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/css"))
        }
        mitPub(datei, p) {
            val fehlt = client.get("/api/buch/li_cbr/pub/OEBPS/fehlt.css") { bearerAuth("TEST-TOKEN"); header(HttpHeaders.IfNoneMatch, "*") }
            assertEquals(HttpStatusCode.NotFound, fehlt.status)
            val da = client.get("/api/buch/li_cbr/pub/OEBPS/stil.css") { bearerAuth("TEST-TOKEN"); header(HttpHeaders.IfNoneMatch, "*") }
            assertEquals(HttpStatusCode.NotModified, da.status)
            assertNotNull(da.headers[HttpHeaders.ETag])
            // Auch ein Skript bleibt 404, nie 304.
            val skript = client.get("/api/buch/li_cbr/pub/OEBPS/a.js") { bearerAuth("TEST-TOKEN"); header(HttpHeaders.IfNoneMatch, "*") }
            assertEquals(HttpStatusCode.NotFound, skript.status)
        }
    }

    @Test
    fun utf16WirdUtf8() {
        val ein = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Gut Ä</p><script>BOESE()</script></body></html>"
        val aus = assertNotNull(entschaerfen(ein.toByteArray(Charsets.UTF_16), xml = true)).toString(Charsets.UTF_8)
        assertTrue("Gut Ä" in aus && "BOESE" !in aus, aus)
        assertTrue("encoding=\"UTF-8\"" in aus, aus)
        val datei = epub()
        mitPub(datei, proxy { respond(ein.toByteArray(Charsets.UTF_16), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/xhtml+xml")) }) {
            val r = holen("OEBPS/k.xhtml")
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("application/xhtml+xml; charset=utf-8", r.headers[HttpHeaders.ContentType])
            val text = r.bodyAsText()
            assertTrue("Gut Ä" in text && "BOESE" !in text, text)
        }
    }

    @Test
    fun svgUndHtmlEntschaerft() {
        val datei = epub()
        var typ = "image/svg+xml"
        mitPub(datei, proxy { xhtml("<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"x()\"><script>y()</script></svg>", typ) }) {
            for (t in listOf("image/svg+xml", "text/html; charset=utf-8")) {
                typ = t
                val text = holen("OEBPS/bild.svg").bodyAsText()
                assertFalse("<script" in text || EREIGNIS_ATTRIBUT.containsMatchIn(text), "$t: $text")
            }
        }
    }

    @Test
    fun markupAlsTeilstueckAbgelehnt() {
        val datei = epub()
        mitPub(datei, proxy {
            respond("<scr", HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentType to listOf("application/xhtml+xml"), HttpHeaders.ContentRange to listOf("bytes 0-3/9")))
        }) {
            // Endung .png, also mit Range: kommt dennoch Markup als 206, wird es nicht durchgereicht.
            val r = holen("OEBPS/bild.png", range = "bytes=0-3")
            assertEquals(HttpStatusCode.BadGateway, r.status)
        }
    }

    // --- Pfade, Anmeldung, Format, Ausfall ------------------------------------------------------------

    @Test
    fun punktSegmente400() {
        val datei = epub()
        mitPub(datei, proxy { xhtml("x") }) {
            for (p in listOf("..", ".", "OEBPS/../../x", "%2E%2E/x", "%2e/x", "OEBPS//k.xhtml", "OEBPS%2Fk.xhtml", "OEBPS%5C..%5Cx", "a%00b", "", "OEBPS/")) {
                assertEquals(HttpStatusCode.BadRequest, holen(p).status, p)
            }
            assertTrue(anReadium.isEmpty(), anReadium.map { it.url }.toString())
        }
    }

    @Test
    fun nichtEpub404() {
        val comic = Files.write(medien.resolve("heft.cbr"), byteArrayOf(1, 2, 3))
        mitPub(comic, proxy { xhtml("x") }) {
            assertEquals(HttpStatusCode.NotFound, holen("manifest.json").status)
            assertTrue(anReadium.isEmpty())
        }
    }

    @Test
    fun ohneAnmeldung401() {
        val datei = epub()
        mitPub(datei, proxy { xhtml("x") }) {
            assertEquals(HttpStatusCode.Unauthorized, holen("manifest.json", token = null).status)
            assertEquals(0, absAufrufe.get())
            assertTrue(anReadium.isEmpty())
            // Falsches Token: ABS sagt 401.
            assertEquals(HttpStatusCode.Unauthorized, holen("manifest.json", token = "FALSCH").status)
            assertTrue(anReadium.isEmpty())
        }
    }

    @Test
    fun ohneReadium503() {
        val datei = epub()
        mitPub(datei, PubProxy({ null }, readiumMock { xhtml("x") })) {
            val r = holen("manifest.json")
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertTrue(EPUB_WEG in r.bodyAsText())
        }
        mitPub(datei, null) {
            assertEquals(HttpStatusCode.ServiceUnavailable, holen("manifest.json").status)
        }
        // Readium läuft nicht (Verbindung verweigert): 502 mit derselben Meldung.
        mitPub(datei, proxy { throw ConnectException("Connection refused") }) {
            val r = holen("manifest.json")
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertTrue(EPUB_WEG in r.bodyAsText())
        }
    }

    @Test
    fun zuordnungGecacht() {
        val datei = epub()
        mitPub(datei, proxy { xhtml("<p/>") }) {
            holen("OEBPS/a.xhtml")
            val nachErstem = absAufrufe.get()
            holen("OEBPS/b.xhtml")
            assertEquals(nachErstem, absAufrufe.get(), "zweiter Abruf ohne ABS")
            holen("OEBPS/b.xhtml", token = "ANDERES")
            assertTrue(absAufrufe.get() > nachErstem, "anderes Token fragt ABS selbst")
        }
    }

    // --- Live mit echtem readium ----------------------------------------------------------------------

    private fun liveProxy(): PubProxy {
        val programm = System.getProperty("liber.readium")
        assumeTrue("liber.readium nicht gesetzt (READIUM=…/bin/readium)", !programm.isNullOrBlank())
        val d = ReadiumDienst(programm!!, medien).also { dienste += it }
        return PubProxy(d)
    }

    private fun kapitelHrefLive(manifest: String): String =
        Json.parseToJsonElement(manifest).jsonObject["readingOrder"]!!.jsonArray.single().jsonObject["href"]!!.jsonPrimitive.content

    /** Das Test-EPUB, aber das Kapitel heisst `Kapitel 1 – Ä.xhtml` (ohne `#`, siehe [rauteScheitertAnReadium]). */
    private fun epubOhneRaute(): Path {
        val quelle = TestEpub.schreiben(medien.resolve("quelle").resolve("Laterne.epub"))
        val ziel = medien.resolve("Laterne ohne Raute.epub")
        java.util.zip.ZipFile(quelle.toFile()).use { ein ->
            java.util.zip.ZipOutputStream(Files.newOutputStream(ziel)).use { aus ->
                for (eintrag in ein.entries()) {
                    var inhalt = ein.getInputStream(eintrag).readBytes()
                    val name = if (eintrag.name == KAPITEL_DATEI) "OEBPS/Kapitel 1 – Ä.xhtml" else eintrag.name
                    if (name.endsWith(".opf") || name.endsWith("nav.xhtml")) {
                        inhalt = inhalt.toString(Charsets.UTF_8).replace("%C3%84%23.xhtml", "%C3%84.xhtml").toByteArray(Charsets.UTF_8)
                    }
                    val neu = java.util.zip.ZipEntry(name)
                    if (eintrag.method == java.util.zip.ZipEntry.STORED) {
                        neu.method = java.util.zip.ZipEntry.STORED
                        neu.size = inhalt.size.toLong()
                        neu.compressedSize = inhalt.size.toLong()
                        neu.crc = java.util.zip.CRC32().also { it.update(inhalt) }.value
                    }
                    aus.putNextEntry(neu)
                    aus.write(inhalt)
                    aus.closeEntry()
                }
            }
        }
        quelle.parent.toFile().deleteRecursively()
        return ziel
    }

    @Test
    fun ressourceMitLeerzeichenUmlautUndRaute() {
        val p = liveProxy()
        val datei = epubOhneRaute()
        mitPub(datei, p) {
            val manifest = holen("manifest.json")
            assertEquals(HttpStatusCode.OK, manifest.status)
            val text = manifest.bodyAsText()
            assertFalse("127.0.0.1" in text || "/webpub/" in text || "\"self\"" in text, text)
            val href = kapitelHrefLive(text)
            assertEquals("OEBPS/Kapitel%201%20%E2%80%93%20%C3%84.xhtml", href)
            val r = holen(href)
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("application/xhtml+xml; charset=utf-8", r.headers[HttpHeaders.ContentType])
            val xhtml = r.bodyAsText()
            assertTrue(KAPITEL_SATZ in xhtml, xhtml)
            // Nichts von den drei Skriptwegen kommt an.
            assertFalse(Regex("<\\s*/?\\s*script", RegexOption.IGNORE_CASE).containsMatchIn(xhtml), xhtml)
            assertFalse(EREIGNIS_ATTRIBUT.containsMatchIn(xhtml), xhtml)
            val js = holen("OEBPS/boese.js")
            assertEquals(HttpStatusCode.NotFound, js.status)
            assertFalse("extern-boese" in js.bodyAsText())
            // Stylesheet und Positionen gehen durch.
            assertEquals(HttpStatusCode.OK, holen("OEBPS/stil.css").status)
            val pos = holen("~readium/positions.json")
            assertEquals(HttpStatusCode.OK, pos.status)
            assertFalse("127.0.0.1" in pos.bodyAsText())
        }
    }

    /**
     * readium 0.11.0 findet Dateien mit `#` im Namen nicht: Es dekodiert `%23` zu `#`, sucht dann aber nach
     * `…%C3%84#.xhtml`, während das Manifest `…%C3%84%23.xhtml` nennt (direkt per curl ebenso). Liber reicht den
     * Href unverändert weiter ([rauteKodiertWieImManifest]). Wird dieser Test rot, kann readium es: dann hier 200
     * erwarten.
     */
    @Test
    fun rauteScheitertAnReadium() {
        val p = liveProxy()
        val datei = epub()
        mitPub(datei, p) {
            assertEquals(HttpStatusCode.NotFound, holen(KAPITEL_HREF).status)
        }
    }

    @Test
    fun rauteKodiertWieImManifest() {
        val datei = epub()
        mitPub(datei, proxy { xhtml("<p/>") }) {
            assertEquals(HttpStatusCode.OK, holen(KAPITEL_HREF).status)
            assertEquals("/webpub/${pubPfad(medien, datei)}/$KAPITEL_HREF", anReadium.single().url.encodedPath)
        }
    }

    @Test
    fun hrefKodierungWieKotlin() {
        val p = liveProxy()
        val datei = epub()
        mitPub(datei, p) {
            assertEquals(KAPITEL_HREF, kapitelHrefLive(holen("manifest.json").bodyAsText()))
        }
    }

    private companion object {
        /** Ein wirksames `on…=`-Attribut (nicht `data-liber-on…=`). */
        val EREIGNIS_ATTRIBUT = Regex("[\\s/\"']on\\w+\\s*=", RegexOption.IGNORE_CASE)
    }
}
