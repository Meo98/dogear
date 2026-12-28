package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.Wurzel
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.braucht
import app.liber.server.bibliothek.scan.Kandidat
import app.liber.server.bibliothek.scan.ordnerLaufen
import app.liber.shared.BuchFormat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExtraktionTest {
    private val ordner: Path = Files.createTempDirectory("liber-extraktion")
    private val wurzel = Wurzel(1, ordner, WurzelArt.BUECHER)

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    private fun datei(rel: String, bytes: ByteArray): Path {
        val p = ordner.resolve(rel)
        Files.createDirectories(p.parent)
        return Files.write(p, bytes)
    }

    private fun opf(titel: String?, autor: String?, sprache: String? = null): ByteArray {
        val meta = buildString {
            if (titel != null) append("<dc:title>$titel</dc:title>")
            if (autor != null) append("<dc:creator>$autor</dc:creator>")
            if (sprache != null) append("<dc:language>$sprache</dc:language>")
        }
        return """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">$meta</metadata></package>""".toByteArray()
    }

    private fun kandidat(rel: String): Kandidat = ordnerLaufen(wurzel).single { it.relPfad == rel }

    @Test
    fun eingebettetVorBeigabeVorOrdner() {
        TestMedien.epub(ordner.resolve("Ada Beispiel/Ordnertitel/buch.epub").also { Files.createDirectories(it.parent) }, titel = "Das Leuchtfeuer", autor = null)
        datei("Ada Beispiel/Ordnertitel/metadata.opf", opf("OPF-Titel", "Opf Autorin", sprache = "de"))
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Ordnertitel"))
        assertFalse(e.ungueltig)
        assertEquals(BuchFormat.EPUB, e.format)
        assertEquals("buch.epub", e.primaer)
        assertEquals("Das Leuchtfeuer", e.meta.titel)
        // Ohne Autor im EPUB gewinnt die Beigabe vor dem Ordnernamen.
        assertEquals(listOf("Opf Autorin"), e.meta.autoren)
        assertEquals("de", e.meta.sprache)
        // Die Beschreibung aus dem EPUB kommt als Klartext dazu (E4).
        assertEquals("Ein kurzer Text.", e.meta.beschreibung)
        assertContentEquals(TestMedien.coverBytes, e.cover)
    }

    @Test
    fun ohneEingebettetGiltOpfBeigabe() {
        datei("Ada Beispiel/Ordnertitel/buch.mobi", "kein echtes mobi".toByteArray())
        datei("Ada Beispiel/Ordnertitel/buch.opf", opf("OPF-Titel", null))
        datei("Ada Beispiel/Ordnertitel/metadata.json", """{"title": "JSON-Titel", "authors": ["Json Autor"], "genres": ["Roman"]}""".toByteArray())
        datei("Ada Beispiel/Ordnertitel/buch.nfo", "Title: NFO-Titel\nGenre: Krimi\nLanguage: Deutsch\n".toByteArray())
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Ordnertitel"))
        assertFalse(e.ungueltig)
        assertEquals(BuchFormat.ANDERES, e.format)
        assertEquals("buch.mobi", e.primaer)
        // *.opf > metadata.json > *.nfo > Ordnername, je Feld.
        assertEquals("OPF-Titel", e.meta.titel)
        assertEquals(listOf("Json Autor"), e.meta.autoren)
        assertEquals(listOf("Roman"), e.meta.genres)
        assertEquals("Deutsch", e.meta.sprache)
        assertNull(e.cover)
    }

    @Test
    fun ordnerbildVorEpubCover() {
        val bild = TestMedien.pngBytes(30, 40, 0x00FF00)
        TestMedien.epub(ordner.resolve("Ada Beispiel/Titel/buch.epub").also { Files.createDirectories(it.parent) })
        datei("Ada Beispiel/Titel/aaa.png", TestMedien.pngBytes(5, 5, 0xFF0000))
        datei("Ada Beispiel/Titel/cover.png", bild)
        // Ein Bild, das keines ist, wird übergangen.
        datei("Ada Beispiel/Titel/folder.jpg", "<svg/>".toByteArray())
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Titel"))
        assertContentEquals(bild, e.cover)

        // Ohne cover.* gilt ein anderes Bild im Ordner, ebenfalls vor dem EPUB-Cover.
        Files.delete(ordner.resolve("Ada Beispiel/Titel/cover.png"))
        val ohne = Extraktion().extrahieren(kandidat("Ada Beispiel/Titel"))
        assertContentEquals(TestMedien.pngBytes(5, 5, 0xFF0000), ohne.cover)
    }

    @Test
    fun kaputtesEpubUngueltigMitOrdnertitel() {
        datei("Moers, Walter/Zamonien/Band 2 - Rumo/buch.epub", "kein zip".toByteArray())
        datei("Moers, Walter/Zamonien/Band 2 - Rumo/desc.txt", "Aus der Beigabe.".toByteArray())
        val e = Extraktion().extrahieren(kandidat("Moers, Walter/Zamonien/Band 2 - Rumo"))
        assertTrue(e.ungueltig)
        assertEquals(BuchFormat.EPUB, e.format)
        assertEquals("Rumo", e.meta.titel)
        assertEquals(listOf("Walter Moers"), e.meta.autoren)
        assertEquals("2", e.meta.reihen.single().folge)
        assertEquals("Aus der Beigabe.", e.meta.beschreibung)
        assertNull(e.cover)
    }

    @Test
    fun einzeldateiInDerWurzel() {
        datei("Leuchtturm 01 - Das_Leuchtfeuer.pdf", "kein pdf".toByteArray())
        val e = Extraktion().extrahieren(kandidat("Leuchtturm 01 - Das_Leuchtfeuer.pdf"))
        assertTrue(e.ungueltig)
        assertEquals(BuchFormat.PDF, e.format)
        assertEquals("Leuchtturm 01 - Das_Leuchtfeuer.pdf", e.primaer)
        assertEquals("Das_Leuchtfeuer", e.meta.titel)
        assertEquals("1", e.meta.reihen.single().folge)
    }

    @Test
    fun ohneTitelGiltLetzterPfadteil() {
        datei("[B0015T963C]/buch.mobi", "x".toByteArray())
        val e = Extraktion().extrahieren(kandidat("[B0015T963C]"))
        assertEquals("[B0015T963C]", e.meta.titel)
        assertEquals("B0015T963C", e.meta.asin)
    }

    @Test
    fun hoerbuchOhneFfprobeUngueltig() {
        datei("Ada Beispiel/Hörspiel/01.mp3", "kein mp3".toByteArray())
        datei("Ada Beispiel/Hörspiel/02.mp3", "kein mp3".toByteArray())
        val e = Extraktion(audio = null).extrahieren(kandidat("Ada Beispiel/Hörspiel"))
        assertTrue(e.ungueltig)
        assertEquals(BuchFormat.HOERBUCH, e.format)
        assertNull(e.hoerbuch)
        assertNull(e.primaer)
        assertEquals("Hörspiel", e.meta.titel)
        assertEquals(listOf("Ada Beispiel"), e.meta.autoren)
    }

    @Test
    fun hoerbuchOhneLesbareSpurUngueltig() {
        braucht("ffprobe")
        datei("Ada Beispiel/Hörspiel/01.mp3", "kein mp3".toByteArray())
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Hörspiel"))
        assertTrue(e.ungueltig)
        assertNull(e.hoerbuch)
        assertEquals("Hörspiel", e.meta.titel)
    }

    @Test
    fun hoerbuchMitTagsUndBild() {
        braucht("ffmpeg")
        val tags = mapOf("album" to "Tag-Titel", "artist" to "Tag Autor", "comment" to "<b>Aus</b> dem Tag")
        TestMedien.audio(ordner.resolve("Ada Beispiel/Hörspiel/02.mp3"), tags = tags)
        TestMedien.audio(ordner.resolve("Ada Beispiel/Hörspiel/01.mp3"), tags = tags, mitBild = true)
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Hörspiel"))
        assertFalse(e.ungueltig)
        assertEquals(BuchFormat.HOERBUCH, e.format)
        assertEquals("Tag-Titel", e.meta.titel)
        assertEquals(listOf("Tag Autor"), e.meta.autoren)
        assertEquals("Aus dem Tag", e.meta.beschreibung)
        assertEquals(listOf("01.mp3", "02.mp3"), e.hoerbuch!!.spuren.map { it.datei })
        assertTrue(e.dauer!! > 3.5, "dauer ${e.dauer}")
        assertContentEquals(TestMedien.audioBildBytes, e.cover)
    }

    @Test
    fun epubNebenMp3IstEbookFormatMitSpuren() {
        braucht("ffmpeg")
        TestMedien.epub(ordner.resolve("Ada Beispiel/Titel/buch.epub").also { Files.createDirectories(it.parent) }, titel = "Das Leuchtfeuer")
        TestMedien.audio(ordner.resolve("Ada Beispiel/Titel/teil 2.mp3"), tags = mapOf("album" to "Tag-Titel"))
        TestMedien.audio(ordner.resolve("Ada Beispiel/Titel/teil 1.mp3"))
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Titel"))
        assertFalse(e.ungueltig)
        assertEquals(BuchFormat.EPUB, e.format)
        assertEquals("buch.epub", e.primaer)
        assertEquals("Das Leuchtfeuer", e.meta.titel)
        val hoerbuch = assertNotNull(e.hoerbuch)
        assertEquals(listOf("teil 1.mp3", "teil 2.mp3"), hoerbuch.spuren.map { it.datei })
        assertEquals(hoerbuch.dauer, e.dauer)
    }

    @Test
    fun mehrereEbooksPrimaerNachRang() {
        datei("Ada Beispiel/Titel/a.pdf", "x".toByteArray())
        datei("Ada Beispiel/Titel/b.cbz", "x".toByteArray())
        TestMedien.epub(ordner.resolve("Ada Beispiel/Titel/d 10.epub"), titel = "Zehn")
        TestMedien.epub(ordner.resolve("Ada Beispiel/Titel/d 9.epub"), titel = "Neun")
        val gelesen = mutableListOf<String>()
        val ex = Extraktion(
            epub = { gelesen += it.fileName.toString(); EpubLeser.lesen(it) },
            pdf = { gelesen += it.fileName.toString(); error("PDF darf nicht gelesen werden") },
            comic = { gelesen += it.fileName.toString(); error("Comic darf nicht gelesen werden") },
            audio = null,
        )
        val e = ex.extrahieren(kandidat("Ada Beispiel/Titel"))
        // epub vor pdf/cbz; bei Gleichstand die natürliche Sortierung («d 9» vor «d 10»).
        assertEquals("d 9.epub", e.primaer)
        assertEquals(listOf("d 9.epub"), gelesen)
        assertEquals("Neun", e.meta.titel)
        assertEquals(BuchFormat.EPUB, e.format)
    }

    @Test
    fun ausgelasteterLeserGehtDurch() {
        datei("Ada Beispiel/Titel/a.pdf", "x".toByteArray())
        val ex = Extraktion(pdf = { throw LeserAusgelastet("PDF-Leser ausgelastet") })
        // Kein «ungültig»: der Scanner versucht es später erneut (E10).
        assertFailsWith<LeserAusgelastet> { ex.extrahieren(kandidat("Ada Beispiel/Titel")) }
    }

    @Test
    fun grosseBeigabeWirdUebergangen() {
        datei("Ada Beispiel/Titel/buch.mobi", "x".toByteArray())
        datei("Ada Beispiel/Titel/metadata.json", ("{\"title\": \"Zu gross\", \"x\": \"" + "a".repeat(2 * 1024 * 1024) + "\"}").toByteArray())
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Titel"))
        assertEquals("Titel", e.meta.titel)
    }

    // ---------- Fix-Welle: Ersatztitel, Hörbuch-Metadaten, Audio-Bild ----------

    @Test
    fun ersatztitelBereinigtSonstUnbenannt() {
        // Nur Steuerzeichen im Namen: kein roher Rest, sondern «Unbenannt».
        datei("\u202E\u202E/buch.mobi", "x".toByteArray())
        assertEquals("Unbenannt", Extraktion().extrahieren(kandidat("\u202E\u202E")).meta.titel)
        // ASIN mit Steuerzeichen: der Ersatz ist bereinigt.
        datei("[B0015T963C]\u202E/buch.mobi", "x".toByteArray())
        assertEquals("[B0015T963C]", Extraktion().extrahieren(kandidat("[B0015T963C]\u202E")).meta.titel)
    }

    @Test
    fun hoerbuchMetaIstBereinigt() {
        braucht("ffmpeg")
        braucht("ffprobe")
        val lang = "Tag\u202E" + "A".repeat(600)
        TestMedien.audio(ordner.resolve("Ada Beispiel/Hörspiel/01.mp3"), tags = mapOf("album" to lang, "artist" to "Tag\u202E Autor"))
        val e = Extraktion().extrahieren(kandidat("Ada Beispiel/Hörspiel"))
        val h = assertNotNull(e.hoerbuch)
        // Auch Extrakt.hoerbuch.meta ist bereinigt (E8), nicht nur Extrakt.meta.
        assertEquals(("Tag" + "A".repeat(600)).take(MAX_TITEL), h.meta.titel)
        assertEquals(listOf("Tag Autor"), h.meta.autoren)
        assertEquals(e.meta.titel, h.meta.titel)
    }

    @Test
    fun fehlerBeimAudioBildMachtNurKeinCover() {
        braucht("ffmpeg")
        braucht("ffprobe")
        TestMedien.audio(ordner.resolve("Ada Beispiel/Hörspiel/01.mp3"), mitBild = true)
        val kaputt = object : AudioLeser() {
            override fun bild(pfad: Path): ByteArray? = throw IllegalStateException("ffmpeg spinnt")
        }
        val e = Extraktion(audio = kaputt).extrahieren(kandidat("Ada Beispiel/Hörspiel"))
        assertFalse(e.ungueltig)
        assertNull(e.cover)
        // Ausgelastet geht weiter an den Scanner (E10), wie bei den anderen Lesern.
        val voll = object : AudioLeser() {
            override fun bild(pfad: Path): ByteArray? = throw LeserAusgelastet("voll")
        }
        assertFailsWith<LeserAusgelastet> { Extraktion(audio = voll).extrahieren(kandidat("Ada Beispiel/Hörspiel")) }
    }
}
