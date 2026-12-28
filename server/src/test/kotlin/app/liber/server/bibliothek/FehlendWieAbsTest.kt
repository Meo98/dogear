package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Fix-Welle C (Prüfpunkt `BibliothekDb.alle()`): Wie unter ABS (0.8.0, `isMissing`) bleiben fehlende Bücher in
 * der Liste und tragen `fehlt = true`; weder der ABS-Weg noch die eigene Bibliothek verstecken sie.
 */
class FehlendWieAbsTest {
    private val ordner: Path = Files.createTempDirectory("liber-fehlend")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val admin = Aufrufer("TEST-TOKEN") { Ich("u1", "leser1") }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    @Test
    fun nativZeigtFehlendeMitMarke() = runBlocking {
        val pfad = Files.createDirectories(ordner.resolve("buecher"))
        val wurzel = db.wurzel(pfad, WurzelArt.BUECHER)
        TestMedien.epub(pfad.resolve("Bleibt.epub"), titel = "Bleibt")
        TestMedien.epub(pfad.resolve("Weg.epub"), titel = "Weg")
        val cover = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
        val scanner = Scanner(db, listOf(wurzel), Extraktion(), cover)
        scanner.vollscan()
        Files.delete(pfad.resolve("Weg.epub"))
        assertEquals(1, scanner.vollscan().fehlt)

        val bib = NativeBibliothek(db, listOf(wurzel), cover, scanner, istAdmin = { true })
        val liste = bib.buecher(admin).associate { it.titel to it.fehlt }
        assertEquals(mapOf("Bleibt" to false, "Weg" to true), liste)
    }

    @Test
    fun absZeigtFehlendeMitMarke() = runBlocking {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val bibliotheken = checkNotNull(javaClass.getResource("/abs/libraries.json")).readText()
        val abs = AbsClient(
            "http://abs.test",
            AbsClient.httpClient(MockEngine { req ->
                when (req.url.encodedPath) {
                    "/api/libraries" -> respond(bibliotheken, HttpStatusCode.OK, json)
                    "/api/libraries/lib_buecher/items" -> respond(
                        """{"results":[{"id":"li_da","media":{"metadata":{"title":"Bleibt"},"ebookFormat":"epub"}},""" +
                            """{"id":"li_weg","isMissing":true,"media":{"metadata":{"title":"Weg"},"ebookFormat":"epub"}}]}""",
                        HttpStatusCode.OK, json,
                    )
                    else -> respond("", HttpStatusCode.NotFound)
                }
            }),
        )
        val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))
        val liste = Backend.abs(abs, einst).bibliothek.buecher(admin).associate { it.titel to it.fehlt }
        assertEquals(mapOf("Bleibt" to false, "Weg" to true), liste)
    }
}
