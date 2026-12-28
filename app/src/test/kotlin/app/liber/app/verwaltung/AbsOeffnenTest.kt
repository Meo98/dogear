package app.liber.app.verwaltung

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// absOeffnen braucht einen Context, darum Robolectric.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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
        assertEquals("http://abs.test:13378/config/libraries", absZiel("http://abs.test:13378", null))
    }

    @Test
    fun `abschliessenderSchraegstrichEgal`() {
        assertEquals("https://abs.test/abs/item/li_1", absZiel("https://abs.test/abs/", "li_1"))
        assertEquals("https://abs.test/abs/config/libraries", absZiel("https://abs.test/abs//", null))
    }

    @Test
    fun `nurHttpMitHost`() {
        // Wie absLink im Web: ohne http(s)-Adresse mit Host kein Knopf.
        for (roh in listOf(null, "", "tel:0441234567", "javascript:alert(1)", "content://x.test/a", "file:///sdcard/a",
            "intent://x#Intent;end", "https://", "http:///pfad", "abs.test", "kaputt url")) {
            assertNull(absZiel(roh, null), "$roh")
            assertNull(absZiel(roh, "li_1"), "$roh")
        }
        assertEquals("HTTPS://abs.test/config/libraries", absZiel("HTTPS://abs.test", null))
    }

    @Test
    fun `oeffnenNurHttp`() {
        val k = RuntimeEnvironment.getApplication()
        val schatten = shadowOf(k)
        for (url in listOf("tel:0441234567", "javascript:alert(1)", "content://x.test/a", "https://")) {
            absOeffnen(k, url)
            assertNull(schatten.nextStartedActivity, url)
        }
        absOeffnen(k, "https://abs.test/item/li_1")
        val intent = assertNotNull(schatten.nextStartedActivity)
        assertEquals("https://abs.test/item/li_1", intent.dataString)
    }
}
