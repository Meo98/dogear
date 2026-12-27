package app.dogear.app.hoeren

import app.dogear.app.daten.ApiFehler
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HoerFortschrittTest {
    private val gespeichert = mutableListOf<FortschrittSetzen>()
    private var jetzt = 1_000_000L

    private fun TestScope.fortschritt() = HoerFortschritt(
        speichern = { gespeichert += it },
        uhr = { jetzt },
        scope = this,
    )

    /** Spielt [sekunden] Sekunden im Sekundentakt ab, beginnend bei [ab]. */
    private fun TestScope.abspielen(f: HoerFortschritt, ab: Double, sekunden: Int, dauer: Double = 1000.0) {
        for (i in 1..sekunden) {
            jetzt += 1000
            f.position(ab + i, dauer, laeuft = true)
            runCurrent()
        }
    }

    @Test
    fun speichertAlle15Sekunden() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 10.0, sekunden = 60)
        // Nach 15, 30, 45, 60 s Wiedergabe.
        assertEquals(listOf(25.0, 40.0, 55.0, 70.0), gespeichert.map { it.sekunden })
        val erster = gespeichert.first()
        assertEquals(1000.0, erster.dauer)
        assertEquals(0.025, erster.anteil, 1e-9)
        assertNull(erster.locator)
        assertNull(erster.fertig)
    }

    @Test
    fun pauseSpeichertSofort() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 0.0, sekunden = 20) // speichert bei 15 s
        gespeichert.clear()
        jetzt += 300
        f.position(20.3, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(20.3), gespeichert.map { it.sekunden })
        // Pause ohne neue Position speichert nicht doppelt.
        f.pause()
        runCurrent()
        assertEquals(1, gespeichert.size)
    }

    @Test
    fun sprungSpeichertSofort() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 0.0, sekunden = 7)
        f.position(500.0, 1000.0, laeuft = true)
        f.sprung()
        runCurrent()
        assertEquals(listOf(500.0), gespeichert.map { it.sekunden })
    }

    @Test
    fun beendenSpeichertSofort() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 0.0, sekunden = 22) // speichert bei 15 s
        gespeichert.clear()
        val job = f.beenden()
        runCurrent()
        assertEquals(listOf(22.0), gespeichert.map { it.sekunden })
        // Der Dienst wartet beim Beenden auf diesen Job.
        assertTrue(job!!.isCompleted)
    }

    @Test
    fun ersteFuenfSekundenSpeichernNicht() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 100.0, sekunden = 4)
        f.pause()
        f.sprung()
        assertNull(f.beenden())
        runCurrent()
        assertTrue(gespeichert.isEmpty(), "in den ersten 5 s darf nichts gespeichert werden: $gespeichert")
        jetzt += 1000 // jetzt 5 s nach dem Start
        f.position(105.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(105.0), gespeichert.map { it.sekunden })
    }

    @Test
    fun fertigNurAmEndeDerLetztenSpur() = runTest {
        val f = fortschritt()
        jetzt += 6000
        // Auch kurz vor Schluss nie fertig: das entscheidet ABS selbst (< 10 s Rest).
        f.position(999.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        f.ende(1000.0)
        runCurrent()
        assertEquals(listOf(null, true), gespeichert.map { it.fertig })
        assertEquals(1000.0, gespeichert.last().sekunden)
        assertEquals(1.0, gespeichert.last().anteil, 1e-9)
        // Wird danach weitergehört (zurückgespult), geht kein fertig mehr mit.
        jetzt += 1000
        f.position(500.0, 1000.0, laeuft = false)
        f.sprung()
        runCurrent()
        assertNull(gespeichert.last().fertig)
    }

    @Test
    fun startpositionNachServerstand() {
        fun stand(sek: Double?, fertig: Boolean) = Fortschritt("b", 0.0, null, fertig, 0L, sek)
        assertEquals(0.0, startSekunden(null, 1000.0))
        assertEquals(420.0, startSekunden(stand(420.0, false), 1000.0))
        // Fertig und am Schluss: von vorn.
        assertEquals(0.0, startSekunden(stand(995.0, true), 1000.0))
        assertEquals(0.0, startSekunden(stand(990.0, true), 1000.0))
        // Fertig markiert, aber noch nicht am Schluss (z. B. von Hand markiert): an der Position.
        assertEquals(400.0, startSekunden(stand(400.0, true), 1000.0))
        assertEquals(0.0, startSekunden(stand(null, false), 1000.0))
    }

    @Test
    fun fortschrittNichtLesbarHeisstNichtAbspielen() = runTest {
        assertEquals(StartStand.Bei(0.0), startStand(1000.0) { null })
        assertEquals(StartStand.Bei(42.0), startStand(1000.0) { Fortschritt("b", 0.0, null, false, 0L, 42.0) })
        assertEquals(StartStand.NichtLesbar, startStand(1000.0) { throw ApiFehler.NichtErreichbar })
        assertEquals(StartStand.NichtLesbar, startStand(1000.0) { throw ApiFehler.Server("500") })
        assertEquals(StartStand.NichtLesbar, startStand(1000.0) { throw IllegalStateException("kaputtes JSON") })
        // Abgelaufene Anmeldung geht weiter (ServerApi meldet ab).
        assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { startStand(1000.0) { throw ApiFehler.AnmeldungAbgelaufen } }
    }

    @Test
    fun merktSekundenDesLetztenErfolgreichenSaves() = runTest {
        val f = HoerFortschritt(speichern = { gespeichert += it }, uhr = { jetzt }, scope = this, startSekunden = 40.0)
        assertEquals(40.0, f.zuletztGespeichertSek)
        jetzt += 6000
        f.position(50.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(50.0, f.zuletztGespeichertSek)
        // Übernommener fremder Stand zählt als bekannt.
        f.standUebernommen(800.0)
        assertEquals(800.0, f.zuletztGespeichertSek)
    }

    @Test
    fun fehlgeschlagenerSaveAendertMerkwertNicht() = runTest {
        val f = HoerFortschritt(speichern = { error("Netz weg") }, uhr = { jetzt }, scope = this, startSekunden = 40.0)
        jetzt += 6000
        f.position(500.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(40.0, f.zuletztGespeichertSek)
    }

    @Test
    fun fremderStandNachLangerPause() {
        fun server(sek: Double, aktualisiert: Long = 2_000L, fertig: Boolean = false) =
            Fortschritt("b", 0.0, null, fertig, aktualisiert, sek)
        // Kurz pausiert: nicht nachfragen.
        assertFalse(standPruefen(pausiertMs = 60_000L))
        assertTrue(standPruefen(pausiertMs = 60_001L))
        assertFalse(standPruefen(pausiertMs = null))
        // Echter fremder Stand (anderes Gerät, andere Sekunden): dorthin.
        assertEquals(800.0, fremdeSekunden(server(800.0), zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertEquals(294.0, fremdeSekunden(server(294.0), zuletztGespeichertSek = 400.0, lokal = 300.0))
        // Höchstens 5 s Abweichung vom Lokalen oder vom letzten Save: bleiben.
        assertNull(fremdeSekunden(server(305.0), zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertNull(fremdeSekunden(server(800.0), zuletztGespeichertSek = 798.0, lokal = 300.0))
        assertNull(fremdeSekunden(server(800.0), zuletztGespeichertSek = 300.0, lokal = 797.0))
        // Kein Stand, keine Sekunden oder anderswo fertig gehört: bleiben.
        assertNull(fremdeSekunden(null, zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertNull(fremdeSekunden(Fortschritt("b", 0.0, null, false, 2_000L, null), zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertNull(fremdeSekunden(server(1000.0, fertig = true), zuletztGespeichertSek = 300.0, lokal = 300.0))
    }

    @Test
    fun serverUhrVorausSpringtNichtAufEigenenAeltherenStandZurueck() = runTest {
        // Offline weitergehört: Pause-Save schlug fehl, der Server hält den eigenen Stand von 300 s
        // mit einer Uhr, die vorausgeht («neuer»). Lokal steht es inzwischen bei 900 s.
        var klappt = false
        val f = HoerFortschritt(
            speichern = { if (klappt) gespeichert += it else error("offline") },
            uhr = { jetzt }, scope = this, startSekunden = 300.0,
        )
        jetzt += 6000
        f.position(900.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(300.0, f.zuletztGespeichertSek)
        val server = Fortschritt("b", 0.3, null, false, Long.MAX_VALUE, 300.0)
        assertNull(fremdeSekunden(server, f.zuletztGespeichertSek, lokal = 900.0))
        // Gegenprobe: anderes Gerät hat 300 s -> 600 s gehört, wir kennen nur 300.
        val fremd = Fortschritt("b", 0.6, null, false, 1L, 600.0)
        assertEquals(600.0, fremdeSekunden(fremd, f.zuletztGespeichertSek, lokal = 900.0))
    }

    @Test
    fun fehlgeschlagenesSpeichernWirdWiederholt() = runTest {
        var versuche = 0
        val f = HoerFortschritt(
            speichern = { versuche++; if (versuche == 1) error("Netz weg") else gespeichert += it },
            uhr = { jetzt },
            scope = this,
        )
        jetzt += 6000
        f.position(50.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        f.pause()
        runCurrent()
        assertEquals(listOf(50.0), gespeichert.map { it.sekunden })
    }
}
