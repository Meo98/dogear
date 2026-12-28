package app.liber.server.lesen

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Href des Kapitels, wörtlich so, wie `readium serve` es in der readingOrder des Manifests schreibt.
 * Task 6 (Pub-Proxy) und Task 17 vergleichen dagegen.
 */
const val KAPITEL_HREF = "OEBPS/Kapitel%201%20%E2%80%93%20%C3%84%23.xhtml"

/** Ein Satz aus dem Kapitel, eigener Text. */
const val KAPITEL_SATZ = "Die Laterne am Hafen brannte noch, als Lina das Boot losband."

/** Name der Kapiteldatei im ZIP (mit Leerzeichen, Gedankenstrich, Umlaut und `#`). */
const val KAPITEL_DATEI = "OEBPS/Kapitel 1 – Ä#.xhtml"

/**
 * Baut ein kleines EPUB 3 als ZIP: `mimetype` unkomprimiert zuerst, Container, OPF, Navigation, ein
 * Kapitel, ein Stylesheet und ein Skript (`boese.js`). Das Kapitel bindet das Skript extern ein und
 * enthält zusätzlich ein Inline-`<script>` und ein `onload=`, damit die Skriptsperre im Pub-Proxy
 * alle drei Wege prüfen kann.
 */
object TestEpub {

    fun schreiben(ziel: Path): Path {
        Files.createDirectories(ziel.toAbsolutePath().parent)
        ZipOutputStream(Files.newOutputStream(ziel)).use { zip ->
            val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetype.size.toLong()
                    compressedSize = mimetype.size.toLong()
                    crc = CRC32().also { it.update(mimetype) }.value
                },
            )
            zip.write(mimetype)
            zip.closeEntry()
            for ((name, inhalt) in dateien()) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(inhalt.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return ziel
    }

    private fun dateien(): List<Pair<String, String>> = listOf(
        "META-INF/container.xml" to """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent(),
        "OEBPS/content.opf" to """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id" xml:lang="de">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="id">liber-test-laterne-am-hafen</dc:identifier>
                <dc:title>Die Laterne am Hafen</dc:title>
                <dc:creator>Liber-Test</dc:creator>
                <dc:language>de</dc:language>
                <meta property="dcterms:modified">2026-12-28T00:00:00Z</meta>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="k1" href="Kapitel%201%20%E2%80%93%20%C3%84%23.xhtml" media-type="application/xhtml+xml" properties="scripted"/>
                <item id="stil" href="stil.css" media-type="text/css"/>
                <item id="boese" href="boese.js" media-type="application/javascript"/>
              </manifest>
              <spine>
                <itemref idref="k1"/>
              </spine>
            </package>
        """.trimIndent(),
        "OEBPS/nav.xhtml" to """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="de">
              <head><title>Inhalt</title></head>
              <body>
                <nav epub:type="toc"><ol><li><a href="Kapitel%201%20%E2%80%93%20%C3%84%23.xhtml">Erstes Kapitel</a></li></ol></nav>
              </body>
            </html>
        """.trimIndent(),
        KAPITEL_DATEI to """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="de">
              <head>
                <title>Erstes Kapitel</title>
                <link rel="stylesheet" type="text/css" href="stil.css"/>
                <script type="text/javascript" src="boese.js"></script>
                <script type="text/javascript">document.title = "inline-boese";</script>
              </head>
              <body onload="document.title = 'onload-boese'">
                <h1>Erstes Kapitel</h1>
                <p>$KAPITEL_SATZ</p>
                <p>Über dem Wasser lag Nebel, und die Möwen schwiegen.</p>
              </body>
            </html>
        """.trimIndent(),
        "OEBPS/stil.css" to "body { font-family: serif; }\nh1 { font-size: 1.4em; }\n",
        "OEBPS/boese.js" to "document.title = \"extern-boese\";\n",
    )
}
