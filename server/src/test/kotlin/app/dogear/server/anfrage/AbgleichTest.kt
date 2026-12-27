package app.dogear.server.anfrage

import app.dogear.server.abs.AbsClient
import app.dogear.server.quelle.ShelfmarkClient
import app.dogear.shared.AnfrageStand
import app.dogear.shared.Art
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AbgleichTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val pfad = Files.createTempDirectory("dogear-abgleich").resolve("dogear.db")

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

    private fun abs(scans: MutableList<String> = mutableListOf()) = AbsClient(
        "http://abs.test",
        AbsClient.httpClient(MockEngine { req ->
            when {
                req.method == HttpMethod.Post -> { scans += req.url.encodedPath; respond("", HttpStatusCode.OK) }
                req.url.encodedPath == "/api/libraries" -> respond(fixture("/abs/libraries.json"), HttpStatusCode.OK, json)
                req.url.encodedPath == "/api/libraries/lib_buecher/items" -> respond(items, HttpStatusCode.OK, json)
                req.url.encodedPath == "/api/me" -> respond(fixture("/abs/me.json"), HttpStatusCode.OK, json)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }),
    )

    @Test
    fun ladenWirdLaedt() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, laedt, jetzt = 4_000_000)
        Abgleich(db, shelfmark(), abs(), adminToken = null, uhr = { 4_100_000 }).einmal()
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
        Abgleich(db, shelfmark(), abs(scans), adminToken = "ADMIN-TOKEN", uhr = { 4_100_000 }).einmal()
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
        val abgleich = Abgleich(db, shelfmark(), abs(), adminToken = "ADMIN-TOKEN", uhr = { 4_100_000 })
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
        val abgleich = Abgleich(db, shelfmark(), abs(), adminToken = null, uhr = { 4_100_000 })
        abgleich.einmal()
        assertEquals(AnfrageStand.FERTIG, db.eigene("u", a.id)!!.stand)
        abgleich.zuordnenFuer("u", "TEST-TOKEN")
        assertEquals("li_neu", db.eigene("u", a.id)!!.buchId)
        db.close()
    }

    @Test
    fun fehlschlagWirdUebernommen() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, fehler, jetzt = 4_000_000)
        Abgleich(db, shelfmark(), abs(), adminToken = null, uhr = { 4_100_000 }).einmal()
        val neu = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.FEHLGESCHLAGEN, neu.stand)
        assertEquals("No book files found in download", neu.meldung)
        assertNull(neu.fortschritt)
        db.close()
    }

    @Test
    fun abgleichNachNeustart() = runTest {
        // Vor dem «Neustart»: Anfrage angelegt, Server stirbt.
        AnfrageDb(pfad).use { it.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.BUCH, laedt, jetzt = 4_000_000) }
        // Nach dem Neustart: neue DB-Verbindung, neuer Abgleich, nichts im Speicher.
        val db = AnfrageDb(pfad)
        Abgleich(db, shelfmark(), abs(), adminToken = null, uhr = { 4_100_000 }).einmal()
        assertEquals(AnfrageStand.LAEDT, db.fuerBenutzer("u").single().stand)
        db.close()
    }

    @Test
    fun shelfmarkWegWirftNicht() = runTest {
        val db = AnfrageDb(pfad)
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", emptyList(), Art.BUCH, laedt)
        Abgleich(db, shelfmark { throw java.io.IOException("weg") }, abs(), adminToken = null).einmal()
        assertEquals(AnfrageStand.WARTET, db.eigene("u", a.id)!!.stand)
        db.close()
    }

    @Test
    fun titelNormalisiert() {
        assertEquals("die verwandlung", normalisiert("Die_Verwandlung!"))
        assertEquals("kafka s process", normalisiert("  Kafka's — Process. "))
    }
}
