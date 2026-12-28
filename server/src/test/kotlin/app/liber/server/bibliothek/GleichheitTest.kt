package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backendBauen
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.shared.Suchergebnis
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Dieselbe synthetische Bibliothek einmal so, wie ABS sie meldet (`gleichheit-items.json`, von Hand
 * nach den ABS-Regeln für genau diese Dateien geschrieben), und einmal selbst gescannt: `/api/bibliothek`
 * und `/api/suche` müssen unter `abs` und `nativ` dieselben Bücher liefern (ohne `id`/`hinzugefuegt`,
 * Dauer ±0,5 s). Die Hörbücher gibt es nur mit ffmpeg; ohne fehlen sie auf beiden Seiten.
 */
class GleichheitTest {

    private val ordner: Path = Files.createTempDirectory("liber-gleich")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecher: Path = Files.createDirectories(medien.resolve("buecher"))
    private val hoer: Path = Files.createDirectories(medien.resolve("hoerbuecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Hörbücher nur mit ffmpeg (Erzeugen) und ffprobe (Lesen); im strengen Lauf müssen beide da sein. */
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
        // CBR als ZIP mit Endung .cbr (so liegen viele «CBR» tatsächlich vor).
        TestMedien.cbz(buecher.resolve("Nachtfalter.cbr"))
        if (mitAudio) {
            TestMedien.audio(
                hoer.resolve("Stille Nacht.m4b"), sekunden = 3.0,
                tags = mapOf("title" to "Stille Nacht", "album" to "Stille Nacht", "artist" to "Erika Muster"),
            )
            val ordner = Files.createDirectories(hoer.resolve("Hans Autor/Langer Weg"))
            for (n in 1..2) {
                TestMedien.audio(
                    ordner.resolve("0$n.mp3"), sekunden = 2.0,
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

    private val einst = Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache"), stateDir = ordner.resolve("state"))

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    /** ABS mit genau dieser Bibliothek; ohne Fortschritt, damit `fortschritt` auf beiden Seiten null ist. */
    private val abs = AbsClient(
        "http://abs.test",
        AbsClient.httpClient(
            MockEngine { anfrage ->
                val json = headersOf(HttpHeaders.ContentType, "application/json")
                when (anfrage.url.encodedPath) {
                    "/api/me" -> respond("""{"id":"usr_1","username":"leser1","mediaProgress":[]}""", HttpStatusCode.OK, json)
                    "/api/libraries" -> respond(
                        """{"libraries":[{"id":"lib_test","name":"Test","mediaType":"book","folders":[]}]}""",
                        HttpStatusCode.OK, json,
                    )
                    "/api/libraries/lib_test/items" -> respond(fixture("gleichheit-items.json"), HttpStatusCode.OK, json)
                    else -> respond("", HttpStatusCode.NotFound)
                }
            },
        ),
    )

    private val shelfmark = ShelfmarkClient(
        "http://shelfmark.test",
        ShelfmarkClient.httpClient(MockEngine { respond("", HttpStatusCode.NotFound) }),
    )

    private fun abfragen(backend: Backend, pfad: String): String {
        var text = ""
        testApplication {
            application { liber(backend, if (backend.art == BackendArt.ABS) einstAbs else einstNativ, shelfmark, null, null) }
            val r = client.get(pfad) { bearerAuth("TEST-TOKEN") }
            assertEquals(HttpStatusCode.OK, r.status, "$pfad unter ${backend.art}: ${r.bodyAsText()}")
            text = r.bodyAsText()
        }
        return text
    }

    private fun liste(text: String): List<BuchKurz> = LiberJson.decodeFromString(ListSerializer(BuchKurz.serializer()), text)

    private fun treffer(text: String): List<BuchKurz> = LiberJson.decodeFromString(Suchergebnis.serializer(), text).bibliothek

    /** Ohne Audio fehlen die Hörbücher auch auf der ABS-Seite. */
    private fun ohneHoerbuecherFallsNoetig(b: List<BuchKurz>) = if (mitAudio) b else b.filter { it.format != BuchFormat.HOERBUCH }

    /** Vergleichbar: ohne `id`/`hinzugefuegt`, nach Titel sortiert. */
    private fun vergleichbar(b: List<BuchKurz>): List<BuchKurz> =
        b.map { it.copy(id = "", hinzugefuegt = 0) }.sortedBy { it.titel }

    private fun assertGleich(erwartet: List<BuchKurz>, ist: List<BuchKurz>, was: String) {
        val e = vergleichbar(erwartet)
        val i = vergleichbar(ist)
        assertEquals(e.map { it.titel }, i.map { it.titel }, "$was: Titel")
        e.zip(i).forEach { (a, n) ->
            assertEquals(a.copy(dauerSekunden = null), n.copy(dauerSekunden = null), "$was: ${a.titel}")
            val da = a.dauerSekunden
            val dn = n.dauerSekunden
            if ((da == null) != (dn == null)) fail("$was: ${a.titel} Dauer $da gegen $dn")
            if (da != null && dn != null) assertTrue(abs(da - dn) <= 0.5, "$was: ${a.titel} Dauer $da gegen $dn")
        }
    }

    /** Jede Seite mit ihren eigenen Einstellungen, auch in den Routen (Review Task 19). */
    private val einstNativ = einst.copy(backend = BackendArt.NATIV)
    private val einstAbs = einst.copy(backend = BackendArt.ABS)

    private fun beide(test: (abs: Backend, nativ: Backend) -> Unit) {
        val dienst = NativeDienst(
            BibliothekDb(anfrageDb), einstNativ, scope, istAdmin = { it == "TEST-TOKEN" },
        )
        runBlocking { dienst.scanner.vollscan() }
        val nativ = backendBauen(einstNativ, abs, dienst)
        val absBackend = backendBauen(einstAbs, abs, dienst)
        assertEquals(BackendArt.ABS, absBackend.art)
        assertEquals(BackendArt.NATIV, nativ.art)
        test(absBackend, nativ)
    }

    @Test
    fun bibliothekGleich() = beide { absBackend, nativ ->
        val vonAbs = ohneHoerbuecherFallsNoetig(liste(abfragen(absBackend, "/api/bibliothek")))
        val selbst = liste(abfragen(nativ, "/api/bibliothek"))
        assertEquals(if (mitAudio) 6 else 4, vonAbs.size, "Fixture: ${vonAbs.map { it.titel }}")
        assertGleich(vonAbs, selbst, "/api/bibliothek")
    }

    @Test
    fun sucheGleich() = beide { absBackend, nativ ->
        // Titelwort, Autor, Reihe und ein Wort in mehreren Titeln (nur mit Audio zwei Treffer).
        for (q in listOf("leuchtfeuer", "beispiel", "küstenlichter", "nachtfalter", "bericht", "nacht", "muster", "langer weg")) {
            val vonAbs = ohneHoerbuecherFallsNoetig(treffer(abfragen(absBackend, "/api/suche?q=$q")))
            val selbst = treffer(abfragen(nativ, "/api/suche?q=$q"))
            assertTrue(vonAbs.isNotEmpty() || (!mitAudio && q in setOf("muster", "langer weg")), "keine ABS-Treffer für «$q»")
            assertGleich(vonAbs, selbst, "/api/suche?q=$q")
        }
    }
}
