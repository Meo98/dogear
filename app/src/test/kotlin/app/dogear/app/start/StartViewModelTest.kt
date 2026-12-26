package app.dogear.app.start

import app.dogear.app.testApi
import app.dogear.app.testBuch
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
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
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class StartViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    private fun liste(l: List<BuchKurz>) = DogearJson.encodeToString(ListSerializer(BuchKurz.serializer()), l)

    private suspend fun StartViewModel.fertig(): Laden.Fertig<StartDaten> =
        withTimeout(5000) { zustand.first { it !is Laden.Laeuft } } as Laden.Fertig<StartDaten>

    @Test
    fun `neuHinzugefuegtMaximalZehn`() = runBlocking {
        val alle = (1..15).map { testBuch(it) }
        val api = testApi { req ->
            respond(if (req.url.encodedPath == "/api/weiter") "[]" else liste(alle), HttpStatusCode.OK, json)
        }
        val vm = StartViewModel(api)
        val daten = vm.fertig().wert

        assertEquals(10, daten.neu.size)
        assertEquals((15 downTo 6).map { "b$it" }, daten.neu.map { it.id })
        assertEquals(15, daten.alle.size)
    }

    @Test
    fun `netzfehlerWirdZuMeldung`() = runBlocking {
        val api = testApi { throw IOException("weg") }
        val vm = StartViewModel(api)
        val z = withTimeout(5000) { vm.zustand.first { it !is Laden.Laeuft } }

        assertEquals(Laden.Fehler("Server nicht erreichbar"), z)
    }

    @Test
    fun `nochmalsLaedtNeu`() = runBlocking {
        var versuche = 0
        val api = testApi { req ->
            if (req.url.encodedPath == "/api/weiter") {
                versuche++
                if (versuche == 1) throw IOException("weg") else respond("[]", HttpStatusCode.OK, json)
            } else respond(liste(listOf(testBuch(1))), HttpStatusCode.OK, json)
        }
        val vm = StartViewModel(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fehler } }

        vm.nochmals()
        val daten = vm.fertig().wert

        assertIs<Laden.Fertig<StartDaten>>(vm.zustand.value)
        assertEquals(1, daten.alle.size)
        assertEquals(2, versuche)
    }

    @Test
    fun `aktualisierenZeigtNeueDatenOhneLadezustand`() = runBlocking {
        var runde = 0
        val api = testApi { req ->
            if (req.url.encodedPath == "/api/weiter") {
                respond(liste(if (runde == 0) emptyList() else listOf(testBuch(3))), HttpStatusCode.OK, json)
            } else respond(liste(listOf(testBuch(3))), HttpStatusCode.OK, json)
        }
        val vm = StartViewModel(api)
        assertEquals(0, vm.fertig().wert.weiter.size)

        runde = 1
        vm.aktualisieren()
        assertIs<Laden.Fertig<StartDaten>>(vm.zustand.value) // kein Wechsel auf Laeuft
        val neu = withTimeout(5000) { vm.zustand.first { it is Laden.Fertig && it.wert.weiter.isNotEmpty() } }

        assertEquals(listOf("b3"), (neu as Laden.Fertig<StartDaten>).wert.weiter.map { it.id })
    }

    @Test
    fun `aktualisierenBehaeltAlteDatenBeiFehler`() = runBlocking {
        var kaputt = false
        val api = testApi { req ->
            if (kaputt) throw IOException("weg")
            respond(if (req.url.encodedPath == "/api/weiter") "[]" else liste(listOf(testBuch(1))), HttpStatusCode.OK, json)
        }
        val vm = StartViewModel(api)
        vm.fertig()

        kaputt = true
        vm.aktualisieren()
        kotlinx.coroutines.delay(300)

        assertEquals(1, (vm.zustand.value as Laden.Fertig<StartDaten>).wert.alle.size)
    }
}
