package app.dogear.app.ui

import androidx.lifecycle.ViewModelProvider
import app.dogear.app.lesen.readium.LeseEinstellungenSpeicher
import app.dogear.app.lesen.readium.ReadiumReaderViewModel
import app.dogear.app.daten.sync.FortschrittWeg
import app.dogear.shared.BuchFormat
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.LocalizedString
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Jede Öffnung des Lesers hat eigene ViewModels: Schliessen räumt ab, Wiederöffnen lädt neu. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BildschirmAblagenTest {
    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    @Test
    fun `schliessenRaeumtAbUndWiederoeffnenLaedtNeu`() = runBlocking {
        val geoeffnet = AtomicInteger()
        val fortschrittAbrufe = AtomicInteger()
        val weg = object : FortschrittWeg {
            override suspend fun lesen(buchId: String): Fortschritt? {
                fortschrittAbrufe.incrementAndGet()
                return null
            }

            override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) = Unit
        }
        val einstellungen = LeseEinstellungenSpeicher(RuntimeEnvironment.getApplication())
        val ablagen = BildschirmAblagen()

        suspend fun leser(oeffnung: String): ReadiumReaderViewModel {
            val fabrik = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                    ReadiumReaderViewModel(
                        weg, "b1", BuchFormat.EPUB,
                        oeffnen = { _, _ ->
                            geoeffnet.incrementAndGet()
                            Publication(Manifest(metadata = Metadata(localizedTitle = LocalizedString("Test"))))
                        },
                        einstellungsSpeicher = einstellungen,
                        speicherScope = CoroutineScope(Dispatchers.Unconfined),
                    ) as T
            }
            val vm = ViewModelProvider(ablagen.ablage(oeffnung), fabrik)[ReadiumReaderViewModel::class.java]
            withTimeout(5000) { vm.zustand.first { it !is Laden.Laeuft } }
            return vm
        }

        val erste = leser("oeffnung-1")
        var geschlossen = false
        erste.addCloseable { geschlossen = true }
        assertEquals(1, geoeffnet.get())
        assertEquals(1, fortschrittAbrufe.get())

        assertSame(erste, leser("oeffnung-1")) // Drehen: gleiche Öffnung, kein neues Laden
        assertEquals(1, geoeffnet.get())
        assertFalse(geschlossen)

        ablagen.freigeben("oeffnung-1") // Leser verlassen
        assertTrue(geschlossen, "onCleared muss beim Schliessen laufen")

        val zweite = leser("oeffnung-2") // wieder öffnen
        assertNotSame(erste, zweite)
        assertEquals(2, geoeffnet.get())
        assertEquals(2, fortschrittAbrufe.get(), "Wiederöffnen muss den Stand neu laden")
    }
}
