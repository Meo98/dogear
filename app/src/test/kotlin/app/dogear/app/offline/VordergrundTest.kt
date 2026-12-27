package app.dogear.app.offline

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class VordergrundTest {
    @Test
    fun nachErstemScheiternKeinWeitererVersuch() = runTest {
        var versuche = 0
        val meldungen = mutableListOf<Throwable>()
        val v = Vordergrund({ _, _ -> versuche++; throw IllegalStateException("aus dem Hintergrund") }, { meldungen += it })
        repeat(5) { v("Titel", it / 5f) }
        assertEquals(1, versuche)
        assertEquals(1, meldungen.size)
    }

    @Test
    fun gelingtEsBleibtEsDabei() = runTest {
        val anteile = mutableListOf<Float>()
        val v = Vordergrund({ _, a -> anteile += a }, { error("kein Fehler erwartet") })
        v("Titel", 0f)
        v("Titel", 0.5f)
        assertEquals(listOf(0f, 0.5f), anteile)
    }
}
