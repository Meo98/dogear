package app.liber.app.start

import kotlin.test.Test
import kotlin.test.assertEquals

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
}
