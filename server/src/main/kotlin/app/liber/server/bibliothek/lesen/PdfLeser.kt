package app.liber.server.bibliothek.lesen

import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO

/**
 * Liest Titel, Autoren und ein Cover (Seite 1) aus einem PDF.
 *
 * PDFs aus der Bibliothek gelten als nicht vertrauenswürdig, darum:
 * - Puffer nur in Temp-Dateien, nicht im Heap (`createTempFileOnlyStreamCache`).
 * - Die ganze Arbeit läuft in einem eigenen Thread mit [zeitlimitMs]; bei Ablauf wird das
 *   Dokument geschlossen und [UngueltigeDatei] geworfen.
 * - Es wird nur gelesen und Seite 1 gerastert. JavaScript, Aktionen und Formulare führt PDFBox
 *   dabei nicht aus.
 * - Das Raster ist auf [MAX_KANTE_PX] je Kante begrenzt, auch bei riesigen Seitenformaten.
 */
class PdfLeser(private val zeitlimitMs: Long = 30_000) {

    fun lesen(pfad: Path): Gelesen {
        val offen = AtomicReference<PDDocument?>()
        val ausfuehrer = Executors.newSingleThreadExecutor { r ->
            Thread(r, "liber-pdf-leser").apply { isDaemon = true }
        }
        try {
            val auftrag = ausfuehrer.submit<Gelesen> { lesenImThread(pfad, offen) }
            return try {
                auftrag.get(zeitlimitMs, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                auftrag.cancel(true)
                throw UngueltigeDatei("PDF-Zeitlimit von $zeitlimitMs ms überschritten: ${pfad.fileName}", e)
            } catch (e: ExecutionException) {
                val ursache = e.cause ?: e
                if (ursache is UngueltigeDatei) throw ursache
                throw UngueltigeDatei("PDF nicht lesbar: ${pfad.fileName}", ursache)
            }
        } finally {
            ausfuehrer.shutdownNow()
            // Schliessen bricht auch eine noch laufende Rasterung ab (sie scheitert dann am
            // geschlossenen Dokument); Fehler beim Schliessen sind hier egal.
            offen.getAndSet(null)?.let { runCatching { it.close() } }
        }
    }

    private fun lesenImThread(pfad: Path, offen: AtomicReference<PDDocument?>): Gelesen {
        val doc = Loader.loadPDF(pfad.toFile(), IOUtils.createTempFileOnlyStreamCache())
        offen.set(doc)
        // Wurde der Auftrag schon abgebrochen, gar nicht erst weitermachen.
        if (Thread.currentThread().isInterrupted) throw UngueltigeDatei("PDF abgebrochen")
        val seitenzahl = doc.numberOfPages
        if (seitenzahl < 1) throw UngueltigeDatei("PDF ohne Seiten: ${pfad.fileName}")

        val xmp = runCatching { xmpLesen(doc) }.getOrNull()
        val info = doc.documentInformation
        val dateiname = pfad.fileName.toString()
        // XMP vor /Info; ein Titel, der nur der Dateiname ist, zählt nicht.
        val titel = listOf(xmp?.titel, info.title.bereinigt()).firstOrNull { it != null && !istDateiname(it, dateiname) }
        val autoren = xmp?.autoren?.takeIf { it.isNotEmpty() } ?: autorenAusInfo(info.author)
        val cover = seiteEinsAlsJpeg(doc)
        return Gelesen(Metadaten(titel = titel, autoren = autoren), cover)
    }

    private class Xmp(val titel: String?, val autoren: List<String>)

    /** `dc:title` (bevorzugt `x-default`) und `dc:creator` aus dem XMP-Paket des Katalogs. */
    private fun xmpLesen(doc: PDDocument): Xmp? {
        val metadaten = doc.documentCatalog.metadata ?: return null
        val roh = metadaten.createInputStream().use { it.readNBytes(MAX_XMP_BYTES + 1) }
        if (roh.size > MAX_XMP_BYTES) return null
        val xml = Jsoup.parse(String(roh, Charsets.UTF_8), "", Parser.xmlParser())
        fun eintraege(feld: String): List<Element> {
            val e = xml.allElements.firstOrNull { it.tagName().equals(feld, ignoreCase = true) } ?: return emptyList()
            val li = e.allElements.filter { it.tagName().equals("rdf:li", ignoreCase = true) }
            return li.ifEmpty { listOf(e) }
        }
        val titelLi = eintraege("dc:title")
        val titel = (titelLi.firstOrNull { it.attr("xml:lang").equals("x-default", true) } ?: titelLi.firstOrNull())
            ?.text().bereinigt()
        val autoren = eintraege("dc:creator").mapNotNull { it.text().bereinigt() }.distinct()
        return Xmp(titel, autoren)
    }

    /** `/Info Author` ist ein einzelner Text; mehrere Namen trennt man dort üblich mit «;». */
    private fun autorenAusInfo(roh: String?): List<String> =
        roh?.split(';')?.mapNotNull { it.bereinigt() }?.distinct() ?: emptyList()

    private fun istDateiname(titel: String, dateiname: String): Boolean =
        titel.equals(dateiname, ignoreCase = true) ||
            titel.equals(dateiname.substringBeforeLast('.'), ignoreCase = true)

    /** Seite 1 mit [COVER_DPI], die längere Kante höchstens [MAX_KANTE_PX], als JPEG. */
    private fun seiteEinsAlsJpeg(doc: PDDocument): ByteArray {
        val box = doc.getPage(0).cropBox
        // 1 pt = 1/72 Zoll; die Skala rechnet Punkte in Pixel um.
        val maxPunkte = maxOf(box.width, box.height)
        val skala = if (maxPunkte <= 0f) COVER_DPI / 72f else minOf(COVER_DPI / 72f, MAX_KANTE_PX / maxPunkte)
        val renderer = PDFRenderer(doc).apply { isSubsamplingAllowed = true }
        val bild = renderer.renderImage(0, skala, ImageType.RGB)
        val aus = ByteArrayOutputStream()
        if (!ImageIO.write(bild, "jpg", aus)) throw UngueltigeDatei("Kein JPEG-Schreiber verfügbar")
        return aus.toByteArray()
    }

    private fun String?.bereinigt(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        const val COVER_DPI = 100f
        const val MAX_KANTE_PX = 2000f
        const val MAX_XMP_BYTES = 1024 * 1024
    }
}
