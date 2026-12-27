package app.dogear.app.lesen.readium

import app.dogear.app.testApi
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchFormat
import app.dogear.shared.DogearJson
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlin.test.assertIs

// Locator und Publication brauchen echte Android-Klassen, darum Robolectric.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadiumReaderViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val zeit = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(zeit)
    private val gespeichert = java.util.concurrent.CopyOnWriteArrayList<FortschrittSetzen>()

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

    private fun vm(start: Locator): ReadiumReaderViewModel {
        val api = testApi { req ->
            when {
                req.method == HttpMethod.Put -> {
                    gespeichert += DogearJson.decodeFromString(FortschrittSetzen.serializer(), String(req.body.toByteArray()))
                    respond("", HttpStatusCode.NoContent)
                }
                req.url.encodedPath.endsWith("/fortschritt") -> {
                    val f = locatorSpeichern(start)
                    respond(
                        DogearJson.encodeToString(Fortschritt.serializer(), Fortschritt("b1", f.anteil, f.locator, false, 1L)),
                        HttpStatusCode.OK, json,
                    )
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val publikation = Publication(Manifest(metadata = Metadata(localizedTitle = LocalizedString("Test"))))
        return ReadiumReaderViewModel(
            api, "b1", BuchFormat.PDF,
            oeffnen = { _, _ -> publikation },
            einstellungsSpeicher = LeseEinstellungenSpeicher(RuntimeEnvironment.getApplication()),
            speicherScope = CoroutineScope(dispatcher),
        )
    }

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
}
