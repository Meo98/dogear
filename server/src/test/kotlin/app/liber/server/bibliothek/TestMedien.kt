package app.liber.server.bibliothek

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDMetadata
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

/**
 * Synthetische Testmedien: eigener Text, Bilder aus [BufferedImage], nichts Urheberrechtliches.
 * Die Dateien entstehen nur in temporären Ordnern der Tests.
 */
object TestMedien {

    /** Woher der Leser das Cover nehmen soll. */
    enum class CoverArt { EPUB3, EPUB2_META, GUIDE, ERSTES_BILD, KEINS }

    /** Das Cover, das [epub] einbettet (blau, hochkant). */
    val coverBytes: ByteArray by lazy { pngBytes(60, 90) }

    /** Ein Zierbild, das im Manifest vor dem Cover steht, damit der Fallback «erstes Bild» unterscheidbar bleibt. */
    val zierBytes: ByteArray by lazy { pngBytes(20, 20, 0xCC6633) }

    /** Ein einfarbiges PNG. */
    fun pngBytes(breite: Int, hoehe: Int, farbe: Int = 0x3366CC): ByteArray {
        val bild = BufferedImage(breite, hoehe, BufferedImage.TYPE_INT_RGB)
        val g = bild.createGraphics()
        g.color = java.awt.Color(farbe)
        g.fillRect(0, 0, breite, hoehe)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(bild, "png", it) }.toByteArray()
    }

    /**
     * Schreibt ein kleines EPUB nach [ziel]. [reihe] ist (Name, Folge); mit [epub3Reihe] als
     * EPUB3-`belongs-to-collection`, sonst als `calibre:series`. [beschreibung] wird wie bei
     * Calibre als escapter Text abgelegt.
     */
    fun epub(
        ziel: Path,
        titel: String = "Das Leuchtfeuer",
        autor: String? = "Ada Beispiel",
        reihe: Pair<String, String>? = null,
        epub3Reihe: Boolean = true,
        coverArt: CoverArt = CoverArt.EPUB3,
        isbn: String? = null,
        beschreibung: String? = "<p>Ein <b>kurzer</b> Text.</p>",
    ): Path {
        val meta = StringBuilder()
        meta.append("<dc:title>${esc(titel)}</dc:title>\n")
        if (autor != null) meta.append("<dc:creator opf:role=\"aut\">${esc(autor)}</dc:creator>\n")
        meta.append("<dc:language>de</dc:language>\n")
        meta.append("<dc:identifier id=\"uid\">liber-test-${titel.hashCode()}</dc:identifier>\n")
        if (isbn != null) meta.append("<dc:identifier>urn:isbn:${esc(isbn)}</dc:identifier>\n")
        if (beschreibung != null) meta.append("<dc:description>${esc(beschreibung)}</dc:description>\n")
        if (reihe != null) {
            if (epub3Reihe) {
                meta.append("<meta property=\"belongs-to-collection\" id=\"r1\">${esc(reihe.first)}</meta>\n")
                meta.append("<meta refines=\"#r1\" property=\"collection-type\">series</meta>\n")
                meta.append("<meta refines=\"#r1\" property=\"group-position\">${esc(reihe.second)}</meta>\n")
            } else {
                meta.append("<meta name=\"calibre:series\" content=\"${esc(reihe.first)}\"/>\n")
                meta.append("<meta name=\"calibre:series_index\" content=\"${esc(reihe.second)}\"/>\n")
            }
        }
        if (coverArt == CoverArt.EPUB2_META) meta.append("<meta name=\"cover\" content=\"umschlag\"/>\n")

        val manifest = StringBuilder()
        manifest.append("<item id=\"kap1\" href=\"text/kapitel1.xhtml\" media-type=\"application/xhtml+xml\"/>\n")
        val mitBild = coverArt != CoverArt.KEINS
        if (mitBild && coverArt != CoverArt.ERSTES_BILD) {
            manifest.append("<item id=\"zier\" href=\"bilder/zier.png\" media-type=\"image/png\"/>\n")
        }
        if (mitBild) {
            val eigenschaft = if (coverArt == CoverArt.EPUB3) " properties=\"cover-image\"" else ""
            manifest.append("<item id=\"umschlag\" href=\"bilder/umschlag%20vorne.png\" media-type=\"image/png\"$eigenschaft/>\n")
        }
        if (coverArt == CoverArt.GUIDE) {
            manifest.append("<item id=\"umschlagseite\" href=\"text/umschlag.xhtml\" media-type=\"application/xhtml+xml\"/>\n")
        }
        val guide = if (coverArt == CoverArt.GUIDE) {
            "<guide><reference type=\"cover\" title=\"Umschlag\" href=\"text/umschlag.xhtml\"/></guide>"
        } else {
            ""
        }

        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
$meta</metadata>
<manifest>
$manifest</manifest>
<spine><itemref idref="kap1"/></spine>
$guide
</package>
"""
        val container = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/inhalt.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
"""
        val kapitel = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Eins</title></head>
<body><p>Am Ufer stand ein Turm, und nachts brannte dort ein Licht.</p></body></html>
"""
        val umschlagSeite = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Umschlag</title></head>
<body><div><img src="../bilder/umschlag%20vorne.png" alt="Umschlag"/></div></body></html>
"""
        val eintraege = buildList {
            add("META-INF/container.xml" to container.toByteArray())
            add("OEBPS/inhalt.opf" to opf.toByteArray())
            add("OEBPS/text/kapitel1.xhtml" to kapitel.toByteArray())
            if (mitBild) add("OEBPS/bilder/umschlag vorne.png" to coverBytes)
            if (mitBild && coverArt != CoverArt.ERSTES_BILD) add("OEBPS/bilder/zier.png" to zierBytes)
            if (coverArt == CoverArt.GUIDE) add("OEBPS/text/umschlag.xhtml" to umschlagSeite.toByteArray())
        }
        return zip(ziel, eintraege)
    }

    /** Schreibt ein EPUB-artiges ZIP: `mimetype` zuerst und unkomprimiert, dann [eintraege]. */
    fun zip(ziel: Path, eintraege: List<Pair<String, ByteArray>>): Path {
        Files.createDirectories(ziel.toAbsolutePath().parent)
        ZipOutputStream(Files.newOutputStream(ziel)).use { zip ->
            val mime = "application/epub+zip".toByteArray()
            val eintrag = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                crc = CRC32().also { it.update(mime) }.value
            }
            zip.putNextEntry(eintrag)
            zip.write(mime)
            zip.closeEntry()
            for ((name, daten) in eintraege) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(daten)
                zip.closeEntry()
            }
        }
        return ziel
    }

    /**
     * Schreibt ein PDF mit [seiten] A5-Seiten nach [ziel]; jede trägt «Seite n» in Helvetica.
     * [titel] und [autor] landen im `/Info`-Wörterbuch, [xmpTitel] (falls gesetzt) als `dc:title`
     * im XMP-Paket des Katalogs.
     */
    fun pdf(
        ziel: Path,
        titel: String? = "Ein Bericht",
        autor: String? = "Bea Muster",
        xmpTitel: String? = null,
        seiten: Int = 2,
    ): Path {
        Files.createDirectories(ziel.toAbsolutePath().parent)
        PDDocument().use { doc ->
            val schrift = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            repeat(seiten) { n ->
                val seite = PDPage(PDRectangle.A5)
                doc.addPage(seite)
                PDPageContentStream(doc, seite).use { inhalt ->
                    inhalt.beginText()
                    inhalt.setFont(schrift, 18f)
                    inhalt.newLineAtOffset(50f, 500f)
                    inhalt.showText("Seite ${n + 1}")
                    inhalt.endText()
                }
            }
            doc.documentInformation.title = titel
            doc.documentInformation.author = autor
            if (xmpTitel != null) {
                val xmp = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:title><rdf:Alt><rdf:li xml:lang="x-default">${esc(xmpTitel)}</rdf:li></rdf:Alt></dc:title>
</rdf:Description>
</rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
                val metadaten = PDMetadata(doc)
                metadaten.importXMPMetadata(xmp.toByteArray())
                doc.documentCatalog.metadata = metadaten
            }
            doc.save(ziel.toFile())
        }
        return ziel
    }

    /** Die Bytes der Comicseite mit Index [i] (0-basiert); jede Seite hat eine eigene Breite. */
    fun comicSeite(i: Int): ByteArray = pngBytes(10 + i, 15, 0x228844 + i * 0x10)

    /**
     * Schreibt ein Comic-ZIP nach [ziel] (für CBR dieselbe Funktion mit Endung `.cbr`).
     * Ohne [namen] heissen die Seiten `seite01.png` … ; sonst trägt `namen[i]` die Bytes
     * [comicSeite]`(i)`. [comicInfo] (falls gesetzt) liegt als `ComicInfo.xml` in der Wurzel.
     */
    fun cbz(ziel: Path, seiten: Int = 3, comicInfo: String? = null, namen: List<String>? = null): Path {
        Files.createDirectories(ziel.toAbsolutePath().parent)
        val dateien = namen ?: (1..seiten).map { "seite%02d.png".format(it) }
        ZipOutputStream(Files.newOutputStream(ziel)).use { zip ->
            dateien.forEachIndexed { i, name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(comicSeite(i))
                zip.closeEntry()
            }
            if (comicInfo != null) {
                zip.putNextEntry(ZipEntry("ComicInfo.xml"))
                zip.write(comicInfo.toByteArray())
                zip.closeEntry()
            }
        }
        return ziel
    }

    /** Das Cover, das [audio] mit `mitBild` als `attached_pic` einbettet. */
    val audioBildBytes: ByteArray by lazy { pngBytes(24, 24, 0x884422) }

    /**
     * Schreibt eine stille Audiodatei (8 kHz mono) nach [ziel], Format nach Endung (`.mp3`, `.m4b`, …).
     * [tags] landen als `-metadata k=v` (bei MP4 ohne Bild auch eigene Schlüssel wie `narrator`), [kapitel] als
     * `FFMETADATA1`-Kapitel (Start in Sekunden, Titel; Ende = nächster Start bzw. [sekunden]).
     * Mit [mitBild] kommt [audioBildBytes] als `attached_pic` dazu. Läuft `ffmpeg` (aus `FFMPEG`).
     */
    fun audio(
        ziel: Path,
        sekunden: Double = 2.0,
        tags: Map<String, String> = emptyMap(),
        kapitel: List<Pair<Double, String>> = emptyList(),
        mitBild: Boolean = false,
    ): Path {
        val ordner = ziel.toAbsolutePath().parent
        Files.createDirectories(ordner)
        val hilfe = Files.createTempDirectory("liber-audio")
        try {
            val befehl = mutableListOf(Werkzeuge.ffmpeg, "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", "anullsrc=r=8000:cl=mono")
            var eingaenge = 1
            var kapitelEingang = -1
            if (kapitel.isNotEmpty()) {
                val text = StringBuilder(";FFMETADATA1\n")
                kapitel.forEachIndexed { i, (start, titel) ->
                    val ende = kapitel.getOrNull(i + 1)?.first ?: sekunden
                    text.append("[CHAPTER]\nTIMEBASE=1/1000\n")
                    text.append("START=${(start * 1000).toLong()}\nEND=${(ende * 1000).toLong()}\n")
                    text.append("title=${titel.replace(Regex("([=;#\\\\\n])"), "\\\\$1")}\n")
                }
                val datei = hilfe.resolve("kapitel.txt")
                Files.writeString(datei, text)
                befehl += listOf("-i", datei.toString())
                kapitelEingang = eingaenge++
            }
            var bildEingang = -1
            if (mitBild) {
                val datei = hilfe.resolve("bild.png")
                Files.write(datei, audioBildBytes)
                befehl += listOf("-i", datei.toString())
                bildEingang = eingaenge++
            }
            befehl += listOf("-map", "0:a")
            if (bildEingang >= 0) befehl += listOf("-map", "$bildEingang:v", "-c:v", "copy", "-disposition:v:0", "attached_pic")
            befehl += if (kapitelEingang >= 0) {
                listOf("-map_metadata", "$kapitelEingang", "-map_chapters", "$kapitelEingang")
            } else {
                listOf("-map_metadata", "-1")
            }
            befehl += listOf("-t", sekunden.toString())
            val endung = ziel.fileName.toString().substringAfterLast('.').lowercase()
            // Eigene MP4-Schlüssel (narrator, series) nur mit `use_metadata_tags`; dann schreibt der Muxer aber
            // kein `covr`-Bild mehr, darum bei MP4 mit Bild nur die iTunes-Standardtags.
            if (endung in setOf("m4a", "m4b", "mp4") && !mitBild) befehl += listOf("-movflags", "use_metadata_tags")
            for ((k, v) in tags) befehl += listOf("-metadata", "$k=$v")
            befehl += listOf("--", ziel.toAbsolutePath().toString())
            val prozess = ProcessBuilder(befehl).redirectErrorStream(true).start()
            val ausgabe = prozess.inputStream.readAllBytes().toString(Charsets.UTF_8)
            check(prozess.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) { "ffmpeg hängt" }
            check(prozess.exitValue() == 0) { "ffmpeg endete mit ${prozess.exitValue()}: $ausgabe" }
        } finally {
            hilfe.toFile().deleteRecursively()
        }
        return ziel
    }

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
