package app.dogear.app.lesen.readium

import android.content.Context
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.offline.DownloadAblage
import app.dogear.app.offline.SICHERER_NAME
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.adapter.pdfium.document.PdfiumDocumentFactory
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File
import java.io.IOException

/**
 * Öffnet EPUB und PDF mit Readium. Ein fertiger Download wird ohne Netz geöffnet; sonst wird das Buch
 * einmal in den Cache geladen (`cacheDir/buecher/<id>.<endung>`). Liegt es schon dort, wird nicht neu geladen.
 */
class Publikationen(context: Context, private val api: ServerApi, private val downloads: DownloadAblage) {
    private val kontext = context.applicationContext
    private val ordner = File(kontext.cacheDir, "buecher")
    private val httpClient = DefaultHttpClient()
    private val assetRetriever = AssetRetriever(kontext.contentResolver, httpClient)
    private val opener = PublicationOpener(
        DefaultPublicationParser(kontext, httpClient, assetRetriever, PdfiumDocumentFactory(kontext)),
    )

    suspend fun oeffnen(buchId: String, endung: String): Publication {
        if (!SICHERER_NAME.matches(buchId) || !SICHERER_NAME.matches(endung)) {
            throw ApiFehler.Server("Ungültige Buchkennung")
        }
        val lokal = downloads.buchDatei(buchId)
        if (lokal != null) {
            // Heruntergeladen: nie löschen, der Nutzer entscheidet über Löschen und neu Laden.
            return publikation(lokal) ?: throw ApiFehler.Server("Download beschädigt – bitte löschen und neu laden")
        }
        val datei = File(ordner, "$buchId.${endung.lowercase()}")
        if (!datei.exists()) herunterladen(buchId, datei)
        return publikation(datei) ?: run {
            // Vermutlich beschädigt: beim nächsten Versuch frisch laden.
            datei.delete()
            throw ApiFehler.Server("Buch lässt sich nicht öffnen")
        }
    }

    /** Datei mit Readium öffnen; null, wenn das nicht geht. */
    private suspend fun publikation(datei: File): Publication? {
        val asset = assetRetriever.retrieve(datei).getOrNull() ?: return null
        val publikation = opener.open(asset, allowUserInteraction = false).getOrNull()
        if (publikation == null) asset.close()
        return publikation
    }

    /** In eine Temp-Datei laden und erst am Schluss umbenennen, damit kein halbes Buch liegen bleibt. */
    private suspend fun herunterladen(buchId: String, ziel: File) {
        withContext(Dispatchers.IO) {
            ordner.mkdirs()
            val temp = File(ordner, "${ziel.name}.teil")
            try {
                // Über ServerApi: 401 meldet ab wie überall sonst.
                temp.outputStream().use { aus -> api.dateiLaden(buchId, 0) { aus } }
                if (!temp.renameTo(ziel)) throw ApiFehler.Server("Buch konnte nicht gespeichert werden")
            } catch (e: IOException) {
                throw ApiFehler.NichtErreichbar
            } finally {
                temp.delete()
            }
        }
    }
}
