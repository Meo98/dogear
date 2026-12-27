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
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import app.dogear.app.App
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.lokal.DownloadDao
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
private const val TAG = "DogearDownload"

internal enum class LaufErgebnis { ERFOLG, WIEDERHOLEN, FEHLER }

/**
 * Vordergrund mit Fortschrittsbalken. Scheitert [setzen] einmal (z. B. Start aus dem Hintergrund
 * unter Android 12+), lädt der Lauf ohne weiter und versucht es nicht bei jedem Anteil erneut.
 */
internal class Vordergrund(
    private val setzen: suspend (titel: String, anteil: Float) -> Unit,
    private val protokoll: (Throwable) -> Unit,
) {
    private var moeglich = true

    suspend operator fun invoke(titel: String, anteil: Float) {
        if (!moeglich) return
        try {
            setzen(titel, anteil)
        } catch (e: IllegalStateException) {
            moeglich = false
            protokoll(e)
        }
    }
}

/**
 * Ein Lauf des [DownloadWorker] ohne Android-Teile: Zustand in der Zeile pflegen, [laden] aufrufen,
 * Fehler in Meldungen übersetzen. [wurzel] = Ordner aller Downloads.
 */
internal class DownloadLauf(
    private val dao: DownloadDao,
    private val wurzel: File,
    private val frei: () -> Long,
    private val uhr: () -> Long,
    private val vordergrund: suspend (titel: String, anteil: Float) -> Unit,
    private val laden: suspend (BuchDetail, suspend (Float) -> Unit) -> Long,
    private val protokoll: (String, Throwable) -> Unit = { _, _ -> },
) {
    /** Die Zeile wurde gelöscht (Download entfernt): Lauf beenden. */
    private object Geloescht : Exception()

    /**
     * [versuch] = runAttemptCount. [abbruchDurchApp]: wurde die Arbeit von der App abgebrochen (Löschen
     * oder REPLACE durch einen neuen Lauf)? Dann gehört die Zeile nicht mehr diesem Lauf.
     */
    suspend fun ausfuehren(id: String, versuch: Int, abbruchDurchApp: () -> Boolean): LaufErgebnis {
        if (!SICHERER_NAME.matches(id)) return LaufErgebnis.FEHLER
        val ordner = File(wurzel, id)
        val zeile = dao.holen(id) ?: return ordnerWeg(ordner)
        val detail = try {
            DogearJson.decodeFromString(BuchDetail.serializer(), zeile.detail)
        } catch (e: Exception) {
            return fehler(id, zeile.anteil, "Download fehlgeschlagen")
        }
        val titel = detail.kurz.titel

        var letzterAnteil = zeile.anteil
        var zuletzt = Long.MIN_VALUE
        vordergrund(titel, letzterAnteil)
        if (dao.stand(id, DownloadZustand.LAEDT, letzterAnteil, 0, null) == 0) return ordnerWeg(ordner)

        return try {
            val groesse = laden(detail) { a ->
                letzterAnteil = a
                val jetzt = uhr()
                if (zuletzt == Long.MIN_VALUE || jetzt - zuletzt >= SCHREIB_TAKT_MS) {
                    zuletzt = jetzt
                    if (dao.stand(id, DownloadZustand.LAEDT, a, 0, null) == 0) throw Geloescht
                    vordergrund(titel, a)
                }
            }
            if (dao.stand(id, DownloadZustand.FERTIG, 1f, groesse, null) == 0) ordnerWeg(ordner) else LaufErgebnis.ERFOLG
        } catch (e: Geloescht) {
            ordnerWeg(ordner)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                when {
                    // Gelöscht: auch den Ordner entfernen (falls dieser Lauf noch etwas geschrieben hat).
                    dao.holen(id) == null -> ordnerWeg(ordner)
                    // Von der App ersetzt: die Zeile gehört dem neuen Lauf, nichts überschreiben.
                    abbruchDurchApp() -> Unit
                    // Vom System gestoppt (z. B. Netz weg): wartet auf den nächsten Lauf.
                    else -> dao.stand(id, DownloadZustand.WARTET, letzterAnteil, 0, null)
                }
            }
            throw e
        } catch (e: ApiFehler.NichtErreichbar) {
            if (versuch < VERSUCHE) {
                dao.stand(id, DownloadZustand.WARTET, letzterAnteil, 0, null)
                LaufErgebnis.WIEDERHOLEN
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
            protokoll("Download $id: Schreibfehler", e)
            fehler(id, letzterAnteil, if (voll) zuWenig(frei()) else "Speichern fehlgeschlagen")
        } catch (e: Exception) {
            protokoll("Download $id fehlgeschlagen", e)
            fehler(id, letzterAnteil, "Download fehlgeschlagen")
        }
    }

    private fun zuWenig(frei: Long) = "Zu wenig Speicher (frei: ${groesseText(frei)})"

    private suspend fun fehler(id: String, anteil: Float, meldung: String): LaufErgebnis {
        dao.stand(id, DownloadZustand.FEHLER, anteil, 0, meldung)
        return LaufErgebnis.FEHLER
    }

    private suspend fun ordnerWeg(ordner: File): LaufErgebnis {
        withContext(Dispatchers.IO) { ordner.deleteRecursively() }
        return LaufErgebnis.ERFOLG
    }
}

/** Lädt ein Buch im Vordergrund (Benachrichtigung mit Balken) über den [Herunterlader]. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as App
        val ablage = app.downloads
        val id = inputData.getString(BUCH_ID) ?: return Result.failure()
        val herunterlader = Herunterlader(app.api, ablage.ordner, ablage::frei, app.fortschritt::merken)
        val lauf = DownloadLauf(
            dao = app.db.downloads(),
            wurzel = ablage.ordner,
            frei = ablage::frei,
            uhr = SystemClock::elapsedRealtime,
            vordergrund = Vordergrund({ titel, anteil -> setForeground(foregroundInfo(titel, anteil)) }) {
                Log.w(TAG, "Vordergrund nicht möglich, lade ohne", it)
            }::invoke,
            laden = herunterlader::laden,
            protokoll = { text, e -> Log.w(TAG, text, e) },
        )
        return when (lauf.ausfuehren(id, runAttemptCount) { stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP }) {
            LaufErgebnis.ERFOLG -> Result.success()
            LaufErgebnis.WIEDERHOLEN -> Result.retry()
            LaufErgebnis.FEHLER -> Result.failure()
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
    }
}
