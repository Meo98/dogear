package app.dogear.app.hoeren

import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun fertigAb98Prozent() = runTest {
        val f = fortschritt()
        jetzt += 6000
        f.position(979.9, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        f.position(980.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(null, true), gespeichert.map { it.fertig })
        assertEquals(0.98, gespeichert.last().anteil, 1e-9)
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
