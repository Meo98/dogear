package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsItemQuelle
import app.liber.server.bibliothek.lesen.AudioLeser
import app.liber.server.bibliothek.lesen.AudioProbe
import app.liber.server.bibliothek.lesen.UngueltigeDatei
import app.liber.server.verwaltung.VerwaltungTestHilfe
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Schattenbericht gegen ein ABS im Speicher (nie das Live-ABS): dieselbe synthetische Bibliothek wie im
 * [GleichheitTest] (Fixture `gleichheit-items.json`, Pfade auf den Temp-Ordner umgeschrieben), selbst gescannt
 * mit ID-Übernahme. Gezielte Verfälschungen der ABS-Seite müssen als Abweichung erscheinen.
 */
class SchattenberichtTest {

    private val ordner: Path = Files.createTempDirectory("liber-schatten").toRealPath()
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecher: Path = Files.createDirectories(medien.resolve("buecher"))
    private val hoer: Path = Files.createDirectories(medien.resolve("hoerbuecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Wartezeit 0 (Fix-Welle C): Bücher ohne ABS-Item entstehen gleich und erscheinen als «nur nativ».
    private val einst = Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache"), stateDir = ordner.resolve("state"), absWartenMs = 0)

    private val mitAudio: Boolean = if (System.getenv("LIBER_TESTS_STRENG") == "1") {
        true
    } else {
        Werkzeuge.vorhanden(Werkzeuge.ffmpeg) && Werkzeuge.vorhanden(Werkzeuge.ffprobe)
    }

    init {
        TestMedien.epub(
            buecher.resolve("Das Leuchtfeuer.epub"), titel = "Das Leuchtfeuer", autor = "Ada Beispiel",
            reihe = "Küstenlichter" to "2", epub3Reihe = false,
        )
        TestMedien.pdf(buecher.resolve("Ein Bericht.pdf"), titel = "Ein Bericht", autor = null)
        TestMedien.cbz(buecher.resolve("Heft der Woche.cbz"))
        TestMedien.cbz(buecher.resolve("Nachtfalter.cbr"))
        if (mitAudio) {
            TestMedien.audio(
                hoer.resolve("Stille Nacht.m4b"), sekunden = 3.0,
                tags = mapOf("title" to "Stille Nacht", "album" to "Stille Nacht", "artist" to "Erika Muster"),
            )
            val weg = Files.createDirectories(hoer.resolve("Hans Autor/Langer Weg"))
            for (n in 1..2) {
                TestMedien.audio(
                    weg.resolve("0$n.mp3"), sekunden = 2.0,
                    tags = mapOf("title" to "Teil $n", "album" to "Langer Weg", "artist" to "Hans Autor", "track" to "$n"),
                )
            }
        }
    }

    @AfterTest
    fun aufraeumen() {
        scope.cancel()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    // ---------- ABS im Speicher ----------

    private fun ino(p: Path): Long = Files.getAttribute(p, "unix:ino") as Long

    /** Eine ABS-Spur; [rel] ist `metadata.relPath` (relativ zum Item-Ordner), null = ohne `metadata`. */
    private fun spur(id: String, datei: Path, start: Double, dauer: Double, mime: String, rel: String? = null) = buildJsonObject {
        put("index", 1)
        put("startOffset", start)
        put("duration", dauer)
        put("title", datei.fileName.toString())
        put("contentUrl", "/api/items/$id/file/${ino(datei)}")
        put("mimeType", mime)
        if (rel != null) put("metadata", buildJsonObject { put("filename", datei.fileName.toString()); put("relPath", rel) })
    }

    private fun kapitel(vararg starts: Pair<Double, Double>) = JsonArray(
        starts.mapIndexed { i, (s, e) -> buildJsonObject { put("id", i); put("start", s); put("end", e); put("title", "Kapitel $i") } },
    )

    /** Ein ABS 2.38 im Speicher: Items wie in der Fixture, erweiterte Items mit Spuren/Kapiteln je ID. */
    private inner class FakeAbs {
        val items: MutableList<JsonObject> = run {
            val text = VerwaltungTestHilfe.fixture("gleichheit-items.json").replace("/srv/medien/", "$medien/")
            LiberJson.parseToJsonElement(text).jsonObject["results"]!!.jsonArray.map { it.jsonObject }
                .filter { mitAudio || it["id"]!!.jsonPrimitive.content !in setOf("li_g5", "li_g6") }
                .map { item ->
                    // ABS hat Cover für EPUB und Comics (eingebettet); beim PDF hier von Hand gesetzt.
                    if (item["id"]!!.jsonPrimitive.content in setOf("li_g1", "li_g2", "li_g3", "li_g4")) {
                        item.media("coverPath", JsonPrimitive("$medien/cover-${item["id"]!!.jsonPrimitive.content}.jpg"))
                    } else {
                        item
                    }
                }.toMutableList()
        }
        val spuren = HashMap<String, JsonArray>()
        val kapitel = HashMap<String, JsonArray>()
        val anfragen = CopyOnWriteArrayList<String>()
        val gleichzeitig = AtomicInteger()
        val hoechstens = AtomicInteger()
        @Volatile var itemPause = 0L
        /** Diese Items beantwortet `GET /api/items/{id}` mit 404 (inzwischen in ABS gelöscht). */
        val itemWeg: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** Diese Items liefert ABS als kaputtes JSON. */
        val itemKaputt: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        init {
            if (mitAudio) {
                spuren["li_g5"] = JsonArray(listOf(spur("li_g5", hoer.resolve("Stille Nacht.m4b"), 0.0, 3.0, "audio/mp4")))
                kapitel["li_g5"] = JsonArray(emptyList())
                val weg = hoer.resolve("Hans Autor/Langer Weg")
                spuren["li_g6"] = JsonArray(
                    listOf(spur("li_g6", weg.resolve("01.mp3"), 0.0, 2.0, "audio/mpeg"), spur("li_g6", weg.resolve("02.mp3"), 2.0, 2.0, "audio/mpeg")),
                )
                // ABS bildet bei mehreren Dateien ohne Kapitel eines je Datei.
                kapitel["li_g6"] = kapitel(0.0 to 2.0, 2.0 to 4.0)
            }
        }

        fun aendern(id: String, f: (JsonObject) -> JsonObject) {
            val i = items.indexOfFirst { it["id"]!!.jsonPrimitive.content == id }
            items[i] = f(items[i])
        }

        private val json = headersOf(HttpHeaders.ContentType, "application/json")

        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
            val pfad = req.url.encodedPath
            val token = req.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ").orEmpty()
            anfragen += "${req.method.value} $pfad"
            when {
                // ABLAUF-TOKEN: authorize, Bibliotheken und Liste gehen noch; erst der Item-Abruf bekommt 401
                // (das Token läuft mitten im Bericht ab).
                token == "ABLAUF-TOKEN" && pfad.startsWith("/api/items/") -> respond("", HttpStatusCode.Unauthorized)
                token !in setOf("TEST-TOKEN", "LESER-TOKEN", "ABLAUF-TOKEN") -> respond("", HttpStatusCode.Unauthorized)
                pfad == "/api/authorize" && req.method == HttpMethod.Post -> respond(
                    VerwaltungTestHilfe.fixture(if (token == "LESER-TOKEN") "authorize-leser.json" else "authorize-admin.json"),
                    HttpStatusCode.OK, json,
                )
                pfad == "/api/libraries" -> respond(
                    """{"libraries":[{"id":"lib_test","name":"Test","mediaType":"book","folders":""" +
                        """[{"fullPath":"$buecher"},{"fullPath":"$hoer"}]}]}""",
                    HttpStatusCode.OK, json,
                )
                pfad == "/api/libraries/lib_test/items" -> respond(
                    buildJsonObject { put("results", JsonArray(items.toList())) }.toString(), HttpStatusCode.OK, json,
                )
                pfad.startsWith("/api/items/") -> {
                    val id = pfad.removePrefix("/api/items/")
                    val item = items.firstOrNull { it["id"]!!.jsonPrimitive.content == id }
                    if (item == null || id in itemWeg) {
                        respond("", HttpStatusCode.NotFound)
                    } else if (id in itemKaputt) {
                        respond("{kaputt", HttpStatusCode.OK, json)
                    } else {
                        val jetzt = gleichzeitig.incrementAndGet()
                        hoechstens.accumulateAndGet(jetzt, ::maxOf)
                        try {
                            if (itemPause > 0) delay(itemPause)
                            val erweitert = item
                                .media("tracks", spuren[id] ?: JsonArray(emptyList()))
                                .media("chapters", kapitel[id] ?: JsonArray(emptyList()))
                            respond(erweitert.toString(), HttpStatusCode.OK, json)
                        } finally {
                            gleichzeitig.decrementAndGet()
                        }
                    }
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        val client = AbsClient("http://abs.test", AbsClient.httpClient(MockEngine(handler)))
    }

    private fun JsonObject.mit(k: String, v: JsonElement) = JsonObject(this + (k to v))
    private fun JsonObject.media(k: String, v: JsonElement) = mit("media", this["media"]!!.jsonObject.mit(k, v))
    private fun JsonObject.meta(k: String, v: JsonElement) =
        media("metadata", this["media"]!!.jsonObject["metadata"]!!.jsonObject.mit(k, v))

    private val abs = FakeAbs()

    /** Scan mit ID-Übernahme (E19) über dasselbe Fake-ABS. */
    private fun gescannt(): NativeDienst {
        val dienst = NativeDienst(
            BibliothekDb(anfrageDb), einst, scope, istAdmin = { it == "TEST-TOKEN" },
            absIds = AbsItemQuelle(abs.client, "TEST-TOKEN"),
        )
        runBlocking { dienst.scanner.vollscan() }
        return dienst
    }

    private fun vergleich(d: NativeDienst) = SchattenVergleich(abs.client, d.db, d.wurzeln, d.scanner, d.extraktion.audio)

    private fun bericht(d: NativeDienst = gescannt()): SchattenBericht = runBlocking { vergleich(d).bericht("TEST-TOKEN") }

    private val anzahl get() = if (mitAudio) 6 else 4

    private fun id(o: JsonObject) = o["id"]!!.jsonPrimitive.content

    /** Ein weiteres ABS-Item nach der Vorlage [vorlage] (Fixture-ID) an [pfad]. */
    private fun neuesItem(vorlage: String, neueId: String, pfad: Path, titel: String): JsonObject =
        abs.items.first { id(it) == vorlage }.mit("id", JsonPrimitive(neueId)).mit("path", JsonPrimitive(pfad.toString()))
            .mit("relPath", JsonPrimitive(medien.relativize(pfad).toString())).meta("title", JsonPrimitive(titel))

    private fun SchattenBericht.zeile(feld: String, rel: String? = null) =
        abweichungen.single { it.feld == feld && (rel == null || it.relPfad == rel) }

    private fun langerWegSpuren(vararg spuren: Triple<String, Double, Double>) {
        val weg = hoer.resolve("Hans Autor/Langer Weg")
        abs.spuren["li_g6"] = JsonArray(spuren.map { (datei, start, dauer) -> spur("li_g6", weg.resolve(datei), start, dauer, "audio/mpeg") })
    }

    // ---------- Tests ----------

    @Test
    fun gleicheBibliothekKeineAbweichung() {
        val b = bericht()
        assertEquals(emptyList(), b.abweichungen)
        assertEquals(emptyList(), b.nurAbs)
        assertEquals(emptyList(), b.nurNativ)
        assertEquals(anzahl, b.buecherAbs)
        assertEquals(anzahl, b.buecherNativ)
        assertEquals(anzahl, b.gleich)
        assertFalse(b.scanLaeuft)
        // Alle eigenen Bücher tragen die ABS-ID (E19).
        val erwartet = mutableListOf(SchattenWurzel("buecher", 4, 4, 0))
        erwartet += if (mitAudio) SchattenWurzel("hoerbuecher", 2, 2, 0) else SchattenWurzel("hoerbuecher", 0, 0, 0)
        assertEquals(erwartet, b.wurzeln)
        // Spuren und Kapitel nur für Hörbücher abgerufen.
        val abrufe = abs.anfragen.filter { it.startsWith("GET /api/items/") }.sorted()
        assertEquals(if (mitAudio) listOf("GET /api/items/li_g5", "GET /api/items/li_g6") else emptyList(), abrufe)
    }

    @Test
    fun verfaelschteSpurdauerWirdRot() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        val d = gescannt()
        val weg = hoer.resolve("Hans Autor/Langer Weg")
        abs.spuren["li_g6"] = JsonArray(
            listOf(spur("li_g6", weg.resolve("01.mp3"), 0.0, 2.0, "audio/mpeg"), spur("li_g6", weg.resolve("02.mp3"), 2.0, 5.0, "audio/mpeg")),
        )
        val b = bericht(d)
        val a = b.abweichungen.single()
        assertEquals("hoerbuecher/Hans Autor/Langer Weg", a.relPfad)
        assertEquals("spurdauer[1]", a.feld)
        assertEquals("5.0", a.abs)
        assertNull(a.erwartet)
        assertEquals(anzahl - 1, b.gleich)
    }

    @Test
    fun hoerbuchAutorAbweichungIstEcht() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        // Liber liest den Autor wie ABS (artist vor album_artist): eine Abweichung ist nie Tag-Vorrang.
        val d = gescannt()
        abs.aendern("li_g5") { it.meta("authorName", JsonPrimitive("Fremder Autor")) }
        val b = bericht(d)
        val z = b.zeile("autor", "hoerbuecher/Stille Nacht.m4b")
        assertEquals("Fremder Autor", z.abs)
        assertEquals("Erika Muster", z.nativ)
        assertNull(z.erwartet)
    }

    @Test
    fun sprecherTagVorrangNurMitNarratorTag() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        // Mit narrator-Tag nimmt Liber ihn, ABS den composer: erwartet.
        val datei = TestMedien.audio(
            hoer.resolve("Sprecherbuch.mp3"), sekunden = 2.0,
            tags = mapOf("album" to "Sprecherbuch", "artist" to "Autor Eins", "narrator" to "Sprecher Zwei", "composer" to "Sprecher Drei"),
        )
        abs.items += neuesItem("li_g5", "li_spr", datei, "Sprecherbuch").meta("authorName", JsonPrimitive("Autor Eins"))
            .meta("narratorName", JsonPrimitive("Sprecher Drei"))
        abs.spuren["li_spr"] = JsonArray(listOf(spur("li_spr", datei, 0.0, 2.0, "audio/mpeg")))
        val d = gescannt()
        // Ohne narrator-Tag (Stille Nacht) ist ein anderer ABS-Sprecher echt.
        abs.aendern("li_g5") { it.meta("narratorName", JsonPrimitive("Sprecher Vier")) }
        val b = bericht(d)
        val mit = b.zeile("sprecher", "hoerbuecher/Sprecherbuch.mp3")
        assertEquals("Sprecher Drei", mit.abs)
        assertEquals("Sprecher Zwei", mit.nativ)
        assertEquals(ERWARTET_TAG_VORRANG, mit.erwartet)
        assertNull(b.zeile("sprecher", "hoerbuecher/Stille Nacht.m4b").erwartet)
    }

    /** Ein Hörbuch `<name>.mp3` mit narrator/composer-Tags, als ABS-Item [id] mit dem ABS-Sprecher [absSprecher]. */
    private fun sprecherbuch(id: String, name: String, narrator: String?, composer: String?, absSprecher: String) {
        val tags = buildMap {
            put("album", name)
            put("artist", "Autor Eins")
            narrator?.let { put("narrator", it) }
            composer?.let { put("composer", it) }
        }
        val datei = TestMedien.audio(hoer.resolve("$name.mp3"), sekunden = 2.0, tags = tags)
        abs.items += neuesItem("li_g5", id, datei, name).meta("authorName", JsonPrimitive("Autor Eins"))
            .meta("narratorName", JsonPrimitive(absSprecher))
        abs.spuren[id] = JsonArray(listOf(spur(id, datei, 0.0, 2.0, "audio/mpeg")))
    }

    @Test
    fun sprecherNurErwartetWennRangfolgeDieAbweichungErklaert() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        // narrator ≠ composer, aber ABS hat weder den composer noch Liber etwas anderes als narrator: echt.
        sprecherbuch("li_s1", "Fremdsprecher", "Sprecher Zwei", "Sprecher Drei", absSprecher = "Sprecher Vier")
        // narrator == composer: die Rangfolge kann nichts erklären.
        sprecherbuch("li_s2", "Gleichsprecher", "Sprecher Zwei", "Sprecher Zwei", absSprecher = "Sprecher Vier")
        // Kein composer: ABS hat dann keinen Sprecher, Liber den narrator: erwartet.
        sprecherbuch("li_s3", "Nurnarrator", "Sprecher Zwei", null, absSprecher = "")
        val b = bericht(gescannt())
        assertNull(b.zeile("sprecher", "hoerbuecher/Fremdsprecher.mp3").erwartet)
        assertNull(b.zeile("sprecher", "hoerbuecher/Gleichsprecher.mp3").erwartet)
        assertEquals(ERWARTET_TAG_VORRANG, b.zeile("sprecher", "hoerbuecher/Nurnarrator.mp3").erwartet)
    }

    @Test
    fun ffprobeFehlerImBerichtIstEcht() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        sprecherbuch("li_s1", "Sprecherbuch", "Sprecher Zwei", "Sprecher Drei", absSprecher = "Sprecher Drei")
        val d = gescannt()
        val kaputt = object : AudioLeser() {
            override fun proben(pfad: Path): AudioProbe = throw UngueltigeDatei("ffprobe kaputt")
        }
        val b = runBlocking { SchattenVergleich(abs.client, d.db, d.wurzeln, d.scanner, kaputt).bericht("TEST-TOKEN") }
        assertNull(b.zeile("sprecher", "hoerbuecher/Sprecherbuch.mp3").erwartet)
    }

