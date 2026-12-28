package app.liber.server.anfrage

import app.liber.server.Einstellungen
import app.liber.server.backend.Backend
import app.liber.server.abs.AbsClient
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Ich
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AbgleichTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val pfad = Files.createTempDirectory("liber-abgleich").resolve("liber.db")

    // IDs aus shelfmark/aktivitaet.json
    private val laedt = "1:https://indexer.test/details/a3"
    private val fertig = "1:https://indexer.test/details/h1"
    private val fehler = "1:https://indexer.test/details/a2"

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource(name)) { "Fixture fehlt: $name" }.readText()

    private fun shelfmark(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
        respond(fixture("/shelfmark/aktivitaet.json"), HttpStatusCode.OK, json)
    }) = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(handler)))

    /** ABS mit einem frisch hinzugefügten Hörbuch «Die Verwandlung» (Ordnername wie aus Shelfmark). */
    private val items = """{"results":[
        {"id":"li_alt","addedAt":1000,"media":{"metadata":{"title":"Die Verwandlung","authorName":"Franz Kafka"},"ebookFormat":"epub"}},
        {"id":"li_neu","addedAt":5000000,"media":{"metadata":{"title":"Die_Verwandlung (Ungekürzt)","authorName":"Kafka, Franz"},"numAudioFiles":2}}
    ]}"""

    private var itemAbrufe = 0

    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    private fun aufrufer(token: String) = Aufrufer(token) { Ich("u", "u") }

    /** Hintergrund-Aufrufer mit dem Admin-Token (früher `adminToken`). */
    private val admin = aufrufer("ADMIN-TOKEN")

    private fun abs(scans: MutableList<String> = mutableListOf()) = Backend.abs(absClient(scans), einst).bibliothek

    private fun absClient(scans: MutableList<String>) = AbsClient(
        "http://abs.test",
        AbsClient.httpClient(MockEngine { req ->
            when {
                req.method == HttpMethod.Post -> { scans += req.url.encodedPath; respond("", HttpStatusCode.OK) }
                req.url.encodedPath == "/api/libraries" -> respond(fixture("/abs/libraries.json"), HttpStatusCode.OK, json)
                req.url.encodedPath == "/api/libraries/lib_buecher/items" -> { itemAbrufe++; respond(items, HttpStatusCode.OK, json) }
                req.url.encodedPath == "/api/me" -> respond(fixture("/abs/me.json"), HttpStatusCode.OK, json)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }),
    )

    @Test
    fun ladenWirdLaedt() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, laedt, jetzt = 4_000_000)
        Abgleich(db, shelfmark(), abs(), hintergrund = null, uhr = { 4_100_000 }).einmal()
        val neu = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.LAEDT, neu.stand)
        assertEquals(0.42, neu.fortschritt)
        db.close()
    }

    @Test
    fun fertigWirdInBibliothekMitBuchId() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.HOERBUCH, fertig, jetzt = 4_000_000)
        val scans = mutableListOf<String>()
        Abgleich(db, shelfmark(), abs(scans), hintergrund = admin, uhr = { 4_100_000 }).einmal()
        val neu = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.IN_BIBLIOTHEK, neu.stand)
        // li_alt war schon vor der Anfrage da und zählt nicht.
        assertEquals("li_neu", neu.buchId)
        assertEquals(listOf("/api/libraries/lib_buecher/scan"), scans)
        db.close()
    }

    @Test
    fun fertigOhneTrefferBleibtFertig() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:9", "Das Schloss", listOf("Franz Kafka"), Art.BUCH, fertig, jetzt = 4_000_000)
        val abgleich = Abgleich(db, shelfmark(), abs(), hintergrund = admin, uhr = { 4_100_000 })
        abgleich.einmal()
        assertEquals(AnfrageStand.FERTIG, db.eigene("u", a.id)!!.stand)
        // Bleibt offen (weiter suchen), bis 24 h vorbei sind.
        assertEquals(listOf(a.id), db.offene(seit = 4_100_000 - Abgleich.SUCHDAUER_MS).map { it.anfrage.id })
        assertEquals(emptyList(), db.offene(seit = 4_100_000 + Abgleich.SUCHDAUER_MS).map { it.anfrage.id })
        db.close()
    }

    @Test
    fun zuordnenMitBenutzerTokenOhneAdmin() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.HOERBUCH, fertig, jetzt = 4_000_000)
        val abgleich = Abgleich(db, shelfmark(), abs(), hintergrund = null, uhr = { 4_100_000 })
        abgleich.einmal()
        assertEquals(AnfrageStand.FERTIG, db.eigene("u", a.id)!!.stand)
        abgleich.zuordnenFuer("u", aufrufer("TEST-TOKEN"))
        assertEquals("li_neu", db.eigene("u", a.id)!!.buchId)
        db.close()
    }

    @Test
    fun fehlschlagWirdUebernommen() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, fehler, jetzt = 4_000_000)
        Abgleich(db, shelfmark(), abs(), hintergrund = null, uhr = { 4_100_000 }).einmal()
        val neu = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.FEHLGESCHLAGEN, neu.stand)
        assertEquals("No book files found in download", neu.meldung)
        assertNull(neu.fortschritt)
        assertTrue(neu.nochmalsMoeglich)
        db.close()
    }

    @Test
    fun abgleichNachNeustart() = runTest {
        // Vor dem «Neustart»: Anfrage angelegt, Server stirbt.
        AnfrageDb(pfad).use { it.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, laedt, jetzt = 4_000_000) }
        // Nach dem Neustart: neue DB-Verbindung, neuer Abgleich, nichts im Speicher.
        val db = AnfrageDb(pfad)
        Abgleich(db, shelfmark(), abs(), hintergrund = null, uhr = { 4_100_000 }).einmal()
        assertEquals(AnfrageStand.LAEDT, db.fuerBenutzer("u").single().stand)
        db.close()
    }

    /** Fängt die Log-Zeilen von [Abgleich] ab, statt sie auszugeben. */
    private fun <T> mitLog(block: () -> T): Pair<T, List<String>> {
        val logger = LoggerFactory.getLogger(Abgleich::class.java) as Logger
        val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }
        val vorher = logger.isAdditive
        logger.isAdditive = false
        logger.addAppender(mitschnitt)
        try {
            return block() to mitschnitt.list.map { it.formattedMessage }
        } finally {
            logger.detachAppender(mitschnitt)
            logger.isAdditive = vorher
        }
    }

    @Test
    fun shelfmarkWegWirftNicht() {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, laedt)
        val (_, log) = mitLog {
            runBlocking { Abgleich(db, shelfmark { throw java.io.IOException("weg") }, abs(), hintergrund = null).einmal() }
        }
        assertEquals(AnfrageStand.WARTET, db.eigene("u", a.id)!!.stand)
        assertEquals(1, log.size)
        assertTrue(log.single().contains("weg"), log.single())
        db.close()
    }

    @Test
    fun verschwundeneAufgabeWirdNachEinerStundeFehlgeschlagen() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, "1:https://indexer.test/details/weg", jetzt = 0)
        var jetzt = Abgleich.VERSCHWUNDEN_MS - 1
        val abgleich = Abgleich(db, shelfmark(), abs(), hintergrund = null, uhr = { jetzt })
        abgleich.einmal()
        assertEquals(AnfrageStand.WARTET, db.eigene("u", a.id)!!.stand)
        // Fällt Shelfmark aus, gilt die Aufgabe nicht als verschwunden.
        jetzt = Abgleich.VERSCHWUNDEN_MS + 1
        Abgleich(db, shelfmark { throw java.io.IOException("weg") }, abs(), hintergrund = null, uhr = { jetzt }).let {
            mitLog { runBlocking { it.einmal() } }
        }
        assertEquals(AnfrageStand.WARTET, db.eigene("u", a.id)!!.stand)
        abgleich.einmal()
        val neu = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.FEHLGESCHLAGEN, neu.stand)
        assertEquals("In Shelfmark nicht mehr gefunden", neu.meldung)
        // Die Aufgabe ist weg: Shelfmark kann sie nicht wiederholen.
        assertEquals(false, neu.nochmalsMoeglich)
        db.close()
    }

    @Test
    fun fertigOhneTrefferBleibtNach24hFertigMitHinweis() = runTest {
        val db = AnfrageDb(pfad)
        // Erneute Anfrage eines längst fertigen Releases: ABS-Eintrag ist älter als die Anfrage.
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.HOERBUCH, fertig, jetzt = 9_000_000)
        var jetzt = 9_100_000L
        val abgleich = Abgleich(db, shelfmark(), abs(), hintergrund = admin, uhr = { jetzt })
        abgleich.einmal()
        assertEquals(AnfrageStand.FERTIG, db.eigene("u", a.id)!!.stand)
        jetzt += Abgleich.SUCHDAUER_MS + 1
        abgleich.einmal()
        val neu = db.eigeneZeile("u", a.id)!!
        // Der Download ist fertig; nur die Zuordnung fehlt. Kein Fehlschlag, kein «Nochmals».
        assertEquals(AnfrageStand.FERTIG, neu.anfrage.stand)
        assertEquals("Nicht automatisch gefunden – bitte in der Bibliothek suchen", neu.anfrage.meldung)
        assertEquals(false, neu.anfrage.nochmalsMoeglich)
        assertEquals(Ursache.NICHT_ZUGEORDNET, neu.ursache)
        // Wird nicht mehr verfolgt und später nicht nochmals angefasst.
        assertEquals(emptyList(), db.offene(seit = 0).map { it.anfrage.id })
        jetzt += Abgleich.SUCHDAUER_MS + 1
        abgleich.einmal()
        assertEquals(neu.aktualisiert, db.eigeneZeile("u", a.id)!!.aktualisiert)
        db.close()
    }

    @Test
    fun zuordnenFuerHoechstensEinmalProMinute() = runTest {
        val db = AnfrageDb(pfad)
        db.anlegen("u", "hardcover:9", "Das Schloss", listOf("Franz Kafka"), Art.BUCH, fertig, jetzt = 4_000_000)
        db.aktualisieren(1, AnfrageStand.FERTIG, null, null, null, jetzt = 4_000_000)
        var jetzt = 4_100_000L
        val abgleich = Abgleich(db, shelfmark(), abs(), hintergrund = null, uhr = { jetzt })
        abgleich.zuordnenFuer("u", aufrufer("TEST-TOKEN"))
        abgleich.zuordnenFuer("u", aufrufer("TEST-TOKEN"))
        assertEquals(1, itemAbrufe)
        jetzt += 60_001
        abgleich.zuordnenFuer("u", aufrufer("TEST-TOKEN"))
        assertEquals(2, itemAbrufe)
        // Mit Admin-Token ordnet der Hintergrund zu; der Abruf der Liste lädt ABS nie.
        val mitAdmin = Abgleich(db, shelfmark(), abs(), hintergrund = admin, uhr = { jetzt })
        mitAdmin.zuordnenFuer("u", aufrufer("TEST-TOKEN"))
        assertEquals(2, itemAbrufe)
        db.close()
    }

    @Test
    fun titelNormalisiert() {
        assertEquals("die verwandlung", normalisiert("Die_Verwandlung!"))
        assertEquals("kafka s process", normalisiert("  Kafka's — Process. "))
    }

    @Test
    fun shelfmarkMeldungOhneLinks() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, fehler, jetzt = 4_000_000)
        val sm = shelfmark {
            respond(
                """{"status":{"error":{"$fehler":{"id":"$fehler","progress":0,"status_message":"Indexer https://indexer.test/api?apikey=GEHEIM antwortet nicht"}}}}""",
                HttpStatusCode.OK, json,
            )
        }
        val abgleich = Abgleich(db, sm, abs(), hintergrund = null, uhr = { 4_100_000 })
        abgleich.einmal()
        val neu = db.eigeneZeile("u", a.id)!!
        assertEquals("Indexer [Link entfernt] antwortet nicht", neu.anfrage.meldung)
        db.close()
    }
}
