package app.dogear.app.start

import app.dogear.app.beendenUndMainZuruecksetzen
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
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class StartViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private val viewModels = mutableListOf<StartViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private fun neu(api: app.dogear.app.daten.ServerApi) = StartViewModel(api).also { viewModels += it }

    private fun liste(l: List<BuchKurz>) = DogearJson.encodeToString(ListSerializer(BuchKurz.serializer()), l)

    private suspend fun StartViewModel.fertig(): Laden.Fertig<StartDaten> =
        withTimeout(5000) { zustand.first { it !is Laden.Laeuft } } as Laden.Fertig<StartDaten>

    private val leereVorschlaege = """{"reihen":[],"erstellt":1,"hinweis":null}"""

    private fun antwort(pfad: String, weiter: String = "[]", vorschlaege: String = leereVorschlaege) = when (pfad) {
        "/api/weiter" -> weiter
        "/api/vorschlaege" -> vorschlaege
        else -> error("unerwarteter Aufruf $pfad")
    }

    @Test
    fun `startHoltKeineBibliothekMehr`() = runBlocking {
        // Beide Aufrufe laufen parallel auf IO-Threads: eine einfache Liste verlöre Einträge.
        val pfade = java.util.concurrent.CopyOnWriteArrayList<String>()
        val api = testApi { req ->
            pfade += req.url.encodedPath
            respond(antwort(req.url.encodedPath, liste(listOf(testBuch(1)))), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        val daten = vm.fertig().wert
        withTimeout(5000) { vm.vorschlaege.first { it != null } }

        assertEquals(listOf("b1"), daten.weiter.map { it.id })
        assertEquals(setOf("/api/weiter", "/api/vorschlaege"), pfade.toSet())
    }

    @Test
    fun `vorschlaegeGeladen`() = runBlocking {
        val fund = """{"quelleId":"q:1","titel":"Dune","autoren":["Frank Herbert"],"coverUrl":null,"jahr":null,"beschreibung":null}"""
        val v = """{"reihen":[{"titel":"Für dich","genre":null,"funde":[$fund]}],"erstellt":5,"hinweis":null}"""
        val api = testApi { req -> respond(antwort(req.url.encodedPath, vorschlaege = v), HttpStatusCode.OK, json) }
        val vm = neu(api)
        val geladen = withTimeout(5000) { vm.vorschlaege.first { it != null } }!!

        assertEquals(listOf("Für dich"), geladen.reihen.map { it.titel })
        assertEquals("Dune", geladen.reihen[0].funde[0].titel)
    }

    @Test
    fun `vorschlagFehlerVersteecktNurReihen`() = runBlocking {
        val api = testApi { req ->
            if (req.url.encodedPath == "/api/vorschlaege") respondError(HttpStatusCode.BadGateway)
            else respond("[]", HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        vm.fertig()
        kotlinx.coroutines.delay(300)

        assertIs<Laden.Fertig<StartDaten>>(vm.zustand.value)
        assertNull(vm.vorschlaege.value)
    }

    @Test
    fun `offlineKeineVorschlaege`() = runBlocking {
        val api = testApi { throw IOException("weg") }
        val vm = neu(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fehler } }

        assertEquals(true, vm.offline.value)
        assertNull(vm.vorschlaege.value)
        assertEquals(emptyList(), vm.heruntergeladen.value)
    }

    @Test
    fun `ohneVorschlaegeZeigtGenreHinweis`() = runBlocking {
        val v = """{"reihen":[],"erstellt":1,"hinweis":"Wähle Genres, damit hier Vorschläge erscheinen"}"""
        val api = testApi { req -> respond(antwort(req.url.encodedPath, vorschlaege = v), HttpStatusCode.OK, json) }
        val vm = neu(api)
        val geladen = withTimeout(5000) { vm.vorschlaege.first { it != null } }!!

        assertEquals(emptyList(), geladen.reihen)
        assertEquals("Wähle Genres, damit hier Vorschläge erscheinen", geladen.hinweis)
    }

    @Test
    fun `berechnungWirdErkanntUndNachgeladen`() = runBlocking {
        var runde = 0
        val api = testApi { req ->
            // Nur Vorschlags-Aufrufe zählen; /api/weiter läuft parallel und darf die Runde nicht verschieben.
            val v = if (req.url.encodedPath != "/api/vorschlaege" || runde++ == 0) """{"reihen":[],"erstellt":1,"hinweis":"Vorschläge werden berechnet"}"""
            else """{"reihen":[{"titel":"Für dich","genre":null,"funde":[]}],"erstellt":2,"hinweis":null}"""
            respond(antwort(req.url.encodedPath, vorschlaege = v), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        val erste = withTimeout(5000) { vm.vorschlaege.first { it != null } }!!
        assertEquals(true, erste.wirdBerechnet())

        vm.vorschlaegeNachladen()

        assertEquals(false, vm.vorschlaege.value!!.wirdBerechnet())
    }

    @Test
    fun `berechnungWirdNachDemLetztenVersuchAufgegeben`() = runBlocking {
        val kalt = """{"reihen":[],"erstellt":1,"hinweis":"Vorschläge werden berechnet"}"""
        var anfragen = 0
        val api = testApi { req ->
            if (req.url.encodedPath == "/api/vorschlaege") anfragen++
            respond(antwort(req.url.encodedPath, vorschlaege = kalt), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        withTimeout(5000) { vm.vorschlaege.first { it != null } }
        assertEquals(false, vm.berechnungAufgegeben.value)

        vm.nachfragenBisFertig(max = 3, abstandMs = 0)

        assertEquals(true, vm.berechnungAufgegeben.value)
        assertEquals(4, anfragen)
    }

    @Test
    fun `nachfragenEndetSobaldVorschlaegeDaSind`() = runBlocking {
        var runde = 0
        val api = testApi { req ->
            val v = if (req.url.encodedPath != "/api/vorschlaege" || runde++ < 2) """{"reihen":[],"erstellt":1,"hinweis":"Vorschläge werden berechnet"}"""
            else """{"reihen":[{"titel":"Für dich","genre":null,"funde":[]}],"erstellt":2,"hinweis":null}"""
            respond(antwort(req.url.encodedPath, vorschlaege = v), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        withTimeout(5000) { vm.vorschlaege.first { it != null } }

        vm.nachfragenBisFertig(max = 5, abstandMs = 0)

        assertEquals(false, vm.berechnungAufgegeben.value)
        assertEquals(false, vm.vorschlaege.value!!.wirdBerechnet())
    }

    @Test
    fun `nochmalsSetztAufgegebenZurueck`() = runBlocking {
        val kalt = """{"reihen":[],"erstellt":1,"hinweis":"Vorschläge werden berechnet"}"""
        val api = testApi { req -> respond(antwort(req.url.encodedPath, vorschlaege = kalt), HttpStatusCode.OK, json) }
        val vm = neu(api)
        withTimeout(5000) { vm.vorschlaege.first { it != null } }
        vm.nachfragenBisFertig(max = 1, abstandMs = 0)
        assertEquals(true, vm.berechnungAufgegeben.value)

        vm.vorschlaegeNochmals()

        assertEquals(false, vm.berechnungAufgegeben.value)
    }

    @Test
    fun `netzfehlerWirdZuMeldung`() = runBlocking {
        val api = testApi { throw IOException("weg") }
        val vm = neu(api)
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
            } else respond(leereVorschlaege, HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fehler } }

        vm.nochmals()
        val daten = vm.fertig().wert

        assertIs<Laden.Fertig<StartDaten>>(vm.zustand.value)
        assertEquals(0, daten.weiter.size)
        assertEquals(2, versuche)
    }

    @Test
    fun `aktualisierenZeigtNeueDatenOhneLadezustand`() = runBlocking {
        var runde = 0
        val api = testApi { req ->
            respond(
                antwort(req.url.encodedPath, liste(if (runde == 0) emptyList() else listOf(testBuch(3)))),
                HttpStatusCode.OK, json,
            )
        }
        val vm = neu(api)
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
            respond(antwort(req.url.encodedPath, liste(listOf(testBuch(1)))), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        vm.fertig()

        kaputt = true
        vm.aktualisieren()
        kotlinx.coroutines.delay(300)

        assertEquals(1, (vm.zustand.value as Laden.Fertig<StartDaten>).wert.weiter.size)
    }
}
