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
    fun merktZeitDerEigenenSpeicherung() = runTest {
        var wand = 5_000_000L
        val f = HoerFortschritt(speichern = { gespeichert += it }, uhr = { jetzt }, scope = this, wanduhr = { wand }, bekannterStand = 4_000_000L)
        assertEquals(4_000_000L, f.bekannterStand)
        jetzt += 6000
        f.position(50.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(5_000_000L, f.bekannterStand)
        // Übernommener fremder Stand zählt als bekannt.
        f.standUebernommen(6_000_000L)
        assertEquals(6_000_000L, f.bekannterStand)
        wand = 5_500_000L
        f.position(60.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(6_000_000L, f.bekannterStand, "nie rückwärts")
    }

    @Test
    fun fremderStandNachLangerPause() {
        fun server(sek: Double, aktualisiert: Long, fertig: Boolean = false) =
            Fortschritt("b", 0.0, null, fertig, aktualisiert, sek)
        val bekannt = 1_000L
        // Kurz pausiert: nicht nachfragen.
        assertFalse(standPruefen(pausiertMs = 60_000L))
        assertTrue(standPruefen(pausiertMs = 60_001L))
        assertFalse(standPruefen(pausiertMs = null))
        // Neuer und mehr als 5 s anders: dorthin.
        assertEquals(800.0, fremdeSekunden(server(800.0, 2_000L), bekannt, lokal = 300.0))
        assertEquals(294.0, fremdeSekunden(server(294.0, 2_000L), bekannt, lokal = 300.0))
        // Höchstens 5 s Abweichung: bleiben.
        assertNull(fremdeSekunden(server(305.0, 2_000L), bekannt, lokal = 300.0))
        // Nicht neuer als der eigene Stand: bleiben.
        assertNull(fremdeSekunden(server(800.0, 1_000L), bekannt, lokal = 300.0))
        assertNull(fremdeSekunden(server(800.0, 500L), bekannt, lokal = 300.0))
        // Kein Stand, keine Sekunden oder anderswo fertig gehört: bleiben.
        assertNull(fremdeSekunden(null, bekannt, lokal = 300.0))
        assertNull(fremdeSekunden(Fortschritt("b", 0.0, null, false, 2_000L, null), bekannt, lokal = 300.0))
        assertNull(fremdeSekunden(server(1000.0, 2_000L, fertig = true), bekannt, lokal = 300.0))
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
