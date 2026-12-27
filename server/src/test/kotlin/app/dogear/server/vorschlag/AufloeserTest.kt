package app.dogear.server.vorschlag

import app.dogear.server.quelle.ShelfmarkClient
import app.dogear.shared.Fund
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AufloeserTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private class MapCache : AufloesungsCache {
        val karte = mutableMapOf<String, Pair<Fund?, Long>>()
        override fun holen(schluessel: String) = karte[schluessel]
        override fun merken(schluessel: String, fund: Fund?) {
            karte[schluessel] = fund to 0L
        }
    }

    private fun buch(id: String, titel: String, autor: String) =
        """{"provider":"hardcover","provider_id":"$id","title":"$titel","authors":["$autor"]}"""

    private var anfragen = 0

    private fun aufloeser(
        cache: AufloesungsCache = MapCache(),
        antwort: String,
        uhr: () -> Long = { 0L },
    ): Aufloeser {
        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            anfragen++
            assertEquals("/api/metadata/search", req.url.encodedPath)
            respond("""{"books":[$antwort]}""", HttpStatusCode.OK, json)
        }
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(handler)))
        return Aufloeser(sm, cache, uhr)
    }

    private val mort = Kandidat("Mort", listOf("Terry Pratchett"), 1987, "openlibrary")

    @Test
    fun findetPerTitelUndAutor() = runTest {
        val a = aufloeser(antwort = buch("1", "Mort Hörbuch Cover", "Anderer") + "," +
            buch("2", "Mort: A Discworld Novel", "Terry Pratchett"))
        val f = assertNotNull(a.fund(mort))
        assertEquals("hardcover:2", f.quelleId)
    }

    @Test
    fun schicktTitelUndAutorMitLeeremQuery() = runTest {
        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            assertEquals("", req.url.parameters["query"])
            assertEquals("Mort", req.url.parameters["title"])
            assertEquals("Terry Pratchett", req.url.parameters["author"])
            assertEquals("5", req.url.parameters["limit"])
            respond("""{"books":[]}""", HttpStatusCode.OK, json)
        }
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(handler)))
        assertNull(Aufloeser(sm, MapCache(), { 0L }).fund(mort))
    }

    @Test
    fun fremderAutorWirdVerworfen() = runTest {
        val a = aufloeser(antwort = buch("1", "Mort", "Jemand Anderes"))
        assertNull(a.fund(mort))
    }

    @Test
    fun ohneTrefferNullUndGemerkt() = runTest {
        val cache = MapCache()
        val a = aufloeser(cache, antwort = "")
        assertNull(a.fund(mort))
        assertEquals(1, anfragen)
        assertNull(a.fund(mort))
        assertEquals(1, anfragen)
        assertEquals(1, cache.karte.size)
    }

    @Test
    fun trefferGemerktUndNachDreissigTagenNeu() = runTest {
        var jetzt = 1_000L
        val cache = object : AufloesungsCache {
            val k = mutableMapOf<String, Pair<Fund?, Long>>()
            override fun holen(schluessel: String) = k[schluessel]
            override fun merken(schluessel: String, fund: Fund?) { k[schluessel] = fund to jetzt }
        }
        val a = aufloeser(cache, antwort = buch("2", "Mort", "Terry Pratchett"), uhr = { jetzt })
        assertNotNull(a.fund(mort))
        assertNotNull(a.fund(mort))
        assertEquals(1, anfragen)
        jetzt += 31L * 24 * 3600 * 1000
        assertNotNull(a.fund(mort))
        assertEquals(2, anfragen)
    }

    @Test
    fun shelfmarkKandidatOhneAufloesen() = runTest {
        val a = aufloeser(antwort = "")
        val fund = Fund("hardcover:9", "Mort", listOf("Terry Pratchett"), null, 1987, null)
        assertEquals(fund, a.fund(Kandidat("Mort", listOf("Terry Pratchett"), 1987, "shelfmark", fund)))
        assertEquals(0, anfragen)
    }

    @Test
    fun kernTitelSchneidetUntertitelAb() {
        assertEquals("der hobbit", kernTitel("Der Hobbit: Oder Hin und zurück"))
        assertEquals("mort", kernTitel("Mort (Discworld #4)"))
        assertEquals("mort", kernTitel("Mort - A Novel"))
        assertEquals("mort", kernTitel("Mort – A Novel"))
        assertEquals("a b", kernTitel("A-B"))
    }

    @Test
    fun ohneAutorNichtAufgeloest() = runTest {
        val a = aufloeser(antwort = buch("1", "Mort", "Terry Pratchett"))
        assertNull(a.fund(Kandidat("Mort", emptyList(), null, "openlibrary")))
        assertEquals(0, anfragen)
    }

    @Test
    fun leererKernTitelNull() = runTest {
        val a = aufloeser(antwort = buch("1", "(Roman)", "Terry Pratchett"))
        assertNull(a.fund(Kandidat("(Roman)", listOf("Terry Pratchett"), null, "openlibrary")))
        assertNull(a.fund(Kandidat(" – ", listOf("Terry Pratchett"), null, "openlibrary")))
        assertEquals(0, anfragen)
    }
}
