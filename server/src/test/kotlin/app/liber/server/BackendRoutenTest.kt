package app.liber.server

import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Fortschritte
import app.liber.server.backend.Herkunft
import app.liber.server.backend.Konten
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.ApplicationCall
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Routen gegen ein Fake-[Backend] aus Lambdas, ganz ohne ABS. */
class BackendRoutenTest {

    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    private fun buch(id: String, format: BuchFormat, dauer: Double? = null) = Buch(
        id = id, titel = "Titel $id", untertitel = null, autoren = listOf("Autorin"), sprecher = emptyList(),
        reihen = emptyList(), format = format, hinzugefuegt = 1, geaendert = 1, dauer = dauer, groesse = 1234,
        beschreibung = "Text", isbn = null, genres = emptyList(), gruppe = "g", relPfad = id,
        fehlt = false, ungueltig = false,
    )

    private class FakeKonten(val anmelden: suspend (String, String) -> AnmeldeAntwort = { _, _ -> error("unerwartet") }) : Konten {
        override suspend fun anmelden(benutzer: String, passwort: String, herkunft: Herkunft) = anmelden.invoke(benutzer, passwort)
        override suspend fun ich(token: String) = Ich("u1", "leser1")
    }

    private class FakeBibliothek(
        val buecher: suspend () -> List<Buch> = { error("unerwartet") },
        val buch: suspend (String) -> Buch = { error("unerwartet") },
        val suchen: suspend (String) -> List<Buch> = { error("unerwartet") },
    ) : Bibliothek {
        var aufrufe = 0
        override suspend fun buecher(a: Aufrufer): List<Buch> { aufrufe++; return buecher.invoke() }
        override suspend fun buch(a: Aufrufer, id: String): Buch { aufrufe++; return buch.invoke(id) }
        override suspend fun suchen(a: Aufrufer, q: String): List<Buch> { aufrufe++; return suchen.invoke(q) }
        override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt = error("unerwartet")
        override suspend fun dateipfad(a: Aufrufer, id: String): Path = error("unerwartet")
        override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = error("unerwartet")
        override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) = error("unerwartet")
        override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) = error("unerwartet")
        override suspend fun loeschen(a: Aufrufer, id: String): Boolean = error("unerwartet")
        override suspend fun scanAnstossen(a: Aufrufer) = error("unerwartet")
    }

    private class FakeFortschritte(val anteil: Double? = null) : Fortschritte {
        override suspend fun alle(a: Aufrufer): List<Lesestand> = emptyList()
        override suspend fun weiter(a: Aufrufer): List<Buch> = emptyList()
        override suspend fun von(a: Aufrufer, id: String): Fortschritt? = null
        override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = anteil
        override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = error("unerwartet")
    }

    private fun mitBackend(
        bibliothek: Bibliothek = FakeBibliothek(),
        konten: Konten = FakeKonten(),
        fortschritte: Fortschritte = FakeFortschritte(),
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))
        val backend = Backend(BackendArt.NATIV, konten, bibliothek, fortschritte)
        application { liber(backend, einst, sm, anfragenDb = null, abgleich = null) }
        test()
    }

    private suspend fun ApplicationTestBuilder.fehler(pfad: String): Pair<HttpStatusCode, Fehler> {
        val r = client.get(pfad) { bearerAuth("TEST-TOKEN") }
        return r.status to LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText())
    }

    @Test
    fun nichtGefunden404() = mitBackend(FakeBibliothek(buch = { throw NichtGefunden("Buch fehlt") })) {
        val (status, f) = fehler("/api/buch/b1")
        assertEquals(HttpStatusCode.NotFound, status)
        assertEquals("Buch fehlt", f.meldung)
    }

    @Test
    fun nichtVerfuegbar503MitMeldung() = mitBackend(FakeBibliothek(buecher = { throw NichtVerfuegbar("Scan läuft") })) {
        val (status, f) = fehler("/api/bibliothek")
        assertEquals(HttpStatusCode.ServiceUnavailable, status)
        assertEquals("Scan läuft", f.meldung)
    }

    @Test
    fun anmeldungAbgelehnt401() = mitBackend(konten = FakeKonten(anmelden = { _, _ -> throw AnmeldungAbgelehnt() })) {
        val r = client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"leser1","passwort":"falsch"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertEquals("Benutzername oder Passwort falsch", LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung)
    }

    @Test
    fun bibliothekFiltertTypUeberBackend() = mitBackend(
        FakeBibliothek(buecher = { listOf(buch("e", BuchFormat.EPUB), buch("h", BuchFormat.HOERBUCH, 60.0)) }),
    ) {
        suspend fun ids(typ: String): List<String> {
            val r = client.get("/api/bibliothek?typ=$typ") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            return LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), r.bodyAsText()).map { it.id }
        }
        assertEquals(listOf("e"), ids("buecher"))
        assertEquals(listOf("h"), ids("hoerbuecher"))
        assertEquals(listOf("e", "h"), ids("alle"))
    }

    @Test
    fun sucheNutztBackendSuchen() {
        val bib = FakeBibliothek(suchen = { q -> if (q == "kafka") listOf(buch("k", BuchFormat.EPUB)) else emptyList() })
        mitBackend(bib) {
            val leer = client.get("/api/suche?q=%20") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.BadRequest, leer.status)
            assertEquals(0, bib.aufrufe)
            val r = client.get("/api/suche?q=kafka") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            val ergebnis = LiberJson.decodeFromString(app.liber.shared.Suchergebnis.serializer(), r.bodyAsText())
            assertEquals(listOf("k"), ergebnis.bibliothek.map { it.id })
            assertEquals(1, bib.aufrufe)
        }
    }

    @Test
    fun detailSetztDauerAuchFuerEbook() = mitBackend(
        FakeBibliothek(buch = { id -> buch(id, BuchFormat.EPUB, dauer = 42.0) }),
        fortschritte = FakeFortschritte(anteil = 0.5),
    ) {
        val r = client.get("/api/buch/b1") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.OK, r.status)
        val d = LiberJson.decodeFromString(BuchDetail.serializer(), r.bodyAsText())
        assertEquals(42.0, d.dauerSekunden)
        // In der Kurzform nur bei Hörbüchern.
        assertNull(d.kurz.dauerSekunden)
        assertEquals(0.5, d.kurz.fortschritt)
        assertEquals(1234L, d.dateiGroesse)
        assertEquals("Text", d.beschreibung)
    }
}
