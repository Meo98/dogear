package app.dogear.app.offline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.dogear.app.App
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.shared.BuchDetail
import app.dogear.shared.DogearJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** Versuche bei «Server nicht erreichbar», bevor der Download als Fehler gilt. */
private const val VERSUCHE = 5

/** Höchstens so oft wird der Anteil in die Datenbank geschrieben. */
private const val SCHREIB_TAKT_MS = 500L

private const val KANAL = "downloads"

/** Lädt ein Buch im Vordergrund (Benachrichtigung mit Balken) über den [Herunterlader]. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    /** Die Zeile wurde gelöscht (Download entfernt): Arbeit beenden. */
    private object Geloescht : Exception()

    override suspend fun doWork(): Result {
        val app = applicationContext as App
        val dao = app.db.downloads()
        val ablage = app.downloads
        val id = inputData.getString(BUCH_ID) ?: return Result.failure()
        if (!SICHERER_NAME.matches(id)) return Result.failure()
        val ordner = File(ablage.ordner, id)
        val zeile = dao.holen(id) ?: return ordnerWeg(ordner)
        val detail = try {
            DogearJson.decodeFromString(BuchDetail.serializer(), zeile.detail)
        } catch (e: Exception) {
            dao.stand(id, DownloadZustand.FEHLER, zeile.anteil, 0, "Download fehlgeschlagen")
            return Result.failure()
        }
        val titel = detail.kurz.titel

        var letzterAnteil = zeile.anteil
        var zuletzt = 0L
        vordergrund(titel, letzterAnteil)
        if (dao.stand(id, DownloadZustand.LAEDT, letzterAnteil, 0, null) == 0) return ordnerWeg(ordner)

        val herunterlader = Herunterlader(app.api, ablage.ordner, ablage::frei, app.fortschritt::merken)
        return try {
            val groesse = herunterlader.laden(detail) { a ->
                letzterAnteil = a
                val jetzt = SystemClock.elapsedRealtime()
                if (jetzt - zuletzt >= SCHREIB_TAKT_MS) {
                    zuletzt = jetzt
                    if (dao.stand(id, DownloadZustand.LAEDT, a, 0, null) == 0) throw Geloescht
                    vordergrund(titel, a)
                }
            }
            if (dao.stand(id, DownloadZustand.FERTIG, 1f, groesse, null) == 0) ordnerWeg(ordner) else Result.success()
        } catch (e: Geloescht) {
            ordnerWeg(ordner)
        } catch (e: CancellationException) {
            // Abgebrochen: ist die Zeile weg (gelöscht), auch den Ordner entfernen; sonst wartet sie
            // auf den nächsten Lauf (z. B. Netz weg).
            withContext(NonCancellable) {
                if (dao.holen(id) == null) ordnerWeg(ordner) else dao.stand(id, DownloadZustand.WARTET, letzterAnteil, 0, null)
            }
            throw e
        } catch (e: ApiFehler.NichtErreichbar) {
            if (runAttemptCount < VERSUCHE) {
                dao.stand(id, DownloadZustand.WARTET, letzterAnteil, 0, null)
                Result.retry()
            } else {
                fehler(id, letzterAnteil, "Server nicht erreichbar")
            }
        } catch (e: ApiFehler.AnmeldungAbgelaufen) {
            fehler(id, letzterAnteil, "Anmeldung abgelaufen")
        } catch (e: ZuWenigSpeicher) {
            fehler(id, letzterAnteil, zuWenig(e.frei))
        } catch (e: ApiFehler) {
            fehler(id, letzterAnteil, e.message ?: "Download fehlgeschlagen")
        } catch (e: IOException) {
            val voll = e.message?.let { "No space" in it || "ENOSPC" in it } == true
            Log.w(TAG, "Download $id: Schreibfehler", e)
            fehler(id, letzterAnteil, if (voll) zuWenig(ablage.frei()) else "Speichern fehlgeschlagen")
        } catch (e: Exception) {
            Log.w(TAG, "Download $id fehlgeschlagen", e)
            fehler(id, letzterAnteil, "Download fehlgeschlagen")
        }
    }

    private fun zuWenig(frei: Long) = "Zu wenig Speicher (frei: ${groesseText(frei)})"

    private suspend fun fehler(id: String, anteil: Float, meldung: String): Result {
        (applicationContext as App).db.downloads().stand(id, DownloadZustand.FEHLER, anteil, 0, meldung)
        return Result.failure()
    }

    private suspend fun ordnerWeg(ordner: File): Result {
        withContext(Dispatchers.IO) { ordner.deleteRecursively() }
        return Result.success()
    }

    /** Vordergrund mit Fortschrittsbalken; scheitert das (z. B. Start aus dem Hintergrund), lädt er trotzdem. */
    private suspend fun vordergrund(titel: String, anteil: Float) {
        try {
            setForeground(foregroundInfo(titel, anteil))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Vordergrund nicht möglich", e)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(
        (applicationContext as App).db.downloads().holen(inputData.getString(BUCH_ID) ?: "")?.titel ?: "",
        0f,
    )

    private fun foregroundInfo(titel: String, anteil: Float): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(KANAL) == null) {
            manager.createNotificationChannel(NotificationChannel(KANAL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val benachrichtigung = NotificationCompat.Builder(applicationContext, KANAL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Dogear lädt „$titel“")
            .setProgress(100, (anteil * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        val nr = this.id.hashCode()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(nr, benachrichtigung, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(nr, benachrichtigung)
        }
    }

    companion object {
        const val BUCH_ID = "buchId"
        private const val TAG = "DogearDownload"
    }
}
