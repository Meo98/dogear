package app.liber.app.verwaltung

import kotlin.test.Test
import kotlin.test.assertEquals

class AbsOeffnenTest {
    @Test
    fun `zielBuch`() {
        assertEquals("https://abs.test/item/li_1", absZiel("https://abs.test", "li_1"))
        // Die ID bleibt in ihrem Pfadsegment.
        assertEquals("https://abs.test/item/a%2Fb%20c", absZiel("https://abs.test", "a/b c"))
    }

    @Test
    fun `zielBibliothek`() {
        assertEquals("https://abs.test/config/libraries", absZiel("https://abs.test", null))
    }

    @Test
    fun `abschliessenderSchraegstrichEgal`() {
        assertEquals("https://abs.test/abs/item/li_1", absZiel("https://abs.test/abs/", "li_1"))
        assertEquals("https://abs.test/abs/config/libraries", absZiel("https://abs.test/abs//", null))
    }
}
