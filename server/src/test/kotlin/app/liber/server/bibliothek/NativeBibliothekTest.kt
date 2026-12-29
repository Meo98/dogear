package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsFehler
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Herkunft
import app.liber.server.backend.Konten
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.liber
import app.liber.server.lesen.PubProxy
import app.liber.server.lesen.pubPfad
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.ComicInhalt
import app.liber.shared.Fehler
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.LiberJson
import app.liber.shared.Suchergebnis
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lese- und Hörwege der eigenen Bibliothek über die echten Routen, auf einer gescannten Temp-Wurzel. */
class NativeBibliothekTest {

    private val ordner: Path = Files.createTempDirectory("liber-nativ")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecherPfad: Path = Files.createDirectories(medien.resolve("buecher"))
    private val hoerPfad: Path = Files.createDirectories(medien.resolve("hoerbuecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val wurzeln = listOf(db.wurzel(buecherPfad, WurzelArt.BUECHER), db.wurzel(hoerPfad, WurzelArt.HOERBUECHER))
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private val scanner = Scanner(db, wurzeln, Extraktion(), ablage)

    private val epubDatei = TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
    private val ohneCoverDatei = TestMedien.epub(
        buecherPfad.resolve("Ohne Cover.epub"), titel = "Graue Mappe", autor = "Bea Muster", coverArt = TestMedien.CoverArt.KEINS,
    )
    private val pdfDatei = TestMedien.pdf(buecherPfad.resolve("Bericht.pdf"), titel = "Ein Bericht")
    private val cbzDatei = TestMedien.cbz(buecherPfad.resolve("Heft.cbz"))

    init {
        runBlocking { scanner.vollscan() }
    }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun zeile(rel: String): BuchZeile = db.zeilen().single { it.buch.relPfad == rel }
    private fun id(rel: String): String = zeile(rel).buch.id

    /** `TEST-TOKEN` (Admin) und `LESER` (kein Admin) sind angemeldet; alles andere ist «Anmeldung abgelaufen». */
    private class FakeKonten : Konten {
        override suspend fun anmelden(benutzer: String, passwort: String, herkunft: Herkunft): AnmeldeAntwort = error("unerwartet")
        override suspend fun ich(token: String): Ich = when (token) {
            "TEST-TOKEN" -> Ich("u1", "leser1")
            "LESER" -> Ich("u2", "leser")
            else -> throw AbsFehler(401, "abgelaufen")
        }
    }

    /** E18: nur Admins; gezählt, damit sichtbar ist, dass jede Route fragt. */
    private val adminFragen = java.util.concurrent.atomic.AtomicInteger()
    private val istAdmin: suspend (String) -> Boolean = { adminFragen.incrementAndGet(); it == "TEST-TOKEN" }

    private fun bibliothek(s: Scanner? = scanner) = NativeBibliothek(db, wurzeln, ablage, s, istAdmin)

    private val anReadium = CopyOnWriteArrayList<HttpRequestData>()

    private fun readiumProxy(): PubProxy = PubProxy({ "http://127.0.0.1:15080/webpub" }, HttpClient(MockEngine { anfrage ->
        anReadium += anfrage
        respond("{\"links\":[],\"readingOrder\":[]}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/webpub+json"))
    }) { followRedirects = false })

    private fun mitServer(proxy: PubProxy? = null, test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val sm = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }))
        application {
            liber(
                Backend(BackendArt.NATIV, FakeKonten(), bibliothek(), KeineFortschritte(istAdmin)),
                Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache")),
                sm, null, null, pubProxy = proxy,
            )
        }
        test()
    }

    private suspend fun ApplicationTestBuilder.holen(pfad: String, range: String? = null, token: String? = "TEST-TOKEN"): HttpResponse =
        client.get(pfad) {
            if (token != null) bearerAuth(token)
            if (range != null) header(HttpHeaders.Range, range)
        }

    private fun liste(text: String): List<BuchKurz> = LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), text)

    private fun meldung(r: HttpResponse): String = runBlocking { LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung }

    /** Legt von Hand ein Buch an (ohne Scan), z. B. mit einem Pfad, den der Scanner nie speichern würde. */
    private fun vonHand(
        id: String,
        wurzel: Wurzel,
        relPfad: String,
        dateien: List<DateiZeile>,
        format: BuchFormat = BuchFormat.EPUB,
        spuren: List<SpurZeile>? = null,
        kapitel: List<KapitelZeile>? = null,
        dauer: Double? = null,
    ) {
        val vorlage = zeile("Leuchtfeuer.epub")
        val z = vorlage.copy(
            buch = vorlage.buch.copy(id = id, relPfad = relPfad, format = format, dauer = dauer, titel = "Von Hand $id"),
            wurzelId = wurzel.id, istDatei = false, dev = null, ino = null, fingerprint = null, cover = null, coverHash = null,
        )
        db.speichern(z, dateien, spuren, kapitel, ftsText(z.buch))
    }

    // --- Liste, Detail, Suche ---------------------------------------------------------------------------

    @Test
    fun bibliothekListeUndFilter() = mitServer {
        val alle = liste(holen("/api/bibliothek").bodyAsText())
        assertTrue(alle.map { it.titel }.containsAll(listOf("Das Leuchtfeuer", "Graue Mappe", "Ein Bericht")), alle.toString())
        assertEquals(4, alle.size)
        assertEquals(setOf(BuchFormat.EPUB, BuchFormat.PDF, BuchFormat.CBZ), alle.map { it.format }.toSet())
        assertTrue(alle.all { it.fortschritt == null }, "ohne Fortschritt")
        assertEquals(4, liste(holen("/api/bibliothek?typ=buecher").bodyAsText()).size)
        assertEquals(0, liste(holen("/api/bibliothek?typ=hoerbuecher").bodyAsText()).size)
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/bibliothek", token = "FALSCH").status)
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/bibliothek", token = null).status)
    }

    @Test
    fun detailMitBeschreibungUndGroesse() = mitServer {
        val r = holen("/api/buch/${id("Leuchtfeuer.epub")}")
        assertEquals(HttpStatusCode.OK, r.status)
        val d = LiberJson.decodeFromString(BuchDetail.serializer(), r.bodyAsText())
        assertEquals("Das Leuchtfeuer", d.kurz.titel)
        assertEquals("Ada Beispiel", d.kurz.autor)
        assertEquals("Ein kurzer Text.", d.beschreibung, "Klartext, kein HTML (E4)")
        assertEquals(Files.size(epubDatei), d.dateiGroesse)
        assertNull(d.kurz.fortschritt)
        assertEquals(false, d.ausAnfrage)
    }

    @Test
    fun sucheUeberFts() = mitServer {
        fun treffer(q: String): List<String> = runBlocking {
            val r = holen("/api/suche?q=$q")
            assertEquals(HttpStatusCode.OK, r.status, q)
            LiberJson.decodeFromString(Suchergebnis.serializer(), r.bodyAsText()).bibliothek.map { it.titel }
        }
        assertEquals(listOf("Das Leuchtfeuer"), treffer("leucht"))
        // Autorin und Titel, Reihenfolge egal.
        assertEquals(listOf("Graue Mappe"), treffer("mappe%20muster"))
        assertEquals(emptyList(), treffer("gibtsnicht"))
        // Operatoren der Eingabe wirken nicht (kein FTS-Syntaxfehler, kein 500).
        assertEquals(emptyList(), treffer("%22%20OR%20*"))
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/suche?q=leucht", token = "FALSCH").status)
    }

    // --- Cover ------------------------------------------------------------------------------------------

    @Test
    fun coverMitEtagUnd304() = mitServer {
        val id = id("Leuchtfeuer.epub")
        val hash = assertNotNull(zeile("Leuchtfeuer.epub").coverHash)
        val r = holen("/api/buch/$id/cover")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("image/jpeg", r.headers[HttpHeaders.ContentType])
        val etag = "\"${hash.take(16)}-400\""
        assertEquals(etag, r.headers[HttpHeaders.ETag])
        val bytes = r.bodyAsBytes()
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        assertTrue(r.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox;") })
        val wieder = client.get("/api/buch/$id/cover") {
            bearerAuth("TEST-TOKEN")
            header(HttpHeaders.IfNoneMatch, "\"anderes\", $etag")
        }
        assertEquals(HttpStatusCode.NotModified, wieder.status)
        assertEquals(etag, wieder.headers[HttpHeaders.ETag])
        assertEquals(0, wieder.bodyAsBytes().size)
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id/cover", token = "FALSCH").status)
    }

    @Test
    fun ohneCover404() = mitServer {
        assertNull(zeile("Ohne Cover.epub").coverHash)
        assertEquals(HttpStatusCode.NotFound, holen("/api/buch/${id("Ohne Cover.epub")}/cover").status)
        // Original verschwunden (UngueltigesBild): ebenfalls 404, nicht 500.
        val z = zeile("Leuchtfeuer.epub")
        for (teil in listOf("state", "cache")) {
            val o = ordner.resolve(teil)
            if (Files.exists(o)) Files.walk(o).filter { Files.isRegularFile(it) }.toList().forEach { Files.delete(it) }
        }
        assertEquals(HttpStatusCode.NotFound, holen("/api/buch/${z.buch.id}/cover").status)
    }

    // --- Dateien ----------------------------------------------------------------------------------------

    @Test
    fun epubDateiMitRange() = mitServer {
        val id = id("Leuchtfeuer.epub")
        val inhalt = Files.readAllBytes(epubDatei)
        val r = holen("/api/buch/$id/datei", range = "bytes=0-3")
        assertEquals(HttpStatusCode.PartialContent, r.status)
        assertEquals("bytes 0-3/${inhalt.size}", r.headers[HttpHeaders.ContentRange])
        assertEquals("4", r.headers[HttpHeaders.ContentLength])
        assertContentEquals(inhalt.copyOfRange(0, 4), r.bodyAsBytes())
        assertEquals("application/epub+zip", r.headers[HttpHeaders.ContentType])
        assertEquals("attachment", r.headers[HttpHeaders.ContentDisposition])
        assertTrue(r.headers.getAll("Content-Security-Policy").orEmpty().any { it.startsWith("sandbox;") })
        assertEquals("nosniff", r.headers["X-Content-Type-Options"])
        val ganz = holen("/api/buch/$id/datei")
        assertEquals(HttpStatusCode.OK, ganz.status)
        assertContentEquals(inhalt, ganz.bodyAsBytes())
        assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, holen("/api/buch/$id/datei", range = "bytes=0-1,4-5").status)
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id/datei", token = "FALSCH").status)
    }

    @Test
    fun pdfInline() = mitServer {
        val r = holen("/api/buch/${id("Bericht.pdf")}/datei")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("application/pdf", r.headers[HttpHeaders.ContentType])
        assertNull(r.headers[HttpHeaders.ContentDisposition])
        assertContentEquals(Files.readAllBytes(pdfDatei), r.bodyAsBytes())
    }

    @Test
    fun comicSeitenUeberEigenenPfad() = mitServer {
        val id = id("Heft.cbz")
        val inhalt = LiberJson.decodeFromString(ComicInhalt.serializer(), holen("/api/buch/$id/comic").bodyAsText())
        assertEquals(3, inhalt.seiten.size)
        val seite = holen("/api/buch/$id/comic/seite/0")
        assertEquals(HttpStatusCode.OK, seite.status)
        assertEquals("image/jpeg", seite.headers[HttpHeaders.ContentType])
        val datei = holen("/api/buch/$id/datei")
        assertEquals("application/vnd.comicbook+zip", datei.headers[HttpHeaders.ContentType])
        assertContentEquals(Files.readAllBytes(cbzDatei), datei.bodyAsBytes())
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id/comic", token = "FALSCH").status)
    }

    @Test
    fun pubPfadNurEpub() = mitServer(readiumProxy()) {
        val r = holen("/api/buch/${id("Leuchtfeuer.epub")}/pub/manifest.json")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals("/webpub/${pubPfad(medien, epubDatei)}/manifest.json", anReadium.single().url.encodedPath)
        // PDF und Comic gehen nie an readium.
        assertEquals(HttpStatusCode.NotFound, holen("/api/buch/${id("Bericht.pdf")}/pub/manifest.json").status)
        assertEquals(HttpStatusCode.NotFound, holen("/api/buch/${id("Heft.cbz")}/pub/manifest.json").status)
        assertEquals(1, anReadium.size)
    }

    // --- Hörbücher --------------------------------------------------------------------------------------

    @Test
    fun hoerbuchUndSpurMitRange() {
        braucht("ffmpeg")
        braucht("ffprobe")
        val buchOrdner = hoerPfad.resolve("Cora Klang/Stille Tage")
        TestMedien.audio(buchOrdner.resolve("01 Anfang.mp3"), sekunden = 2.0)
        val zweite = TestMedien.audio(buchOrdner.resolve("02 Ende.mp3"), sekunden = 3.0)
        runBlocking { scanner.vollscan() }
        val id = id("Cora Klang/Stille Tage")
        mitServer {
            val h = LiberJson.decodeFromString(HoerbuchInhalt.serializer(), holen("/api/buch/$id/hoerbuch").bodyAsText())
            assertEquals(id, h.buchId)
            assertEquals(listOf(0, 1), h.spuren.map { it.index })
            assertEquals(listOf("audio/mpeg", "audio/mpeg"), h.spuren.map { it.mime })
            assertTrue(h.dauer in 4.5..5.5, "dauer ${h.dauer}")
            assertTrue(h.spuren[1].start in 1.5..2.5, "start ${h.spuren[1].start}")
            // Ohne eingebettete Kapitel: eine Spur = ein Kapitel, Titel = Dateiname ohne Endung.
            assertEquals(listOf("01 Anfang", "02 Ende"), h.kapitel.map { it.titel })
            assertEquals(listOf(0, 1), h.kapitel.map { it.index })
            val inhalt = Files.readAllBytes(zweite)
            val r = holen("/api/buch/$id/spur/1", range = "bytes=0-9")
            assertEquals(HttpStatusCode.PartialContent, r.status)
            assertEquals("audio/mpeg", r.headers[HttpHeaders.ContentType])
            assertEquals("bytes 0-9/${inhalt.size}", r.headers[HttpHeaders.ContentRange])
            assertContentEquals(inhalt.copyOfRange(0, 10), r.bodyAsBytes())
            assertNull(r.headers[HttpHeaders.ContentDisposition])
            val list = liste(holen("/api/bibliothek?typ=hoerbuecher").bodyAsText())
            assertEquals(listOf(id), list.map { it.id })
            assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id/spur/1", token = "FALSCH").status)
            assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id/hoerbuch", token = "FALSCH").status)
        }
    }

    @Test
    fun spurIndexFalsch404() {
        val ordnerBuch = Files.createDirectories(hoerPfad.resolve("Manuell"))
        val bytes = ByteArray(300) { it.toByte() }
        Files.write(ordnerBuch.resolve("a.mp3"), bytes)
        Files.write(ordnerBuch.resolve("b.ogg"), bytes)
        vonHand(
            "li_manuell", wurzeln[1], "Manuell",
            dateien = listOf(DateiZeile("a.mp3", null, null, 300, 0, "audio"), DateiZeile("b.ogg", null, null, 300, 0, "audio")),
            format = BuchFormat.HOERBUCH,
            // Stabile Indizes mit Lücke (eine Spur wurde entfernt): gesucht wird nach idx, nicht nach Position.
            spuren = listOf(SpurZeile(0, "a.mp3", 0.0, 3.0, "audio/mpeg"), SpurZeile(2, "b.ogg", 3.0, 4.0, "audio/ogg")),
            kapitel = emptyList(),
        )
        mitServer {
            assertEquals(HttpStatusCode.OK, holen("/api/buch/li_manuell/spur/0").status)
            val zwei = holen("/api/buch/li_manuell/spur/2")
            assertEquals(HttpStatusCode.OK, zwei.status)
            assertEquals("audio/ogg", zwei.headers[HttpHeaders.ContentType])
            assertEquals(HttpStatusCode.NotFound, holen("/api/buch/li_manuell/spur/1").status)
            assertEquals(HttpStatusCode.NotFound, holen("/api/buch/li_manuell/spur/5").status)
            assertEquals(HttpStatusCode.BadRequest, holen("/api/buch/li_manuell/spur/-1").status)
            val h = LiberJson.decodeFromString(HoerbuchInhalt.serializer(), holen("/api/buch/li_manuell/hoerbuch").bodyAsText())
            assertEquals(listOf(0, 2), h.spuren.map { it.index })
            assertEquals(7.0, h.dauer, "ohne buch.dauer die Summe der Spuren")
            assertEquals(listOf("a", "b"), h.kapitel.map { it.titel })
            // E-Book ohne Spuren: kein Hörbuch.
            assertEquals(HttpStatusCode.NotFound, holen("/api/buch/${id("Leuchtfeuer.epub")}/hoerbuch").status)
            assertEquals(HttpStatusCode.NotFound, holen("/api/buch/${id("Leuchtfeuer.epub")}/spur/0").status)
        }
    }

    // --- Sicherheit -------------------------------------------------------------------------------------

    @Test
    fun symlinkAusbruch403() {
        val aussen = Files.createDirectories(ordner.resolve("aussen"))
        Files.write(aussen.resolve("buch.epub"), "geheim".toByteArray())
        Files.write(aussen.resolve("a.mp3"), "geheim".toByteArray())
        // Ordner-Symlink aus der Wurzel hinaus.
        Files.createSymbolicLink(buecherPfad.resolve("Ausbruch"), aussen)
        vonHand("li_aus", wurzeln[0], "Ausbruch", listOf(DateiZeile("buch.epub", null, null, 6, 0, "ebook")))
        // Datei-Symlink in einem echten Buchordner.
        val echt = Files.createDirectories(buecherPfad.resolve("Echt"))
        Files.createSymbolicLink(echt.resolve("buch.epub"), aussen.resolve("buch.epub"))
        vonHand("li_link", wurzeln[0], "Echt", listOf(DateiZeile("buch.epub", null, null, 6, 0, "ebook")))
        // `..` im relpfad bzw. im Dateinamen.
        vonHand("li_hoch", wurzeln[0], "../../aussen", listOf(DateiZeile("buch.epub", null, null, 6, 0, "ebook")))
        Files.createDirectories(buecherPfad.resolve("Echt2"))
        vonHand("li_datei", wurzeln[0], "Echt2", listOf(DateiZeile("../../../aussen/buch.epub", null, null, 6, 0, "ebook")))
        // Spur über einen Symlink.
        Files.createSymbolicLink(buecherPfad.resolve("Ausbruch2"), aussen)
        vonHand(
            "li_spur", wurzeln[0], "Ausbruch2", emptyList(), format = BuchFormat.HOERBUCH,
            spuren = listOf(SpurZeile(0, "a.mp3", 0.0, 1.0, "audio/mpeg")), kapitel = emptyList(),
        )
        mitServer {
            for (id in listOf("li_aus", "li_link", "li_hoch", "li_datei")) {
                val r = holen("/api/buch/$id/datei")
                assertEquals(HttpStatusCode.Forbidden, r.status, id)
                assertTrue("geheim" !in r.bodyAsText(), id)
                assertEquals(HttpStatusCode.Forbidden, holen("/api/buch/$id/comic").status, id)
            }
            assertEquals(HttpStatusCode.Forbidden, holen("/api/buch/li_spur/spur/0").status)
        }
    }

    // --- Probebetrieb: Fortschritt und Löschen -----------------------------------------------------------

    @Test
    fun fortschrittPut503MitMeldung() = mitServer {
        val id = id("Leuchtfeuer.epub")
        val r = client.put("/api/buch/$id/fortschritt") {
            bearerAuth("TEST-TOKEN")
            contentType(ContentType.Application.Json)
            setBody(LiberJson.encodeToString(FortschrittSetzen.serializer(), FortschrittSetzen(0.5, null)))
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("Fortschritt im Probebetrieb nicht verfügbar", meldung(r))
        assertEquals(HttpStatusCode.NoContent, holen("/api/buch/$id/fortschritt").status, "kein Fortschritt")
        assertEquals("[]", holen("/api/weiter").bodyAsText())
        // Auch ohne gespeicherten Fortschritt wird das Token geprüft.
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/weiter", token = "FALSCH").status)
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id/fortschritt", token = "FALSCH").status)
        val fremd = client.put("/api/buch/$id/fortschritt") {
            bearerAuth("FALSCH")
            contentType(ContentType.Application.Json)
            setBody(LiberJson.encodeToString(FortschrittSetzen.serializer(), FortschrittSetzen(0.5, null)))
        }
        assertEquals(HttpStatusCode.Unauthorized, fremd.status)
        assertEquals(HttpStatusCode.Unauthorized, holen("/api/buch/$id", token = "FALSCH").status)
    }

    @Test
    fun loeschen503() = mitServer {
        val id = id("Leuchtfeuer.epub")
        val r = client.delete("/api/buch/$id") { bearerAuth("TEST-TOKEN") }
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("Im Probebetrieb nicht verfügbar", meldung(r))
        assertTrue(Files.exists(epubDatei))
        assertNotNull(db.zeile(id))
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/api/buch/$id") { bearerAuth("FALSCH") }.status)
    }

    @Test
    fun unbekannteId404() = mitServer {
        for (pfad in listOf("", "/cover", "/datei", "/hoerbuch", "/spur/0", "/comic")) {
            assertEquals(HttpStatusCode.NotFound, holen("/api/buch/li_gibtsnicht$pfad").status, pfad)
        }
        // Gespeichert, aber die Datei ist weg: 404, nicht 500.
        val id = id("Bericht.pdf")
        Files.delete(pdfDatei)
        assertEquals(HttpStatusCode.NotFound, holen("/api/buch/$id/datei").status)
    }

    // --- E18: Probebetrieb nur für Admins -----------------------------------------------------------------

    @Test
    fun nichtAdmin403AufAllenRouten() = mitServer(readiumProxy()) {
        val epub = id("Leuchtfeuer.epub")
        val cbz = id("Heft.cbz")
        val pfade = listOf(
            "/api/bibliothek", "/api/bibliothek?typ=hoerbuecher", "/api/suche?q=leucht", "/api/weiter", "/api/verlauf",
            "/api/buch/$epub", "/api/buch/$epub/cover", "/api/buch/$epub/datei", "/api/buch/$epub/hoerbuch",
            "/api/buch/$epub/spur/0", "/api/buch/$epub/fortschritt", "/api/buch/$epub/pub/manifest.json",
            "/api/buch/$cbz/comic", "/api/buch/$cbz/comic/seite/0",
            // Auch unbekannte IDs verraten nichts (403 vor 404).
            "/api/buch/li_gibtsnicht", "/api/buch/li_gibtsnicht/datei",
        )
        for (pfad in pfade) {
            val r = holen(pfad, token = "LESER")
            assertEquals(HttpStatusCode.Forbidden, r.status, pfad)
            assertEquals("Eigene Bibliothek im Probebetrieb nur für Admins", meldung(r), pfad)
            // Der Admin kommt auf denselben Routen durch (kein 403).
            assertTrue(holen(pfad).status != HttpStatusCode.Forbidden, pfad)
        }
        val put = client.put("/api/buch/$epub/fortschritt") {
            bearerAuth("LESER")
            contentType(ContentType.Application.Json)
            setBody(LiberJson.encodeToString(FortschrittSetzen.serializer(), FortschrittSetzen(0.5, null)))
        }
        assertEquals(HttpStatusCode.Forbidden, put.status)
        assertEquals(HttpStatusCode.Forbidden, client.delete("/api/buch/$epub") { bearerAuth("LESER") }.status)
        assertTrue(anReadium.size <= 1, "readium nur für den Admin")
        // Admin: echte Inhalte.
        assertEquals(HttpStatusCode.OK, holen("/api/bibliothek").status)
        assertEquals(HttpStatusCode.OK, holen("/api/buch/$epub/datei").status)
        assertEquals(HttpStatusCode.OK, holen("/api/buch/$cbz/comic").status)
    }

    @Test
    fun scanNurAdmin() = runBlocking {
        val leser = Aufrufer("LESER") { FakeKonten().ich(it) }
        val admin = Aufrufer("TEST-TOKEN") { FakeKonten().ich(it) }
        val fehler = runCatching { bibliothek().scanAnstossen(leser) }.exceptionOrNull()
        assertTrue(fehler is app.liber.server.backend.KeinZugriff, fehler.toString())
        val ohneScanner = runCatching { bibliothek(null).scanAnstossen(admin) }.exceptionOrNull()
        assertTrue(ohneScanner is app.liber.server.backend.NichtVerfuegbar, ohneScanner.toString())
        bibliothek().scanAnstossen(admin)
        // Der angestossene Lauf endet (Scanner läuft im Hintergrund; danach ist er wieder frei).
        val bis = System.currentTimeMillis() + 30_000
        while (scanner.laeuft.value && System.currentTimeMillis() < bis) Thread.sleep(20)
        assertEquals(false, scanner.laeuft.value)
    }
}
