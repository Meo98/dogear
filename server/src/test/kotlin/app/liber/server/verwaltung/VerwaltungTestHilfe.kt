package app.liber.server.verwaltung

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.SchattenVergleich
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.vorschlag.Aufloeser
import app.liber.server.vorschlag.FluechtigerAufloesungsCache
import app.liber.server.vorschlag.ShelfmarkQuelle
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.server.vorschlag.VorschlagSpeicher
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Paths

/** Gemeinsame Hilfen der Verwaltungstests: ABS und Shelfmark nur als MockEngine, nie das echte ABS. */
internal object VerwaltungTestHilfe {

    val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    fun fixture(name: String): String =
        checkNotNull(VerwaltungTestHilfe::class.java.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    fun MockRequestHandleScope.antwortJson(text: String): HttpResponseData = respond(text, HttpStatusCode.OK, json)

    fun MockRequestHandleScope.antwort(name: String): HttpResponseData = antwortJson(fixture(name))

    /** Standard: Shelfmark nicht erreichbar. */
    val shelfmarkWeg: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
        throw java.io.IOException("Connection refused")
    }

    fun neueDb() = AnfrageDb(Files.createTempDirectory("liber-verwaltung").resolve("liber.db"))

    /**
     * Test-App wie `RoutenTest.mitAbs`, aber mit Verwaltung und frei wählbaren [einst].
     * [uhr] steuert den Rechte-Cache; [adminToken] geht an den Abgleich (darf in der Verwaltung nie auftauchen).
     */
    fun mitAbs(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        einst: Einstellungen = this.einst,
        db: AnfrageDb? = neueDb(),
        uhr: () -> Long = System::currentTimeMillis,
        adminToken: String? = null,
        coverVorschau: CoverVorschau? = null,
        coverUploads: CoverUploads = CoverUploads(),
        schatten: SchattenVergleich? = null,
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val http = AbsClient.httpClient(MockEngine(handler))
        val abs = AbsClient("http://abs.test", http)
        val verwaltung = AbsVerwaltung("http://abs.test", http)
        val rechte = RechteCache(verwaltung, uhr = uhr)
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(shelfmarkWeg)))
        val backend = Backend.abs(abs, einst)
        val speicher = db?.let { VorschlagSpeicher(it) }
        val vorschlaege = VorschlagDienst(
            sm, listOf(ShelfmarkQuelle(sm)), Aufloeser(sm, speicher ?: FluechtigerAufloesungsCache()),
            backend.bibliothek, backend.fortschritte, speicher, db,
        )
        val hintergrund = adminToken?.let { Aufrufer(it, backend.konten::ich) }
        application {
            liber(
                abs, einst, sm, db, db?.let { Abgleich(it, sm, backend.bibliothek, hintergrund) }, vorschlaege,
                verwaltung = verwaltung, rechte = rechte, coverVorschau = coverVorschau, coverUploads = coverUploads,
                schatten = schatten,
            )
        }
        test()
    }
}
