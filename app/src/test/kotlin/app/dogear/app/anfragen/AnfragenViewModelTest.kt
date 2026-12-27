package app.dogear.app.anfragen

import app.dogear.app.testApi
import app.dogear.app.ui.Laden
import app.dogear.shared.Anfrage
import app.dogear.shared.AnfrageStand
import app.dogear.shared.Art
import app.dogear.shared.DogearJson
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class AnfragenViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest fun start() = Dispatchers.setMain(dispatcher)
    @AfterTest fun ende() = Dispatchers.resetMain()

    private fun anfrage(stand: AnfrageStand, fortschritt: Double? = null) =
        Anfrage(7, "q:1", "Dune", listOf("Herbert"), Art.BUCH, stand, fortschritt, null, null, 1,
            nochmalsMoeglich = stand == AnfrageStand.FEHLGESCHLAGEN)

    private fun liste(vararg a: Anfrage) = DogearJson.encodeToString(ListSerializer(Anfrage.serializer()), a.toList())

    private suspend fun warteAuf(zaehler: AtomicInteger, n: Int) =
        withTimeout(5000) { while (zaehler.get() < n) delay(10) }

    @Test
    fun `aktualisiertAlle10s`() = runBlocking {
        val aufrufe = AtomicInteger()
        val api = testApi {
            aufrufe.incrementAndGet()
            respond(liste(anfrage(AnfrageStand.WARTET)), HttpStatusCode.OK, json)
        }
        val vm = AnfragenViewModel(api) // Standard: 10 s

        vm.sichtbar(true)
        warteAuf(aufrufe, 1)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        delay(100) // die Schleife ist damit sicher im delay(10 s) angekommen

        dispatcher.scheduler.advanceTimeBy(9_990)
        dispatcher.scheduler.runCurrent()
        delay(100)
        assertEquals(1, aufrufe.get()) // vor 10 s nichts Neues

        dispatcher.scheduler.advanceTimeBy(20)
        dispatcher.scheduler.runCurrent()
        warteAuf(aufrufe, 2)
        delay(100)
        dispatcher.scheduler.advanceTimeBy(10_000)
        dispatcher.scheduler.runCurrent()
        warteAuf(aufrufe, 3)
        delay(100)

        vm.sichtbar(false)
        dispatcher.scheduler.advanceTimeBy(30_000)
        dispatcher.scheduler.runCurrent()
        delay(100)
        assertEquals(3, aufrufe.get()) // unsichtbar: keine Aktualisierung mehr
    }

    @Test
    fun `nochmalsRuftServer`() = runBlocking {
        val pfade = mutableListOf<String>()
        val api = testApi { req ->
            if (req.method == HttpMethod.Post) {
                pfade += req.url.encodedPath
                respond(
                    DogearJson.encodeToString(Anfrage.serializer(), anfrage(AnfrageStand.WARTET)),
                    HttpStatusCode.OK, json,
                )
            } else respond(liste(anfrage(AnfrageStand.FEHLGESCHLAGEN)), HttpStatusCode.OK, json)
        }
        val vm = AnfragenViewModel(api)
        vm.sichtbar(true)
        val a = (withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } } as Laden.Fertig).wert.single()

        vm.nochmals(a)
        withTimeout(5000) { while (pfade.isEmpty()) delay(10) }

        assertEquals(listOf("/api/anfragen/7/nochmals"), pfade)
    }

    @Test
    fun `nochmalsDoppeltippSchicktEinmal`() = runBlocking {
        val posts = AtomicInteger()
        val api = testApi { req ->
            if (req.method == HttpMethod.Post) {
                posts.incrementAndGet()
                delay(300) // Shelfmark antwortet langsam
                respond(
                    DogearJson.encodeToString(Anfrage.serializer(), anfrage(AnfrageStand.WARTET)),
                    HttpStatusCode.OK, json,
                )
            } else respond(liste(anfrage(AnfrageStand.FEHLGESCHLAGEN)), HttpStatusCode.OK, json)
        }
        val vm = AnfragenViewModel(api)
        vm.sichtbar(true)
        val a = (withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } } as Laden.Fertig).wert.single()

        vm.nochmals(a)
        vm.nochmals(a)
        warteAuf(posts, 1)
        delay(600)
        assertEquals(1, posts.get())
        // Nach der Antwort ist «Nochmals» wieder frei.
        vm.nochmals(a)
        warteAuf(posts, 2)
    }

    @Test
    fun `nochmalsNurWennMoeglich`() = runBlocking {
        val posts = AtomicInteger()
        val api = testApi { req ->
            if (req.method == HttpMethod.Post) posts.incrementAndGet()
            respond(liste(), HttpStatusCode.OK, json)
        }
        val vm = AnfragenViewModel(api)
        vm.nochmals(anfrage(AnfrageStand.FEHLGESCHLAGEN).copy(nochmalsMoeglich = false))
        delay(200)
        assertEquals(0, posts.get())
    }

    @Test
    fun `standTextZeigtProzent`() {
        assertEquals("Lädt 42 %", standText(anfrage(AnfrageStand.LAEDT, 0.42)))
        assertEquals("Wartet", standText(anfrage(AnfrageStand.WARTET)))
        assertEquals("In der Bibliothek", standText(anfrage(AnfrageStand.IN_BIBLIOTHEK)))
    }
}
