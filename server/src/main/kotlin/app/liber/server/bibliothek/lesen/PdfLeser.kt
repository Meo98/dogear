package app.liber.server.bibliothek.lesen

import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

/**
 * Liest Titel, Autoren und ein Cover (Seite 1) aus einem PDF.
 *
 * PDFs aus der Bibliothek gelten als nicht vertrauenswürdig, darum:
 * - Puffer nur in Temp-Dateien, nicht im Heap (`createTempFileOnlyStreamCache`).
 * - Die ganze Arbeit läuft auf einem begrenzten [PdfArbeiter] mit [zeitlimitMs]; bei Ablauf wird
 *   das Dokument geschlossen und [UngueltigeDatei] geworfen.
 * - Es wird nur gelesen und Seite 1 gerastert. JavaScript, Aktionen und Formulare führt PDFBox
 *   dabei nicht aus.
 * - Das Raster ist auf [MAX_KANTE_PX] je Kante begrenzt, auch bei riesigen Seitenformaten.
 */
class PdfLeser(
    private val zeitlimitMs: Long = 30_000,
    private val arbeiter: PdfArbeiter = PdfArbeiter.GEMEINSAM,
    /** Ordner für die Temp-Puffer von PDFBox; null = `java.io.tmpdir`. */
    private val tempOrdner: Path? = null,
) {

    fun lesen(pfad: Path): Gelesen {
        val lauf = Lauf(arbeiter)
        return arbeiter.ausfuehren(zeitlimitMs, beiAblauf = lauf::abbrechen) { lesenImThread(pfad, lauf) }
    }

    private fun lesenImThread(pfad: Path, lauf: Lauf): Gelesen {
        val puffer = if (tempOrdner == null) {
            IOUtils.createTempFileOnlyStreamCache()
        } else {
            MemoryUsageSetting.setupTempFileOnly().setTempDir(tempOrdner.toFile()).streamCache
        }
        val doc = Loader.loadPDF(pfad.toFile(), puffer)
        // Das Dokument gehört ab hier dem Lauf; er schliesst es genau einmal, egal wer zuerst kommt.
        val abgebrochen = lauf.uebernehmen(doc)
        try {
            // Lief das Zeitlimit schon während des Ladens ab, sofort aufhören.
            if (abgebrochen) throw UngueltigeDatei("PDF abgebrochen: ${pfad.fileName}")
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
        } finally {
            lauf.schliessen()
        }
    }

    /**
     * Ein Leseauftrag: hält das geladene Dokument, damit der Aufrufer es bei Zeitablauf schliessen
     * kann, und merkt sich den Abbruch für den Fall, dass das Laden erst danach fertig wird.
     */
    private class Lauf(private val arbeiter: PdfArbeiter) {
        private var doc: PDDocument? = null
        private var abgebrochen = false
        private var geschlossen = false

        /** Übernimmt [d]; gibt zurück, ob der Auftrag schon abgebrochen wurde. */
        @Synchronized
        fun uebernehmen(d: PDDocument): Boolean {
            doc = d
            arbeiter.dokumentGeoeffnet()
            return abgebrochen
        }

        @Synchronized
        fun abbrechen() {
            abgebrochen = true
            // Schliessen lässt eine noch laufende Rasterung am geschlossenen Dokument scheitern.
            schliessen()
        }

        @Synchronized
        fun schliessen() {
            val d = doc ?: return
            if (geschlossen) return
            geschlossen = true
            runCatching { d.close() }
            arbeiter.dokumentGeschlossen()
        }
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

/**
 * Begrenzter Pool für PDF-Arbeit (Entscheid E7). Ein Platz wird erst frei, wenn der Auftrag
 * wirklich endet, nicht schon beim Zeitablauf: PDFBox reagiert nicht auf Interrupts, ein
 * abgelaufener Thread läuft also noch weiter und zählt mit. Sind alle Plätze belegt, scheitert
 * ein neuer Aufruf sofort, statt weitere Threads zu starten.
 */
class PdfArbeiter(private val threads: Int = 2) {
    private val plaetze = Semaphore(threads)
    private val dienst: ExecutorService = Executors.newFixedThreadPool(threads) { r ->
        Thread(r, "liber-pdf-leser").apply { isDaemon = true }
    }
    private val offen = AtomicInteger()

    /** Aufträge, die gerade laufen (auch solche, deren Zeitlimit schon abgelaufen ist). */
    val belegt: Int get() = threads - plaetze.availablePermits()

    /** Geladene, noch nicht geschlossene PDF-Dokumente (für Tests und Diagnose). */
    val offeneDokumente: Int get() = offen.get()

    internal fun dokumentGeoeffnet() { offen.incrementAndGet() }
    internal fun dokumentGeschlossen() { offen.decrementAndGet() }

    /**
     * Führt [arbeit] auf dem Pool aus und wartet höchstens [zeitlimitMs]. Bei Ablauf wird
     * [beiAblauf] gerufen und [UngueltigeDatei] (vorübergehend) geworfen; jeder andere Fehler wird zu
     * [UngueltigeDatei]. Sind alle Plätze belegt oder ist der Pool beendet: sofort [LeserAusgelastet]
     * («später erneut», E10).
     */
    fun <T> ausfuehren(zeitlimitMs: Long, beiAblauf: () -> Unit = {}, arbeit: () -> T): T {
        if (!plaetze.tryAcquire()) {
            throw LeserAusgelastet("PDF-Leser ausgelastet, später erneut versuchen")
        }
        val ergebnis = CompletableFuture<T>()
        try {
            // Ein nicht abbrechbarer Runnable: sein finally läuft immer, der Platz geht nie verloren.
            dienst.execute {
                try {
                    ergebnis.complete(arbeit())
                } catch (t: Throwable) {
                    ergebnis.completeExceptionally(t)
                } finally {
                    plaetze.release()
                }
            }
        } catch (e: RejectedExecutionException) {
            plaetze.release()
            throw LeserAusgelastet("PDF-Leser beendet, später erneut versuchen", e)
        }
        return try {
            ergebnis.get(zeitlimitMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            runCatching(beiAblauf)
            throw UngueltigeDatei("PDF-Zeitlimit von $zeitlimitMs ms überschritten", e, voruebergehend = true)
        } catch (e: ExecutionException) {
            val ursache = e.cause ?: e
            if (ursache is UngueltigeDatei) throw ursache
            throw UngueltigeDatei("PDF nicht lesbar: ${ursache.message}", ursache)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching(beiAblauf)
            throw UngueltigeDatei("PDF-Lesen unterbrochen", e, voruebergehend = true)
        }
    }

    /** Beendet die Threads (für Tests); laufende Aufträge werden nicht abgewartet. */
    fun beenden() {
        dienst.shutdownNow()
    }

    companion object {
        /** Der gemeinsame Pool aller [PdfLeser] ohne eigenen Arbeiter. */
        val GEMEINSAM = PdfArbeiter(threads = 2)
    }
}
