package app.liber.server.backend

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backendBauen
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.NativeDienst
import app.liber.server.bibliothek.TestMedien
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** E19: Admins lesen aus der eigenen Bibliothek, alle anderen Konten je Anfrage über ABS (statt 403). */
class HybridTest {
    private val ordner: Path = Files.createTempDirectory("liber-hybrid")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecher: Path = Files.createDirectories(medien.resolve("buecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val einst = Einstellungen(
        0, "http://abs.test", medien, ordner.resolve("cache"),
        stateDir = ordner.resolve("state"), backend = BackendArt.NATIV,
    )
    private val abs = FakeAbs(
        benutzer = mapOf("TOKEN-ADMIN" to ("usr_admin" to "admin"), "TOKEN-LESER" to ("usr_leser" to "leser")),
        items = mapOf("li_abs" to "Aus Audiobookshelf"),
    )
    private val istAdmin: suspend (String) -> Boolean = { it == "TOKEN-ADMIN" }
    private val dienst: NativeDienst
    private val backend: Backend

    init {
        TestMedien.epub(buecher.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
        dienst = NativeDienst(BibliothekDb(anfrageDb), einst, scope, istAdmin)
        runBlocking { dienst.scanner.vollscan() }
        backend = hybridBauen(backendBauen(einst, abs.client, dienst) { NativFortschritte(abs.client, it.db) }, abs.client, einst, istAdmin)
    }

    @AfterTest
    fun aufraeumen() {
        scope.cancel()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }))

    private fun mitServer(block: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) = testApplication {
        application { liber(backend, einst, shelfmark, null, null) }
        block()
    }

    private fun titel(text: String) = LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), text).map { it.titel }

    @Test
    fun adminNativLeserUeberAbs() = mitServer {
        val alsAdmin = client.get("/api/bibliothek") { bearerAuth("TOKEN-ADMIN") }
        assertEquals(HttpStatusCode.OK, alsAdmin.status, alsAdmin.bodyAsText())
        assertEquals(listOf("Das Leuchtfeuer"), titel(alsAdmin.bodyAsText()))
        assertTrue(abs.anfragen.none { it.first == "TOKEN-ADMIN" && it.second.contains("/api/libraries") }, "Admin: nicht über ABS")

        val alsLeser = client.get("/api/bibliothek") { bearerAuth("TOKEN-LESER") }
        assertEquals(HttpStatusCode.OK, alsLeser.status, alsLeser.bodyAsText())
        assertEquals(listOf("Aus Audiobookshelf"), titel(alsLeser.bodyAsText()))
        assertTrue(abs.anfragen.any { it.first == "TOKEN-LESER" && it.second == "GET /api/libraries/lib/items" })

        // Auch Suche und Einzelbuch je Aufrufer.
        val suche = client.get("/api/suche?q=audiobookshelf") { bearerAuth("TOKEN-LESER") }
        assertEquals(HttpStatusCode.OK, suche.status, suche.bodyAsText())
        assertTrue(suche.bodyAsText().contains("Aus Audiobookshelf"))
        assertEquals(HttpStatusCode.OK, client.get("/api/buch/li_abs") { bearerAuth("TOKEN-LESER") }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/buch/li_abs") { bearerAuth("TOKEN-ADMIN") }.status)
    }

    @Test
    fun falschesTokenBleibt401() = mitServer {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek") { bearerAuth("TOKEN-FALSCH") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek").status)
    }

    @Test
    fun fortschrittJeAufrufer() = mitServer {
        // Der Leser schreibt über ABS mit seinem eigenen Token.
        val r = client.put("/api/buch/li_abs/fortschritt") {
            bearerAuth("TOKEN-LESER")
            contentType(ContentType.Application.Json)
            setBody("""{"anteil":0.3,"locator":"L"}""")
        }
        assertEquals(HttpStatusCode.NoContent, r.status, r.bodyAsText())
        assertEquals(listOf("TOKEN-LESER" to "li_abs"), abs.patches.map { it.first to it.second })
        assertNotNull(abs.fortschritt["usr_leser" to "li_abs"])
        // Der Admin schreibt für ein Buch ohne ABS-Gegenstück lokal.
        val lokal = dienst.db.zeilen().single().buch.id
        val a = client.put("/api/buch/$lokal/fortschritt") {
            bearerAuth("TOKEN-ADMIN")
            contentType(ContentType.Application.Json)
            setBody("""{"anteil":0.6,"locator":"K"}""")
        }
        assertEquals(HttpStatusCode.NoContent, a.status, a.bodyAsText())
        assertEquals(0.6, dienst.db.lokalerFortschritt("usr_admin", lokal)?.anteil)
        val weiter = client.get("/api/weiter") { bearerAuth("TOKEN-ADMIN") }
        assertEquals(listOf("Das Leuchtfeuer"), titel(weiter.bodyAsText()))
        assertEquals(listOf(0.6), LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), weiter.bodyAsText()).map { it.fortschritt })
        assertEquals(listOf("Aus Audiobookshelf"), titel(client.get("/api/weiter") { bearerAuth("TOKEN-LESER") }.bodyAsText()))
    }

    @Test
    fun absBackendBleibtUnveraendert() {
        val nurAbs = backendBauen(einst.copy(backend = BackendArt.ABS), abs.client, dienst)
        assertSame(nurAbs, hybridBauen(nurAbs, abs.client, einst, istAdmin))
    }
}
