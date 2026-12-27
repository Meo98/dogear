package app.dogear.app.hoeren

import androidx.media3.common.Player
import app.dogear.shared.Kapitel
import app.dogear.shared.Spur
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ZeitachseTest {
    private val spuren = listOf(
        Spur(0, 0.0, 100.0, "audio/mpeg"),
        Spur(1, 100.0, 100.0, "audio/mpeg"),
        Spur(2, 200.0, 100.0, "audio/mpeg"),
    )
    private val kapitel = listOf(
        Kapitel(0, "Eins", 0.0, 50.0),
        Kapitel(1, "Zwei", 50.0, 180.0),
        Kapitel(2, "Drei", 180.0, 300.0),
    )
    private val achse = Zeitachse(spuren, kapitel)

    @Test
    fun zeitUmrechnungAnSpurgrenzen() {
        assertEquals(0 to 99_900L, achse.zuSpur(99.9))
        assertEquals(1 to 0L, achse.zuSpur(100.0))
        assertEquals(2 to 100_000L, achse.zuSpur(300.0))
        assertEquals(0 to 0L, achse.zuSpur(0.0))
        // Ausserhalb des Buchs: auf Anfang bzw. Ende der letzten Spur begrenzt.
        assertEquals(0 to 0L, achse.zuSpur(-5.0))
        assertEquals(2 to 100_000L, achse.zuSpur(400.0))
        for (x in listOf(0.0, 0.001, 42.5, 99.9, 100.0, 100.001, 199.999, 200.0, 250.25, 300.0)) {
            val (spur, ms) = achse.zuSpur(x)
            assertEquals(x, achse.zuGesamt(spur, ms), 1e-9, "Rundreise für $x")
        }
    }

    @Test
    fun kapitelBeiRand() {
        assertEquals("Eins", achse.kapitelBei(0.0).titel)
        assertEquals("Eins", achse.kapitelBei(49.999).titel)
        assertEquals("Zwei", achse.kapitelBei(50.0).titel)
        assertEquals("Drei", achse.kapitelBei(180.0).titel)
        // Letzter Rand und darüber hinaus gehören zum letzten Kapitel, davor zum ersten.
        assertEquals("Drei", achse.kapitelBei(300.0).titel)
        assertEquals("Drei", achse.kapitelBei(1000.0).titel)
        assertEquals("Eins", achse.kapitelBei(-1.0).titel)
    }

    @Test
    fun sprungUeberSpurgrenzen() {
        assertEquals(1 to 20_000L, achse.verschoben(0, 90_000L, 30.0))
        assertEquals(0 to 80_000L, achse.verschoben(1, 10_000L, -30.0))
        // Am Rand begrenzt.
        assertEquals(0 to 0L, achse.verschoben(0, 10_000L, -30.0))
        assertEquals(2 to 100_000L, achse.verschoben(2, 90_000L, 30.0))
    }

    @Test
    fun systemtastenSpringen30Sekunden() {
        // Kopfhörer-Doppel-/Dreifachklick und Weiter/Zurück auf Sperrbildschirm: ±30 s, nie ganze Dateien.
        assertEquals(30.0, systemSprung(Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(30.0, systemSprung(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertEquals(30.0, systemSprung(Player.COMMAND_SEEK_FORWARD))
        assertEquals(-30.0, systemSprung(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertEquals(-30.0, systemSprung(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        assertEquals(-30.0, systemSprung(Player.COMMAND_SEEK_BACK))
        assertNull(systemSprung(Player.COMMAND_PLAY_PAUSE))
    }
}
