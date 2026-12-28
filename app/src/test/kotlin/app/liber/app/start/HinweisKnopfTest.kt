package app.liber.app.start

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HinweisKnopfTest {
    @Test
    fun keineNeuenHeisstAnpassen() {
        // Genres sind gewählt, die Quellen haben nur nichts Neues: nicht erneut zum Wählen auffordern.
        assertEquals("Genres anpassen", hinweisKnopf("Zu deinen Genres gibt es gerade keine neuen Vorschläge"))
    }

    @Test
    fun andereHinweiseHeissenWaehlen() {
        assertEquals("Genres wählen", hinweisKnopf("Wähle Genres, damit hier Vorschläge erscheinen"))
    }

    @Test
    fun untenNurOhneAnpassenInDerKarte() {
        // Die Hinweiskarte hat schon «Genres anpassen»: unten nicht nochmals.
        assertFalse(genresAnpassenUnten(HINWEIS_KEINE_NEUEN))
        assertTrue(genresAnpassenUnten(null))
        assertTrue(genresAnpassenUnten("Wähle Genres, damit hier Vorschläge erscheinen"))
        assertTrue(genresAnpassenUnten("Vorschläge werden berechnet"))
    }
}
