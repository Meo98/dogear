package app.liber.app.verwaltung

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.daten.ServerApi
import app.liber.app.testApi
import app.liber.app.ui.Laden
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class BearbeitenViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val viewModels = mutableListOf<BearbeitenViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private fun neu(api: ServerApi) = BearbeitenViewModel(api, "b1").also { viewModels += it }

    private val stand = MetadatenStand("b1", "Der Titel", listOf("Anna A", "Bert B"), "Reihe", "2", "Text\nzwei", 7)

    private fun text(m: MetadatenStand) = LiberJson.encodeToString(MetadatenStand.serializer(), m)

    /** Gesendete PUT-Bodies. */
    private val gesendet: MutableList<MetadatenAendern> = Collections.synchronizedList(mutableListOf())

    private suspend fun fertig(vm: BearbeitenViewModel) =
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } as Laden.Fertig<MetadatenStand> }.wert

    private suspend fun <T> warte(flow: StateFlow<T>, bis: (T) -> Boolean) = withTimeout(5000) { flow.first(bis) }

    /** GET liefert [stand]; PUT antwortet mit [putStatus] und [putBody] (bei 200 dem neuen Stand). */
    private fun api(putStatus: HttpStatusCode = HttpStatusCode.OK, putBody: String? = null, neuerStand: MetadatenStand = stand) =
        testApi { req ->
            if (req.method == HttpMethod.Put) {
                gesendet += LiberJson.decodeFromString(MetadatenAendern.serializer(), (req.body as TextContent).text)
                respond(putBody ?: text(stand.copy(stand = 8)), putStatus, json)
            } else {
                respond(text(neuerStand), HttpStatusCode.OK, json)
            }
        }

    @Test
    fun `speichernMitStand`() = runBlocking<Unit> {
        val vm = neu(api())
        assertEquals(stand, fertig(vm))
        // Formular mit dem gelesenen Stand gefüllt; Autoren mit Komma.
        assertEquals("Der Titel", vm.titel.value)
        assertEquals("Anna A, Bert B", vm.autor.value)
        assertEquals("Reihe", vm.reihe.value)
        assertEquals("2", vm.nummer.value)
        assertEquals("Text\nzwei", vm.beschreibung.value)
        vm.titel.value = "  Neuer Titel "
        vm.reihe.value = "  "
        vm.nummer.value = " "
        vm.speichern()
        warte(vm.gespeichert) { it }
        assertEquals(
            listOf(MetadatenAendern("Neuer Titel", listOf("Anna A", "Bert B"), null, null, "Text\nzwei", 7)),
            gesendet.toList(),
        )
        assertFalse(vm.konflikt.value)
        assertNull(vm.fehlerFeld.value)
    }

    @Test
    fun `konfliktBehaeltEingaben`() = runBlocking<Unit> {
        val neuer = stand.copy(titel = "Von jemand anderem", stand = 9)
        var holen = 0
        val vm = neu(testApi { req ->
            if (req.method == HttpMethod.Put) {
                gesendet += LiberJson.decodeFromString(MetadatenAendern.serializer(), (req.body as TextContent).text)
                respond("""{"meldung":"Inzwischen geändert – bitte neu laden"}""", HttpStatusCode.Conflict, json)
            } else {
                holen++
                respond(text(if (holen == 1) stand else neuer), HttpStatusCode.OK, json)
            }
        })
        fertig(vm)
        vm.titel.value = "Meine Eingabe"
        vm.beschreibung.value = "Mein Text"
        vm.speichern()
        warte(vm.konflikt) { it }
        // Eingaben bleiben, nichts gilt als gespeichert.
        assertEquals("Meine Eingabe", vm.titel.value)
        assertEquals("Mein Text", vm.beschreibung.value)
        assertFalse(vm.gespeichert.value)
        assertEquals("Inzwischen geändert – bitte neu laden", vm.meldung.value)
        assertEquals(7, gesendet.single().stand)
        // «Neu laden» holt den neuen Stand und füllt das Formular damit.
        vm.neuLaden()
        warte(vm.zustand) { it is Laden.Fertig && it.wert.stand == 9L }
        assertEquals("Von jemand anderem", vm.titel.value)
        assertFalse(vm.konflikt.value)
        assertNull(vm.meldung.value)
    }

    @Test
    fun `feldFehler`() = runBlocking<Unit> {
        val vm = neu(api(HttpStatusCode.BadRequest, """{"meldung":"Ungültig: reihenNummer"}"""))
        fertig(vm)
        vm.nummer.value = "abc"
        vm.speichern()
        warte(vm.fehlerFeld) { it != null }
        assertEquals("reihenNummer", vm.fehlerFeld.value)
        assertNull(vm.meldung.value)
        assertFalse(vm.gespeichert.value)
        assertEquals("abc", vm.nummer.value)

        // Ein 400 ohne bekanntes Feld ist ein allgemeiner Fehler.
        val vm2 = neu(api(HttpStatusCode.BadRequest, """{"meldung":"Ungültig: Anfrage"}"""))
        fertig(vm2)
        vm2.speichern()
        warte(vm2.meldung) { it != null }
        assertEquals("Ungültig: Anfrage", vm2.meldung.value)
        assertNull(vm2.fehlerFeld.value)
        assertFalse(vm2.konflikt.value)

        // Mehr als 10 Autoren prüft schon die App: kein Aufruf, Fehler am Feld.
        val vm3 = neu(api())
        fertig(vm3)
        gesendet.clear()
        vm3.autor.value = (1..11).joinToString(", ") { "Autor $it" }
        vm3.speichern()
        assertEquals("autoren", vm3.fehlerFeld.value)
        assertEquals(emptyList(), gesendet.toList())
        // Ebenso ein einzelner Autor über 200 Zeichen; das Feld selbst fasst 2018 (10 × 200 + «, »).
        assertEquals(2018, MAX_AUTOR_FELD)
        vm3.autor.value = "A".repeat(201) + ", B"
        vm3.speichern()
        assertEquals("autoren", vm3.fehlerFeld.value)
        assertEquals(emptyList(), gesendet.toList())

        // 403: «Keine Berechtigung», die Rechte sind neu zu laden.
        val vm4 = neu(api(HttpStatusCode.Forbidden, """{"meldung":"Kein Recht"}"""))
        fertig(vm4)
        val veraltet = async(Dispatchers.Unconfined) { vm4.rechteVeraltet.first() }
        vm4.speichern()
        warte(vm4.meldung) { it != null }
        assertEquals("Keine Berechtigung", vm4.meldung.value)
        withTimeout(5000) { veraltet.await() }
    }

    @Test
    fun `autorenGetrennt`() = runBlocking<Unit> {
        // V5: leere Einträge fallen weg, jeder Autor getrimmt.
        assertEquals(listOf("A", "B"), autorenAus(" A , ,B,, "))
        assertEquals(emptyList(), autorenAus(" , "))
        val vm = neu(api())
        fertig(vm)
        vm.autor.value = "Clara C,, ,Dora D , "
        vm.speichern()
        warte(vm.gespeichert) { it }
        assertEquals(listOf("Clara C", "Dora D"), gesendet.single().autoren)
    }

    @Test
    fun `dateinameErkennenUndBereinigen`() {
        assertEquals(true, siehtWieDateinameAus("Kafka_Der_Process"))
        assertEquals(true, siehtWieDateinameAus("Der Process.EPUB"))
        assertEquals(true, siehtWieDateinameAus("Kafka-Der-Process"))
        assertEquals(false, siehtWieDateinameAus("Der Process"))
        assertEquals(false, siehtWieDateinameAus("Jean-Paul"))
        assertEquals(false, siehtWieDateinameAus("Jede_ Frau"))
        assertEquals("Kafka Der Process", titelVorschlag("Kafka_Der__Process.epub"))
        assertNull(titelVorschlag("Der Process"))
    }

    @Test
    fun `vorschlagFuelltTitelOhneZuSpeichern`() = runBlocking<Unit> {
        val vm = neu(api(neuerStand = stand.copy(titel = "Kafka_Der_Process")))
        fertig(vm)
        vm.vorschlagUebernehmen()
        assertEquals("Kafka Der Process", vm.titel.value)
        assertEquals(0, gesendet.size)
        // Titel ist jetzt sauber: kein weiterer Vorschlag.
        assertNull(titelVorschlag(vm.titel.value))
    }
}
