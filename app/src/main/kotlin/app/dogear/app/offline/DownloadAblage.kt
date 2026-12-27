package app.dogear.app.offline

import android.content.Context
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadDao
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.ComicInhalt
import app.dogear.shared.DogearJson
import app.dogear.shared.HoerbuchInhalt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.util.Locale

/** Nur harmlose Zeichen in Datei- und Ordnernamen, damit eine Buch-ID nie aus ihrem Ordner herausführt. */
val SICHERER_NAME = Regex("^[A-Za-z0-9_-]+$")

// Layout unter filesDir/downloads/<buchId>/
internal const val DETAIL = "detail.json"
internal const val COVER = "cover.jpg"
internal const val EPUB = "buch.epub"
internal const val PDF = "buch.pdf"
internal const val INHALT = "inhalt.json"
internal const val SEITEN = "seiten"
internal const val SPUREN = "spuren"
internal const val TEIL = ".teil"

/** Geladener Anfang einer abgebrochenen grossen Datei; der nächste Lauf setzt dort fort. */
internal const val REST = ".rest"

internal fun seitenName(index: Int) = "$index.jpg"
internal fun spurName(index: Int) = "$index.audio"

/** Eindeutiger Name der Arbeit eines Downloads. */
internal fun downloadArbeit(buchId: String) = "download-$buchId"

private const val MB = 1_000_000L

/** Grösse für die Anzeige (1 MB = 1 000 000 B): «< 1 MB», «123 MB», «1.2 GB». */
fun groesseText(bytes: Long): String = when {
    bytes < MB -> "< 1 MB"
    bytes < 1000 * MB -> "${bytes / MB} MB"
    else -> String.format(Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0)
}

/**
 * Heruntergeladene Bücher unter `filesDir/downloads/<buchId>/`: `detail.json`, `cover.jpg`,
 * `buch.epub` | `buch.pdf`, `inhalt.json` + `seiten/<index>.jpg` (Comic) oder
 * `inhalt.json` + `spuren/<index>.audio` (Hörbuch). Lokal gilt ein Buch erst bei [DownloadZustand.FERTIG].
 */
class DownloadAblage(context: Context, private val dao: DownloadDao) {
    private val kontext = context.applicationContext

    /** Wurzel aller Downloads. */
    val ordner = File(kontext.filesDir, "downloads")

    fun alle(): Flow<List<Download>> = dao.alle()

    fun beobachten(buchId: String): Flow<Download?> = dao.beobachten(buchId)

    /** Zeile «wartet» anlegen und den [DownloadWorker] einplanen (ein laufender wird ersetzt). */
    suspend fun starten(detail: BuchDetail) {
        val id = detail.kurz.id
        pruefen(id)
        val alt = dao.holen(id)
        dao.speichern(
            Download(
                buchId = id,
                titel = detail.kurz.titel,
                format = detail.kurz.format,
                detail = DogearJson.encodeToString(BuchDetail.serializer(), detail),
                zustand = DownloadZustand.WARTET,
                anteil = alt?.anteil ?: 0f,
                groesse = 0,
                fehler = null,
                erstellt = alt?.erstellt ?: System.currentTimeMillis(),
            ),
        )
        val anfrage = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(DownloadWorker.BUCH_ID to id))
            .build()
        WorkManager.getInstance(kontext).enqueueUniqueWork(downloadArbeit(id), ExistingWorkPolicy.REPLACE, anfrage)
    }

    /** Arbeit abbrechen, Ordner und Zeile löschen. Der lokale Lesestand bleibt. */
    suspend fun loeschen(buchId: String) {
        pruefen(buchId)
        WorkManager.getInstance(kontext).cancelUniqueWork(downloadArbeit(buchId))
        dao.loeschen(buchId)
        withContext(Dispatchers.IO) { File(ordner, buchId).deleteRecursively() }
    }

    /**
     * Beim App-Start: Ordner ohne Zeile entfernen (z. B. Löschen durch Absturz unterbrochen).
     * [starten] legt die Zeile vor der Arbeit an, ein laufender Download hat also immer eine.
     */
    suspend fun verwaisteWegraeumen() {
        val namen = withContext(Dispatchers.IO) { ordner.listFiles()?.map { it.name } } ?: return
        for (name in namen) {
            if (dao.holen(name) == null) withContext(Dispatchers.IO) { File(ordner, name).deleteRecursively() }
        }
    }

    /** Summe der Grössen aller Downloads in Bytes. */
    fun belegt(): Flow<Long> = dao.alle().map { liste -> liste.sumOf { it.groesse } }

    /** Freier Platz im App-Speicher in Bytes. */
    fun frei(): Long = StatFs(kontext.filesDir.path).availableBytes

    suspend fun buchDatei(id: String): File? {
        val d = fertig(id) ?: return null
        val name = when (d.format) {
            BuchFormat.EPUB -> EPUB
            BuchFormat.PDF -> PDF
            else -> return null
        }
        return vorhanden(File(ordner(id), name))
    }

    suspend fun comicInhalt(id: String): ComicInhalt? =
        if (fertig(id) == null) null else jsonLesen(File(ordner(id), INHALT), ComicInhalt.serializer())

    suspend fun seite(id: String, index: Int): File? =
        if (fertig(id) == null) null else vorhanden(File(ordner(id), "$SEITEN/${seitenName(index)}"))

    suspend fun hoerbuch(id: String): HoerbuchInhalt? =
        if (fertig(id) == null) null else jsonLesen(File(ordner(id), INHALT), HoerbuchInhalt.serializer())

    suspend fun spur(id: String, index: Int): File? =
        if (fertig(id) == null) null else vorhanden(File(ordner(id), "$SPUREN/${spurName(index)}"))

    suspend fun detail(id: String): BuchDetail? {
        val d = fertig(id) ?: return null
        return try {
            DogearJson.decodeFromString(BuchDetail.serializer(), d.detail)
        } catch (e: SerializationException) {
            null
        }
    }

    /** Cover schon während des Ladens. */
    suspend fun cover(id: String): File? {
        if (!SICHERER_NAME.matches(id)) return null
        val d = dao.holen(id) ?: return null
        if (d.zustand != DownloadZustand.LAEDT && d.zustand != DownloadZustand.FERTIG) return null
        return vorhanden(File(ordner(id), COVER))
    }

    private suspend fun fertig(id: String): Download? {
        if (!SICHERER_NAME.matches(id)) return null
        return dao.holen(id)?.takeIf { it.zustand == DownloadZustand.FERTIG }
    }

    private fun ordner(id: String) = File(ordner, id)

    private suspend fun vorhanden(f: File): File? = withContext(Dispatchers.IO) { f.takeIf { it.isFile } }

    private suspend fun <T> jsonLesen(f: File, serializer: KSerializer<T>): T? = withContext(Dispatchers.IO) {
        try {
            DogearJson.decodeFromString(serializer, f.readText())
        } catch (e: IOException) {
            null
        } catch (e: SerializationException) {
            null
        }
    }

    private fun pruefen(id: String) {
        if (!SICHERER_NAME.matches(id)) throw ApiFehler.Server("Ungültige Buchkennung")
    }
}
