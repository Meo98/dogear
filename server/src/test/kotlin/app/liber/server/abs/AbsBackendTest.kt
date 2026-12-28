package app.liber.server.abs

import app.liber.server.Einstellungen
import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Ich
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AbsBackendTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun MockRequestHandleScope.antwort(name: String): HttpResponseData =
        respond(fixture(name), HttpStatusCode.OK, json)

    /** Merkt jeden ABS-Pfad (mit Query), damit die Tests die Aufrufe zählen können. */
    private val pfade = mutableListOf<String>()

    private fun backend(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): Backend {
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine { req ->
            pfade += req.url.encodedPath
            handler(req)
        }))
        // Kein Test hier liest Dateien: der Ordner muss nicht existieren.
        val medien = Paths.get("build/absbackend-test")
        val einst = Einstellungen(port = 0, absUrl = "http://abs.test", medienDir = medien, cacheDir = medien)
        return Backend.abs(abs, einst)
    }

    private val aufrufer = Aufrufer("TEST-TOKEN") { Ich("usr_test0001", "leser") }

    @Test
    fun artIstAbs() {
        assertEquals(BackendArt.ABS, backend { respond("", HttpStatusCode.NotFound) }.art)
    }

    @Test
    fun buecherGleicheAufrufeWieItemsRoh() = runTest {
        val b = backend { req ->
            when (req.url.encodedPath) {
                "/api/libraries" -> antwort("libraries.json")
                "/api/libraries/lib_buecher/items" -> antwort("items.json")
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val buecher = b.bibliothek.buecher(aufrufer)
        assertEquals(listOf("li_cbr", "li_hoerbuch"), buecher.map { it.id })
        // Nur die Buch-Bibliothek, kein /api/me (Fortschritt kommt getrennt), keine Podcasts.
        assertEquals(listOf("/api/libraries", "/api/libraries/lib_buecher/items"), pfade)
    }

    @Test
    fun weiterSortierungAusAbs() = runTest {
        val b = backend { req ->
            when (req.url.encodedPath) {
                "/api/me/items-in-progress" -> {
                    assertEquals("1000", req.url.parameters["limit"])
                    respond(
                        """{"libraryItems":[
                            {"id":"li_b","addedAt":1,"media":{"metadata":{"title":"B"},"ebookFormat":"epub"}},
                            {"id":"li_a","addedAt":2,"media":{"metadata":{"title":"A"},"ebookFormat":"epub"}}
                        ]}""",
                        HttpStatusCode.OK,
                        json,
                    )
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        // Reihenfolge wie von ABS geliefert, ohne Umsortieren.
        assertEquals(listOf("li_b", "li_a"), b.fortschritte.weiter(aufrufer).map { it.id })
        assertEquals(listOf("/api/me/items-in-progress"), pfade)
    }

    @Test
    fun alleOhneItemIdFehlen() = runTest {
        val b = backend { req ->
            when (req.url.encodedPath) {
                "/api/me" -> respond(
                    """{"id":"usr_test0001","username":"leser","mediaProgress":[
                        {"libraryItemId":"li_cbr","ebookProgress":0.37,"lastUpdate":5},
                        {"libraryItemId":null,"progress":0.9,"lastUpdate":6},
                        {"progress":0.1,"lastUpdate":7}
                    ]}""",
                    HttpStatusCode.OK,
                    json,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val staende = b.fortschritte.alle(aufrufer)
        assertEquals(listOf("li_cbr"), staende.map { it.buchId })
        assertEquals(0.37, staende.single().anteil)
        assertEquals(listOf("/api/me"), pfade)
    }

    @Test
    fun anmeldenFalsch401WirdAnmeldungAbgelehnt() = runTest {
        val b = backend { respond("Unauthorized", HttpStatusCode.Unauthorized) }
        assertFailsWith<AnmeldungAbgelehnt> { b.konten.anmelden("leser", "falsch") }
    }

    @Test
    fun anmeldenAbs502BleibtAbsFehler() = runTest {
        val b = backend { respond("Bad Gateway", HttpStatusCode.BadGateway) }
        assertEquals(502, assertFailsWith<AbsFehler> { b.konten.anmelden("leser", "geheim") }.status)
    }

    @Test
    fun anmeldenRichtigLiefertToken() = runTest {
        val b = backend { antwort("login.json") }
        val a = b.konten.anmelden("leser", "geheim")
        assertEquals("TEST-TOKEN", a.token)
        assertEquals(listOf("/login"), pfade)
    }

    @Test
    fun ichGecacht() = runTest {
        val b = backend { req ->
            if (req.url.encodedPath == "/api/me") antwort("me.json") else respond("", HttpStatusCode.NotFound)
        }
        assertEquals(Ich("usr_test0001", "leser"), b.konten.ich("T"))
        assertEquals(Ich("usr_test0001", "leser"), b.konten.ich("T"))
        assertEquals(listOf("/api/me"), pfade)
    }

    @Test
    fun anteilFuerDetail401GehtWeiter502Null() = runTest {
        var status = HttpStatusCode.Unauthorized
        val b = backend { respond("x", status) }
        assertEquals(401, assertFailsWith<AbsFehler> { b.fortschritte.anteilFuerDetail(aufrufer, "li_cbr") }.status)
        status = HttpStatusCode.BadGateway
        assertNull(b.fortschritte.anteilFuerDetail(aufrufer, "li_cbr"))
        // 404 heisst «noch kein Fortschritt».
        status = HttpStatusCode.NotFound
        assertNull(b.fortschritte.anteilFuerDetail(aufrufer, "li_cbr"))
        assertEquals(List(3) { "/api/me/progress/li_cbr" }, pfade)
    }

    @Test
    fun anteilFuerDetailAusProgress() = runTest {
        val b = backend { antwort("progress.json") }
        assertTrue((b.fortschritte.anteilFuerDetail(aufrufer, "li_cbr") ?: 0.0) > 0)
    }

    @Test
    fun suchenWortUndWieVorher() = runTest {
        val b = backend { req ->
            when (req.url.encodedPath) {
                "/api/libraries" -> antwort("libraries.json")
                "/api/libraries/lib_buecher/items" -> respond(
                    """{"results":[
                        {"id":"li_p","addedAt":1,"media":{"metadata":{"title":"Der Process","authorName":"Franz Kafka"},"ebookFormat":"epub"}},
                        {"id":"li_s","addedAt":2,"media":{"metadata":{"title":"Das Schloss","authorName":"Franz Kafka"},"ebookFormat":"epub"}},
                        {"id":"li_r","addedAt":3,"media":{"metadata":{"title":"Die_Stadt","seriesName":"Träumende Bücher #1"},"ebookFormat":"cbr"}}
                    ]}""",
                    HttpStatusCode.OK,
                    json,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        assertEquals(listOf("li_p"), b.bibliothek.suchen(aufrufer, "kafka process").map { it.id })
        assertEquals(listOf("li_p", "li_s"), b.bibliothek.suchen(aufrufer, "KAFKA").map { it.id })
        // Titel mit Unterstrichen und die Reihe zählen mit.
        assertEquals(listOf("li_r"), b.bibliothek.suchen(aufrufer, "stadt träumende").map { it.id })
        assertEquals(6, pfade.size)
        // Nur Satzzeichen: keine Wörter, also auch kein ABS-Aufruf.
        assertEquals(emptyList(), b.bibliothek.suchen(aufrufer, "!?"))
        assertEquals(6, pfade.size)
    }

    @Test
    fun loeschen403IstKeineBerechtigung() = runTest {
        var status = HttpStatusCode.Forbidden
        val b = backend { respond("x", status) }
        assertEquals(false, b.bibliothek.loeschen(aufrufer, "li_cbr"))
        status = HttpStatusCode.OK
        assertEquals(true, b.bibliothek.loeschen(aufrufer, "li_cbr"))
        status = HttpStatusCode.NotFound
        assertEquals(404, assertFailsWith<AbsFehler> { b.bibliothek.loeschen(aufrufer, "li_cbr") }.status)
    }

    @Test
    fun buchUeberItemExpanded() = runTest {
        val b = backend { req ->
            assertEquals("1", req.url.parameters["expanded"])
            if (req.url.encodedPath == "/api/items/li_hoerbuch") antwort("item-hoerbuch.json")
            else respond("", HttpStatusCode.NotFound)
        }
        val buch = b.bibliothek.buch(aufrufer, "li_hoerbuch")
        assertEquals("li_hoerbuch", buch.id)
        assertEquals(3600.5, buch.dauer)
        assertEquals(listOf("/api/items/li_hoerbuch"), pfade)
    }
}
