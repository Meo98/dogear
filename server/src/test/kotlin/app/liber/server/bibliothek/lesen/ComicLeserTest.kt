package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bild.istRasterbild
import app.liber.server.comic.RarArchiv
import app.liber.server.comic.UngueltigesArchiv
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class ComicLeserTest {
    private val ordner: Path = Files.createTempDirectory("liber-comic")

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    private val volleInfo = """<?xml version="1.0" encoding="utf-8"?>
<ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <Title>Die Insel im Nebel</Title>
  <Series>Leuchtturm-Chroniken</Series>
  <Number>3</Number>
  <Volume>1</Volume>
  <Summary>&lt;p&gt;Ein Boot, ein Sturm.&lt;/p&gt;</Summary>
  <Year>2019</Year>
  <Writer>Ada Beispiel, Bert Muster</Writer>
  <Genre>Abenteuer, Fantasy</Genre>
  <LanguageISO>de</LanguageISO>
</ComicInfo>
"""

    /** Ein ZIP mit genau diesen Einträgen (für Fälle, die [TestMedien.cbz] nicht abdeckt). */
    private fun zip(name: String, eintraege: List<Pair<String, ByteArray>>): Path {
        val ziel = ordner.resolve(name)
        ZipOutputStream(Files.newOutputStream(ziel)).use { z ->
            for ((n, b) in eintraege) {
                z.putNextEntry(ZipEntry(n))
                z.write(b)
                z.closeEntry()
            }
        }
        return ziel
    }

    @Test
    fun comicInfoFelder() {
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("a.cbz"), comicInfo = volleInfo))
        val m = g.meta
        assertEquals("Die Insel im Nebel", m.titel)
        assertEquals(listOf(Reihe("Leuchtturm-Chroniken", "3")), m.reihen)
        assertEquals(listOf("Ada Beispiel", "Bert Muster"), m.autoren)
        assertEquals("<p>Ein Boot, ein Sturm.</p>", m.beschreibungHtml)
        assertEquals("2019", m.jahr)
        assertEquals("de", m.sprache)
        assertEquals(listOf("Abenteuer", "Fantasy"), m.genres)
        assertContentEquals(TestMedien.comicSeite(0), g.cover)
    }

    @Test
    fun volumeWennNumberFehlt() {
        val info = "<ComicInfo><Series>Reihe X</Series><Volume>2</Volume></ComicInfo>"
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("v.cbz"), comicInfo = info))
        assertEquals(listOf(Reihe("Reihe X", "2")), g.meta.reihen)
    }

    @Test
    fun comicInfoInUnterordnerOhneGrossKlein() {
        val info = "<ComicInfo><Title>Tief drin</Title></ComicInfo>".toByteArray()
        val pfad = zip(
            "u.cbz",
            listOf(
                "band/s1.png" to TestMedien.comicSeite(0),
                "band/meta/comicinfo.XML" to info,
                // Ein macOS-Ableger mit gleichem Namen darf nicht gewinnen.
                "__MACOSX/ComicInfo.xml" to "<ComicInfo><Title>Falsch</Title></ComicInfo>".toByteArray(),
            ),
        )
        assertEquals("Tief drin", ComicLeser.lesen(pfad).meta.titel)
    }

    @Test
    fun frontCoverSeiteGewinnt() {
        val info = """<ComicInfo><Pages>
<Page Image="0" Type="InnerCover"/>
<Page Image="2" Type="FrontCover"/>
</Pages></ComicInfo>"""
        // Absichtlich ungeordnet abgelegt: der Index gilt in der sortierten Seitenliste.
        val namen = listOf("s3.png", "s1.png", "s2.png")
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("f.cbz"), comicInfo = info, namen = namen))
        // Sortiert: s1 (Bytes 1), s2 (Bytes 2), s3 (Bytes 0) → Index 2 = s3.
        assertContentEquals(TestMedien.comicSeite(0), g.cover)
    }

    @Test
    fun frontCoverAusserhalbNimmtErsteSeite() {
        val info = """<ComicInfo><Pages><Page Image="99" Type="FrontCover"/></Pages></ComicInfo>"""
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("g.cbz"), comicInfo = info))
        assertContentEquals(TestMedien.comicSeite(0), g.cover)
    }

    @Test
    fun ohneComicInfoErsteSeiteNatuerlich() {
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("n.cbz"), namen = listOf("p10.png", "p2.png")))
        assertContentEquals(TestMedien.comicSeite(1), g.cover) // p2
        assertEquals(Metadaten(), g.meta)
    }

    @Test
    fun cbrMitZipInhalt() {
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("z.cbr"), comicInfo = volleInfo))
        assertEquals("Die Insel im Nebel", g.meta.titel)
        assertContentEquals(TestMedien.comicSeite(0), g.cover)
    }

    @Test
    fun archivOhneBilderUngueltig() {
        val pfad = TestMedien.cbz(ordner.resolve("leer.cbz"), comicInfo = volleInfo, namen = listOf("liesmich.txt"))
        assertFailsWith<UngueltigeDatei> { ComicLeser.lesen(pfad) }
    }

    @Test
    fun keinArchivUngueltig() {
        val pfad = ordner.resolve("kaputt.cbz").also { Files.writeString(it, "kein Archiv") }
        assertFailsWith<UngueltigeDatei> { ComicLeser.lesen(pfad) }
    }

    @Test
    fun macosxOrdnerZaehltNicht() {
        val namen = listOf("__MACOSX/._a.png", "__MACOSX/a.png", "b.png")
        val g = ComicLeser.lesen(TestMedien.cbz(ordner.resolve("m.cbz"), namen = namen))
        assertContentEquals(TestMedien.comicSeite(2), g.cover)

        val nurMac = TestMedien.cbz(ordner.resolve("m2.cbz"), namen = listOf("__MACOSX/a.png", "__MACOSX/b.jpg"))
        assertFailsWith<UngueltigeDatei> { ComicLeser.lesen(nurMac) }
    }

    @Test
    fun coverOhneRasterSignaturFaelltAufErsteSeite() {
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()
        val info = """<ComicInfo><Pages><Page Image="1" Type="FrontCover"/></Pages></ComicInfo>""".toByteArray()
        val pfad = zip(
            "s.cbz",
            listOf("1.png" to TestMedien.comicSeite(0), "2.png" to svg, "ComicInfo.xml" to info),
        )
        assertContentEquals(TestMedien.comicSeite(0), ComicLeser.lesen(pfad).cover)

        val nurSvg = zip("s2.cbz", listOf("1.png" to svg))
        val g = ComicLeser.lesen(nurSvg)
        assertNull(g.cover)
    }

    @Test
    fun riesigeComicInfoWirdIgnoriert() {
        // Hoch komprimierbar: wenige KB im ZIP, entpackt grösser als die XML-Grenze.
        val gross = "<ComicInfo><Title>x</Title>" + " ".repeat(ComicLeser.MAX_XML_BYTES + 10) + "</ComicInfo>"
        val pfad = TestMedien.cbz(ordner.resolve("bombe.cbz"), comicInfo = gross)
        assertTrue(Files.size(pfad) < 1024 * 1024)
        val g = ComicLeser.lesen(pfad)
        assertNull(g.meta.titel)
        assertContentEquals(TestMedien.comicSeite(0), g.cover)
    }

    @Test
    fun gesamtbudgetBegrenztEntpacken() {
        val pfad = TestMedien.cbz(ordner.resolve("b.cbz"), comicInfo = volleInfo)
        val info = volleInfo.toByteArray().size
        // Budget reicht für ComicInfo, aber nicht mehr für das Cover.
        val g = ComicLeser.lesen(pfad, ComicLeser.Grenzen(gesamtBytes = info.toLong() + 5))
        assertEquals("Die Insel im Nebel", g.meta.titel)
        assertNull(g.cover)
    }

    @Test
    fun zuVieleEintraegeUngueltig() {
        val pfad = TestMedien.cbz(ordner.resolve("viele.cbz"), seiten = 6)
        assertFailsWith<UngueltigeDatei> { ComicLeser.lesen(pfad, ComicLeser.Grenzen(eintraege = 5)) }
    }

    @Test
    fun echteCbrCoverBegrenztGelesen() {
        // Nur lesend und nur lokal: echtes RAR aus der Bibliothek, sonst übersprungen.
        val buecher = Paths.get("/srv/medien/buecher")
        assumeTrue(Files.isReadable(buecher))
        val band = Files.list(buecher).use { s -> s.filter { it.fileName.toString().contains("_01_") }.findFirst().orElse(null) }
        assumeTrue(band != null && Files.isReadable(band))
        val cover = ComicLeser.lesen(band).cover
        assertNotNull(cover)
        assertTrue(istRasterbild(cover))
    }

    /** Schreibt ein ausführbares Shell-Skript als falsches unrar. */
    private fun falschesUnrar(name: String, inhalt: String): String {
        val skript = ordner.resolve(name)
        Files.writeString(skript, "#!/bin/sh\n$inhalt\n")
        Files.setPosixFilePermissions(skript, PosixFilePermissions.fromString("rwx------"))
        return skript.toString()
    }

    /** Eine Datei, die wie ein RAR beginnt (Inhalt egal, das falsche unrar liest sie nicht). */
    private fun rarAttrappe(): Path = ordner.resolve("x.cbr").also { Files.write(it, "Rar!\u001a\u0007\u0000".toByteArray()) }

    @Test
    fun rarZeitlimitBeendetUnrar() {
        val pidDatei = ordner.resolve("pid")
        val unrar = falschesUnrar("unrar-schlaeft", "echo \$\$ > '$pidDatei'\nexec sleep 60")
        val archiv = RarArchiv(rarAttrappe(), unrar, zeitlimitMs = 300)
        val start = System.nanoTime()
        assertFailsWith<UngueltigesArchiv> { archiv.eintraege() }
        assertFailsWith<UngueltigesArchiv> { archiv.lesenBegrenzt("seite.png", 1024) }
        assertFailsWith<UngueltigesArchiv> { archiv.lesen("seite.png") }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000, "Zeitlimit hat nicht gegriffen")
        val pid = Files.readString(pidDatei).trim().toLong()
        // Der zuletzt gestartete Prozess muss tot sein (kein Leck).
        val lebt = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
        assertTrue(!lebt, "unrar-Prozess $pid lebt noch")
    }

    @Test
    fun rarZeitlimitMachtComicUngueltig() {
        // Namensliste kommt sofort, das Entpacken hängt.
        val unrar = falschesUnrar("unrar-haengt", "case \"\$1\" in lb) echo seite1.png ;; *) exec sleep 60 ;; esac")
        val archiv = RarArchiv(rarAttrappe(), unrar, zeitlimitMs = 300)
        assertFailsWith<UngueltigeDatei> { ComicLeser.lesen(rarAttrappe(), ComicLeser.Grenzen()) { archiv } }
    }

    @Test
    fun rarNamenslisteBegrenzt() {
        val unrar = falschesUnrar("unrar-redet", "exec yes seite.png")
        val archiv = RarArchiv(rarAttrappe(), unrar)
        val start = System.nanoTime()
        assertFailsWith<UngueltigesArchiv> { archiv.eintraege() }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000)
    }

    @Test
    fun rarPlatzhalterImNamenAbgelehnt() {
        val unrar = falschesUnrar("unrar-p", "printf X")
        val archiv = RarArchiv(rarAttrappe(), unrar)
        assertContentEquals("X".toByteArray(), archiv.lesenBegrenzt("seite.png", 10))
        for (name in listOf("a*.png", "a?.png", "a[1].png")) {
            assertFailsWith<UngueltigesArchiv>(name) { archiv.lesenBegrenzt(name, 10) }
            assertFailsWith<UngueltigesArchiv>(name) { archiv.lesen(name) }
        }
    }

    @Test
    fun rarBegrenztLesenBrichtUnrarAb() {
        // Ein falsches unrar, das endlos Nullen ausgibt: die Grenze muss das Lesen beenden.
        val skript = ordner.resolve("unrar-falsch")
        Files.writeString(skript, "#!/bin/sh\nexec cat /dev/zero\n")
        Files.setPosixFilePermissions(skript, PosixFilePermissions.fromString("rwx------"))
        val archiv = RarArchiv(ordner.resolve("x.cbr"), skript.toString())
        assertNull(archiv.lesenBegrenzt("seite.png", 1024 * 1024))
    }
}
