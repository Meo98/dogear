package app.liber.server.vorschlag

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Ich
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.Art
import app.liber.shared.Fund
import app.liber.shared.Vorschlaege
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VorschlaegeTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val db = AnfrageDb(Files.createTempDirectory("liber-vorschlaege").resolve("liber.db"))
    private var jetzt = 1_000_000L
    private val uhr = { jetzt }
    private val speicher = VorschlagSpeicher(db, uhr)

    @AfterTest
    fun schliessen() = db.close()

    // --- ABS: Items mit Fortschritt ---

    private class Buch(
        val id: String,
        val titel: String,
        val autor: String?,
        val reihe: String? = null,
        val genres: List<String> = emptyList(),
        val gelesen: Boolean = true,
    )

    private val bibliothek = mutableListOf<Buch>()

    private fun itemJson(b: Buch): String {
        val reihe = b.reihe?.let { "\"$it\"" } ?: "null"
        val autor = b.autor?.let { "\"$it\"" } ?: "null"
        val genres = b.genres.joinToString(",") { "\"$it\"" }
        return """{"id":"${b.id}","addedAt":1,"media":{"metadata":{"title":"${b.titel}","authorName":$autor,""" +
            """"seriesName":$reihe,"genres":[$genres]},"ebookFormat":"epub"}}"""
    }

    private val absHandler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        when (req.url.encodedPath) {
            "/api/libraries" -> respond("""{"libraries":[{"id":"lib","mediaType":"book"}]}""", HttpStatusCode.OK, json)
            "/api/libraries/lib/items" ->
                respond("""{"results":[${bibliothek.joinToString(",", transform = ::itemJson)}]}""", HttpStatusCode.OK, json)
            "/api/me" -> {
                val fortschritt = bibliothek.filter { it.gelesen }
                    .joinToString(",") { """{"libraryItemId":"${it.id}","progress":0.5,"lastUpdate":1}""" }
                respond("""{"id":"usr_a","username":"a","mediaProgress":[$fortschritt]}""", HttpStatusCode.OK, json)
            }
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    // --- Shelfmark: Metadatensuche nach Parametern ---

    private fun sm(id: String, titel: String, autor: String, reihe: String? = null, nr: Double? = null) =
        Fund("hardcover:$id", titel, listOf(autor), null, null, null, reihe, nr)

    private fun smJson(f: Fund): String {
        val reihe = f.reihe?.let { "\"$it\"" } ?: "null"
        return """{"provider":"hardcover","provider_id":"${f.quelleId.substringAfter(':')}","title":"${f.titel}",""" +
            """"authors":["${f.autoren.first()}"],"series_name":$reihe,"series_position":${f.reihenNummer}}"""
    }

    private val reihen = mutableMapOf<String, List<Fund>>()
    private val vonAutor = mutableMapOf<String, List<Fund>>()

    /** Titel → Treffer beim Auflösen. */
    private val finden = mutableMapOf<String, List<Fund>>()
    private var shelfmarkWeg = false
    private var shelfmarkAnfragen = 0
    private var findenAnfragen = 0

    private val smHandler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        shelfmarkAnfragen++
        if (shelfmarkWeg) throw java.io.IOException("Connection refused")
        assertEquals("/api/metadata/search", req.url.encodedPath)
        val p = req.url.parameters
        val funde = when {
            p["series"] != null -> reihen[p["series"]].orEmpty()
            p["title"] != null -> { findenAnfragen++; finden[p["title"]].orEmpty() }
            p["author"] != null -> vonAutor[p["author"]].orEmpty()
            else -> emptyList()
        }
        respond("""{"books":[${funde.joinToString(",", transform = ::smJson)}]}""", HttpStatusCode.OK, json)
    }

    // --- Quellen ---

    private class FakeQuelle(
        override val name: String,
        val liefern: suspend (Genre) -> List<Kandidat>,
    ) : VorschlagQuelle {
        // Genres laufen parallel: Zähler atomar, sonst gehen Aufrufe verloren (flackerte im Nix-Bau).
        private val zaehler = java.util.concurrent.atomic.AtomicInteger()
        val aufrufe: Int get() = zaehler.get()
        override suspend fun beliebtIn(genre: Genre, sprache: String?, limit: Int): List<Kandidat> {
            zaehler.incrementAndGet()
            assertEquals(30, limit)
            return liefern(genre).take(limit)
        }
    }

    /** Schon aufgelöste Kandidaten (wie die Shelfmark-Quelle): `<präfix><genre>-<i>`. */
    private fun fertige(praefix: String, anzahl: Int): suspend (Genre) -> List<Kandidat> = { g ->
        (1..anzahl).map { i ->
            val f = sm("$praefix${g.schluessel}-$i", "$praefix ${g.schluessel} $i", "Autor $praefix$i")
            Kandidat(f.titel, f.autoren, null, "shelfmark", f)
        }
    }

    private fun dienst(
        quellen: List<VorschlagQuelle> = emptyList(),
        mitDb: Boolean = true,
        scope: kotlinx.coroutines.CoroutineScope? = null,
        warteMs: Long = 3_000,
        aufloesCache: AufloesungsCache? = null,
    ): VorschlagDienst {
        val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(smHandler)))
        val abs = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine(absHandler)))
        val backend = Backend.abs(abs, einst)
        val cache = aufloesCache ?: if (mitDb) speicher else FluechtigerAufloesungsCache()
        val aufloeser = Aufloeser(shelfmark, cache, uhr)
        val s = if (mitDb) speicher else null
        val d = if (mitDb) db else null
        val bib = backend.bibliothek
        val fort = backend.fortschritte
        return if (scope == null) {
            VorschlagDienst(shelfmark, quellen, aufloeser, bib, fort, s, d, uhr = uhr, warteMs = warteMs)
        } else {
            VorschlagDienst(shelfmark, quellen, aufloeser, bib, fort, s, d, uhr = uhr, scope = scope, warteMs = warteMs)
        }
    }

    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    /** Aufrufer zum Token; der Dienst bekommt den Benutzer getrennt, `ich()` liefert nur der Vollständigkeit halber. */
    private fun aufrufer(token: String) = Aufrufer(token) { Ich("usr_a", "a") }

    private suspend fun VorschlagDienst.fuer(benutzer: String, token: String) = fuer(benutzer, aufrufer(token))

    private suspend fun VorschlagDienst.genresSetzen(benutzer: String, token: String, schluessel: List<String>) =
        genresSetzen(benutzer, aufrufer(token), schluessel)

    private fun Vorschlaege.fuerDich() = reihen.firstOrNull { it.genre == null }?.funde.orEmpty()

    private val discworld = (1..8).map { sm("dw$it", "Discworld Band $it", "Terry Pratchett", "Discworld", it.toDouble()) }

    @Test
    fun fuerDichNaechsteInDerReihe() = runTest {
        bibliothek += Buch("li_3", "Discworld Band 3", "Terry Pratchett", "Discworld #3")
        reihen["Discworld"] = discworld
        val v = dienst().fuer("usr_a", "T")
        val fuerDich = v.reihen.single { it.genre == null }
        assertEquals("Für dich", fuerDich.titel)
        assertEquals(listOf(4.0, 5.0), fuerDich.funde.map { it.reihenNummer })
        assertNull(v.hinweis)
    }

    @Test
    fun dublettenNurEinmal() = runTest {
        bibliothek += Buch("li_1", "Pyramids", "Terry Pratchett")
        vonAutor["Terry Pratchett"] = listOf(
            sm("m1", "Mort", "Terry Pratchett"),
            sm("m2", "Mort: A Discworld Novel", "Terry Pratchett"),
            sm("m3", "Mort (Discworld #4)", "Terry Pratchett"),
            sm("m4", "MORT", "Terry Pratchett"),
            sm("m5", "Mort - Gevatter Tod", "Terry Pratchett"),
        )
        val f = dienst().fuer("usr_a", "T").fuerDich()
        assertEquals(listOf("hardcover:m1"), f.map { it.quelleId })
    }

    @Test
    fun bibliothekAusgeschlossen() = runTest {
        bibliothek += Buch("li_1", "Mort", "Terry Pratchett")
        vonAutor["Terry Pratchett"] = listOf(sm("m1", "Mort", "Terry Pratchett"), sm("p1", "Pyramids", "Terry Pratchett"))
        assertEquals(listOf("Pyramids"), dienst().fuer("usr_a", "T").fuerDich().map { it.titel })
    }

    @Test
    fun untertitelZaehltNichtBeimAusschluss() = runTest {
        bibliothek += Buch("li_1", "Mort", "Terry Pratchett")
        bibliothek += Buch("li_2", "Small Gods: A Novel of Discworld", "Terry Pratchett")
        vonAutor["Terry Pratchett"] = listOf(
            sm("m1", "Mort: A Discworld Novel", "Terry Pratchett"),
            sm("s1", "Small Gods", "Terry Pratchett"),
            sm("p1", "Pyramids", "Terry Pratchett"),
        )
        assertEquals(listOf("Pyramids"), dienst().fuer("usr_a", "T").fuerDich().map { it.titel })
    }

    @Test
    fun angefordertesVerschwindetSofort() = runTest {
        bibliothek += Buch("li_1", "Mort", "Terry Pratchett")
        vonAutor["Terry Pratchett"] = listOf(
            sm("p1", "Pyramids", "Terry Pratchett"),
            sm("e1", "Eric", "Terry Pratchett"),
            sm("g1", "Guards! Guards!", "Terry Pratchett"),
        )
        val d = dienst()
        assertEquals(3, d.fuer("usr_a", "T").fuerDich().size)
        assertNotNull(speicher.cache("usr_a"))
        // Gleiche quelleId bzw. gleicher Kerntitel mit gleichem Autor: weg, obwohl der Cache noch frisch ist.
        db.anlegen("usr_a", "hardcover:p1", "Pyramids", listOf("Terry Pratchett"), Art.BUCH, "t1")
        db.anlegen("usr_a", "hardcover:anders", "Eric: Faust", listOf("Terry Pratchett"), Art.BUCH, "t2")
        // Anfragen anderer Benutzer zählen nicht.
        db.anlegen("usr_b", "hardcover:g1", "Guards! Guards!", listOf("Terry Pratchett"), Art.BUCH, "t3")
        assertEquals(listOf("Guards! Guards!"), d.fuer("usr_a", "T").fuerDich().map { it.titel })
    }

    @Test
    fun lieblingsgenresZuerstDannProfil() = runTest {
        // Profil: Humor 1, Science Fiction 1, Fantasy 1 + «epic fantasy» 1 = 2 (Schreibweisen zählen zusammen).
        bibliothek += Buch("a", "A", null, genres = listOf("Humor"))
        bibliothek += Buch("b", "B", null, genres = listOf("Science Fiction"))
        bibliothek += Buch("c", "C", null, genres = listOf("Fantasy"))
        bibliothek += Buch("d", "D", null, genres = listOf("epic fantasy", "Krimi"))
        speicher.genresSetzen("usr_a", listOf("horror", "krimi"))
        val v = dienst(listOf(FakeQuelle("shelfmark", fertige("S", 12)))).fuer("usr_a", "T")
        assertEquals(listOf("horror", "krimi", "fantasy", "humor"), v.reihen.map { it.genre })
        assertEquals("Beliebt in Horror", v.reihen[0].titel)
        assertTrue(v.reihen.all { it.funde.size == 12 })
    }

    @Test
    fun hoechstensVierGenreReihen() = runTest {
        speicher.genresSetzen("usr_a", listOf("horror", "krimi", "fantasy", "humor", "thriller", "klassiker"))
        val q = FakeQuelle("shelfmark", fertige("S", 12))
        val v = dienst(listOf(q)).fuer("usr_a", "T")
        assertEquals(listOf("horror", "krimi", "fantasy", "humor"), v.reihen.map { it.genre })
        assertEquals(4, q.aufrufe)
    }

    @Test
    fun naechsteQuelleFuelltAuf() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        // Erste Quelle: 30 fremde Kandidaten, nur 5 kennt Shelfmark.
        val ol = FakeQuelle("openlibrary") { _ ->
            (1..30).map { i -> Kandidat("Krimi $i", listOf("Anna Autor$i"), null, "openlibrary") }
        }
        for (i in 1..5) finden["Krimi $i"] = listOf(sm("ol$i", "Krimi $i", "Anna Autor$i"))
        val zweite = FakeQuelle("shelfmark", fertige("S", 20))
        val reihe = dienst(listOf(ol, zweite)).fuer("usr_a", "T").reihen.single()
        assertEquals(12, reihe.funde.size)
        assertEquals((1..5).map { "hardcover:ol$it" }, reihe.funde.take(5).map { it.quelleId })
        assertEquals("hardcover:Skrimi-1", reihe.funde[5].quelleId)
    }

    @Test
    fun quelleFaelltAusNaechsteUebernimmt() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi", "horror"))
        val kaputt = FakeQuelle("openlibrary") { throw QuellenFehler("weg") }
        val v = dienst(listOf(kaputt, FakeQuelle("shelfmark", fertige("S", 12)))).fuer("usr_a", "T")
        assertEquals(listOf(12, 12), v.reihen.map { it.funde.size })
        assertNull(v.hinweis)
        assertEquals(2, kaputt.aufrufe)
    }

    @Test
    fun einGenreOhneQuelleFehltNurDieseReihe() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi", "horror"))
        val q = FakeQuelle("shelfmark") { g ->
            if (g.schluessel == "krimi") throw QuellenFehler("weg") else fertige("S", 12)(g)
        }
        val v = dienst(listOf(q)).fuer("usr_a", "T")
        assertEquals(listOf("horror"), v.reihen.map { it.genre })
        assertNull(v.hinweis)
    }

    @Test
    fun aufloesungImSpeicher30Tage() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        finden["Mort"] = listOf(sm("m1", "Mort", "Terry Pratchett"))
        val d = dienst(listOf(FakeQuelle("openlibrary") { listOf(Kandidat("Mort", listOf("Terry Pratchett"), null, "openlibrary")) }))
        assertEquals("hardcover:m1", d.fuer("usr_a", "T").reihen.single().funde.single().quelleId)
        assertEquals(1, findenAnfragen)
        // Neu rechnen (Cache leer): Auflösung kommt aus der Datenbank.
        speicher.genresSetzen("usr_a", listOf("krimi"))
        d.fuer("usr_a", "T")
        assertEquals(1, findenAnfragen)
        jetzt += 31L * 24 * 3600 * 1000
        speicher.genresSetzen("usr_a", listOf("krimi"))
        d.fuer("usr_a", "T")
        assertEquals(2, findenAnfragen)
    }

    @Test
    fun ohneShelfmarkLeereReihenMitHinweis() = runTest {
        shelfmarkWeg = true
        bibliothek += Buch("li_3", "Discworld Band 3", "Terry Pratchett", "Discworld #3")
        speicher.genresSetzen("usr_a", listOf("krimi"))
        val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(smHandler)))
        val ol = FakeQuelle("openlibrary") { listOf(Kandidat("Mort", listOf("Terry Pratchett"), null, "openlibrary")) }
        val v = dienst(listOf(ol, ShelfmarkQuelle(shelfmark))).fuer("usr_a", "T")
        assertEquals(emptyList(), v.reihen)
        assertEquals("Quellen gerade nicht erreichbar", v.hinweis)
        assertNull(speicher.cache("usr_a"))
    }

    @Test
    fun alterCacheSofortNeuImHintergrund() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        val tor = CompletableDeferred<Unit>()
        val q = FakeQuelle("shelfmark") { g ->
            // Zweite Berechnung wartet, bis der Test sie freigibt.
            if (jetzt > 1_000_000L) tor.await()
            fertige(if (jetzt > 1_000_000L) "N" else "A", 12)(g)
        }
        val d = dienst(listOf(q), scope = backgroundScope)
        val erste = d.fuer("usr_a", "T")
        assertEquals(1, q.aufrufe)
        jetzt += 7L * 3600 * 1000
        val alt = d.fuer("usr_a", "T")
        val nochmalAlt = d.fuer("usr_a", "T")
        assertEquals(erste, alt)
        assertEquals(erste, nochmalAlt)
        tor.complete(Unit)
        d.hintergrundAbwarten()
        assertEquals(2, q.aufrufe)
        val (neu, erstellt) = assertNotNull(speicher.cache("usr_a"))
        assertEquals(jetzt, erstellt)
        assertTrue(neu.reihen.single().funde.all { it.quelleId.startsWith("hardcover:N") })
    }

    @Test
    fun gewaehlteGenresOhneTrefferEigenerHinweis() = runTest {
        speicher.genresSetzen("usr_a", listOf("fantasy"))
        // Die Quelle hat nichts (oder nur Bekanntes): nicht «Wähle Genres», die sind ja gewählt.
        val v = dienst(listOf(FakeQuelle("shelfmark") { emptyList() })).fuer("usr_a", "T")
        assertEquals(emptyList(), v.reihen)
        assertEquals("Zu deinen Genres gibt es gerade keine neuen Vorschläge", v.hinweis)
    }

    @Test
    fun ohneProfilKeineReihen() = runTest {
        bibliothek += Buch("li_1", "Mort", "Terry Pratchett", gelesen = false)
        val v = dienst(listOf(FakeQuelle("shelfmark", fertige("S", 12)))).fuer("usr_a", "T")
        assertEquals(emptyList(), v.reihen)
        assertEquals("Wähle Genres, damit hier Vorschläge erscheinen", v.hinweis)
        assertEquals(0, shelfmarkAnfragen)
    }

    @Test
    fun ohneDbNurFluechtigerCacheOhneLieblingsgenres() = runTest {
        bibliothek += Buch("a", "A", null, genres = listOf("Horror"))
        val q = FakeQuelle("shelfmark", fertige("S", 12))
        val d = dienst(listOf(q), mitDb = false)
        assertEquals(listOf("horror"), d.fuer("usr_a", "T").reihen.map { it.genre })
        // Ohne Datenbank hält das Ergebnis nur im Speicher (sonst ginge eine Hintergrund-Berechnung verloren).
        d.fuer("usr_a", "T")
        assertEquals(1, q.aufrufe)
        assertEquals(false, d.genresSetzen("usr_a", "T", listOf("krimi")))
    }

    @Test
    fun unerwarteterFehlerEinerQuelleKostetNurDieReihe() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        val kaputt = FakeQuelle("openlibrary") { throw IllegalStateException("Fehler im Code") }
        val v = dienst(listOf(kaputt, FakeQuelle("shelfmark", fertige("S", 3)))).fuer("usr_a", "T")
        assertEquals(3, v.reihen.single().funde.size)
    }

    // --- Fix-Runde 1: kalter Cache, Single-Flight, Negativ-Eintrag, robustes Auflösen ---

    private fun langsam(tor: CompletableDeferred<Unit>) = FakeQuelle("shelfmark") { g -> tor.await(); fertige("S", 12)(g) }

    @Test
    fun kalterCacheBlockiertNichtUndLiefertDanachAusDemCache() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        val tor = CompletableDeferred<Unit>()
        val q = langsam(tor)
        val d = dienst(listOf(q), warteMs = 200)
        val start = System.nanoTime()
        val kalt = d.fuer("usr_a", "T")
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000, "kalter Aufruf muss begrenzt warten")
        assertEquals(emptyList(), kalt.reihen)
        assertEquals("Vorschläge werden berechnet", kalt.hinweis)
        tor.complete(Unit)
        d.hintergrundAbwarten()
        val danach = d.fuer("usr_a", "T")
        assertEquals(listOf("krimi"), danach.reihen.map { it.genre })
        assertNull(danach.hinweis)
        assertEquals(1, q.aufrufe)
    }

    @Test
    fun zweiKalteAufrufeEineBerechnung() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        val tor = CompletableDeferred<Unit>()
        val q = langsam(tor)
        val d = dienst(listOf(q), warteMs = 200)
        val a = async { d.fuer("usr_a", "T") }
        val b = async { d.fuer("usr_a", "T") }
        assertEquals("Vorschläge werden berechnet", a.await().hinweis)
        assertEquals("Vorschläge werden berechnet", b.await().hinweis)
        tor.complete(Unit)
        d.hintergrundAbwarten()
        assertEquals(1, q.aufrufe)
    }

    @Test
    fun genresSetzenDannAbrufenEineBerechnung() = runTest {
        val q = FakeQuelle("shelfmark", fertige("S", 12))
        val d = dienst(listOf(q))
        assertTrue(d.genresSetzen("usr_a", "T", listOf("krimi")))
        assertEquals(listOf("krimi"), d.fuer("usr_a", "T").reihen.map { it.genre })
        d.hintergrundAbwarten()
        assertEquals(1, q.aufrufe)
    }

    @Test
    fun quellenWegKurzGemerkt() = runTest {
        shelfmarkWeg = true
        speicher.genresSetzen("usr_a", listOf("krimi"))
        val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine(smHandler)))
        val q = ShelfmarkQuelle(shelfmark)
        val d = dienst(listOf(q))
        assertEquals("Quellen gerade nicht erreichbar", d.fuer("usr_a", "T").hinweis)
        val nachErster = shelfmarkAnfragen
        jetzt += 2L * 60 * 1000
        assertEquals("Quellen gerade nicht erreichbar", d.fuer("usr_a", "T").hinweis)
        assertEquals(nachErster, shelfmarkAnfragen)
        assertNull(speicher.cache("usr_a"))
        // Nach 3 Minuten wird es wieder versucht.
        jetzt += 2L * 60 * 1000
        d.fuer("usr_a", "T")
        assertTrue(shelfmarkAnfragen > nachErster)
    }

    @Test
    fun einKaputterKandidatKostetNurIhn() = runTest {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        for (i in 1..3) finden["Krimi $i"] = listOf(sm("ol$i", "Krimi $i", "Anna Autor$i"))
        val kaputterCache = object : AufloesungsCache {
            override fun holen(schluessel: String) =
                if (schluessel.startsWith("krimi 2|")) throw IllegalStateException("kaputt") else speicher.holen(schluessel)
            override fun merken(schluessel: String, fund: Fund?) = speicher.merken(schluessel, fund)
        }
        val ol = FakeQuelle("openlibrary") { _ -> (1..3).map { i -> Kandidat("Krimi $i", listOf("Anna Autor$i"), null, "openlibrary") } }
        val v = dienst(listOf(ol), aufloesCache = kaputterCache).fuer("usr_a", "T")
        assertEquals(listOf("hardcover:ol1", "hardcover:ol3"), v.reihen.single().funde.map { it.quelleId })
    }

    @Test
    fun fuerDichOhneLeerenKerntitel() = runTest {
        bibliothek += Buch("li_1", "Eric", "Terry Pratchett")
        vonAutor["Terry Pratchett"] = listOf(
            sm("x1", "(Mort) By Terry Pratchett (Author) Paperback on", "Terry Pratchett"),
            sm("p1", "Pyramids", "Terry Pratchett"),
        )
        assertEquals(listOf("Pyramids"), dienst().fuer("usr_a", "T").fuerDich().map { it.titel })
    }
}
