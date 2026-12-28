package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.Wurzel
import app.liber.server.bibliothek.WurzelArt
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OrdnerlaufTest {
    private val ordner: Path = Files.createTempDirectory("liber-ordnerlauf")
    private val aussen: Path = Files.createTempDirectory("liber-ordnerlauf-aussen")
    private val wurzel = Wurzel(1, ordner, WurzelArt.BUECHER)

    @AfterTest
    fun aufraeumen() {
        // Ohne Symlinks zu folgen löschen (deleteRecursively würde dem Link nach aussen folgen).
        loeschen(ordner)
        loeschen(aussen)
    }

    private fun loeschen(p: Path) {
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun datei(rel: String, inhalt: String = "x"): Path {
        val p = ordner.resolve(rel)
        Files.createDirectories(p.parent)
        Files.writeString(p, inhalt)
        return p
    }

    private fun laufen(teilbaum: String? = null) = ordnerLaufen(wurzel, teilbaum)

    private fun Kandidat.namen() = dateien.map { it.relPfad }

    @Test
    fun einzelneEpubInWurzelIstDateiItem() {
        datei("Buch.epub", "abc")
        datei("liesmich.txt")
        val k = laufen().single()
        assertEquals("Buch.epub", k.relPfad)
        assertTrue(k.istDatei)
        assertEquals(ordner.resolve("Buch.epub"), k.pfad)
        assertEquals(listOf("Buch.epub"), k.namen())
        val d = k.dateien.single()
        assertEquals(DateiArt.EBOOK, d.art)
        assertEquals(3L, d.groesse)
        assertTrue(d.mtime > 0)
        assertNotNull(k.ino)
        assertNotNull(k.dev)
        assertEquals(Files.getAttribute(ordner.resolve("Buch.epub"), "unix:ino"), k.ino)
    }

    @Test
    fun audioInWurzelJeDateiEinItem() {
        datei("a.mp3")
        datei("b.m4b")
        val k = laufen()
        assertEquals(listOf("a.mp3", "b.m4b"), k.map { it.relPfad })
        assertTrue(k.all { it.istDatei })
    }

    @Test
    fun ordnerMitMp3IstEinItem() {
        datei("Hörbuch/01.mp3")
        datei("Hörbuch/02.mp3")
        datei("Hörbuch/10.mp3")
        val k = laufen().single()
        assertEquals("Hörbuch", k.relPfad)
        assertFalse(k.istDatei)
        assertEquals(ordner.resolve("Hörbuch"), k.pfad)
        assertEquals(listOf("01.mp3", "02.mp3", "10.mp3"), k.namen())
        assertTrue(k.dateien.all { it.art == DateiArt.AUDIO })
        assertEquals(Files.getAttribute(ordner.resolve("Hörbuch"), "unix:ino"), k.ino)
    }

    @Test
    fun cdOrdnerGehoerenZumEltern() {
        datei("Titel/CD1/a.mp3")
        datei("Titel/CD2/b.mp3")
        val k = laufen().single()
        assertEquals("Titel", k.relPfad)
        assertEquals(listOf("CD1/a.mp3", "CD2/b.mp3"), k.namen())
    }

    @Test
    fun cdOrdnerVariantenUndCdInWurzel() {
        datei("A/Disc 1/a.mp3")
        datei("A/teil2/b.mp3")
        datei("A/Part 10/c.mp3")
        datei("A/DISK3/d.mp3")
        // Ein CD-Ordner direkt in der Wurzel hat keinen Eltern-Item-Ordner und ist selbst das Item.
        datei("CD1/x.mp3")
        val k = laufen()
        assertEquals(listOf("A", "CD1"), k.map { it.relPfad })
        assertEquals(setOf("DISK3/d.mp3", "Disc 1/a.mp3", "Part 10/c.mp3", "teil2/b.mp3"), k[0].namen().toSet())
        assertEquals(listOf("x.mp3"), k[1].namen())
    }

    @Test
    fun verschachtelterItemOrdnerGehoertZumOberen() {
        datei("Buch/buch.epub")
        datei("Buch/Extras/Hörprobe/probe.mp3")
        datei("Buch/Extras/notiz.txt")
        val k = laufen().single()
        assertEquals("Buch", k.relPfad)
        assertEquals(listOf("buch.epub", "Extras/Hörprobe/probe.mp3", "Extras/notiz.txt"), k.namen())
    }

    @Test
    fun autorReiheTitelDreiEbenen() {
        datei("Autor/Reihe/Band 1/band1.epub")
        datei("Autor/Reihe/Band 2/CD1/a.mp3")
        datei("Autor/Reihe/Band 2/CD2/b.mp3")
        datei("Autor/Einzeltitel/titel.pdf")
        datei("Autor/autor.jpg")
        datei("Autor/Reihe/reihe.nfo")
        val k = laufen()
        assertEquals(listOf("Autor/Einzeltitel", "Autor/Reihe/Band 1", "Autor/Reihe/Band 2"), k.map { it.relPfad })
        assertEquals(listOf("titel.pdf"), k[0].namen())
        assertEquals(listOf("band1.epub"), k[1].namen())
        assertEquals(listOf("CD1/a.mp3", "CD2/b.mp3"), k[2].namen())
        assertEquals(ordner.resolve("Autor/Reihe/Band 2"), k[2].pfad)
    }

    @Test
    fun temporaereNamenIgnoriert() {
        datei("Buch/buch.epub")
        datei("Buch/.x")
        datei("Buch/a.part")
        datei("Buch/a.crdownload")
        datei("Buch/b.epub.tmp")
        datei("Buch/c.!qB")
        datei("Buch/d.mp3.partial~")
        datei("Buch/@eaDir/thumb.jpg")
        datei("Buch/__MACOSX/._buch.epub")
        datei("_UNPACK_x/neu.epub")
        datei(".versteckt/geheim.epub")
        datei("@eaDir/x.epub")
        datei("Laden/laden.epub.part")
        val k = laufen().single()
        assertEquals("Buch", k.relPfad)
        assertEquals(listOf("buch.epub"), k.namen())
    }

    @Test
    fun istTemporaerErkenntNamen() {
        for (n in listOf(".x", "a.part", "A.PART", "a.tmp", "a.!qB", "a.crdownload", "a.partial~", "_UNPACK_x", "@eaDir", "__MACOSX", "a.download", "Autor/_UNPACK_x/b.mp3")) {
            assertTrue(istTemporaer(n), n)
        }
        for (n in listOf("a.epub", "Teil 1", "part", "Autor/Buch/b.mp3", "metadata.json")) {
            assertFalse(istTemporaer(n), n)
        }
    }

    @Test
    fun dateiArtNachEndung() {
        assertEquals(DateiArt.EBOOK, dateiArt("a.EPUB"))
        assertEquals(DateiArt.EBOOK, dateiArt("a.fb2"))
        assertEquals(DateiArt.EBOOK, dateiArt("a.cbr"))
        assertEquals(DateiArt.AUDIO, dateiArt("a.m4b"))
        assertEquals(DateiArt.AUDIO, dateiArt("a.opus"))
        assertEquals(DateiArt.BILD, dateiArt("cover.JPG"))
        assertEquals(DateiArt.BILD, dateiArt("cover.webp"))
        assertEquals(DateiArt.BEIGABE, dateiArt("buch.opf"))
        assertEquals(DateiArt.BEIGABE, dateiArt("info.nfo"))
        assertEquals(DateiArt.BEIGABE, dateiArt("Metadata.JSON"))
        assertEquals(DateiArt.SONST, dateiArt("andere.json"))
        assertEquals(DateiArt.SONST, dateiArt("liesmich.txt"))
        assertEquals(DateiArt.SONST, dateiArt("ohneendung"))
    }

    @Test
    fun ignoreDateiBlendetOrdnerAus() {
        datei("Sichtbar/a.epub")
        datei("Versteckt/.ignore", "")
        datei("Versteckt/b.epub")
        datei("Versteckt/Unter/c.epub")
        datei("Sichtbar/Teil/.ignore", "")
        datei("Sichtbar/Teil/d.mp3")
        val k = laufen().single()
        assertEquals("Sichtbar", k.relPfad)
        assertEquals(listOf("a.epub"), k.namen())
    }

    @Test
    fun ignoreDateiInWurzelBlendetNichtsAus() {
        // Wie ABS: eine `.ignore` direkt in der Wurzel zählt nicht.
        datei(".ignore", "")
        datei("Buch/a.epub")
        assertEquals(listOf("Buch"), laufen().map { it.relPfad })
    }

    @Test
    fun symlinkNachAussenWirdIgnoriert() {
        Files.writeString(aussen.resolve("fremd.epub"), "x")
        Files.createDirectories(aussen.resolve("Fremdordner"))
        Files.writeString(aussen.resolve("Fremdordner/fremd.mp3"), "x")
        datei("Buch/a.epub")
        Files.createSymbolicLink(ordner.resolve("Link"), aussen)
        Files.createSymbolicLink(ordner.resolve("link.epub"), aussen.resolve("fremd.epub"))
        Files.createSymbolicLink(ordner.resolve("Buch/link.epub"), aussen.resolve("fremd.epub"))
        Files.createSymbolicLink(ordner.resolve("Buch/Ordnerlink"), aussen.resolve("Fremdordner"))
        val k = laufen()
        assertEquals(listOf("Buch"), k.map { it.relPfad })
        assertEquals(listOf("a.epub"), k.single().namen())
        assertTrue(laufen("Link").isEmpty())
        assertTrue(laufen("link.epub").isEmpty())
        assertTrue(k.flatMap { it.dateien }.none { it.pfad.toRealPath().startsWith(aussen.toRealPath()) })
    }

    @Test
    fun wurzelAlsSymlinkWirdGelaufen() {
        // Die Wurzel selbst darf ein Link sein (vom Betreiber gesetzt); darunter wird keinem gefolgt.
        datei("Buch/a.epub")
        val link = aussen.resolve("wurzel-link")
        Files.createSymbolicLink(link, ordner)
        val k = ordnerLaufen(Wurzel(2, link, WurzelArt.BUECHER)).single()
        assertEquals("Buch", k.relPfad)
        assertEquals(link.resolve("Buch"), k.pfad)
        assertEquals(link.resolve("Buch/a.epub"), k.dateien.single().pfad)
    }

    @Test
    fun teilbaumNurDieserZweig() {
        datei("Autor A/Titel 1/a.epub")
        datei("Autor A/Titel 2/CD1/b.mp3")
        datei("Autor B/Titel/c.epub")
        datei("einzeln.pdf")
        val a = laufen("Autor A")
        assertEquals(listOf("Autor A/Titel 1", "Autor A/Titel 2"), a.map { it.relPfad })
        assertEquals(listOf("CD1/b.mp3"), a[1].namen())
        val e = laufen("einzeln.pdf").single()
        assertEquals("einzeln.pdf", e.relPfad)
        assertTrue(e.istDatei)
        assertTrue(laufen("fehlt").isEmpty())
        assertTrue(laufen("_UNPACK_neu").isEmpty())
        // Ein Ordner mit direkten Medien als Teilbaum ist selbst das Item.
        datei("Direkt/x.mp3")
        assertEquals(listOf("Direkt"), laufen("Direkt").map { it.relPfad })
    }

    @Test
    fun teilbaumOhneAusbruch() {
        datei("Buch/a.epub")
        for (t in listOf("..", ".", "", "Buch/..", "../x", "a/b")) {
            assertTrue(runCatching { laufen(t) }.getOrElse { emptyList() }.isEmpty(), t)
        }
    }

    @Test
    fun ordnerOhneMedienKeinItem() {
        datei("Leer/cover.jpg")
        datei("Leer/metadata.json")
        datei("Leer/Unter/notiz.txt")
        Files.createDirectories(ordner.resolve("Ganz leer"))
        datei("cover.jpg")
        assertTrue(laufen().isEmpty())
    }

    @Test
    fun beigabenUndBilderGehoerenZumItem() {
        datei("Buch/buch.epub")
        datei("Buch/cover.jpg")
        datei("Buch/buch.opf")
        datei("Buch/metadata.json")
        datei("Buch/info.nfo")
        datei("Buch/Bilder/folder.png")
        datei("Buch/liesmich.txt")
        val k = laufen().single()
        val arten = k.dateien.associate { it.relPfad to it.art }
        assertEquals(
            mapOf(
                "Bilder/folder.png" to DateiArt.BILD,
                "buch.epub" to DateiArt.EBOOK,
                "buch.opf" to DateiArt.BEIGABE,
                "cover.jpg" to DateiArt.BILD,
                "info.nfo" to DateiArt.BEIGABE,
                "liesmich.txt" to DateiArt.SONST,
                "metadata.json" to DateiArt.BEIGABE,
            ),
            arten,
        )
        assertTrue(k.dateien.all { it.ino != null && it.pfad == ordner.resolve("Buch").resolve(it.relPfad) })
    }

    @Test
    fun tiefeIstBegrenzt() {
        val tief = (1..40).joinToString("/") { "e$it" }
        datei("$tief/zu-tief.epub")
        datei("Buch/a.epub")
        assertEquals(listOf("Buch"), laufen().map { it.relPfad })
    }

    @Test
    fun wurzelFehltGibtNichts() {
        assertTrue(ordnerLaufen(Wurzel(3, ordner.resolve("gibt-es-nicht"), WurzelArt.BUECHER)).isEmpty())
    }

    // ---------- Fix-Welle: Temp-Endungen nur an Dateinamen, Item-Grenzen, Schleifen, Rechte ----------

    @Test
    fun tempEndungNurAmDateinamen() {
        // Ein Ordner «….old» ist kein halb geladenes File: Sein Buch zählt (wie ABS, das nur Dateiendungen prüft).
        datei("Notizen.old/buch.epub")
        datei("Autor.bak/Titel/a.mp3")
        datei("Fertig/b.epub.part")
        val k = laufen()
        assertEquals(listOf("Autor.bak/Titel", "Notizen.old"), k.map { it.relPfad })
        assertFalse(istTemporaer("Notizen.old", ordner = true))
        assertFalse(istTemporaer("Autor.bak/Titel/a.mp3"))
        assertTrue(istTemporaer("Autor/b.epub.part"))
        // Punkt-Namen und `_UNPACK_` gelten auch für Ordner.
        assertTrue(istTemporaer(".versteckt", ordner = true))
        assertTrue(istTemporaer("_UNPACK_x", ordner = true))
    }

    @Test
    fun mehrereEbooksSindEinItem() {
        datei("Buch/band.epub")
        datei("Buch/band.pdf")
        datei("Buch/extra.cbz")
        val k = laufen().single()
        assertEquals("Buch", k.relPfad)
        assertEquals(listOf("band.epub", "band.pdf", "extra.cbz"), k.namen())
    }

    @Test
    fun audioUndEbookSindEinItem() {
        datei("Buch/01.mp3")
        datei("Buch/02.mp3")
        datei("Buch/begleitheft.pdf")
        val k = laufen().single()
        assertEquals("Buch", k.relPfad)
        assertEquals(listOf(DateiArt.AUDIO, DateiArt.AUDIO, DateiArt.EBOOK), k.dateien.map { it.art })
    }

    @Test
    fun symlinkSchleifeEndet() {
        datei("Buch/a.epub")
        // Links zurück auf die Wurzel und auf den eigenen Ordner: nie folgen, der Lauf endet vollständig.
        Files.createSymbolicLink(ordner.resolve("Buch/Schleife"), ordner)
        Files.createSymbolicLink(ordner.resolve("Buch/Selbst"), ordner.resolve("Buch"))
        Files.createSymbolicLink(ordner.resolve("Kreis"), ordner.resolve("Kreis"))
        val lauf = ordnerLauf(wurzel)
        assertEquals(listOf("Buch"), lauf.kandidaten.map { it.relPfad })
        assertEquals(listOf("a.epub"), lauf.kandidaten.single().namen())
        assertTrue(lauf.vollstaendig)
    }

    @Test
    fun unlesbarerOrdnerMachtLaufUnvollstaendig() {
        org.junit.Assume.assumeFalse("root liest alles", System.getProperty("user.name") == "root")
        datei("Offen/a.epub")
        datei("Gesperrt/b.epub")
        val gesperrt = ordner.resolve("Gesperrt")
        Files.setPosixFilePermissions(gesperrt, emptySet())
        try {
            val lauf = ordnerLauf(wurzel)
            assertEquals(listOf("Offen"), lauf.kandidaten.map { it.relPfad })
            assertTrue(lauf.lesbar)
            assertFalse(lauf.vollstaendig, "Ein unlesbarer Unterordner darf nichts als fehlend markieren (E11)")
        } finally {
            Files.setPosixFilePermissions(gesperrt, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
        }
    }
}
