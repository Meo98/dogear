package app.liber.server.vorschlag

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
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenLibraryQuelleTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/openlibrary/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun docs(vararg titel: String): String =
        titel.joinToString(",", """{"numFound":${titel.size},"docs":[""", "]}") {
            """{"key":"/works/$it","title":"$it","author_name":["Autor $it"],"first_publish_year":2000}"""
        }

    private val krimi = GENRES.first { it.schluessel == "krimi" }
    private val fantasy = GENRES.first { it.schluessel == "fantasy" }

    private fun quelle(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        OpenLibraryQuelle("https://ol.test", OpenLibraryQuelle.httpClient(MockEngine(handler)), takt = 0)

    @Test
    fun deutschZuerstDannAufgefuellt() = runTest {
        val q = quelle { req ->
            if (req.url.parameters["language"] == "ger") respond(docs("D1", "D2"), HttpStatusCode.OK, json)
            else respond(docs("E1", "E2", "E3", "E4", "E5", "E6", "E7", "E8", "E9", "E10"), HttpStatusCode.OK, json)
        }
        val k = q.beliebtIn(fantasy, "ger", 10)
        assertEquals(10, k.size)
        assertEquals(listOf("D1", "D2"), k.take(2).map { it.titel })
        assertEquals("E1", k[2].titel)
        assertTrue(k.all { it.quelle == "openlibrary" && it.fund == null })
        assertEquals(listOf("Autor D1"), k[0].autoren)
        assertEquals(2000, k[0].jahr)
    }

    @Test
    fun ohneSpracheNurEinLaufOhneLanguage() = runTest {
        val q = quelle { req ->
            assertNull(req.url.parameters["language"])
            respond(docs("A", "B"), HttpStatusCode.OK, json)
        }
        assertEquals(2, q.beliebtIn(fantasy, null, 10).size)
    }

    @Test
    fun schicktSortTrendingUndSubject() = runTest {
        val gesehen = mutableListOf<HttpRequestData>()
        val q = quelle { req ->
            gesehen += req
            respond(fixture("suche-kriminalroman-ger.json"), HttpStatusCode.OK, json)
        }
        val k = q.beliebtIn(krimi, "ger", 6)
        assertEquals(6, k.size)
        assertEquals("Das grobmaschige Netz", k[3].titel)
        assertEquals(listOf("Håkan Nesser"), k[3].autoren)
        // Zuerst beide Themen deutsch (Kriminalroman, mystery); 6 Treffer je Lauf reichen schon aus.
        val erste = gesehen.first()
        assertEquals("/search.json", erste.url.encodedPath)
        assertEquals("Kriminalroman", erste.url.parameters["subject"])
        assertEquals("ger", erste.url.parameters["language"])
        assertEquals("trending", erste.url.parameters["sort"])
        assertEquals("6", erste.url.parameters["limit"])
        assertEquals("key,title,author_name,first_publish_year", erste.url.parameters["fields"])
        assertEquals("mystery", gesehen[1].url.parameters["subject"])
    }

    @Test
    fun themenReihumGemischt() = runTest {
        val q = quelle { req ->
            when (req.url.parameters["subject"]) {
                "Kriminalroman" -> respond(docs("K1", "K2"), HttpStatusCode.OK, json)
                else -> respond(docs("M1", "M2"), HttpStatusCode.OK, json)
            }
        }
        assertEquals(listOf("K1", "M1", "K2", "M2"), q.beliebtIn(krimi, "ger", 4).map { it.titel })
    }

    @Test
    fun userAgentOhneKontakt() = runTest {
        val version = checkNotNull(System.getProperty("liber.projektVersion")) { "Projektversion fehlt" }
        val q = quelle { req ->
            assertEquals("Liber/$version (self-hosted)", req.headers[HttpHeaders.UserAgent])
            respond(docs("A"), HttpStatusCode.OK, json)
        }
        q.beliebtIn(fantasy, "ger", 5)
    }

    @Test
    fun fehlerWirftQuellenFehler() = runTest {
        val q = quelle { respond("kaputt", HttpStatusCode.InternalServerError) }
        assertFailsWith<QuellenFehler> { q.beliebtIn(fantasy, "ger", 5) }
        val weg = quelle { throw java.io.IOException("weg") }
        assertFailsWith<QuellenFehler> { weg.beliebtIn(fantasy, "ger", 5) }
    }

    @Test
    fun dubletteAusDeutschUndOhneSpracheNurEinmal() = runTest {
        val q = quelle { respond(docs("A", "B"), HttpStatusCode.OK, json) }
        assertEquals(listOf("A", "B"), q.beliebtIn(fantasy, "ger", 5).map { it.titel })
    }

    @Test
    fun hoechstensEineAnfrageProSekunde() = runTest {
        val zeiten = mutableListOf<Long>()
        val q = OpenLibraryQuelle(
            "https://ol.test",
            OpenLibraryQuelle.httpClient(MockEngine { _ ->
                zeiten += testScheduler.currentTime
                respond(docs("A"), HttpStatusCode.OK, json)
            }),
            uhr = { testScheduler.currentTime },
        )
        // Krimi hat 2 Themen: deutsch 2 Anfragen, dann (zu wenig) ohne Sprache nochmals 2.
        q.beliebtIn(krimi, "ger", 10)
        assertEquals(4, zeiten.size)
        assertEquals(listOf(1_000L, 1_000L, 1_000L), zeiten.zipWithNext { a, b -> b - a })
    }
}
