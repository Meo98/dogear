package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.TestMedien.CoverArt
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubLeserTest {
    private val ordner: Path = Files.createTempDirectory("liber-epub")

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    private fun opf(metadaten: String, rest: String = ""): String = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
$metadaten
</metadata>
$rest
</package>"""

    @Test
    fun epub3MetadatenUndReihe() {
        val datei = TestMedien.epub(ordner.resolve("a.epub"), reihe = "Die Küstenbücher" to "2.0", isbn = "9783161484100")
        val g = EpubLeser.lesen(datei)
        assertEquals("Das Leuchtfeuer", g.meta.titel)
        assertEquals(listOf("Ada Beispiel"), g.meta.autoren)
        assertEquals(emptyList(), g.meta.sprecher)
        assertEquals("de", g.meta.sprache)
        assertEquals(listOf(Reihe("Die Küstenbücher", "2")), g.meta.reihen)
        assertEquals("<p>Ein <b>kurzer</b> Text.</p>", g.meta.beschreibungHtml)
        assertEquals("9783161484100", g.meta.isbn)
    }

    @Test
    fun weitereOpfFelder() {
        val m = EpubLeser.opfLesen(
            opf(
                """
                <dc:title id="t1">Haupttitel</dc:title>
                <dc:title id="t2">Ein Untertitel</dc:title>
                <meta refines="#t1" property="title-type">main</meta>
                <meta refines="#t2" property="title-type">subtitle</meta>
                <dc:publisher>Kleiner Verlag</dc:publisher>
                <dc:date>2019-05-01T00:00:00+00:00</dc:date>
                <dc:subject>Abenteuer</dc:subject>
                <dc:subject>Meer</dc:subject>
                <dc:identifier opf:scheme="ASIN">B000TEST01</dc:identifier>
                <dc:identifier opf:scheme="ISBN">3-16-148410-X</dc:identifier>
                """,
            ),
        )
        assertEquals("Haupttitel", m.titel)
        assertEquals("Ein Untertitel", m.untertitel)
        assertEquals("Kleiner Verlag", m.verlag)
        assertEquals("2019", m.jahr)
        assertEquals(listOf("Abenteuer", "Meer"), m.genres)
        assertEquals("B000TEST01", m.asin)
        assertEquals("316148410X", m.isbn)
    }

    @Test
    fun calibreReiheWennKeinEpub3() {
        val datei = TestMedien.epub(ordner.resolve("c.epub"), reihe = "Kalte Ufer" to "3.0", epub3Reihe = false)
        assertEquals(listOf(Reihe("Kalte Ufer", "3")), EpubLeser.lesen(datei).meta.reihen)
        // Bruchteile bleiben stehen.
        val m = EpubLeser.opfLesen(
            opf("""<meta name="calibre:series" content="Kalte Ufer"/><meta name="calibre:series_index" content="1.5"/>"""),
        )
        assertEquals(listOf(Reihe("Kalte Ufer", "1.5")), m.reihen)
    }

    @Test
    fun epub3ReiheGewinntVorCalibre() {
        val m = EpubLeser.opfLesen(
            opf(
                """
                <dc:title>Buch</dc:title>
                <meta property="belongs-to-collection" id="c1">Reihe A</meta>
                <meta refines="#c1" property="collection-type">series</meta>
                <meta refines="#c1" property="group-position">1</meta>
                <meta name="calibre:series" content="Reihe B"/>
                <meta name="calibre:series_index" content="2.0"/>
                """,
            ),
        )
        assertEquals(listOf(Reihe("Reihe A", "1")), m.reihen)
    }

    @Test
    fun coverAlleVierWege() {
        for (art in CoverArt.entries) {
            val g = EpubLeser.lesen(TestMedien.epub(ordner.resolve("cover-$art.epub"), coverArt = art))
            if (art == CoverArt.KEINS) {
                assertNull(g.cover, "$art")
            } else {
                assertContentEquals(TestMedien.coverBytes, g.cover, "$art")
                // PNG-Signatur
                assertContentEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), g.cover!!.copyOf(4), "$art")
            }
        }
    }

    @Test
    fun isbnAusUrn() {
        val datei = TestMedien.epub(ordner.resolve("i.epub"), isbn = "978-3-16-148410-0")
        assertEquals("9783161484100", EpubLeser.lesen(datei).meta.isbn)
        // Falsche Länge wird verworfen.
        val m = EpubLeser.opfLesen(opf("<dc:identifier>urn:isbn:12345</dc:identifier>"))
        assertNull(m.isbn)
    }

    @Test
    fun sprecherAusNrt() {
        val m = EpubLeser.opfLesen(
            opf(
                """
                <dc:creator opf:role="aut">Ada Beispiel</dc:creator>
                <dc:creator>Bert Ohnerolle</dc:creator>
                <dc:creator opf:role="nrt">Clara Stimme</dc:creator>
                <dc:creator id="k4">Dora Sprecherin</dc:creator>
                <meta refines="#k4" property="role" scheme="marc:relators">nrt</meta>
                <dc:creator opf:role="edt">Emil Herausgeber</dc:creator>
                """,
            ),
        )
        assertEquals(listOf("Ada Beispiel", "Bert Ohnerolle"), m.autoren)
        assertEquals(listOf("Clara Stimme", "Dora Sprecherin"), m.sprecher)
    }

    @Test
    fun beschreibungWirdNurEinmalEntschluesselt() {
        // Calibre: escapetes HTML -> einmal entschlüsselt.
        val calibre = EpubLeser.opfLesen(opf("<dc:description>&lt;p&gt;Hallo&lt;/p&gt;</dc:description>"))
        assertEquals("<p>Hallo</p>", calibre.beschreibungHtml)
        // Doppelt escaped bleibt nach einem Schritt Text, wird nicht zu Markup.
        val doppelt = EpubLeser.opfLesen(opf("<dc:description>&amp;lt;b&amp;gt;</dc:description>"))
        assertEquals("&lt;b&gt;", doppelt.beschreibungHtml)
    }

    @Test
    fun kaputtesZipWirftUngueltigeDatei() {
        val kaputt = ordner.resolve("kaputt.epub")
        Files.write(kaputt, "kein zip, nur Text".toByteArray())
        assertFailsWith<UngueltigeDatei> { EpubLeser.lesen(kaputt) }

        val ohneOpf = TestMedien.zip(ordner.resolve("ohne-opf.epub"), listOf("text/a.xhtml" to "<p/>".toByteArray()))
        assertFailsWith<UngueltigeDatei> { EpubLeser.lesen(ohneOpf) }

        val falscherPfad = TestMedien.zip(
            ordner.resolve("falscher-pfad.epub"),
            listOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="fehlt.opf"/></rootfiles></container>""".toByteArray(),
            ),
        )
        assertFailsWith<UngueltigeDatei> { EpubLeser.lesen(falscherPfad) }
    }

    @Test
    fun opfOhneTitelGibtNullTitel() {
        val m = EpubLeser.opfLesen(opf("<dc:creator>Ada Beispiel</dc:creator>"))
        assertNull(m.titel)
        assertEquals(listOf("Ada Beispiel"), m.autoren)
        assertNull(m.beschreibungHtml)
        assertEquals(emptyList(), m.reihen)
    }

    @Test
    fun externeEntitaetenWerdenNichtAufgeloest() {
        val geheim = ordner.resolve("geheim.txt")
        Files.writeString(geheim, "GEHEIMNIS-123")
        val xml = """<?xml version="1.0"?>
<!DOCTYPE package [
  <!ENTITY xxe SYSTEM "${geheim.toUri()}">
  <!ENTITY a "lol">
  <!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">
  <!ENTITY c "&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;">
  <!ENTITY d "&c;&c;&c;&c;&c;&c;&c;&c;&c;&c;">
]>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:title>T&xxe;</dc:title>
<dc:creator>&d;&d;&d;</dc:creator>
</metadata>
</package>"""
        val m = EpubLeser.opfLesen(xml)
        // Der Rest des Dokuments wird trotz DOCTYPE gelesen, der Test ist also nicht leer.
        assertTrue(m.titel.orEmpty().startsWith("T"), "Titel nicht gelesen: ${m.titel}")
        assertFalse(m.titel.orEmpty().contains("GEHEIMNIS"), "externe Entität wurde aufgelöst: ${m.titel}")
        assertTrue(m.autoren.joinToString().length < 100, "interne Entitäten wurden expandiert")
    }

    @Test
    fun riesigerOpfEintragWirdAbgelehnt() {
        // Stark komprimierbar: wenige KiB im ZIP, entpackt grösser als die Grenze.
        val gross = opf("<dc:title>X</dc:title>" + " ".repeat(EpubLeser.MAX_XML_BYTES + 10))
        val datei = TestMedien.zip(
            ordner.resolve("bombe.epub"),
            listOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="a.opf"/></rootfiles></container>""".toByteArray(),
                "a.opf" to gross.toByteArray(),
            ),
        )
        assertTrue(Files.size(datei) < 1_000_000)
        assertFailsWith<UngueltigeDatei> { EpubLeser.lesen(datei) }
    }

    @Test
    fun zuGrossesCoverWirdUebersprungen() {
        val gross = ByteArray(EpubLeser.MAX_BILD_BYTES + 1)
        val opfText = opf(
            "<dc:title>X</dc:title>",
            """<manifest><item id="c" href="c.png" media-type="image/png" properties="cover-image"/></manifest>""",
        )
        val datei = TestMedien.zip(
            ordner.resolve("grosses-cover.epub"),
            listOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="a.opf"/></rootfiles></container>""".toByteArray(),
                "a.opf" to opfText.toByteArray(),
                "c.png" to gross,
            ),
        )
        val g = EpubLeser.lesen(datei)
        assertEquals("X", g.meta.titel)
        assertNull(g.cover)
    }

    private val containerA = "META-INF/container.xml" to
        """<container><rootfiles><rootfile full-path="a.opf"/></rootfiles></container>""".toByteArray()

    private fun opfMitManifest(items: String, guide: String = "") = opf(
        "<dc:title>Titel bleibt</dc:title><dc:creator>Ada Beispiel</dc:creator>",
        "<manifest>$items</manifest>$guide",
    ).toByteArray()

    @Test
    fun vieleRiesigeBilderSindBegrenzt() {
        val anzahl = 6
        val gross = ByteArray(EpubLeser.MAX_BILD_BYTES + 1)
        val items = (1..anzahl).joinToString("") { """<item id="b$it" href="b$it.png" media-type="image/png"/>""" }
        val datei = TestMedien.zip(
            ordner.resolve("riesen.epub"),
            listOf(containerA, "a.opf" to opfMitManifest(items)) + (1..anzahl).map { "b$it.png" to gross },
        )
        val (g, lesung) = EpubLeser.lesenMitLesung(datei)
        assertEquals("Titel bleibt", g.meta.titel)
        assertNull(g.cover)
        assertTrue(lesung.verbraucht <= EpubLeser.MAX_GESAMT_BYTES + 1, "verbraucht ${lesung.verbraucht}")
        assertTrue(lesung.erschoepft, "Budget hätte greifen müssen")
    }

    @Test
    fun hoechstensAchtCoverKandidaten() {
        val items = (1..50).joinToString("") { """<item id="b$it" href="b$it.png" media-type="image/png"/>""" }
        val datei = TestMedien.zip(
            ordner.resolve("viele.epub"),
            listOf(containerA, "a.opf" to opfMitManifest(items)) + (1..50).map { "b$it.png" to "kein Bild".toByteArray() },
        )
        val (g, lesung) = EpubLeser.lesenMitLesung(datei)
        assertNull(g.cover)
        assertEquals(EpubLeser.MAX_COVER_KANDIDATEN, lesung.kandidaten)
    }

    @Test
    fun zuVieleEintraegeWerdenAbgelehnt() {
        val datei = TestMedien.zip(
            ordner.resolve("eintraege.epub"),
            listOf(containerA, "a.opf" to opfMitManifest("")) +
                (1..EpubLeser.MAX_EINTRAEGE).map { "x/$it.txt" to ByteArray(0) },
        )
        assertFailsWith<UngueltigeDatei> { EpubLeser.lesen(datei) }
    }

    @Test
    fun zuGrosseUmschlagseiteBehaeltMetadaten() {
        val seite = "<html><body>" + " ".repeat(EpubLeser.MAX_XML_BYTES + 10) + "<img src=\"c.png\"/></body></html>"
        val datei = TestMedien.zip(
            ordner.resolve("grosse-seite.epub"),
            listOf(
                containerA,
                "a.opf" to opfMitManifest(
                    """<item id="s" href="s.xhtml" media-type="application/xhtml+xml"/>""",
                    """<guide><reference type="cover" href="s.xhtml"/></guide>""",
                ),
                "s.xhtml" to seite.toByteArray(),
                "c.png" to TestMedien.coverBytes,
            ),
        )
        val g = EpubLeser.lesen(datei)
        assertEquals("Titel bleibt", g.meta.titel)
        assertNull(g.cover)
    }

    @Test
    fun kaputterCoverEintragBehaeltMetadaten() {
        val datei = TestMedien.zip(
            ordner.resolve("kaputtes-cover.epub"),
            listOf(
                containerA,
                "a.opf" to opfMitManifest("""<item id="c" href="kaputt.png" media-type="image/png" properties="cover-image"/>"""),
                "kaputt.png" to TestMedien.pngBytes(300, 300) + ByteArray(50_000) { (it * 31).toByte() },
            ),
        )
        // Deflate-Daten des Eintrags zerstören: 0xFF ergibt einen ungültigen Blocktyp.
        val roh = Files.readAllBytes(datei)
        val name = "kaputt.png".toByteArray()
        val kopf = (0 until roh.size - 30).first { i ->
            roh[i] == 0x50.toByte() && roh[i + 1] == 0x4B.toByte() && roh[i + 2] == 3.toByte() && roh[i + 3] == 4.toByte() &&
                roh.copyOfRange(i + 30, i + 30 + name.size).contentEquals(name)
        }
        fun u16(o: Int) = (roh[o].toInt() and 0xFF) or ((roh[o + 1].toInt() and 0xFF) shl 8)
        val daten = kopf + 30 + u16(kopf + 26) + u16(kopf + 28)
        for (i in 0 until 16) roh[daten + i] = 0xFF.toByte()
        Files.write(datei, roh)

        val g = EpubLeser.lesen(datei)
        assertEquals("Titel bleibt", g.meta.titel)
        assertEquals(listOf("Ada Beispiel"), g.meta.autoren)
        assertNull(g.cover)
    }

    @Test
    fun coverOhneBildSignaturWirdVerworfen() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><rect width="1" height="1"/></svg>""".toByteArray()
        val datei = TestMedien.zip(
            ordner.resolve("svg.epub"),
            listOf(
                containerA,
                "a.opf" to opfMitManifest(
                    """<item id="v" href="v.svg" media-type="image/svg+xml" properties="cover-image"/>""" +
                        """<item id="p" href="p.png" media-type="image/png"/>""",
                ),
                "v.svg" to svg,
                "p.png" to TestMedien.coverBytes,
            ),
        )
        // SVG fällt weg, das nächste echte Bild gewinnt.
        assertContentEquals(TestMedien.coverBytes, EpubLeser.lesen(datei).cover)
    }

    @Test
    fun tiefeVerschachtelungBleibtSchnell() {
        val tiefe = 100_000
        val xml = opf("<x>".repeat(tiefe) + "</x>".repeat(tiefe) + "<dc:title>Tief</dc:title>")
        val start = System.nanoTime()
        val m = EpubLeser.opfLesen(xml)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(ms < 10_000, "dauerte $ms ms")
        assertEquals("Tief", m.titel)
    }
}
