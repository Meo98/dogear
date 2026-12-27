package app.dogear.app.hoeren

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SchlaftimerTest {
    private class Spuren {
        var stopps = 0
        val lautstaerken = mutableListOf<Float>()
    }

    private fun TestScope.timer(s: Spuren) = Schlaftimer(
        uhr = { currentTime },
        scope = backgroundScope,
        aufStopp = { s.stopps++ },
        lautstaerke = { s.lautstaerken += it },
    )

    @Test
    fun minutenStopptNachAblauf() = runTest {
        val s = Spuren()
        val t = timer(s)
        t.minuten(15)
        advanceTimeBy(15 * 60_000L - 1_000)
        runCurrent()
        assertEquals(0, s.stopps)
        assertEquals(1_000L, t.restMs.value)
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(1, s.stopps)
        assertEquals(1f, s.lautstaerken.last())
        assertNull(t.restMs.value)
        // Danach bleibt es ruhig.
        advanceTimeBy(60_000)
        assertEquals(1, s.stopps)
    }

    @Test
    fun schlaftimerKapitelendeFolgtSprung() = runTest {
        val s = Spuren()
        val t = timer(s)
        t.kapitelende(100.0)
        assertTrue(t.kapitelendeAktiv.value)
        t.positionGeaendert(40.0, 100.0)
        assertEquals(60_000L, t.restMs.value)
        // Sprung ins spätere Kapitel: das Ziel wandert mit.
        t.positionGeaendert(150.0, 300.0)
        assertEquals(150_000L, t.restMs.value)
        assertEquals(0, s.stopps)
        // Sprung zurück ins frühere Kapitel.
        t.positionGeaendert(10.0, 100.0)
        assertEquals(90_000L, t.restMs.value)
        assertEquals(0, s.stopps)
        // Ende erreicht, auch wenn die Abfrage erst im nächsten Kapitel landet.
        t.positionGeaendert(99.8, 100.0)
        t.positionGeaendert(100.3, 300.0)
        assertEquals(1, s.stopps)
        assertFalse(t.kapitelendeAktiv.value)
        assertEquals(1f, s.lautstaerken.last())
    }

    @Test
    fun ausBrichtAb() = runTest {
        val s = Spuren()
        val t = timer(s)
        t.minuten(1)
        advanceTimeBy(55_000)
        runCurrent()
        // Mitten in der Rampe: «aus» stellt die Lautstärke zurück.
        assertTrue(s.lautstaerken.isNotEmpty() && s.lautstaerken.last() < 1f)
        t.aus()
        assertEquals(1f, s.lautstaerken.last())
        assertNull(t.restMs.value)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(0, s.stopps)

        t.kapitelende(100.0)
        t.aus()
        t.positionGeaendert(100.5, 100.0)
        assertEquals(0, s.stopps)
        assertFalse(t.kapitelendeAktiv.value)
    }

    @Test
    fun rampeEndetBeiNull() = runTest {
        val s = Spuren()
        val t = timer(s)
        t.minuten(1)
        advanceTimeBy(49_000)
        runCurrent()
        // Bis hierhin volle Lautstärke: nichts gesetzt.
        assertTrue(s.lautstaerken.isEmpty())
        advanceTimeBy(11_500)
        runCurrent()
        val rampe = s.lautstaerken.dropLast(1)
        assertTrue(rampe.isNotEmpty())
        assertEquals(rampe.sortedDescending(), rampe)
        assertTrue(rampe.first() < 1f && rampe.first() > 0.8f)
        assertEquals(0f, rampe.last())
        assertEquals(1, s.stopps)
        assertEquals(1f, s.lautstaerken.last())
    }
}
