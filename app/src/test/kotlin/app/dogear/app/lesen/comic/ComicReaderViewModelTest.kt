package app.dogear.app.lesen.comic

import app.dogear.app.testApi
import app.dogear.app.ui.Laden
import app.dogear.shared.ComicInhalt
import app.dogear.shared.ComicSeite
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class ComicReaderViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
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

    private fun vm(anzahl: Int = 50, locator: String? = null, gespeichertVorher: Boolean = true): ComicReaderViewModel {
        val inhalt = ComicInhalt("b1", (0 until anzahl).map { ComicSeite(it, "$it.jpg") })
        val api = testApi { req ->
            val pfad = req.url.encodedPath
            when {
                pfad.endsWith("/comic") -> respond(DogearJson.encodeToString(ComicInhalt.serializer(), inhalt), HttpStatusCode.OK, json)
                req.method == HttpMethod.Put -> {
                    gespeichert += DogearJson.decodeFromString(FortschrittSetzen.serializer(), String(req.body.toByteArray()))
                    respond("", HttpStatusCode.NoContent)
                }
                pfad.endsWith("/fortschritt") ->
                    if (gespeichertVorher) respond(
                        DogearJson.encodeToString(Fortschritt.serializer(), Fortschritt("b1", 0.5, locator, false, 1L)),
                        HttpStatusCode.OK, json,
                    ) else respond("", HttpStatusCode.NoContent)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        return ComicReaderViewModel(api, "b1", CoroutineScope(dispatcher))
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
}
