package app.dogear.server.quelle

import app.dogear.shared.Angebot
import app.dogear.shared.Art
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ShelfmarkClientTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/shelfmark/$name")) { "Fixture fehlt: $name" }.readText()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun MockRequestHandleScope.antwort(name: String): HttpResponseData =
        respond(fixture(name), HttpStatusCode.OK, json)

    private fun client(
        uhr: () -> Long = System::currentTimeMillis,
        standardSprache: String? = null,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = ShelfmarkClient(
        "http://shelfmark.test",
        ShelfmarkClient.httpClient(MockEngine(handler)),
        uhr,
        standardSprache = standardSprache,
    )

    @Test
    fun sucheAusFixture() = runTest {
        val sm = client { req ->
            assertEquals("/api/metadata/search", req.url.encodedPath)
            assertEquals("Kafka", req.url.parameters["query"])
            antwort("suche.json")
        }
        val funde = sm.suche("Kafka")
        assertEquals(2, funde.size)
        val f = funde[0]
        assertEquals("hardcover:1001", f.quelleId)
        assertEquals("Die Verwandlung", f.titel)
        assertEquals(listOf("Franz Kafka"), f.autoren)
        // Kein Shelfmark-Pfad nach aussen: nur eine undurchsichtige Dogear-Cover-ID.
        val coverUrl = checkNotNull(f.coverUrl)
        assertTrue(coverUrl.startsWith("/api/quelle/cover/"), coverUrl)
        assertFalse(coverUrl.contains("url=") || coverUrl.contains("/api/covers/"), coverUrl)
        assertEquals(
            "/api/covers/hardcover_1001?url=aHR0cHM6Ly9leGFtcGxlLnRlc3QvY292ZXIuanBn",
            sm.coverPfad(coverUrl.removePrefix("/api/quelle/cover/")),
        )
        assertEquals(1915, f.jahr)
        assertNull(funde[1].coverUrl)
        assertNull(funde[1].jahr)
    }

    @Test
    fun beliebtSchicktSortPopularity() = runTest {
        val sm = client { req ->
            assertEquals("/api/metadata/search", req.url.encodedPath)
            assertEquals("fantasy", req.url.parameters["query"])
            assertEquals("popularity", req.url.parameters["sort"])
            assertEquals("30", req.url.parameters["limit"])
            antwort("beliebt.json")
        }
        val funde = sm.beliebt("fantasy")
        assertEquals(listOf("hardcover:2001", "hardcover:2002"), funde.map { it.quelleId })
        assertTrue(checkNotNull(funde[0].coverUrl).startsWith("/api/quelle/cover/"))
        assertNull(funde[0].reihenNummer)
        assertEquals("Discworld", funde[1].reihe)
        assertEquals(4.0, funde[1].reihenNummer)
    }

    @Test
    fun vonAutorMitLeeremQuery() = runTest {
        val sm = client { req ->
            assertEquals("Terry Pratchett", req.url.parameters["author"])
            assertTrue(req.url.parameters.contains("query"))
            assertEquals("", req.url.parameters["query"])
            assertEquals("popularity", req.url.parameters["sort"])
            antwort("autor.json")
        }
        assertEquals(2, sm.vonAutor("Terry Pratchett").size)
    }

    @Test
    fun reiheLiefertNummern() = runTest {
        val sm = client { req ->
            assertEquals("Discworld", req.url.parameters["series"])
            assertEquals("", req.url.parameters["query"])
            assertEquals("series_order", req.url.parameters["sort"])
            assertEquals("50", req.url.parameters["limit"])
            antwort("reihe.json")
        }
        val funde = sm.reihe("Discworld")
        assertEquals(1.0, funde[0].reihenNummer)
        assertEquals("Discworld", funde[0].reihe)
        assertEquals(2.0, funde[1].reihenNummer)
    }

    @Test
    fun keineReleaseAufrufe() = runTest {
        val sm = client { req ->
            if (req.url.encodedPath != "/api/metadata/search") error("verbotener Aufruf: ${req.url}")
            antwort("beliebt.json")
        }
        sm.beliebt("fantasy")
        sm.vonAutor("Terry Pratchett")
        sm.reihe("Discworld")
        sm.suche("Kafka")
    }

    @Test
    fun angeboteAusFixture() = runTest {
        val sm = client { req ->
            assertEquals("/api/releases", req.url.encodedPath)
            assertEquals("hardcover", req.url.parameters["provider"])
            assertEquals("1001", req.url.parameters["book_id"])
            when (req.url.parameters["content_type"]) {
                "ebook" -> antwort("angebote-buch.json")
                "audiobook" -> antwort("angebote-hoerbuch.json")
                else -> error("content_type fehlt")
            }
        }
        val buch = sm.angebote("hardcover:1001", Art.BUCH)
        assertEquals(4, buch.size)
        // Nach Bewertung sortiert: EPUB, PDF, CBZ, ohne Format.
        assertEquals(listOf("epub", "pdf", "cbz", null), buch.map { it.format })
        val epub = buch[0]
        // Undurchsichtige ID: keine Indexer-URL nach aussen.
        assertTrue(COVER_ID.matches(epub.angebotId), epub.angebotId)
        assertFalse(epub.angebotId.contains("indexer"), epub.angebotId)
        assertEquals("epub", epub.format) // aus dem Titel erkannt
        assertEquals(3286000L, epub.groesse)
        assertEquals("prowlarr", epub.quelle)
        assertEquals(Art.BUCH, epub.art)
        assertNull(buch[3].format)
        assertEquals("pdf", buch[1].format)
        assertEquals("cbz", buch[2].format) // aus extra.formats
        val hb = sm.angebote("hardcover:1001", Art.HOERBUCH)
        assertEquals(listOf(Art.HOERBUCH, Art.HOERBUCH), hb.map { it.art })
    }

    @Test
    fun gesperrteAngeboteFehlenUndWerdenNieAutomatischGewaehlt() = runTest {
        var releaseSuchen = 0
        val sm = client { req ->
            assertEquals("/api/releases", req.url.encodedPath)
            releaseSuchen++
            antwort("angebote-buch.json")
        }
        val epub = "1:https://indexer.test/details/a3"
        // Ungesperrt nimmt die Wahl das EPUB.
        assertEquals(epub, sm.waehlen("hardcover:1001", Art.BUCH, null)?.aufgabeId)
        val ohne = sm.angebote("hardcover:1001", Art.BUCH, setOf(epub))
        assertEquals(3, ohne.size)
        assertTrue(ohne.none { it.format == "epub" }, ohne.toString())
        // Gesperrt: nächstbestes (PDF), ohne neue Release-Suche aus dem Gedächtnis.
        val vorher = releaseSuchen
        assertEquals("1:https://indexer.test/details/a2", sm.waehlen("hardcover:1001", Art.BUCH, null, setOf(epub))?.aufgabeId)
        assertEquals(vorher, releaseSuchen)
        // Alle gesperrt: kein automatisches Release, sondern «andere Version wählen».
        val alle = (1..4).map { "1:https://indexer.test/details/a$it" }.toSet()
        assertFailsWith<KeinPassendesAngebot> { sm.waehlen("hardcover:1001", Art.BUCH, null, alle) }
        assertEquals(emptyList(), sm.angebote("hardcover:1001", Art.BUCH, alle))
    }

    @Test
    fun ungueltigeQuelleIdWirdAbgelehnt() = runTest {
        val sm = client { error("darf nicht aufgerufen werden") }
        assertFailsWith<IllegalArgumentException> { sm.angebote("ohne-doppelpunkt", Art.BUCH) }
    }

    private fun angebot(id: String, format: String?, art: Art = Art.BUCH) =
        Angebot(id, format, null, "prowlarr", art, "Titel $id")

    @Test
    fun bestesAngebotBevorzugtEpub() {
        val liste = listOf(angebot("1", null), angebot("2", "cbz"), angebot("3", "pdf"), angebot("4", "epub"))
        assertEquals("4", bestesAngebot(liste, Art.BUCH)?.angebotId)
        assertEquals("3", bestesAngebot(liste.filter { it.format != "epub" }, Art.BUCH)?.angebotId)
        assertEquals("2", bestesAngebot(listOf(angebot("1", null), angebot("2", "cbr")), Art.BUCH)?.angebotId)
        assertEquals("1", bestesAngebot(listOf(angebot("1", null), angebot("2", "mobi")), Art.BUCH)?.angebotId)
        // Hörbuch-Angebote zählen für ein Buch nicht.
        assertEquals("5", bestesAngebot(listOf(angebot("9", "epub", Art.HOERBUCH), angebot("5", null)), Art.BUCH)?.angebotId)
        assertNull(bestesAngebot(emptyList(), Art.BUCH))
    }

    @Test
    fun hoerbuchAngebotGewaehlt() {
        val liste = listOf(angebot("1", "epub"), angebot("2", "m4b", Art.HOERBUCH), angebot("3", null, Art.HOERBUCH))
        assertEquals("2", bestesAngebot(liste, Art.HOERBUCH)?.angebotId)
        assertNull(bestesAngebot(listOf(angebot("1", "epub")), Art.HOERBUCH))
    }

    @Test
    fun herunterladenSchicktVollesRelease() = runTest {
        var body = ""
        var methode: HttpMethod? = null
        val sm = client { req ->
            when (req.url.encodedPath) {
                "/api/releases" -> antwort("angebote-buch.json")
                "/api/releases/download" -> {
                    methode = req.method
                    body = String(req.body.toByteArray())
                    antwort("download.json")
                }
                else -> error("unerwartet: ${req.url}")
            }
        }
        val b = checkNotNull(sm.herunterladen("hardcover:1001", Art.BUCH, null))
        assertEquals("1:https://indexer.test/details/a3", b.aufgabeId)
        assertEquals("Die Verwandlung", b.titel)
        assertEquals(listOf("Franz Kafka"), b.autoren)
        assertEquals(HttpMethod.Post, methode)
        val o = Json.parseToJsonElement(body).jsonObject
        assertEquals("prowlarr", o["source"]!!.jsonPrimitive.content)
        assertEquals("1:https://indexer.test/details/a3", o["source_id"]!!.jsonPrimitive.content)
        assertEquals("ebook", o["content_type"]!!.jsonPrimitive.content)
        assertEquals("Die Verwandlung", o["title"]!!.jsonPrimitive.content)
        assertEquals("Franz Kafka", o["author"]!!.jsonPrimitive.content)
        assertEquals("nzb", o["protocol"]!!.jsonPrimitive.content)
        // extra geht unverändert mit (Shelfmark braucht es für den Download).
        assertEquals(1, o["extra"]!!.jsonObject["indexer_id"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun herunterladenMitAngebotId() = runTest {
        var sourceId = ""
        var releasesAufrufe = 0
        val sm = client { req ->
            if (req.url.encodedPath == "/api/releases") { releasesAufrufe++; antwort("angebote-buch.json") }
            else {
                sourceId = Json.parseToJsonElement(String(req.body.toByteArray())).jsonObject["source_id"]!!.jsonPrimitive.content
                antwort("download.json")
            }
        }
        val pdf = sm.angebote("hardcover:1001", Art.BUCH)[1]
        assertEquals("1:https://indexer.test/details/a2", sm.herunterladen("hardcover:1001", Art.BUCH, pdf.angebotId)?.aufgabeId)
        assertEquals("1:https://indexer.test/details/a2", sourceId)
        // Das gewählte Angebot kommt aus dem Speicher: kein zweiter Release-Abruf.
        assertEquals(1, releasesAufrufe)
        // Rohe Indexer-IDs nimmt der Server nicht an.
        assertNull(sm.herunterladen("hardcover:1001", Art.BUCH, "1:https://indexer.test/details/a2"))
        assertNull(sm.herunterladen("hardcover:1001", Art.BUCH, "gibt-es-nicht"))
    }

    @Test
    fun angeboteNachZehnMinutenNeuGesucht() = runTest {
        var jetzt = 0L
        var releasesAufrufe = 0
        val sm = client(uhr = { jetzt }) { req ->
            if (req.url.encodedPath == "/api/releases") {
                releasesAufrufe++
                antwort(if (req.url.parameters["content_type"] == "audiobook") "angebote-hoerbuch.json" else "angebote-buch.json")
            } else antwort("download.json")
        }
        val id = sm.angebote("hardcover:1001", Art.BUCH)[0].angebotId // EPUB (a3), nach Bewertung vorn
        jetzt = 9 * 60_000L
        assertEquals("1:https://indexer.test/details/a3", sm.herunterladen("hardcover:1001", Art.BUCH, id)?.aufgabeId)
        assertEquals(1, releasesAufrufe)
        // Art gehört zum Schlüssel: Hörbuch-Angebote kommen nicht aus dem Buch-Speicher.
        assertNull(sm.herunterladen("hardcover:1001", Art.HOERBUCH, id))
        assertEquals(2, releasesAufrufe)
        // Abgelaufen: neu suchen, dieselbe ID findet dasselbe Angebot.
        jetzt = 21 * 60_000L
        assertEquals("1:https://indexer.test/details/a3", sm.herunterladen("hardcover:1001", Art.BUCH, id)?.aufgabeId)
        assertEquals(3, releasesAufrufe)
    }

    @Test
    fun doppelteFundeUndAngeboteEinmal() = runTest {
        val sm = client { req ->
            if (req.url.encodedPath == "/api/metadata/search") {
                respond(
                    """{"books":[{"provider":"hardcover","provider_id":"1","title":"A"},{"provider":"hardcover","provider_id":"1","title":"A"},{"provider":"hardcover","provider_id":"2","title":"B"}]}""",
                    HttpStatusCode.OK, json,
                )
            } else {
                respond(
                    """{"releases":[{"source":"prowlarr","source_id":"x"},{"source":"prowlarr","source_id":"x"},{"source":"prowlarr","source_id":"y"}]}""",
                    HttpStatusCode.OK, json,
                )
            }
        }
        assertEquals(listOf("hardcover:1", "hardcover:2"), sm.suche("a").map { it.quelleId })
        assertEquals(2, sm.angebote("hardcover:1", Art.BUCH).map { it.angebotId }.distinct().size)
        assertEquals(2, sm.angebote("hardcover:2", Art.BUCH).size)
    }

    @Test
    fun aktivitaetAusFixture() = runTest {
        val sm = client { req ->
            assertEquals("/api/activity/snapshot", req.url.encodedPath)
            antwort("aktivitaet.json")
        }
        val a = sm.aktivitaet().associateBy { it.id }
        assertEquals(4, a.size)
        assertEquals("downloading", a["1:https://indexer.test/details/a3"]!!.status)
        assertEquals(42.0, a["1:https://indexer.test/details/a3"]!!.fortschritt)
        assertEquals("No book files found in download", a["1:https://indexer.test/details/a2"]!!.meldung)
        assertEquals("complete", a["1:https://indexer.test/details/h1"]!!.status)
    }

    @Test
    fun nochmalsKodiertAufgabeId() = runTest {
        var segmente = emptyList<String>()
        var methode: HttpMethod? = null
        val sm = client { req ->
            segmente = req.url.segments
            methode = req.method
            respond("""{"status":"queued"}""", HttpStatusCode.OK, json)
        }
        sm.nochmals("1:https://indexer.test/details/a2")
        assertEquals(HttpMethod.Post, methode)
        // Die ID enthält «/»: sie muss ein einziges Pfadsegment bleiben.
        assertEquals(listOf("api", "download", "1:https://indexer.test/details/a2", "retry"), segmente)
    }

    @Test
    fun fehlerWirdShelfmarkFehler() = runTest {
        val sm = client { respond("""{"error":"No metadata provider configured"}""", HttpStatusCode.ServiceUnavailable, json) }
        val e = assertFailsWith<ShelfmarkFehler> { sm.suche("x") }
        assertEquals(503, e.status)
        val weg = client { throw java.io.IOException("Connection refused") }
        assertFailsWith<ShelfmarkFehler> { weg.suche("x") }
    }

    @Test
    fun coverRegisterBegrenztUndStabil() {
        val r = CoverRegister(groesse = 2)
        val a = checkNotNull(r.merken("/api/covers/a?url=QQ=="))
        assertEquals(a, r.merken("/api/covers/a?url=QQ=="))
        val b = checkNotNull(r.merken("/api/covers/b?url=Qg=="))
        r.merken("/api/covers/c?url=Qw==")
        assertNull(r.pfad(a)) // ältester Eintrag verdrängt
        assertEquals("/api/covers/b?url=Qg==", r.pfad(b))
        assertNull(r.pfad("unbekannt"))
        // Fremde URLs (Shelfmark-Cover-Cache aus) bekommen keine ID.
        assertNull(r.merken("https://evil.test/x.jpg"))
    }

    @Test
    fun coverAusSucheNachNeustartLadbar() = runTest {
        // Vorschläge/Auflösungen liegen mit Cover-URL in SQLite; nach einem Neustart muss die ID weiter gelten.
        val dir = java.nio.file.Files.createTempDirectory("dogear-cover-neustart")
        val db1 = app.dogear.server.anfrage.AnfrageDb(dir.resolve("dogear.db"))
        val vorher = ShelfmarkClient(
            "http://shelfmark.test",
            ShelfmarkClient.httpClient(MockEngine { antwort("suche.json") }),
            cover = CoverRegister(coverSchluessel(dir), CoverDb(db1)),
        )
        val id = checkNotNull(vorher.suche("Kafka").first().coverUrl).removePrefix("/api/quelle/cover/")
        db1.close()

        val db2 = app.dogear.server.anfrage.AnfrageDb(dir.resolve("dogear.db"))
        var abgerufen: String? = null
        val nachher = ShelfmarkClient(
            "http://shelfmark.test",
            ShelfmarkClient.httpClient(
                MockEngine { req ->
                    abgerufen = req.url.encodedPathAndQuery
                    respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
                },
            ),
            cover = CoverRegister(coverSchluessel(dir), CoverDb(db2)),
        )
        val status = nachher.cover(id) { it.status }
        assertEquals(HttpStatusCode.OK, status)
        assertEquals("/api/covers/hardcover_1001?url=aHR0cHM6Ly9leGFtcGxlLnRlc3QvY292ZXIuanBn", abgerufen)
        db2.close()
    }

    /** Buchdaten wie im live `GET /api/releases` (Hardcover: `language` null, Originaltitel). */
    private val prozessBuch =
        """{"provider":"hardcover","provider_id":"29886","title":"The Trial","authors":["Franz Kafka"],"language":null,""" +
            """"titles_by_language":{"English":"The Trial","German":"Der Prozess","de":"Der Prozess","en":"The Trial"}}"""

    private fun release(id: String, titel: String, groesse: Long, grabs: Int = 0) =
        """{"source":"prowlarr","source_id":"$id","title":"$titel","format":null,"language":null,"size_bytes":$groesse,""" +
            """"seeders":null,"content_type":"book","extra":{"author":null,"grabs":$grabs}}"""

    private fun antwortMit(buch: String?, vararg releases: String) =
        """{"book":${buch ?: "null"},"releases":[${releases.joinToString(",")}]}"""

    private val englisch = release("e1", "Franz Kafka - The Trial (ENG) [epub]", 525_000, grabs = 402)
    private val unmarkiert = release("d1", "Kafka, Franz - Der Prozess", 4_356_048)
    private val deutsch = release("d2", "Kafka .Franz.-.Der.Prozess.ebook.german.epub", 321_774)
    private val neuDeutsch = release("d3", "Franz.Kafka.Der.Prozess.German.Retail.EPUB", 1_200_000, grabs = 5)

    /** Zusatzsuche «der prozess German»: ein schon bekanntes und ein neues Release. */
    private val zusatzsuche = antwortMit(prozessBuch, deutsch, neuDeutsch)

    /** Shelfmark-Attrappe; zählt Release-Suchen als «manual_query|source». */
    private fun prozessClient(
        haupt: String,
        zusatz: String? = zusatzsuche,
        suchen: MutableList<String>,
        uhr: () -> Long = System::currentTimeMillis,
    ) =
        client(uhr = uhr, standardSprache = "de") { req ->
            assertEquals("/api/releases", req.url.encodedPath, "nur Release-Suchen")
            val q = req.url.parameters["manual_query"]
            suchen += "${q ?: "-"}|${req.url.parameters["source"] ?: "-"}|${req.url.parameters["content_type"]}"
            when {
                q == null -> respond(haupt, HttpStatusCode.OK, json)
                zusatz == null -> respond("""{"error":"Unable to reach download source."}""", HttpStatusCode.InternalServerError, json)
                else -> respond(zusatz, HttpStatusCode.OK, json)
            }
        }

    @Test
    fun zusatzsucheNurOhnePassendesDeutschesRelease() = runTest {
        // Normale Suche hat schon ein passendes, deutsch markiertes Release: keine zweite Indexer-Abfrage.
        val suchen = mutableListOf<String>()
        val sm = prozessClient(antwortMit(prozessBuch, englisch, unmarkiert, deutsch), suchen = suchen)
        val liste = sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(listOf("-|-|ebook"), suchen)
        assertEquals("Kafka .Franz.-.Der.Prozess.ebook.german.epub", liste.first().titel)
    }

    @Test
    fun deutscherFundSuchtSonstZusaetzlichMitGerman() = runTest {
        // Nur Englisches und Unmarkiertes: Zusatzsuche mit deutschem Titel, nur bei Prowlarr.
        val suchen = mutableListOf<String>()
        val sm = prozessClient(antwortMit(prozessBuch, englisch, unmarkiert), suchen = suchen)
        val liste = sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(listOf("-|-|ebook", "der prozess German|prowlarr|ebook"), suchen)
        // Vereinigt ohne Doppel; deutsch markierte vorn, Englisch trotz vieler Grabs hinten.
        assertEquals(
            listOf(
                "Franz.Kafka.Der.Prozess.German.Retail.EPUB",
                "Kafka .Franz.-.Der.Prozess.ebook.german.epub",
                "Kafka, Franz - Der Prozess",
                "Franz Kafka - The Trial (ENG) [epub]",
            ),
            liste.map { it.titel },
        )
        // Gemerkt: Anfordern sucht nicht nochmals.
        assertEquals("d3", sm.waehlen("hardcover:29886", Art.BUCH, null)?.aufgabeId)
        assertEquals(2, suchen.size)
    }

    @Test
    fun deutschMarkiertAberUnpassendZaehltNicht() = runTest {
        // Ein deutsches Release eines anderen Buchs verhindert die Zusatzsuche nicht.
        val suchen = mutableListOf<String>()
        val fremd = release("x1", "Pendas .Devin.O.-.Der.Auschwitz-Prozess.-.Voelkermord.vor.Gericht.ebook.german.epub", 1_563_625)
        prozessClient(antwortMit(prozessBuch, englisch, fremd), suchen = suchen).angebote("hardcover:29886", Art.BUCH)
        assertEquals(2, suchen.size)
    }

    @Test
    fun zusatzsucheOhneTrefferWirdSechsStundenNichtWiederholt() = runTest {
        // Usenet-Indexer haben Tageslimits: ein ergebnisloser Zusatz feuert nicht bei jedem Angebote-Aufruf.
        val suchen = mutableListOf<String>()
        var jetzt = 1_000_000L
        val sm = prozessClient(
            antwortMit(prozessBuch, englisch, unmarkiert),
            zusatz = antwortMit(prozessBuch, englisch),
            suchen = suchen,
            uhr = { jetzt },
        )
        sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(2, suchen.size)
        jetzt += 60 * 60 * 1000L
        sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(listOf("-|-|ebook"), suchen.drop(2), "kein zweiter Zusatz innert 6 h")
        // Gilt pro Art: das Hörbuch sucht selbst.
        sm.angebote("hardcover:29886", Art.HOERBUCH)
        assertEquals("der prozess German|prowlarr|audiobook", suchen.last())
        // Nach 6 h wieder.
        jetzt += 5 * 60 * 60 * 1000L + 1
        sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals("der prozess German|prowlarr|ebook", suchen.last())
    }

    @Test
    fun zusatzsucheMitTrefferBleibtOhneSperre() = runTest {
        // Brachte der Zusatz ein passendes deutsches Release, gibt es keine Negativ-Merkung.
        val suchen = mutableListOf<String>()
        val sm = prozessClient(antwortMit(prozessBuch, englisch, unmarkiert), suchen = suchen)
        sm.angebote("hardcover:29886", Art.BUCH)
        sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(4, suchen.size)
    }

    @Test
    fun gesperrtesDeutschesReleaseVerhindertZusatzsucheNicht() = runTest {
        // Das einzige passende deutsche Release ist als falsch markiert: es zählt nicht als vorhanden.
        val suchen = mutableListOf<String>()
        val sm = prozessClient(antwortMit(prozessBuch, englisch, deutsch), suchen = suchen)
        val liste = sm.angebote("hardcover:29886", Art.BUCH, gesperrt = setOf("d2"))
        assertEquals(listOf("-|-|ebook", "der prozess German|prowlarr|ebook"), suchen)
        assertEquals("Franz.Kafka.Der.Prozess.German.Retail.EPUB", liste.first().titel)
        assertTrue(liste.none { it.titel.contains("ebook.german") }, liste.toString())
        // Die automatische Wahl bekommt das neue deutsche Release.
        assertEquals("d3", sm.waehlen("hardcover:29886", Art.BUCH, null, gesperrt = setOf("d2"))?.aufgabeId)
    }

    @Test
    fun manuelleWahlEinesGesperrtenAngebotsWirdAbgelehnt() = runTest {
        // Veraltete Angebotsliste von vor «Falsch»: die gesperrte Version nie wieder anfordern.
        val sm = client { respond(antwortMit(prozessBuch, englisch, deutsch), HttpStatusCode.OK, json) }
        val id = sm.angebote("hardcover:29886", Art.BUCH).first { it.titel.contains("ebook.german") }.angebotId
        assertFailsWith<GesperrtesAngebot> { sm.waehlen("hardcover:29886", Art.BUCH, id, gesperrt = setOf("d2")) }
        // Ohne Sperre geht dieselbe ID durch.
        assertEquals("d2", sm.waehlen("hardcover:29886", Art.BUCH, id)?.aufgabeId)
    }

    @Test
    fun uebersetzteTitelMitNullWerdenIgnoriert() = runTest {
        // Shelfmark kann in titles_by_language null liefern; das darf die Angebote nicht kippen.
        val buch = prozessBuch.replace("\"en\":\"The Trial\"}", "\"en\":\"The Trial\",\"fr\":null}")
        assertTrue(buch.contains("\"fr\":null"))
        val sm = client { respond(antwortMit(buch, unmarkiert), HttpStatusCode.OK, json) }
        assertEquals(1, sm.angebote("hardcover:29886", Art.BUCH).size)
        assertEquals("d1", sm.waehlen("hardcover:29886", Art.BUCH, null)?.aufgabeId)
    }

    @Test
    fun zusatzsucheDarfScheitern() = runTest {
        val suchen = mutableListOf<String>()
        val sm = prozessClient(antwortMit(prozessBuch, englisch, unmarkiert), zusatz = null, suchen = suchen)
        assertEquals(2, sm.angebote("hardcover:29886", Art.BUCH).size)
        assertEquals(2, suchen.size)
    }

    @Test
    fun ohneBuchdatenKeineZusatzsuche() = runTest {
        val suchen = mutableListOf<String>()
        val sm = prozessClient(antwortMit(null, englisch, unmarkiert), suchen = suchen)
        val liste = sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(1, suchen.size)
        // Sprache dann aus der Einstellung: Englisch hinten.
        assertEquals("Kafka, Franz - Der Prozess", liste.first().titel)
    }

    @Test
    fun fremdsprachigerFundOhneZusatzsuche() = runTest {
        val suchen = mutableListOf<String>()
        val buch = prozessBuch.replace("\"language\":null", "\"language\":\"en\"")
        val sm = prozessClient(antwortMit(buch, englisch, unmarkiert), suchen = suchen)
        val liste = sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(1, suchen.size)
        assertEquals("Franz Kafka - The Trial (ENG) [epub]", liste.first().titel)
    }

    @Test
    fun ohneStandardspracheNieZusatzsuche() = runTest {
        var suchen = 0
        val sm = client { req ->
            suchen++
            assertNull(req.url.parameters["manual_query"])
            respond(antwortMit(prozessBuch, englisch, unmarkiert), HttpStatusCode.OK, json)
        }
        sm.angebote("hardcover:29886", Art.BUCH)
        assertEquals(1, suchen)
    }

    @Test
    fun automatischeWahlKenntUebersetzteTitel() = runTest {
        // Buch «The Trial», nur ein deutsches Release: früher KeinPassendesAngebot.
        val sm = client { respond(antwortMit(prozessBuch, unmarkiert), HttpStatusCode.OK, json) }
        assertEquals("d1", sm.waehlen("hardcover:29886", Art.BUCH, null)?.aufgabeId)
    }

    @Test
    fun automatischeWahlKenntTitelDesFunds() = runTest {
        // Die Suche zeigte «Franz Kafka, Der Proceß»; /api/releases liefert «The Trial» ohne Übersetzungen.
        val sm = client { req ->
            if (req.url.encodedPath == "/api/metadata/search") {
                respond(
                    """{"books":[{"provider":"hardcover","provider_id":"29886","title":"Der Proceß","authors":["Franz Kafka"]}]}""",
                    HttpStatusCode.OK, json,
                )
            } else {
                val buch = """{"provider":"hardcover","provider_id":"29886","title":"The Trial","authors":["Franz Kafka"]}"""
                respond(antwortMit(buch, release("p1", "Kafka, Franz - Der Proceß", 900_000)), HttpStatusCode.OK, json)
            }
        }
        assertFailsWith<KeinPassendesAngebot> { sm.waehlen("hardcover:29886", Art.BUCH, null) }
        sm.suche("Kafka Proceß")
        assertEquals("p1", sm.waehlen("hardcover:29886", Art.BUCH, null)?.aufgabeId)
    }
}
