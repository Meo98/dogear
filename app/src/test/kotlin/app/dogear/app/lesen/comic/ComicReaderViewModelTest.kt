package app.dogear.app.lesen.comic

import androidx.room.Room
import app.dogear.app.daten.lokal.DogearDb
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.app.daten.sync.FortschrittWeg
import app.dogear.app.offline.DownloadAblage
import app.dogear.app.testApi
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import coil3.network.httpHeaders
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import app.dogear.app.ui.Laden
import app.dogear.shared.ComicInhalt
import app.dogear.shared.ComicSeite
import app.dogear.shared.DogearJson
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// ComicQuelle braucht Room und Coil-Anfragen mit Context, darum Robolectric.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComicReaderViewModelTest {
    private val zeit = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(zeit)
    private val gespeichert = java.util.concurrent.CopyOnWriteArrayList<FortschrittSetzen>()

    /** Virtuelle Zeit läuft sofort; DataStore und MockEngine arbeiten aber auf echten Threads, darauf wird gewartet. */
    /** Lässt echte Threads [ms] Zeit, ohne die virtuelle Uhr zu bewegen; ein verfrühter Speicheraufruf würde sichtbar. */
    private fun pumpe(ms: Long) {
        val ende = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < ende) { zeit.runCurrent(); Thread.sleep(5) }
    }

    private fun warte(bedingung: () -> Boolean) {
        val ende = System.currentTimeMillis() + 5000
        while (!bedingung()) {
            zeit.advanceUntilIdle()
            check(System.currentTimeMillis() < ende) { "Zeitüberschreitung" }
            Thread.sleep(5)
        }
    }

    @BeforeTest fun start() = Dispatchers.setMain(dispatcher)
    @AfterTest fun ende() = Dispatchers.resetMain()

    /** Fortschritt-Attrappe: liefert den vorgegebenen Stand, Speicherungen landen in [gespeichert]. */
    private inner class FakeWeg(private val stand: Fortschritt?) : FortschrittWeg {
        override suspend fun lesen(buchId: String): Fortschritt? = stand
        override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) {
            gespeichert += f
        }
    }

    private fun vm(
        anzahl: Int = 50,
        locator: String? = null,
        gespeichertVorher: Boolean = true,
        inhaltLaden: suspend (String) -> ComicInhalt = { id -> ComicInhalt(id, (0 until anzahl).map { ComicSeite(it, "$it.jpg") }) },
    ): ComicReaderViewModel {
        val weg = FakeWeg(if (gespeichertVorher) Fortschritt("b1", 0.5, locator, false, 1L) else null)
        return ComicReaderViewModel(weg, inhaltLaden, "b1", CoroutineScope(dispatcher))
    }

    @Test
    fun `startetAufGespeicherterSeite`() {
        val v = vm(locator = comicLocator(41))
        warte { v.zustand.value !is Laden.Laeuft }
        assertIs<Laden.Fertig<Int>>(v.zustand.value)
        assertEquals(41, v.seite.value)
    }

    @Test
    fun `kaputterLocatorStartetBeiNull`() {
        for (l in listOf("kein json", """{"typ":"epub","seite":4}""", """{"typ":"comic","seite":999}""", null)) {
            val v = vm(locator = l)
            warte { v.zustand.value !is Laden.Laeuft }
            assertEquals(0, v.seite.value, "Locator $l")
        }
    }

    @Test
    fun `ohneFortschrittStartetBeiNull`() {
        val v = vm(gespeichertVorher = false)
        warte { v.zustand.value !is Laden.Laeuft }
        assertEquals(0, v.seite.value)
    }

    @Test
    fun `speichertNachZweiSekunden`() {
        val v = vm()
        warte { v.zustand.value !is Laden.Laeuft }
        v.seiteGewechselt(3)
        zeit.advanceTimeBy(400); v.seiteGewechselt(4)
        zeit.advanceTimeBy(400); v.seiteGewechselt(5)
        zeit.advanceTimeBy(1900)
        pumpe(600)
        assertEquals(0, gespeichert.size)
        zeit.advanceTimeBy(200); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        pumpe(300)
        assertEquals(1, gespeichert.size)
        assertEquals(comicLocator(5), gespeichert[0].locator)
        assertEquals(6 / 50.0, gespeichert[0].anteil)
        // Zwischenseite: kein isFinished (null), sonst setzt ABS ein fertiges Buch auf 0 zurück.
        assertNull(gespeichert[0].fertig)
    }

    @Test
    fun `speichernJetztUmgehtDieWartezeit`() {
        val v = vm()
        warte { v.zustand.value !is Laden.Laeuft }
        v.seiteGewechselt(9)
        v.speichernJetzt()
        warte { gespeichert.size >= 1 }
        zeit.advanceTimeBy(5000)
        pumpe(300)
        assertEquals(1, gespeichert.size)
    }

    @Test
    fun `letzteSeiteSetztFertig`() {
        val v = vm(anzahl = 10)
        warte { v.zustand.value !is Laden.Laeuft }
        v.seiteGewechselt(9)
        warte { gespeichert.isNotEmpty() }
        assertEquals(true, gespeichert.single().fertig)
        assertEquals(1.0, gespeichert.single().anteil)
    }

    @Test
    fun `offlineOeffnetLokalenInhalt`() {
        // ComicQuelle liefert offline den Inhalt aus dem Download; der Server wird dafür nicht gebraucht.
        val k = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(k, DogearDb::class.java).allowMainThreadQueries().build()
            .also { it.openHelper.writableDatabase }
        try {
            val ordner = File(k.filesDir, "downloads/b1").also { it.mkdirs() }
            val inhalt = ComicInhalt("b1", (0 until 12).map { ComicSeite(it, "$it.jpg") })
            File(ordner, "inhalt.json").writeText(DogearJson.encodeToString(ComicInhalt.serializer(), inhalt))
            File(ordner, "seiten").mkdirs()
            File(ordner, "seiten/3.jpg").writeText("BILD")
            val detail = BuchDetail(BuchKurz("b1", "Titel", null, null, BuchFormat.CBZ, 1, null), null, null, null, 10)
            runBlocking {
                db.downloads().speichern(
                    Download("b1", "Titel", BuchFormat.CBZ, DogearJson.encodeToString(BuchDetail.serializer(), detail), DownloadZustand.FERTIG, 1f, 4, null, 1),
                )
            }
            var serverGefragt = false
            val api = testApi { serverGefragt = true; respond("", HttpStatusCode.ServiceUnavailable) }
            val quelle = ComicQuelle(api, DownloadAblage(k, db.downloads()))
            val v = vm(locator = comicLocator(7), inhaltLaden = quelle::inhalt)
            warte { v.zustand.value !is Laden.Laeuft }
            assertEquals(Laden.Fertig(12), v.zustand.value)
            assertEquals(7, v.seite.value)
            // Seite aus der lokalen Datei, ohne Anmelde-Header.
            val anfrage = runBlocking { quelle.seite("b1", 3, k) }
            assertEquals(File(ordner, "seiten/3.jpg"), anfrage.data)
            assertTrue(anfrage.httpHeaders.asMap().isEmpty())
            assertFalse(serverGefragt)
            // Fehlt die lokale Seite, geht es über den Server mit Header.
            val online = runBlocking { quelle.seite("b1", 99, k) }
            assertEquals("https://x.test/api/buch/b1/comic/seite/99?groesse=gross", online.data)
            assertEquals("Bearer TOKEN", online.httpHeaders["Authorization"])
        } finally {
            db.close()
            File(k.filesDir, "downloads").deleteRecursively()
        }
    }
}
