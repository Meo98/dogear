package app.dogear.app.anmelden

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.SitzungZustand
import app.dogear.app.daten.neuerHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class AnmeldenViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    private fun sitzung(): Sitzung {
        val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
        return Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
    }

    private fun vm(s: Sitzung, status: HttpStatusCode, body: String): AnmeldenViewModel {
        val engine = MockEngine { respond(body, status, json) }
        return AnmeldenViewModel(ServerApi(neuerHttpClient(engine), s), s)
    }

    @Test
    fun `erfolg speichert sitzung`() = runBlocking {
        val s = sitzung()
        val vm = vm(s, HttpStatusCode.OK, """{"token":"T1","benutzer":"leser"}""")
        vm.serverUrl("https://x.test/"); vm.benutzer("leser"); vm.passwort("geheim")
        vm.anmelden()
        // Anfrage läuft auf echten Threads: auf das Ende warten.
        withTimeout(5000) { vm.zustand.first { it.passwort.isEmpty() && !it.laeuft } }

        assertEquals(SitzungZustand("https://x.test", "T1", "leser"), s.zustand.first())
    }

    @Test
    fun `falsches passwort zeigt meldung`() = runBlocking {
        val s = sitzung()
        val vm = vm(s, HttpStatusCode.Unauthorized, """{"meldung":"Benutzername oder Passwort falsch"}""")
        vm.serverUrl("https://x.test"); vm.benutzer("leser"); vm.passwort("falsch")
        vm.anmelden()
        withTimeout(5000) { vm.zustand.first { it.meldung != null } }

        assertEquals("Benutzername oder Passwort falsch", vm.zustand.value.meldung)
        assertNull(s.zustand.first())
    }

    @Test
    fun `abmelden loescht sitzung und behaelt server fuer die anmeldung`() = runBlocking {
        val s = sitzung()
        s.speichern("https://alt.test:8924", "T1", "leser")
        s.abmelden()
        assertNull(s.zustand.first())
        assertEquals("https://alt.test:8924", s.letzterServer.first())

        // Neue Anmeldung: Server-Feld mit der bisherigen Adresse vorbelegt.
        val vm = vm(s, HttpStatusCode.OK, "{}")
        withTimeout(5000) { vm.zustand.first { it.serverUrl == "https://alt.test:8924" } }
        assertEquals("", vm.zustand.value.benutzer)
    }
}
