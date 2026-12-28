package app.liber.app.lesen.readium

import androidx.room.Room
import androidx.work.testing.WorkManagerTestInitHelper
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.lokal.LiberDb
import app.liber.app.daten.lokal.Download
import app.liber.app.daten.lokal.DownloadZustand
import app.liber.app.daten.sync.FortschrittWeg
import app.liber.app.offline.DownloadAblage
import app.liber.app.testApi
import app.liber.shared.BuchDetail
import app.liber.shared.BuchKurz
import app.liber.app.ui.Laden
import app.liber.shared.BuchFormat
import app.liber.shared.LiberJson
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.LocalizedString
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import java.io.File

// Locator und Publication brauchen echte Android-Klassen, darum Robolectric.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadiumReaderViewModelTest {
    private val zeit = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(zeit)
    private val gespeichert = java.util.concurrent.CopyOnWriteArrayList<FortschrittSetzen>()
    private val ausdruecklich = java.util.concurrent.CopyOnWriteArrayList<Boolean>()

    /** Lässt echte Threads (MockEngine, DataStore) [ms] laufen, ohne die virtuelle Uhr zu bewegen. */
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

    private fun pdfLocator(seite: Int, gesamt: Double?) = Locator(
        href = Url("buch.pdf")!!,
        mediaType = MediaType.PDF,
        locations = Locator.Locations(fragments = listOf("page=$seite"), position = seite, totalProgression = gesamt),
    )

    /** Fortschritt-Attrappe: [stand] liefert lesen, Speicherungen landen in [gespeichert] und [ausdruecklich]. */
    private inner class FakeWeg(var stand: Fortschritt?) : FortschrittWeg {
        override suspend fun lesen(buchId: String): Fortschritt? = stand
        override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) {
            gespeichert += f
            this@ReadiumReaderViewModelTest.ausdruecklich += ausdruecklich
        }
    }

    private fun stand(l: Locator): Fortschritt {
        val f = locatorSpeichern(l)
        return Fortschritt("b1", f.anteil, f.locator, false, 1L)
    }

    private val publikation = Publication(Manifest(metadata = Metadata(localizedTitle = LocalizedString("Test"))))

    private fun vm(
        start: Locator,
        weg: FortschrittWeg = FakeWeg(stand(start)),
        format: BuchFormat = BuchFormat.PDF,
        pub: Publication = publikation,
    ) = ReadiumReaderViewModel(
        weg, "b1", format,
        oeffnen = { _, _ -> pub },
        einstellungsSpeicher = LeseEinstellungenSpeicher(RuntimeEnvironment.getApplication()),
        speicherScope = CoroutineScope(dispatcher),
    )

    @Test
    fun ohneGesamtfortschrittWirdNichtsUeberschrieben() {
        // Der PDF-Navigator meldet zuerst den Seitenanfang ohne totalProgression; das darf die 83 % nicht auf 0 setzen.
        val v = vm(pdfLocator(34, 0.83))
        warte { v.zustand.value !is Laden.Laeuft }
        assertIs<Laden.Fertig<*>>(v.zustand.value)
        v.locatorGewechselt(pdfLocator(34, null))
        v.speichernJetzt()
        zeit.advanceTimeBy(5000)
        pumpe(400)
        assertEquals(emptyList(), gespeichert.map { it.anteil })
        assertEquals(0.83, v.locator.value?.locations?.totalProgression)
    }

    @Test
    fun mitGesamtfortschrittWirdNachZweiSekundenGespeichert() {
        val v = vm(pdfLocator(34, 0.83))
        warte { v.zustand.value !is Laden.Laeuft }
        v.locatorGewechselt(pdfLocator(35, 0.85))
        zeit.advanceTimeBy(1900)
        pumpe(300)
        assertEquals(0, gespeichert.size)
        zeit.advanceTimeBy(200); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        assertEquals(0.85, gespeichert.single().anteil)
    }

    @Test
    fun offlineStartetAmLokalenStand() {
        // Offline liefert der Fortschritt-Weg den lokalen Stand (Seite 50, 0.6); dort beginnt der Leser.
        val v = vm(pdfLocator(10, 0.1), FakeWeg(stand(pdfLocator(50, 0.6))))
        warte { v.zustand.value !is Laden.Laeuft }
        assertIs<Laden.Fertig<*>>(v.zustand.value)
        assertEquals(0.6, v.locator.value?.locations?.totalProgression)
        assertEquals(50, v.locator.value?.locations?.position)
    }

    @Test
    fun inhaltRueckwaertsIstAusdruecklich() {
        val v = vm(pdfLocator(34, 0.83))
        warte { v.zustand.value !is Laden.Laeuft }
        v.inhaltGewaehlt()
        // Derselbe Stand nochmals gemeldet: verbraucht den Sprung nicht.
        v.locatorGewechselt(pdfLocator(34, 0.83))
        v.locatorGewechselt(pdfLocator(3, 0.05))
        // Gleich weitergeblättert: die ausdrückliche Aktion geht trotzdem mit.
        zeit.advanceTimeBy(500)
        v.locatorGewechselt(pdfLocator(4, 0.06))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        assertEquals(listOf(0.06), gespeichert.map { it.anteil })
        assertEquals(listOf(true), ausdruecklich.toList())
        // Danach normales Blättern: nicht mehr ausdrücklich.
        v.locatorGewechselt(pdfLocator(5, 0.07))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 2 }
        assertEquals(listOf(true, false), ausdruecklich.toList())
    }

    @Test
    fun inhaltSprungVerfaelltNachDreiSekunden() {
        val v = vm(pdfLocator(34, 0.83))
        warte { v.zustand.value !is Laden.Laeuft }
        v.inhaltGewaehlt()
        // Der Navigator meldete nie eine neue Stelle (go() ohne Wirkung); später blättert der Nutzer zurück.
        zeit.advanceTimeBy(3100); zeit.runCurrent()
        v.locatorGewechselt(pdfLocator(33, 0.8))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        assertEquals(listOf(false), ausdruecklich.toList())
    }

    @Test
    fun inhaltVorwaertsNichtAusdruecklich() {
        val v = vm(pdfLocator(34, 0.83))
        warte { v.zustand.value !is Laden.Laeuft }
        v.inhaltGewaehlt()
        v.locatorGewechselt(pdfLocator(40, 0.9))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        // Der Sprung ist verbraucht: späteres Zurückblättern ist ebenfalls nicht ausdrücklich.
        v.locatorGewechselt(pdfLocator(39, 0.89))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 2 }
        assertEquals(listOf(false, false), ausdruecklich.toList())
    }

    @Test
    fun ohneInhaltIstZurueckblaetternNichtAusdruecklich() {
        val v = vm(pdfLocator(34, 0.83))
        warte { v.zustand.value !is Laden.Laeuft }
        v.locatorGewechselt(pdfLocator(33, 0.8))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        assertEquals(listOf(false), ausdruecklich.toList())
    }

    private fun epubLocator(progression: Double, text: Locator.Text = Locator.Text()) = Locator(
        href = Url("OEBPS/kap1.xhtml")!!,
        mediaType = MediaType.XHTML,
        locations = Locator.Locations(progression = progression, position = 4, totalProgression = 0.05),
        text = text,
    )

    @Test
    fun textstelleGehtMit() {
        val v = vm(epubLocator(0.3), format = BuchFormat.EPUB)
        warte { v.zustand.value !is Laden.Laeuft }
        assertIs<Laden.Fertig<*>>(v.zustand.value)
        // Gleiche Progression wie gespeichert, aber neu mit Textstelle: das muss trotzdem gespeichert werden.
        val sichtbar = epubLocator(0.31, Locator.Text(highlight = "Als Gregor Samsa eines Morgens"))
        v.locatorGewechselt(epubLocator(0.3), sichtbar)
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        val geladen = locatorLaden(gespeichert.single().locator)!!
        assertEquals("Als Gregor Samsa eines Morgens", geladen.text.highlight)
        assertEquals(0.3, geladen.locations.progression)
        assertEquals(0.05, gespeichert.single().anteil)
        assertEquals("Als Gregor Samsa eines Morgens", v.locator.value?.text?.highlight)
    }

    @Test
    fun pdfErstAufLetzterSeiteFertig() {
        val pdf = Publication(
            Manifest(metadata = Metadata(localizedTitle = LocalizedString("Test"), numberOfPages = 40)),
        )
        val v = vm(pdfLocator(38, 37.0 / 40), pub = pdf)
        warte { v.zustand.value !is Laden.Laeuft }
        v.locatorGewechselt(pdfLocator(39, 38.0 / 40))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 1 }
        v.locatorGewechselt(pdfLocator(40, 39.0 / 40))
        zeit.advanceTimeBy(2100); zeit.runCurrent()
        warte { gespeichert.size >= 2 }
        assertEquals(listOf(null, true), gespeichert.map { it.fertig })
    }

    @Test
    fun kaputterDownloadWirdNichtGeloescht() = runBlocking {
        val kontext = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(kontext)
        val db = Room.inMemoryDatabaseBuilder(kontext, LiberDb::class.java).allowMainThreadQueries().build()
            .also { it.openHelper.writableDatabase }
        val ordner = File(kontext.filesDir, "downloads/b1").also { it.mkdirs() }
        val datei = File(ordner, "buch.epub").also { it.writeText("kein EPUB") }
        var serverGefragt = false
        val api = testApi { serverGefragt = true; respond("", HttpStatusCode.NotFound) }
        try {
            val detail = BuchDetail(BuchKurz("b1", "Titel", null, null, BuchFormat.EPUB, 1, null), null, null, null, 10)
            db.downloads().speichern(
                Download("b1", "Titel", BuchFormat.EPUB, LiberJson.encodeToString(BuchDetail.serializer(), detail), DownloadZustand.FERTIG, 1f, 9, null, 1),
            )
            val publikationen = Publikationen(kontext, api, DownloadAblage(kontext, db.downloads()))
            val fehler = assertFailsWith<ApiFehler.Server> { publikationen.oeffnen("b1", "epub") }
            assertEquals("Download beschädigt – bitte löschen und neu laden", fehler.message)
            // Die heruntergeladene Datei bleibt (der Nutzer löscht sie selbst), der Server wurde nicht gefragt.
            assertTrue(datei.isFile)
            assertFalse(serverGefragt)
        } finally {
            db.close()
            File(kontext.filesDir, "downloads").deleteRecursively()
        }
    }
}
