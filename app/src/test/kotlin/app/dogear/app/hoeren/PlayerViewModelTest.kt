package app.dogear.app.hoeren

import app.dogear.shared.Kapitel
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerViewModelTest {
    private val kapitel = listOf(
        Kapitel(0, "Eins", 0.0, 1000.0),
        Kapitel(1, "Zwei", 1000.0, 3000.0),
        Kapitel(2, "Drei", 3000.0, 8040.0),
    )
    private fun zustand(sek: Double) = WiedergabeZustand(
        buchId = "b1", titel = "T", dauer = 8040.0, kapitel = kapitel, sekunden = sek,
    )

    @Test
    fun kapitelReglerIstKapitelrelativ() {
        val a = ansicht(zustand(2000.0))
        assertEquals(1, a.kapitelIndex)
        assertEquals("Zwei", a.kapitelTitel)
        assertEquals(1000.0, a.kapitelSekunden)
        assertEquals(2000.0, a.kapitelDauer)
        assertEquals(0.5f, a.reglerAnteil)
        assertEquals(6040.0, a.restGesamt)
        // Regler auf 25 % von Kapitel «Zwei» → Buchzeit 1500 s.
        assertEquals(1500.0, reglerZuBuchzeit(a.kapitel, 0.25f))
    }

    @Test
    fun reglerOhneKapitelNimmtGanzesBuch() {
        val a = ansicht(WiedergabeZustand(buchId = "b", dauer = 100.0, sekunden = 25.0))
        assertEquals(0.25f, a.reglerAnteil)
        assertEquals(50.0, reglerZuBuchzeit(a.kapitel, 0.5f))
    }

    @Test
    fun restzeitText() {
        assertEquals("2:14 h übrig", restzeitText(8040.0))
        assertEquals("14 min übrig", restzeitText(840.0))
        assertEquals("0 min übrig", restzeitText(-5.0))
    }
}

class NochmalsEntscheidungTest {
    @Test
    fun keinBuchGeladenStartetFehlgeschlagenesNeu() {
        assertEquals(Nochmals.Starten("b1"), nochmalsAktion(geladen = null, zuletztGestartet = "b1"))
    }

    @Test
    fun anderesBuchGeladenStartetFehlgeschlagenesStattPauseDesLaufenden() {
        assertEquals(Nochmals.Starten("b2"), nochmalsAktion(geladen = "b1", zuletztGestartet = "b2"))
    }

    @Test
    fun gleichesBuchGeladenIstWieAbspielen() {
        assertEquals(Nochmals.AbspielenPause, nochmalsAktion(geladen = "b1", zuletztGestartet = "b1"))
    }

    @Test
    fun nichtsGestartetIstWieAbspielen() {
        assertEquals(Nochmals.AbspielenPause, nochmalsAktion(geladen = null, zuletztGestartet = null))
    }
}
