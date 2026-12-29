package app.liber.server.verwaltung.anbieter

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.NichtVerfuegbar
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnbieterTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/anbieter/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    /** Mitschnitt aller Logs (Wurzel-Logger), damit kein Geheimnis unbemerkt hineinrutscht. */
    private val wurzel = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    private val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }.also { wurzel.addAppender(it) }

    @AfterTest
    fun aufraeumen() {
        wurzel.detachAppender(mitschnitt)
    }

    private val anfragen = mutableListOf<HttpRequestData>()

    private fun http(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        anbieterHttp(MockEngine { req -> anfragen += req; handler(req) })

    private fun neueDb() = AnfrageDb(Files.createTempDirectory("liber-anbieter").resolve("liber.db"))

    private var jetzt = 1_800_000_000_000L
    private val uhr = { jetzt }

    private fun dienst(vararg anbieter: Anbieter) = AnbieterDienst(anbieter.toList(), AnbieterCache(neueDb(), uhr), uhr)

    @Test
    fun openLibraryFelder() = runBlocking<Unit> {
        val ol = OpenLibraryAnbieter(http { respond(fixture("openlibrary.json"), HttpStatusCode.OK, json) }, basis = "https://ol.test")
        assertEquals("openlibrary", ol.name)
        val t = ol.suchen("Die Glasbrücke", "Erika Testfeld")

        val url = anfragen.single().url
        assertEquals("ol.test", url.host)
        assertEquals("/search.json", url.encodedPath)
        assertEquals("Die Glasbrücke", url.parameters["title"])
        assertEquals("Erika Testfeld", url.parameters["author"])
        assertEquals("20", url.parameters["limit"])
        assertEquals("key,title,subtitle,author_name,first_publish_year,isbn,cover_i", url.parameters["fields"])
        // Generischer User-Agent: nur Name und Version.
        assertTrue(anfragen.single().headers[HttpHeaders.UserAgent]!!.matches(Regex("""Liber/\S+""")))

        // Ein Dokument ohne Titel fällt weg.
        assertEquals(2, t.size)
        val a = t[0]
        assertEquals("Die Glasbrücke", a.titel)
        assertEquals("Roman", a.untertitel)
        assertEquals(listOf("Erika Testfeld", "Jon Beispiel"), a.autoren)
        assertEquals("2011", a.jahr)
        assertEquals("9783000000001", a.isbn)
        assertEquals("https://covers.openlibrary.org/b/id/12345-L.jpg", a.coverUrl)
        assertTrue(a.coverSpeicherbar)
        // Jahr als Text statt Zahl: trotzdem gelesen; ohne cover_i kein Cover.
        assertEquals("2014", t[1].jahr)
        assertNull(t[1].coverUrl)
    }

    @Test
    fun googleOhneUndMitKey() = runBlocking<Unit> {
        val ohne = GoogleBooksAnbieter(http { respond(fixture("google.json"), HttpStatusCode.OK, json) }, key = null, basis = "https://g.test")
        assertEquals("google", ohne.name)
        val t = ohne.suchen("Das Uhrwerk", "Mara Probst")
        val url = anfragen.single().url
        assertEquals("/books/v1/volumes", url.encodedPath)
        assertEquals("intitle:Das Uhrwerk inauthor:Mara Probst", url.parameters["q"])
        assertEquals("20", url.parameters["maxResults"])
        assertNull(url.parameters["key"])

        assertEquals(2, t.size)
        val a = t[0]
        assertEquals("Das Uhrwerk der Möwen", a.titel)
        assertEquals("Eine Erzählung", a.untertitel)
        assertEquals(listOf("Mara Probst"), a.autoren)
        assertEquals("2019", a.jahr)
        assertEquals("9783000000025", a.isbn)
        assertEquals("Ein erfundenes Buch.\nZweite Zeile & mehr.", a.beschreibung)
        assertEquals("https://books.google.com/books/content?id=beispiel1&zoom=1", a.coverUrl)
        // Falsche Typen (Autor als Text, Jahr als Zahl) brechen nichts; fremder Cover-Host fällt weg.
        assertEquals("2020", t[1].jahr)
        assertNull(t[1].coverUrl)

        // Mit Key: im Query, aber in keiner Fehlermeldung und keinem Log.
        val key = "AIzaTEST-geheim-0123456789"
        anfragen.clear()
        val mit = GoogleBooksAnbieter(http { respond(fixture("google.json"), HttpStatusCode.OK, json) }, key = key, basis = "https://g.test")
        mit.suchen("Das Uhrwerk", "")
        assertEquals(key, anfragen.single().url.parameters["key"])
        assertEquals("intitle:Das Uhrwerk", anfragen.single().url.parameters["q"])

        for (fehlerhaft in listOf<suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>(
            { respond("kaputt ${it.url}", HttpStatusCode.InternalServerError) },
            { throw java.io.IOException("Verbindung zu ${it.url} abgebrochen") },
            { respond("<html>${it.url}</html>", HttpStatusCode.OK, json) },
        )) {
            val d = dienst(GoogleBooksAnbieter(http(fehlerhaft), key = key, basis = "https://g.test"))
            val e = assertFailsWith<AnbieterFehler> { d.suchen("google", "Neu ${System.nanoTime()}", "") }
            var ursache: Throwable? = e
            while (ursache != null) {
                assertFalse(ursache.toString().contains(key), "Key in Fehlermeldung: $ursache")
                assertFalse(ursache.stackTraceToString().contains(key))
                ursache = ursache.cause
            }
        }
        assertTrue(mitschnitt.list.isNotEmpty(), "Fehler werden geloggt")
        for (ev in mitschnitt.list) {
            assertFalse(ev.formattedMessage.contains(key), "Key im Log: ${ev.formattedMessage}")
            assertFalse(ev.throwableProxy?.message.orEmpty().contains(key), "Key im Log-Fehler")
        }
    }

    @Test
    fun audibleFelder() = runBlocking<Unit> {
        val au = AudibleAnbieter(http { respond(fixture("audible.json"), HttpStatusCode.OK, json) })
        assertEquals("audible", au.name)
        val t = au.suchen("Der Leuchtturm", "Lena Muster")
        val url = anfragen.single().url
        assertEquals("api.audible.de", url.host)
        assertEquals("/1.0/catalog/products", url.encodedPath)
        assertEquals("10", url.parameters["num_results"])
        assertEquals("Relevance", url.parameters["products_sort_by"])
        assertEquals("Der Leuchtturm", url.parameters["title"])
        assertEquals("Lena Muster", url.parameters["author"])
        assertEquals("contributors,product_desc,product_attrs,media,series", url.parameters["response_groups"])
        assertEquals("500", url.parameters["image_sizes"])

        assertEquals(2, t.size)
        val a = t[0]
        assertEquals("Der Leuchtturm aus Papier", a.titel)
        assertEquals("Teil 2 der Küstensaga", a.untertitel)
        assertEquals(listOf("Lena Muster"), a.autoren)
        assertEquals(listOf("Tom Sprechmann", "Ida Stimme"), a.sprecher)
        assertEquals("Küstensaga", a.reihe)
        assertEquals("2", a.reihenNummer)
        assertEquals("2021", a.jahr)
        assertEquals("B0TEST0001", a.asin)
        assertEquals("Ein erfundenes Hörbuch.\nMit zwei Absätzen.", a.beschreibung)
        assertEquals("https://m.media-amazon.com/images/I/beispiel._SL500_.jpg", a.coverUrl)
        assertTrue(a.coverSpeicherbar)
        assertEquals("2022", t[1].jahr)
        assertNull(t[1].reihe)

        // Die Region ist eine eigene Einstellung; eine unbekannte bricht ab.
        assertFailsWith<IllegalArgumentException> { AudibleAnbieter(http { error("nie") }, region = "evil.example/") }
    }

    @Test
    fun itunesCoverNichtSpeicherbar() = runBlocking<Unit> {
        val it = ItunesAnbieter(http { respond(fixture("itunes.json"), HttpStatusCode.OK, json) }, basis = "https://i.test")
        assertEquals("itunes", it.name)
        val t = it.suchen("Sternenstaub", "Pia Erfunden").single()
        val url = anfragen.single().url
        assertEquals("/search", url.encodedPath)
        assertEquals("Sternenstaub Pia Erfunden", url.parameters["term"])
        assertEquals("audiobook", url.parameters["entity"])
        assertEquals("audiobook", url.parameters["media"])
        assertEquals("de", url.parameters["country"])
        assertEquals("20", url.parameters["limit"])

        assertEquals("Sternenstaub für Anfänger", t.titel)
        assertEquals(listOf("Pia Erfunden"), t.autoren)
        assertEquals("2018", t.jahr)
        assertEquals("Ein erfundenes Hörbuch \nmit Umbruch.", t.beschreibung)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Music/beispiel/100x100bb.jpg", t.coverUrl)
        assertFalse(t.coverSpeicherbar)
    }

    @Test
    fun userAgentOhnePersoenlicheMerkmale() = runBlocking<Unit> {
        ItunesAnbieter(http { respond(fixture("itunes.json"), HttpStatusCode.OK, json) }, basis = "https://i.test").suchen("T", "")
        for (ua in listOf(ANBIETER_USER_AGENT, anfragen.single().headers[HttpHeaders.UserAgent]!!)) {
            assertFalse(ua.contains("github", ignoreCase = true), ua)
            assertFalse(ua.contains("Meo98", ignoreCase = true), ua)
            assertTrue(ua.matches(Regex("""Liber/[0-9A-Za-z.+-]+""")), ua)
        }
    }

    @Test
    fun cacheDreissigTage() = runBlocking<Unit> {
        val d = dienst(OpenLibraryAnbieter(http { respond(fixture("openlibrary.json"), HttpStatusCode.OK, json) }))
        val erst = d.suchen("openlibrary", "Die Glasbrücke", "Erika Testfeld")
        assertEquals(1, anfragen.size)
        // Gleiche Suche, nur anders geschrieben: aus dem Cache, ohne HTTP.
        jetzt += 29L * 24 * 3600 * 1000
        assertEquals(erst, d.suchen("openlibrary", "  die glasbrücke!", "ERIKA  Testfeld"))
        assertEquals(1, anfragen.size)
        // Nach 31 Tagen wieder beim Anbieter.
        jetzt += 2L * 24 * 3600 * 1000
        assertEquals(erst, d.suchen("openlibrary", "Die Glasbrücke", "Erika Testfeld"))
        assertEquals(2, anfragen.size)

        // Aufräumen löscht nur Abgelaufenes.
        val db = neueDb()
        val cache = AnbieterCache(db, uhr)
        cache.ablegen("openlibrary", "alt", erst)
        jetzt += 31L * 24 * 3600 * 1000
        cache.ablegen("openlibrary", "neu", erst)
        assertEquals(1, cache.aufraeumen())
        assertNull(cache.holen("openlibrary", "alt"))
        assertEquals(erst, cache.holen("openlibrary", "neu"))
        assertEquals("die glasbrücke\u0000erika testfeld", AnbieterCache.schluessel(" Die Glasbrücke!", "Erika Testfeld"))
    }

    @Test
    fun backoffBei429() = runBlocking<Unit> {
        var status = HttpStatusCode.TooManyRequests
        var kopf = headersOf(HttpHeaders.RetryAfter, "120")
        val ol = OpenLibraryAnbieter(http {
            if (status == HttpStatusCode.OK) respond(fixture("openlibrary.json"), status, json)
            else respond("", status, kopf)
        })
        val d = dienst(ol)
        suspend fun suche(n: Int) = d.suchen("openlibrary", "Titel $n", "")

        assertEquals(ANBIETER_BREMST, assertFailsWith<NichtVerfuegbar> { suche(1) }.message)
        assertEquals(1, anfragen.size)
        jetzt += 60_000
        assertEquals(ANBIETER_BREMST, assertFailsWith<NichtVerfuegbar> { suche(2) }.message)
        assertEquals(1, anfragen.size, "im Backoff kein HTTP")
        jetzt += 61_000
        status = HttpStatusCode.OK
        assertEquals(2, suche(3).size)
        assertEquals(2, anfragen.size)

        // Ohne Retry-After: 15 min, beim nächsten Mal 30 min; 403 zählt wie 429.
        status = HttpStatusCode.Forbidden
        kopf = headersOf()
        assertFailsWith<NichtVerfuegbar> { suche(4) }
        jetzt += 14 * 60_000
        assertFailsWith<NichtVerfuegbar> { suche(5) }
        assertEquals(3, anfragen.size)
        jetzt += 61_000
        status = HttpStatusCode.TooManyRequests
        assertFailsWith<NichtVerfuegbar> { suche(6) }
        assertEquals(4, anfragen.size)
        jetzt += 29 * 60_000
        assertFailsWith<NichtVerfuegbar> { suche(7) }
        assertEquals(4, anfragen.size, "zweites Mal 30 min")
        jetzt += 61_000
        status = HttpStatusCode.OK
        assertEquals(2, suche(8).size)
        assertEquals(5, anfragen.size)

        // Der Backoff gilt nur für diesen Anbieter; ein Cache-Treffer kommt auch während des Backoffs.
        status = HttpStatusCode.TooManyRequests
        kopf = headersOf(HttpHeaders.RetryAfter, "600")
        assertFailsWith<NichtVerfuegbar> { suche(9) }
        assertEquals(2, suche(8).size)
        assertEquals(6, anfragen.size)
    }

    @Test
    fun kaputteAntwortWirdFehler() = runBlocking<Unit> {
        val dreiMb = "{\"docs\":[" + " ".repeat(3 * 1024 * 1024) + "]}"
        val faelle = listOf<Pair<String, suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>>(
            "HTML" to { respond("<!doctype html><html><body>Wartung</body></html>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html")) },
            "3 MB" to { respond(dreiMb, HttpStatusCode.OK, json) },
            "500" to { respond("{}", HttpStatusCode.InternalServerError, json) },
            "302" to { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://anderswo.test/")) },
            "Liste" to { respond("[1,2,3]", HttpStatusCode.OK, json) },
        )
        for ((name, handler) in faelle) {
            anfragen.clear()
            val d = dienst(OpenLibraryAnbieter(http(handler), basis = "https://ol.test"))
            val e = assertFailsWith<AnbieterFehler>(name) { d.suchen("openlibrary", "Titel", "Autor") }
            if (name == "500") assertEquals(500, e.status)
            // Keiner Weiterleitung gefolgt.
            assertEquals(1, anfragen.size, name)
        }

        // 200-KB-Beschreibung mit Steuerzeichen: gekürzt und bereinigt.
        val lang = "Anfang\u0000\u0007‮" + "x".repeat(200 * 1024)
        val body = """{"products":[{"title":"Ti\u0001tel","publisher_summary":${kotlinx.serialization.json.JsonPrimitive(lang)}}]}"""
        val d = dienst(AudibleAnbieter(http { respond(body, HttpStatusCode.OK, json) }, basis = "https://au.test"))
        val t = d.suchen("audible", "Titel", "").single()
        assertEquals("Titel", t.titel)
        val b = t.beschreibung!!
        assertTrue(b.length <= 20_000, "gekürzt auf 20000, ist ${b.length}")
        assertTrue(b.startsWith("Anfangx"))
        assertTrue(b.none { Character.isISOControl(it) || it == '‮' })
    }
}
