package app.dogear.app.lesen.readium

import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// Readium-Url und org.json brauchen echte Android-Klassen, darum Robolectric.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocatorTest {

    @Test
    fun rundreise() {
        val locator = Locator(
            href = Url("kap3.xhtml")!!,
            mediaType = MediaType.XHTML,
            locations = Locator.Locations(progression = 0.4, position = 12, totalProgression = 0.27),
            text = Locator.Text(before = "Als Gregor ", highlight = "Samsa eines Morgens", after = " aus unruhigen"),
        )

        val gesetzt = locatorSpeichern(locator)
        assertEquals(0.27, gesetzt.anteil)
        // Mitten im Buch kein isFinished: ABS würde ein fertiges Buch sonst auf 0 zurücksetzen.
        assertNull(gesetzt.fertig)

        val geladen = assertNotNull(locatorLaden(gesetzt.locator))
        assertEquals("kap3.xhtml", geladen.href.toString())
        assertEquals(0.4, geladen.locations.progression)
        assertEquals("Samsa eines Morgens", geladen.text.highlight)
        assertEquals("Als Gregor ", geladen.text.before)
        assertEquals(" aus unruhigen", geladen.text.after)
        assertEquals(0.27, geladen.locations.totalProgression)
        assertEquals(12, geladen.locations.position)
    }

    @Test
    fun comicLocatorIstNull() {
        assertNull(locatorLaden("""{"typ":"comic","seite":3}"""))
    }

    @Test
    fun kaputtesJsonIstNull() {
        assertNull(locatorLaden("{kein json"))
        assertNull(locatorLaden(null))
    }

    @Test
    fun abNeunundneunzigProzentFertig() {
        fun bei(tp: Double) = locatorSpeichern(
            Locator(Url("ende.xhtml")!!, MediaType.XHTML, locations = Locator.Locations(totalProgression = tp)),
        ).fertig
        assertEquals(true, bei(0.99))
        assertEquals(true, bei(1.0))
        assertNull(bei(0.989))
    }
}
