package app.dogear.app.offline

import app.dogear.app.daten.ApiFehler
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import app.dogear.shared.ComicInhalt
import app.dogear.shared.ComicSeite
import app.dogear.shared.Fortschritt
import app.dogear.shared.HoerbuchInhalt
import app.dogear.shared.Kapitel
import app.dogear.shared.Spur
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.OutputStream
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val MB = 1_000_000L

/** Quelle-Attrappe: liefert kleine Inhalte und merkt sich, was verlangt wurde. */
private class FakeQuelle(private val seitenZahl: Int = 8, private val spurenZahl: Int = 3) : DownloadQuelle {
    val seiten: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    val spuren = mutableListOf<Int>()
    var dateiLadungen = 0

    /** Wirft beim Laden dieser Seite. */
    var seiteWirftBei: Int? = null

    /** Ordner der fertigen Seiten (für [seiteWirftBei]). */
    var seitenOrdner: File? = null

    /** Seiten 0..[index]-1 fertig? Dispatchers.IO startet die Seiten nicht zwingend der Reihe nach. */
    private fun seitenDavorFertig(index: Int): Boolean {
        val ordner = seitenOrdner ?: return seiten.size >= index
        return (0 until index).all { File(ordner, "$it.jpg").exists() }
    }
    var coverWirft: Exception? = null
    var fortschrittStand: Fortschritt? = Fortschritt("b1", 0.25, "loc", false, 7)

    override suspend fun buch(id: String): BuchDetail = error("nicht gebraucht")

    override suspend fun comicInhalt(id: String) =
        ComicInhalt(id, (0 until seitenZahl).map { ComicSeite(it, "s$it.jpg") })

    override suspend fun hoerbuch(id: String) = HoerbuchInhalt(
        id, 30.0 * spurenZahl, listOf(Kapitel(0, "K", 0.0, 30.0 * spurenZahl)),
        (0 until spurenZahl).map { Spur(it, 30.0 * it, 30.0, "audio/mpeg") },
    )

    override suspend fun fortschritt(id: String): Fortschritt? = fortschrittStand

    /** Inhalt der Buchdatei; null = «BUCH-<id>». */
    var dateiInhalt: String? = null

    /** Gemeldete Content-Length; null = echte Länge. */
    var gemeldeteLaenge: Long? = null

    /** Gesetzt: nach dem ersten Teil anhalten ([dateiBegonnen]) und auf diese Freigabe warten. */
    var dateiSperre: CompletableDeferred<Unit>? = null
    val dateiBegonnen = CompletableDeferred<Unit>()

    /** Gesetzt: nach so vielen Bytes reisst die Verbindung ab (NichtErreichbar). */
    var reisstNach: Int? = null

    /** false: der Server kennt kein Range und liefert immer die ganze Datei (200). */
    var rangeGeht = true

    /** Verlangte Startbytes jeder Ladung. */
    val dateiAb = mutableListOf<Long>()

    override suspend fun dateiLaden(id: String, ab: Long, ziel: (Beginn) -> OutputStream) {
        dateiLadungen++
        dateiAb += ab
        liefern((dateiInhalt ?: "BUCH-$id").toByteArray(), ab, ziel)
    }

    private suspend fun liefern(daten: ByteArray, ab: Long, ziel: (Beginn) -> OutputStream) {
        val start = if (rangeGeht) ab.toInt() else 0
        val aus = ziel(Beginn(start.toLong(), gemeldeteLaenge ?: daten.size.toLong()))
        val rest = daten.copyOfRange(start, daten.size)
        reisstNach?.let { n ->
            aus.write(rest, 0, n)
            aus.flush()
            throw ApiFehler.NichtErreichbar
        }
        val sperre = dateiSperre
        if (sperre != null) {
            aus.write(rest, 0, 2)
            aus.flush()
            dateiBegonnen.complete(Unit)
            sperre.await()
            aus.write(rest, 2, rest.size - 2)
        } else {
            aus.write(rest)
        }
    }

    override suspend fun seiteLaden(id: String, index: Int, ziel: OutputStream) {
        if (index == seiteWirftBei) {
            // Erst wenn die Seiten davor fertig auf der Platte sind (es laden zwei gleichzeitig, das Umbenennen
            // kommt erst nach dem Laden), damit der Test nicht vom Takt abhängt.
            while (!seitenDavorFertig(index)) delay(1)
            // Halb geschrieben, dann reisst das Netz.
            ziel.write("halb".toByteArray())
            throw ApiFehler.NichtErreichbar
        }
        seiten += index
        ziel.write("SEITE-$index".toByteArray())
    }

    val spurAb = mutableListOf<Long>()

    override suspend fun spurLaden(id: String, index: Int, ab: Long, ziel: (Beginn) -> OutputStream) {
        spuren += index
        spurAb += ab
        liefern("SPUR-$index".toByteArray(), ab, ziel)
    }

    override suspend fun coverLaden(id: String, ziel: OutputStream) {
        coverWirft?.let { throw it }
        ziel.write("COVER".toByteArray())
    }
}

class HerunterladerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val gemerkt = mutableListOf<Pair<String, Fortschritt?>>()

    private fun detail(format: BuchFormat, id: String = "b1", groesse: Long? = 1000) = BuchDetail(
        BuchKurz(id, "Titel", null, null, format, 1, null), null, null, null, groesse,
    )

    private fun herunterlader(quelle: DownloadQuelle, frei: Long = 10_000 * MB) =
        Herunterlader(quelle, tmp.root, { frei }, { id, f -> gemerkt += id to f })

    private fun ordner(id: String = "b1") = File(tmp.root, id)

    private fun teilDateien() = tmp.root.walk().filter { it.name.endsWith(".teil") }.toList()

    @Test
    fun epubLandetAlsBuchEpub() = runTest {
        val bytes = herunterlader(FakeQuelle()).laden(detail(BuchFormat.EPUB)) {}
        assertEquals("BUCH-b1", File(ordner(), "buch.epub").readText())
        assertTrue(File(ordner(), "detail.json").exists())
        assertTrue(File(ordner(), "cover.jpg").exists())
        assertEquals(ordner().walk().filter { it.isFile }.sumOf { it.length() }, bytes)
        assertTrue(teilDateien().isEmpty())
    }

    @Test
    fun pdfLandetAlsBuchPdf() = runTest {
        herunterlader(FakeQuelle()).laden(detail(BuchFormat.PDF)) {}
        assertEquals("BUCH-b1", File(ordner(), "buch.pdf").readText())
    }

    @Test
    fun comicLaedtAlleSeitenGross() = runTest {
        val q = FakeQuelle(seitenZahl = 8)
        val anteile = Collections.synchronizedList(mutableListOf<Float>())
        herunterlader(q).laden(detail(BuchFormat.CBZ)) { anteile += it }
        assertEquals((0 until 8).toList(), q.seiten.sorted())
        assertTrue(File(ordner(), "inhalt.json").exists())
        for (i in 0 until 8) assertEquals("SEITE-$i", File(ordner(), "seiten/$i.jpg").readText())
        assertEquals(1f, anteile.max())
    }

    @Test
    fun fortsetzenUeberspringtFertigeSeiten() = runTest {
        val seiten = File(ordner(), "seiten").also { it.mkdirs() }
        for (i in 0..4) File(seiten, "$i.jpg").writeText("ALT-$i")
        val q = FakeQuelle(seitenZahl = 8)
        herunterlader(q).laden(detail(BuchFormat.CBR)) {}
        assertEquals(listOf(5, 6, 7), q.seiten.sorted())
        assertEquals("ALT-0", File(seiten, "0.jpg").readText())
    }

    @Test
    fun abbruchLaesstKeineHalbenDateien() = runTest {
        val q = FakeQuelle(seitenZahl = 8).apply { seiteWirftBei = 3; seitenOrdner = File(ordner(), "seiten") }
        assertFailsWith<ApiFehler.NichtErreichbar> { herunterlader(q).laden(detail(BuchFormat.CBZ)) {} }
        assertTrue(teilDateien().isEmpty())
        assertFalse(File(ordner(), "seiten/3.jpg").exists())
        for (i in 0..2) assertEquals("SEITE-$i", File(ordner(), "seiten/$i.jpg").readText())
        assertTrue(gemerkt.isEmpty())
    }

    @Test
    fun hoerbuchLaedtSpurenUndInhalt() = runTest {
        val q = FakeQuelle(spurenZahl = 3)
        val anteile = mutableListOf<Float>()
        herunterlader(q).laden(detail(BuchFormat.HOERBUCH)) { anteile += it }
        assertEquals(listOf(0, 1, 2), q.spuren)
        assertTrue(File(ordner(), "inhalt.json").readText().contains("audio/mpeg"))
        for (i in 0..2) assertEquals("SPUR-$i", File(ordner(), "spuren/$i.audio").readText())
        assertEquals(1f, anteile.last())
        assertEquals(0, q.dateiLadungen)
    }

    @Test
    fun coverFehlerStoertNicht() = runTest {
        val q = FakeQuelle().apply { coverWirft = ApiFehler.Server("kein Cover") }
        herunterlader(q).laden(detail(BuchFormat.EPUB)) {}
        assertTrue(File(ordner(), "buch.epub").exists())
        assertFalse(File(ordner(), "cover.jpg").exists())
        assertTrue(teilDateien().isEmpty())
    }

    @Test
    fun zuWenigSpeicherMeldet() = runTest {
        val q = FakeQuelle()
        val e = assertFailsWith<ZuWenigSpeicher> {
            herunterlader(q, frei = 100 * MB).laden(detail(BuchFormat.EPUB, groesse = 50 * MB)) {}
        }
        assertEquals(100 * MB, e.frei)
        assertEquals(0, q.dateiLadungen)
    }

    @Test
    fun fortschrittWirdGemerkt() = runTest {
        val q = FakeQuelle()
        herunterlader(q).laden(detail(BuchFormat.EPUB)) {}
        assertEquals(listOf("b1" to q.fortschrittStand), gemerkt)
    }

    @Test
    fun ungueltigeIdAbgelehnt() = runTest {
        val q = FakeQuelle()
        assertFailsWith<ApiFehler.Server> { herunterlader(q).laden(detail(BuchFormat.EPUB, id = "../x")) {} }
        assertEquals(0, q.dateiLadungen)
        assertFalse(File(tmp.root.parentFile, "x").exists())
    }

    @Test
    fun paralleleLaeufeTeilenKeineTeilDatei() = runTest {
        // Lauf B (alt, durch REPLACE abgelöst) hängt mitten in der Datei, Lauf A (neu) lädt derweil fertig.
        val alt = FakeQuelle().apply { dateiInhalt = "ALT-VOLLSTAENDIG"; dateiSperre = CompletableDeferred() }
        val b = async { runCatching { herunterlader(alt).laden(detail(BuchFormat.EPUB, groesse = null)) {} } }
        alt.dateiBegonnen.await()
        val neu = FakeQuelle().apply { dateiInhalt = "NEU-VOLLSTAENDIG" }
        herunterlader(neu).laden(detail(BuchFormat.EPUB, groesse = null)) {}
        assertEquals("NEU-VOLLSTAENDIG", File(ordner(), "buch.epub").readText())
        alt.dateiSperre!!.complete(Unit)
        val ergebnisB = b.await()
        // Was auch immer der alte Lauf tut: die fertige Datei ist nie ein halber Stand.
        assertTrue(ergebnisB.isSuccess, "alter Lauf: ${ergebnisB.exceptionOrNull()}")
        assertTrue(File(ordner(), "buch.epub").readText() in setOf("NEU-VOLLSTAENDIG", "ALT-VOLLSTAENDIG"))
        assertTrue(teilDateien().isEmpty())
    }

    @Test
    fun kurzeDateiGiltNichtAlsFertig() = runTest {
        val q = FakeQuelle().apply { gemeldeteLaenge = 100 }
        assertFailsWith<ApiFehler.NichtErreichbar> { herunterlader(q).laden(detail(BuchFormat.EPUB)) {} }
        assertFalse(File(ordner(), "buch.epub").exists())
        assertTrue(teilDateien().isEmpty())
    }

    @Test
    fun vorhandeneDateiMitFalscherGroesseWirdNeuGeladen() = runTest {
        ordner().mkdirs()
        File(ordner(), "buch.epub").writeText("BU")
        val q = FakeQuelle()
        herunterlader(q).laden(detail(BuchFormat.EPUB, groesse = "BUCH-b1".length.toLong())) {}
        assertEquals(1, q.dateiLadungen)
        assertEquals("BUCH-b1", File(ordner(), "buch.epub").readText())
        // Passt die Grösse, wird nicht neu geladen.
        herunterlader(q).laden(detail(BuchFormat.EPUB, groesse = "BUCH-b1".length.toLong())) {}
        assertEquals(1, q.dateiLadungen)
    }

    @Test
    fun abgerissenerDownloadWirdFortgesetzt() = runTest {
        val q = FakeQuelle().apply { dateiInhalt = "0123456789"; reisstNach = 4 }
        assertFailsWith<ApiFehler.NichtErreichbar> { herunterlader(q).laden(detail(BuchFormat.EPUB, groesse = 10)) {} }
        assertFalse(File(ordner(), "buch.epub").exists())
        assertTrue(teilDateien().isEmpty())
        assertEquals("0123", File(ordner(), "buch.epub.rest").readText())
        q.reisstNach = null
        herunterlader(q).laden(detail(BuchFormat.EPUB, groesse = 10)) {}
        assertEquals(listOf(0L, 4L), q.dateiAb)
        assertEquals("0123456789", File(ordner(), "buch.epub").readText())
        assertFalse(File(ordner(), "buch.epub.rest").exists())
        assertTrue(teilDateien().isEmpty())
    }

    @Test
    fun ohneRangeBeginntFortsetzenVonVorn() = runTest {
        ordner().mkdirs()
        File(ordner(), "buch.epub.rest").writeText("XXXX")
        val q = FakeQuelle().apply { dateiInhalt = "0123456789"; rangeGeht = false }
        herunterlader(q).laden(detail(BuchFormat.EPUB, groesse = 10)) {}
        assertEquals(listOf(4L), q.dateiAb)
        assertEquals("0123456789", File(ordner(), "buch.epub").readText())
        assertFalse(File(ordner(), "buch.epub.rest").exists())
    }

    @Test
    fun abgerisseneSpurWirdFortgesetzt() = runTest {
        val q = FakeQuelle(spurenZahl = 1).apply { reisstNach = 2 }
        assertFailsWith<ApiFehler.NichtErreichbar> { herunterlader(q).laden(detail(BuchFormat.HOERBUCH)) {} }
        assertEquals("SP", File(ordner(), "spuren/0.audio.rest").readText())
        q.reisstNach = null
        herunterlader(q).laden(detail(BuchFormat.HOERBUCH)) {}
        assertEquals(listOf(0L, 2L), q.spurAb)
        assertEquals("SPUR-0", File(ordner(), "spuren/0.audio").readText())
        assertFalse(File(ordner(), "spuren/0.audio.rest").exists())
    }
}
