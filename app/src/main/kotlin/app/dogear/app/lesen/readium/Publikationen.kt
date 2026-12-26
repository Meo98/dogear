package app.dogear.app.lesen.readium

import android.content.Context
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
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
import java.net.HttpURLConnection
import java.net.URL

/** Nur harmlose Zeichen in Dateinamen, damit eine Buch-ID nie aus dem Cache-Ordner herausführt. */
private val SICHERER_NAME = Regex("^[A-Za-z0-9_-]+$")

/**
 * Lädt EPUB und PDF einmal in den Cache (`cacheDir/buecher/<id>.<endung>`) und öffnet sie mit Readium.
 * Liegt die Datei schon dort, wird nicht neu geladen.
 */
class Publikationen(context: Context, private val api: ServerApi) {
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
        val datei = File(ordner, "$buchId.${endung.lowercase()}")
        if (!datei.exists()) herunterladen(buchId, datei)
        val asset = assetRetriever.retrieve(datei).getOrNull()
        val publikation = asset?.let { opener.open(it, allowUserInteraction = false).getOrNull() }
        if (publikation == null) {
            asset?.close()
            // Vermutlich beschädigt: beim nächsten Versuch frisch laden.
            datei.delete()
            throw ApiFehler.Server("Buch lässt sich nicht öffnen")
        }
        return publikation
    }

    /** In eine Temp-Datei laden und erst am Schluss umbenennen, damit kein halbes Buch liegen bleibt. */
    private suspend fun herunterladen(buchId: String, ziel: File) {
        val url = api.dateiUrl(buchId)
        val kopf = api.authHeader()
        withContext(Dispatchers.IO) {
            ordner.mkdirs()
            val temp = File(ordner, "${ziel.name}.teil")
            try {
                val verbindung = URL(url).openConnection() as HttpURLConnection
                try {
                    verbindung.setRequestProperty(kopf.first, kopf.second)
                    verbindung.connectTimeout = 15_000
                    verbindung.readTimeout = 30_000
                    when (val status = verbindung.responseCode) {
                        200 -> Unit
                        401 -> throw ApiFehler.AnmeldungAbgelaufen
                        else -> throw ApiFehler.Server("Fehler $status beim Laden des Buchs")
                    }
                    verbindung.inputStream.use { ein -> temp.outputStream().use { aus -> ein.copyTo(aus) } }
                } finally {
                    verbindung.disconnect()
                }
                if (!temp.renameTo(ziel)) throw ApiFehler.Server("Buch konnte nicht gespeichert werden")
            } catch (e: IOException) {
                throw ApiFehler.NichtErreichbar
            } finally {
                temp.delete()
            }
        }
    }
}