    @Test
    fun ffprobeImBerichtHoechstensZweiGleichzeitig() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        for (i in 1..5) sprecherbuch("li_s$i", "Buch $i", "Sprecher Zwei", "Sprecher Drei", absSprecher = "Sprecher Drei")
        val d = gescannt()
        val echt = d.extraktion.audio!!
        val jetzt = AtomicInteger()
        val hoechstens = AtomicInteger()
        val zaehlend = object : AudioLeser() {
            override fun proben(pfad: Path): AudioProbe {
                hoechstens.accumulateAndGet(jetzt.incrementAndGet(), ::maxOf)
                try {
                    Thread.sleep(150)
                    return echt.proben(pfad)
                } finally {
                    jetzt.decrementAndGet()
                }
            }
        }
        val b = runBlocking { SchattenVergleich(abs.client, d.db, d.wurzeln, d.scanner, zaehlend).bericht("TEST-TOKEN") }
        assertEquals(5, b.abweichungen.count { it.feld == "sprecher" && it.erwartet == ERWARTET_TAG_VORRANG })
        assertTrue(hoechstens.get() in 1..2, "gleichzeitig: ${hoechstens.get()}")
    }

    @Test
    fun vertauschteSpurfolgeWirdRot() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        val d = gescannt()
        val weg = hoer.resolve("Hans Autor/Langer Weg")
        abs.spuren["li_g6"] = JsonArray(
            listOf(spur("li_g6", weg.resolve("02.mp3"), 0.0, 2.0, "audio/mpeg"), spur("li_g6", weg.resolve("01.mp3"), 2.0, 2.0, "audio/mpeg")),
        )
        val a = bericht(d).abweichungen.single()
        assertEquals("spurfolge", a.feld)
        assertEquals("02.mp3, 01.mp3", a.abs)
        assertEquals("01.mp3, 02.mp3", a.nativ)
        // Alle Spuren in einem Ordner: keine Disc-Regel, also eine echte Abweichung.
        assertNull(a.erwartet)
    }

    @Test
    fun fehlenderTitelUnterschied() {
        val d = gescannt()
        abs.aendern("li_g2") { it.meta("title", JsonPrimitive("Ein anderer Bericht")) }
        val a = bericht(d).abweichungen.single()
        assertEquals(SchattenAbweichung("buecher/Ein Bericht.pdf", "titel", "Ein anderer Bericht", "Ein Bericht"), a)
    }

    @Test
    fun nurAbsUndNurNativ() {
        // ABS kennt «Heft der Woche» nicht, dafür ein Buch, das es im Ordner nicht (mehr) gibt.
        val heft = abs.items.first { it["id"]!!.jsonPrimitive.content == "li_g3" }
        abs.items.remove(heft)
        abs.items += heft.mit("id", JsonPrimitive("li_weg")).mit("path", JsonPrimitive("$buecher/Verschwunden.epub"))
            .mit("relPath", JsonPrimitive("Verschwunden.epub")).meta("title", JsonPrimitive("Verschwunden"))
        val b = bericht()
        assertEquals(listOf(SchattenEintrag("buecher/Verschwunden.epub", "Verschwunden")), b.nurAbs)
        assertEquals(listOf(SchattenEintrag("buecher/Heft der Woche.cbz", "Heft der Woche")), b.nurNativ)
        assertEquals(emptyList(), b.abweichungen)
        assertEquals(anzahl - 1, b.gleich)
        // Das Heft hat beim Scan kein ABS-Gegenstück gefunden: eigene ID.
        assertEquals(SchattenWurzel("buecher", 4, 3, 1), b.wurzeln.first())
    }

    @Test
    fun erwarteteAbweichungenMarkiert() {
        // Teil-Ordner: ABS führt «Serie/Teil 1» als Buch, Liber hängt ihn an «Serie».
        TestMedien.epub(Files.createDirectories(buecher.resolve("Serie/Teil 1")).resolve("Band.epub"), titel = "Band")
        abs.items += abs.items.first().mit("id", JsonPrimitive("li_teil")).mit("path", JsonPrimitive("$buecher/Serie/Teil 1"))
            .mit("relPath", JsonPrimitive("Serie/Teil 1")).meta("title", JsonPrimitive("Teil 1"))
        // ABS hat für PDFs kein Cover.
        abs.aendern("li_g2") { it.media("coverPath", JsonNull) }
        val b = bericht()
        assertEquals(listOf(SchattenEintrag("buecher/Serie/Teil 1", "Teil 1", ERWARTET_TEIL)), b.nurAbs)
        assertEquals("buecher/Serie", b.nurNativ.single().relPfad)
        assertEquals(ERWARTET_TEIL, b.nurNativ.single().erwartet)
        val cover = b.abweichungen.single()
        assertEquals("cover", cover.feld)
        assertEquals("nein", cover.abs)
        assertEquals("ja", cover.nativ)
        assertTrue(cover.erwartet!!.startsWith("PDF-Cover"))
    }

    // ---------- Review I1–I5: erwartet darf nie eine echte Abweichung verdecken ----------

    @Test
    fun titelNieErwartetDurchRangfolge() {
        // Ordner mit Beigabe: Autor und Reihe dürfen erwartet sein, der Titel nie.
        val mappe = Files.createDirectories(buecher.resolve("Mappe"))
        TestMedien.epub(mappe.resolve("Buch.epub"), titel = "Buch")
        Files.writeString(
            mappe.resolve("metadata.opf"),
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0">""" +
                """<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Buch</dc:title></metadata></package>""",
        )
        abs.items += neuesItem("li_g1", "li_mappe", mappe, "Anders").meta("authorName", JsonPrimitive("Fremder Autor"))
        // Ein Ordner, der wirklich «Jahr - Titel» heisst: ABS behält den Namen, Liber nimmt das Jahr heraus.
        val jahrbuch = Files.createDirectories(buecher.resolve("2019 - Jahrbuch"))
        TestMedien.epub(jahrbuch.resolve("buch.epub"), titel = "Jahrbuch")
        abs.items += neuesItem("li_g1", "li_jahr", jahrbuch, "2019 - Jahrbuch")
        val d = gescannt()
        // Präfix allein reicht nicht; nur genau «Jahr - Titel» ist die Ordnername-Regel.
        abs.aendern("li_g2") { it.meta("title", JsonPrimitive("Nicht Ein Bericht")) }
        abs.aendern("li_g3") { it.meta("title", JsonPrimitive("2019 - Heft der Woche")) }
        if (mitAudio) abs.aendern("li_g5") { it.meta("title", JsonPrimitive("Laute Nacht")) }
        val b = bericht(d)
        assertNull(b.zeile("titel", "buecher/Mappe").erwartet)
        assertEquals(ERWARTET_BEIGABE, b.zeile("autor", "buecher/Mappe").erwartet)
        assertNull(b.zeile("titel", "buecher/Ein Bericht.pdf").erwartet)
        // Die Form «Jahr - Titel» allein reicht nicht: Der Ordner heisst «Heft der Woche», also echt.
        assertNull(b.zeile("titel", "buecher/Heft der Woche.cbz").erwartet)
        assertEquals(ERWARTET_ORDNERNAME, b.zeile("titel", "buecher/2019 - Jahrbuch").erwartet)
        if (mitAudio) assertNull(b.zeile("titel", "hoerbuecher/Stille Nacht.m4b").erwartet)
        assertEquals(SchattenZaehler(echt = if (mitAudio) 4 else 3, erwartet = 1), b.felder["titel"])
    }

    @Test
    fun discNurBeiReinerOrdnerfolge() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        val cds = hoer.resolve("Zwei CDs")
        val tags = mapOf("album" to "Zwei CDs", "artist" to "Hans Autor")
        val a1 = TestMedien.audio(Files.createDirectories(cds.resolve("CD1")).resolve("01.mp3"), sekunden = 1.0, tags = tags)
        val a2 = TestMedien.audio(cds.resolve("CD1/02.mp3"), sekunden = 1.0, tags = tags)
        val b1 = TestMedien.audio(Files.createDirectories(cds.resolve("CD2")).resolve("01.mp3"), sekunden = 1.0, tags = tags)
        abs.items += neuesItem("li_g6", "li_cd", cds, "Zwei CDs").media("duration", JsonPrimitive(3.0))
            .media("numAudioFiles", JsonPrimitive(3))
        val d = gescannt()
        fun folge(vararg dateien: Path) {
            abs.spuren["li_cd"] = JsonArray(dateien.mapIndexed { i, f -> spur("li_cd", f, i.toDouble(), 1.0, "audio/mpeg") })
        }
        // Nur die Ordner vertauscht (CD 2 vor CD 1): erwartet.
        folge(b1, a1, a2)
        assertEquals(ERWARTET_DISC, bericht(d).zeile("spurfolge", "hoerbuecher/Zwei CDs").erwartet)
        // Innerhalb von CD 1 vertauscht: echt, obwohl die Spuren in mehreren Ordnern liegen.
        folge(a2, a1, b1)
        assertNull(bericht(d).zeile("spurfolge", "hoerbuecher/Zwei CDs").erwartet)
    }

    @Test
    fun ohneInoNachOrdnerUndDateiname() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        // Gleiche Dateinamen in zwei CD-Ordnern: ohne ino zählt der Pfad im Item, nicht nur der Name.
        val cds = hoer.resolve("Zwei CDs")
        val tags = mapOf("album" to "Zwei CDs", "artist" to "Hans Autor")
        val a = TestMedien.audio(Files.createDirectories(cds.resolve("CD1")).resolve("01.mp3"), sekunden = 1.0, tags = tags)
        val b = TestMedien.audio(Files.createDirectories(cds.resolve("CD2")).resolve("01.mp3"), sekunden = 1.0, tags = tags)
        abs.items += neuesItem("li_g6", "li_cd", cds, "Zwei CDs").media("duration", JsonPrimitive(2.0))
            .media("numAudioFiles", JsonPrimitive(2))
        val d = gescannt()
        anfrageDb.verbindung.prepareStatement("UPDATE datei SET ino = NULL WHERE buch = 'li_cd'").use { it.executeUpdate() }
        fun folge(vararg dateien: Pair<Path, String>) {
            abs.spuren["li_cd"] = JsonArray(dateien.mapIndexed { i, (f, rel) -> spur("li_cd", f, i.toDouble(), 1.0, "audio/mpeg", rel) })
        }
        folge(a to "CD1/01.mp3", b to "CD2/01.mp3")
        assertTrue(bericht(d).abweichungen.none { it.relPfad == "hoerbuecher/Zwei CDs" && it.feld == "spurfolge" })
        // ABS spielt CD 2 zuerst: das muss auffallen, obwohl beide Dateien «01.mp3» heissen.
        folge(b to "CD2/01.mp3", a to "CD1/01.mp3")
        val z = bericht(d).zeile("spurfolge", "hoerbuecher/Zwei CDs")
        assertEquals("CD2/01.mp3, CD1/01.mp3", z.abs)
        assertTrue(z.nativ!!.startsWith("CD1/01.mp3, CD2/01.mp3"), z.nativ)
        assertEquals(ERWARTET_DISC, z.erwartet)
    }

    @Test
    fun nurListenKuerzenEchtVorErwartet() {
        // Je Liste ein erwarteter (Teil-Ordner) und ein echter Eintrag; bei einer Zeile bleibt der echte.
        TestMedien.epub(Files.createDirectories(buecher.resolve("Serie/Teil 1")).resolve("Band.epub"), titel = "Band")
        TestMedien.epub(buecher.resolve("Zuletzt neu.epub"), titel = "Zuletzt neu")
        abs.items += abs.items.first().mit("id", JsonPrimitive("li_teil")).mit("path", JsonPrimitive("$buecher/Serie/Teil 1"))
            .mit("relPath", JsonPrimitive("Serie/Teil 1")).meta("title", JsonPrimitive("Teil 1"))
        abs.items += abs.items.first().mit("id", JsonPrimitive("li_weg")).mit("path", JsonPrimitive("$buecher/Verschwunden.epub"))
            .mit("relPath", JsonPrimitive("Verschwunden.epub")).meta("title", JsonPrimitive("Verschwunden"))
        val d = gescannt()
        val voll = bericht(d)
        assertEquals(2, voll.nurAbs.size)
        assertEquals(2, voll.nurNativ.size)
        val b = runBlocking { SchattenVergleich(abs.client, d.db, d.wurzeln, d.scanner, maxZeilen = 1).bericht("TEST-TOKEN") }
        assertTrue(b.gekuerzt)
        assertEquals(listOf(SchattenEintrag("buecher/Verschwunden.epub", "Verschwunden")), b.nurAbs)
        assertEquals(listOf(SchattenEintrag("buecher/Zuletzt neu.epub", "Zuletzt neu")), b.nurNativ)
    }

    @Test
    fun ohneInoNachDateiname() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        val d = gescannt()
        anfrageDb.verbindung.prepareStatement("UPDATE datei SET ino = NULL WHERE buch = 'li_g6'").use { it.executeUpdate() }
        // Gleiche Folge nach Dateiname: keine Zeile.
        assertEquals(emptyList(), bericht(d).abweichungen)
        langerWegSpuren(Triple("02.mp3", 0.0, 2.0), Triple("01.mp3", 2.0, 2.0))
        val z = bericht(d).zeile("spurfolge")
        assertTrue(z.nativ!!.contains("ino fehlt"), z.nativ)
        assertNull(z.erwartet)
    }

    @Test
    fun ungleicheSpurzahlVergleichtGemeinsame() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        val d = gescannt()
        // ABS hat nur die zweite Spur, und die ist zu lang.
        langerWegSpuren(Triple("02.mp3", 0.0, 5.0))
        val b = bericht(d)
        assertEquals("1", b.zeile("spuren").abs)
        val dauer = b.zeile("spurdauer[1]")
        assertEquals("5.0", dauer.abs)
        assertNull(dauer.erwartet)
        // Und die Reihenfolge gemeinsamer Spuren zählt auch bei ungleicher Anzahl.
        langerWegSpuren(Triple("02.mp3", 0.0, 2.0), Triple("01.mp3", 2.0, 2.0), Triple("01.mp3", 4.0, 2.0))
        assertNull(bericht(d).zeile("spurfolge").erwartet)
    }

    @Test
    fun kapitelstartBleibtEcht() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        val d = gescannt()
        // Gleiche Anzahl, falscher Start: echt, auch bei mehreren Dateien.
        abs.kapitel["li_g6"] = kapitel(0.0 to 3.0, 3.0 to 4.0)
        assertNull(bericht(d).zeile("kapitelstart[1]").erwartet)
        // Andere Anzahl: nur die Anzahl ist erwartet, ein Start ohne Gegenstück bleibt echt.
        abs.kapitel["li_g6"] = kapitel(0.0 to 1.0, 1.0 to 2.0, 2.0 to 4.0)
        val b = bericht(d)
        assertEquals(ERWARTET_KAPITEL, b.zeile("kapitel").erwartet)
        val start = b.zeile("kapitelstart[1]")
        assertEquals("1.0", start.abs)
        assertNull(start.erwartet)
    }

    // ---------- Review: Kleinere Punkte ----------

    @Test
    fun zweiterBerichtGleichzeitig429() {
        val d = gescannt()
        abs.aendern("li_g2") { it.media("numAudioFiles", JsonPrimitive(1)) }
        abs.itemPause = 1500
        VerwaltungTestHilfe.mitAbs(abs.handler, schatten = vergleich(d)) {
            kotlinx.coroutines.coroutineScope {
                val erster = async { client.get("/api/verwaltung/schatten") { bearerAuth("TEST-TOKEN") } }
                delay(500)
                val zweiter = client.get("/api/verwaltung/schatten") { bearerAuth("TEST-TOKEN") }
                assertEquals(HttpStatusCode.TooManyRequests, zweiter.status)
                assertEquals("no-store", zweiter.headers[HttpHeaders.CacheControl])
                assertEquals(HttpStatusCode.OK, erster.await().status)
            }
            // Danach geht es wieder.
            abs.itemPause = 0
            assertEquals(HttpStatusCode.OK, client.get("/api/verwaltung/schatten") { bearerAuth("TEST-TOKEN") }.status)
        }
    }

    @Test
    fun zeilenGekappt() {
        val d = gescannt()
        abs.aendern("li_g2") { it.meta("title", JsonPrimitive("X")) }
        abs.aendern("li_g3") { it.meta("title", JsonPrimitive("Y")) }
        val b = runBlocking { SchattenVergleich(abs.client, d.db, d.wurzeln, d.scanner, maxZeilen = 1).bericht("TEST-TOKEN") }
        assertTrue(b.gekuerzt)
        assertEquals(1, b.abweichungen.size)
        assertEquals(SchattenZaehler(2, 0), b.felder["titel"])
        assertFalse(bericht(d).gekuerzt)
    }

    @Test
    fun abgelaufenesTokenBleibt401() {
        val d = gescannt()
        // Erst der Item-Abruf bekommt 401: Der Bericht bricht mit 401 ab (kein 500, keine «abruf»-Zeile).
        abs.aendern("li_g2") { it.media("numAudioFiles", JsonPrimitive(1)) }
        abs.anfragen.clear()
        VerwaltungTestHilfe.mitAbs(abs.handler, schatten = vergleich(d)) {
            val r = client.get("/api/verwaltung/schatten") { bearerAuth("ABLAUF-TOKEN") }
            assertEquals(HttpStatusCode.Unauthorized, r.status)
        }
        assertTrue("GET /api/libraries/lib_test/items" in abs.anfragen, abs.anfragen.toString())
        assertTrue(abs.anfragen.any { it.startsWith("GET /api/items/") }, abs.anfragen.toString())
        val fehler = kotlin.test.assertFailsWith<app.liber.server.abs.AbsFehler> {
            runBlocking { vergleich(d).bericht("ABLAUF-TOKEN") }
        }
        assertEquals(401, fehler.status)
    }

    @Test
    fun andererFehlerBeimAbrufNurEineZeile() {
        val d = gescannt()
        abs.aendern("li_g2") { it.media("numAudioFiles", JsonPrimitive(1)) }
        abs.itemKaputt += "li_g2"
        val z = bericht(d).abweichungen.single()
        assertEquals("abruf", z.feld)
        assertEquals("buecher/Ein Bericht.pdf", z.relPfad)
    }

    @Test
    fun gleicheWurzelnamenEindeutig() {
        val zweite = Files.createDirectories(medien.resolve("zwei/buecher"))
        TestMedien.epub(zweite.resolve("Das Leuchtfeuer.epub"), titel = "Zweites Leuchtfeuer")
        val dienst = NativeDienst(
            BibliothekDb(anfrageDb), einst.copy(hoerbuecherDir = zweite), scope, istAdmin = { it == "TEST-TOKEN" },
            absIds = AbsItemQuelle(abs.client, "TEST-TOKEN"),
        )
        runBlocking { dienst.scanner.vollscan() }
        val b = bericht(dienst)
        val namen = b.wurzeln.map { it.name }
        assertEquals(namen.distinct(), namen)
        val zweitesBuch = b.nurNativ.single { it.titel == "Zweites Leuchtfeuer" }.relPfad
        assertFalse(zweitesBuch.startsWith("buecher/"), zweitesBuch)
        assertTrue(b.abweichungen.none { it.relPfad == zweitesBuch })
    }

    @Test
    fun doppelterAbsPfadMehrdeutig() {
        val d = gescannt()
        abs.items += abs.items.first { id(it) == "li_g2" }.mit("id", JsonPrimitive("li_g2b"))
        val b = bericht(d)
        assertEquals(SchattenAbweichung("buecher/Ein Bericht.pdf", "mehrdeutig", "2 ABS-Items", null), b.zeile("mehrdeutig"))
        assertEquals(setOf("li_g2", "li_g2b").size, b.nurAbs.count { it.mehrdeutig })
        assertEquals(anzahl - 1, b.gleich)
    }

    @Test
    fun uebernommenNurBeiRichtigerZuordnung() {
        val d = gescannt()
        // Danach tauscht ABS die IDs zweier Bücher: am Pfad liegt jetzt jeweils die ID des anderen.
        abs.aendern("li_g1") { it.mit("id", JsonPrimitive("tmp")) }
        abs.aendern("li_g2") { it.mit("id", JsonPrimitive("li_g1")) }
        abs.aendern("tmp") { it.mit("id", JsonPrimitive("li_g2")) }
        val b = bericht(d)
        assertEquals(SchattenWurzel("buecher", 4, 2, 2), b.wurzeln.first())
        assertEquals(2, b.abweichungen.count { it.feld == "id" && it.erwartet == null })
    }

    @Test
    fun itemAbrufFehltNurEineZeile() {
        val d = gescannt()
        abs.aendern("li_g2") { it.media("numAudioFiles", JsonPrimitive(1)) }
        abs.itemWeg += "li_g2"
        val b = bericht(d)
        assertEquals(listOf(SchattenAbweichung("buecher/Ein Bericht.pdf", "abruf", "ABS 404", null)), b.abweichungen)
        assertEquals(anzahl - 1, b.gleich)
    }

    @Test
    fun hoechstensVierItemAbrufeGleichzeitig() {
        // Zehn E-Books, die ABS als Bücher mit Audio meldet: jedes braucht einen Item-Abruf.
        for (i in 1..10) {
            val p = TestMedien.epub(buecher.resolve("Band $i.epub"), titel = "Band $i")
            abs.items += abs.items.first().mit("id", JsonPrimitive("li_b$i")).mit("path", JsonPrimitive(p.toString()))
                .mit("relPath", JsonPrimitive("Band $i.epub")).meta("title", JsonPrimitive("Band $i"))
                .media("numAudioFiles", JsonPrimitive(1))
        }
        val d = gescannt()
        abs.itemPause = 150
        bericht(d)
        assertEquals(10 + (if (mitAudio) 2 else 0), abs.anfragen.count { it.startsWith("GET /api/items/") })
        assertTrue(abs.hoechstens.get() in 2..MAX_ITEM_ABRUFE, "gleichzeitig: ${abs.hoechstens.get()}")
    }

    @Test
    fun ohneAdmin403OhneItemAbruf() {
        val d = gescannt()
        abs.anfragen.clear()
        VerwaltungTestHilfe.mitAbs(abs.handler, schatten = vergleich(d)) {
            val r = client.get("/api/verwaltung/schatten") { bearerAuth("LESER-TOKEN") }
            assertEquals(HttpStatusCode.Forbidden, r.status)
            assertEquals(listOf("POST /api/authorize"), abs.anfragen.toList())
        }
    }

    @Test
    fun ohneSchatten503() {
        VerwaltungTestHilfe.mitAbs(abs.handler, schatten = null) {
            val r = client.get("/api/verwaltung/schatten") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
            assertEquals(Fehler("Schattenbetrieb aus"), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            assertEquals("no-store", r.headers[HttpHeaders.CacheControl])
        }
    }

    @Test
    fun berichtOhneAbsolutePfade() {
        val d = gescannt()
        // Dazu ein ABS-Item ausserhalb der Wurzeln und ein verfälschter Titel, damit alle Listen etwas enthalten.
        abs.items += abs.items.first().mit("id", JsonPrimitive("li_aussen")).mit("path", JsonPrimitive("$ordner/anderswo/Fremd.epub"))
            .mit("relPath", JsonPrimitive("Fremd.epub")).meta("title", JsonPrimitive("Fremd"))
        abs.aendern("li_g1") { it.meta("title", JsonPrimitive("Anders")) }
        VerwaltungTestHilfe.mitAbs(abs.handler, schatten = vergleich(d)) {
            val r = client.get("/api/verwaltung/schatten") { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("no-store", r.headers[HttpHeaders.CacheControl])
            val text = r.bodyAsText()
            val b = LiberJson.decodeFromString(SchattenBericht.serializer(), text)
            assertEquals(listOf(SchattenEintrag("Fremd.epub", "Fremd")), b.nurAbs)
            assertEquals("titel", b.abweichungen.single().feld)
            val texte = mutableListOf<String>()
            fun sammeln(e: JsonElement) {
                when (e) {
                    is JsonObject -> e.values.forEach(::sammeln)
                    is JsonArray -> e.forEach(::sammeln)
                    is JsonPrimitive -> if (e.isString) texte += e.content
                    else -> {}
                }
            }
            sammeln(LiberJson.parseToJsonElement(text))
            assertTrue(texte.isNotEmpty())
            assertEquals(emptyList(), texte.filter { it.startsWith(ordner.toString()) || it.startsWith("/") })
            assertFalse(text.contains(ordner.toString()))
            assertFalse(text.contains("TEST-TOKEN"))
        }
    }

    private companion object {
        const val ERWARTET_TEIL = "Teil/Part-Ordner gehören zum Elternordner"
        const val ERWARTET_BEIGABE = "Beigabe-Rangfolge (eingebettet vor Beigabe)"
        const val ERWARTET_ORDNERNAME = "Ordnername-Regel (Jahr/Reihe im Namen)"
        const val ERWARTET_DISC = "Spurreihenfolge nach Disc/Track"
        const val ERWARTET_KAPITEL = "Kapitel je Datei"
        const val ERWARTET_TAG_VORRANG = "Sprecher aus narrator-Tag (ABS: composer)"
    }
}
