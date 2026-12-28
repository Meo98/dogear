package app.liber.app.lesen.readium

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONObject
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
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import java.io.File

/** Wörtlich aus server/src/test/kotlin/app/liber/server/lesen/TestEpub.kt (so schreibt readium den Href). */
private const val KAPITEL_HREF = "OEBPS/Kapitel%201%20%E2%80%93%20%C3%84%23.xhtml"

/** Datei relativ zur Projektwurzel (Gradle startet Unit-Tests im Modulordner `app/`). */
private fun ausProjekt(pfad: String): File {
    var ordner: File? = File("").absoluteFile
    while (ordner != null && !File(ordner, "settings.gradle.kts").isFile) ordner = ordner.parentFile
    return File(checkNotNull(ordner) { "Projektwurzel nicht gefunden" }, pfad)
}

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

    private fun epub(progression: Double, text: Locator.Text = Locator.Text(), href: String = "kap3.xhtml") = Locator(
        href = Url(href)!!,
        mediaType = MediaType.XHTML,
        locations = Locator.Locations(progression = progression, position = 12, totalProgression = 0.27),
        text = text,
    )

    @Test
    fun mitTextstelleUebernimmtText() {
        val text = Locator.Text(before = "Als ", highlight = "Gregor Samsa", after = " eines")
        val ergebnis = mitTextstelle(epub(0.4), epub(0.41, text))
        assertEquals("Gregor Samsa", ergebnis.text.highlight)
        assertEquals("Als ", ergebnis.text.before)
        assertEquals(" eines", ergebnis.text.after)
    }

    @Test
    fun andererHrefOhneText() {
        val aktuell = epub(0.4)
        assertSame(aktuell, mitTextstelle(aktuell, epub(0.0, Locator.Text(highlight = "Anderes Kapitel"), href = "kap4.xhtml")))
        // Leerer Text und fehlender sichtbarer Locator ändern auch nichts.
        assertSame(aktuell, mitTextstelle(aktuell, epub(0.4, Locator.Text(highlight = "  "))))
        assertSame(aktuell, mitTextstelle(aktuell, null))
    }

    @Test
    fun langeTextstelleWirdNichtGespeichert() {
        // Ein riesiger Absatz gehört nicht in jede Speicherung: dann reicht die Progression.
        val aktuell = epub(0.4)
        assertSame(aktuell, mitTextstelle(aktuell, epub(0.4, Locator.Text(highlight = "x".repeat(5000)))))
        assertSame(aktuell, mitTextstelle(aktuell, epub(0.4, Locator.Text(highlight = "x".repeat(TEXTSTELLE_MAX + 1)))))
        assertEquals(TEXTSTELLE_MAX, mitTextstelle(aktuell, epub(0.4, Locator.Text(highlight = "x".repeat(TEXTSTELLE_MAX)))).text.highlight?.length)
    }

    @Test
    fun umfeldWirdGekuerzt() {
        val text = Locator.Text(before = "v".repeat(500) + "VORHER", highlight = "Samsa", after = "NACHHER" + "n".repeat(500))
        val ergebnis = mitTextstelle(epub(0.4), epub(0.4, text)).text
        assertEquals(60, ergebnis.before?.length)
        assertTrue(ergebnis.before!!.endsWith("VORHER"))
        assertEquals(60, ergebnis.after?.length)
        assertTrue(ergebnis.after!!.startsWith("NACHHER"))
        assertEquals("Samsa", ergebnis.highlight)
    }

    @Test
    fun sichtbareStelleFehlerIstNull() = runBlocking {
        // Ein Fehler der WebView darf das Sammeln (und damit das Speichern) nicht beenden.
        assertNull(ersteSichtbareStelle { throw IllegalStateException("WebView weg") })
        val l = epub(0.4)
        assertSame(l, ersteSichtbareStelle { l })
        // Abbruch bleibt Abbruch.
        assertFailsWith<CancellationException> { ersteSichtbareStelle { throw CancellationException("weg") } }
        Unit
    }

    @Test
    fun progressionBleibt() {
        val ergebnis = mitTextstelle(epub(0.4), epub(0.55, Locator.Text(highlight = "Samsa")))
        assertEquals(0.4, ergebnis.locations.progression)
        assertEquals(12, ergebnis.locations.position)
        assertEquals(0.27, ergebnis.locations.totalProgression)
        assertEquals(0.27, locatorSpeichern(ergebnis).anteil)
    }

    @Test
    fun webLocatorLesbar() {
        val roh = javaClass.getResource("/locator/web-verwandlung.json")!!.readText()
        // Eigenes Objekt für die Erwartung: Locator.fromJSON entnimmt die gelesenen Schlüssel.
        val fixture = JSONObject(roh)
        val locator = assertNotNull(Locator.fromJSON(JSONObject(roh)))
        assertEquals(fixture.getString("href"), locator.href.toString())
        assertEquals(fixture.getJSONObject("locations").getDouble("totalProgression"), locator.locations.totalProgression)
        assertEquals(fixture.getJSONObject("text").getString("highlight"), locator.text.highlight)
        // Über locatorLaden (gespeicherter Web-Stand) ebenso.
        assertEquals(locator, locatorLaden(roh))
    }

    @Test
    fun kotlinFixtureGleichWeb() {
        val roh = ausProjekt("web/test/fixtures/locator-kotlin-verwandlung.json").readText()
        val zurueck = locatorLaden(roh)!!.toJSON().toString()
        assertEquals(Json.parseToJsonElement(roh), Json.parseToJsonElement(zurueck))
    }

    @Test
    fun kapitelHrefWieReadium() {
        assertEquals(KAPITEL_HREF, Url.fromDecodedPath("OEBPS/Kapitel 1 – Ä#.xhtml").toString())
    }

    private fun pdf(seite: Int, seiten: Int) = Locator(
        href = Url("publication.pdf")!!,
        mediaType = MediaType.PDF,
        locations = Locator.Locations(
            fragments = listOf("page=$seite"),
            position = seite,
            progression = (seite - 1).toDouble() / seiten,
            totalProgression = (seite - 1).toDouble() / seiten,
        ),
    )

    @Test
    fun pdfErstAufLetzterSeiteFertig() {
        // Wie im Web: «fertig» erst auf der letzten Seite, nicht schon ab 0.99.
        assertEquals(true, locatorSpeichern(pdf(40, 40), seiten = 40).fertig)
        assertNull(locatorSpeichern(pdf(39, 40), seiten = 40).fertig)
        // 0.99 erreicht (Seite 200 von 201), aber nicht die letzte Seite.
        assertNull(locatorSpeichern(pdf(200, 201), seiten = 201).fertig)
        // Ohne Seitenzahl nie fertig.
        assertNull(locatorSpeichern(pdf(40, 40)).fertig)
        assertEquals(39.0 / 40, locatorSpeichern(pdf(40, 40), seiten = 40).anteil)
    }
}
