package app.dogear.app.lesen.comic

import android.content.Context
import app.dogear.app.daten.ServerApi
import app.dogear.app.offline.DownloadAblage
import app.dogear.shared.ComicInhalt
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest

/**
 * Inhalt und Seiten eines Comics: ein fertiger Download zuerst (ohne Netz), sonst der Server.
 * Der Anmelde-Header geht nur mit Anfragen an den eigenen Server, nie mit lokalen Dateien.
 */
class ComicQuelle(private val api: ServerApi, private val downloads: DownloadAblage) {
    suspend fun inhalt(buchId: String): ComicInhalt = downloads.comicInhalt(buchId) ?: api.comicInhalt(buchId)

    /** Bildanfrage für Seite [index]: lokale Datei, sonst die Server-Adresse mit Anmelde-Header. */
    suspend fun seite(buchId: String, index: Int, kontext: Context): ImageRequest {
        val lokal = downloads.seite(buchId, index)
        if (lokal != null) return ImageRequest.Builder(kontext).data(lokal).build()
        val kopf = api.authHeader()
        return ImageRequest.Builder(kontext)
            .data(api.seitenUrl(buchId, index, "gross"))
            .httpHeaders(NetworkHeaders.Builder().add(kopf.first, kopf.second).build())
            .build()
    }
}
