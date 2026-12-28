package app.dogear.app.anfragen

import app.dogear.app.beendenUndMainZuruecksetzen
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
import app.dogear.app.suche.ANGEFORDERT_MELDUNG
import app.dogear.shared.AnfordernAnfrage
import io.ktor.client.engine.mock.toByteArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

    private val viewModels = mutableListOf<AnfragenViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(dispatcher)

    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private fun neu(api: app.dogear.app.daten.ServerApi, intervall: Long = 10_000) =
        AnfragenViewModel(api, intervall).also { viewModels += it }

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
        val vm = neu(api) // Standard: 10 s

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
        val vm = neu(api)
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
        val vm = neu(api)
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
        val vm = neu(api)
        vm.nochmals(anfrage(AnfrageStand.FEHLGESCHLAGEN).copy(nochmalsMoeglich = false))
        delay(200)
        assertEquals(0, posts.get())
    }

    /** Nach «Falsches Buch»: fehlgeschlagen, nicht wiederholbar, aber mit Quelle. */
    private val falscheVersion = anfrage(AnfrageStand.FEHLGESCHLAGEN)
        .copy(nochmalsMoeglich = false, meldung = "Falsche Version – bitte eine andere wählen")

    @Test
    fun `andereVersionNurBeiFehlgeschlagenerAnfrageMitQuelle`() {
        assertEquals(true, andereVersionMoeglich(falscheVersion))
        assertEquals(true, andereVersionMoeglich(anfrage(AnfrageStand.FEHLGESCHLAGEN)))
        assertEquals(false, andereVersionMoeglich(falscheVersion.copy(quelleId = "")))
        for (stand in AnfrageStand.entries - AnfrageStand.FEHLGESCHLAGEN) {
            assertEquals(false, andereVersionMoeglich(anfrage(stand)), stand.name)
        }
    }

    @Test
    fun `andereVersionOeffnetAngeboteUndFordertMitGewaehltemAngebotAn`() = runBlocking {
        val angebot = """[{"angebotId":"o2","format":"epub","groesse":1000,"quelle":"prowlarr","art":"BUCH","titel":"Dune.German.EPUB"}]"""
        val anforderungen = java.util.concurrent.CopyOnWriteArrayList<AnfordernAnfrage>()
        val pfade = java.util.concurrent.CopyOnWriteArrayList<String>()
        val api = testApi { req ->
            pfade += "${req.method.value} ${req.url.encodedPath}"
            when {
                req.url.encodedPath == "/api/quelle/angebote" -> respond(angebot, HttpStatusCode.OK, json)
                req.method == HttpMethod.Post && req.url.encodedPath == "/api/anfragen" -> {
                    anforderungen += DogearJson.decodeFromString(AnfordernAnfrage.serializer(), String(req.body.toByteArray()))
                    respond(DogearJson.encodeToString(Anfrage.serializer(), anfrage(AnfrageStand.WARTET)), HttpStatusCode.OK, json)
                }
                else -> respond(liste(falscheVersion), HttpStatusCode.OK, json)
            }
        }
        val vm = neu(api)

        vm.andereVersion(falscheVersion)
        val blatt = withTimeout(5000) { vm.anforderer.blatt.first { it?.angebote is Laden.Fertig } }!!
        assertEquals("q:1", blatt.fund.quelleId)
        assertEquals("Dune", blatt.fund.titel)
        assertEquals(listOf("Herbert"), blatt.fund.autoren)
        assertEquals(Art.BUCH, blatt.art)
        assertEquals(listOf("o2"), (blatt.angebote as Laden.Fertig).wert.map { it.angebotId })
        assertEquals(1, pfade.count { it == "GET /api/quelle/angebote" })

        // Anfordern über den bestehenden Anforderer, mit dem gewählten Angebot.
        vm.anforderer.anfordern(blatt.fund, blatt.art, "o2")
        withTimeout(5000) { vm.anforderer.meldung.first { it != null } }
        assertEquals(ANGEFORDERT_MELDUNG, vm.anforderer.meldung.value)
        assertEquals("q:1", anforderungen.single().quelleId)
        assertEquals("o2", anforderungen.single().angebotId)
    }

    @Test
    fun `andereVersionOhneMoeglichkeitOeffnetNichts`() {
        val vm = neu(testApi { error("kein Aufruf erwartet") })
        vm.andereVersion(anfrage(AnfrageStand.IN_BIBLIOTHEK))
        assertEquals(null, vm.anforderer.blatt.value)
    }

    @Test
    fun `standTextZeigtProzent`() {
        assertEquals("Lädt 42 %", standText(anfrage(AnfrageStand.LAEDT, 0.42)))
        assertEquals("Wartet", standText(anfrage(AnfrageStand.WARTET)))
        assertEquals("In der Bibliothek", standText(anfrage(AnfrageStand.IN_BIBLIOTHEK)))
    }
}
