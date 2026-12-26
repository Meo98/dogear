package app.dogear.app.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.dogear.app.start.StartViewModel
import app.dogear.app.testApi
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** Die ViewModels der Hauptansicht hängen am Sitzungs-Schlüssel: neue Sitzung = frische Listen. */
@OptIn(ExperimentalCoroutinesApi::class)
class SitzungsViewModelTest {
    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    @Test
    fun `neueSitzungLaedtNeuGleicheSitzungBehaeltListe`() = runBlocking {
        val anfragen = AtomicInteger()
        val api = testApi { req ->
            anfragen.incrementAndGet()
            respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val store = ViewModelStore() // steht für den Activity-Speicher
        val fabrik = StartViewModel.Fabrik(api)
        suspend fun holen(sitzung: String): StartViewModel {
            val vm = ViewModelProvider(store, fabrik)[sitzungsSchluessel("start", sitzung), StartViewModel::class.java]
            withTimeout(5000) { vm.zustand.first { it !is Laden.Laeuft } }
            return vm
        }

        val a = holen("sitzung-1")
        assertEquals(2, anfragen.get())
        assertSame(a, holen("sitzung-1")) // Drehen o. ä.: gleiche Instanz, kein neues Laden
        assertEquals(2, anfragen.get())

        val b = holen("sitzung-2") // Abmelden + Anmelden
        assertNotSame(a, b)
        assertEquals(4, anfragen.get())
    }
}
