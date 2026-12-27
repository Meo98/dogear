package app.dogear.app.daten.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.dogear.app.App
import app.dogear.app.daten.ApiFehler
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/** Reicht offline gesammelte Fortschritte nach, sobald Netz da ist. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            (applicationContext as App).fortschritt.abgleichen()
            Result.success()
        } catch (e: ApiFehler.NichtErreichbar) {
            Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Andere Fehler bessert ein Wiederholen nicht; offene Zeilen bleiben für den nächsten Anstoss.
            Result.success()
        }
}

private const val SYNC_ARBEIT = "fortschritt-sync"

/** Prüfen und Einreihen nacheinander, damit zwei gleichzeitige Anstösse keine zwei Nachfolger anhängen. */
private val planenSperre = Any()

/**
 * Nachreichen einplanen; läuft, sobald irgendein Netz da ist. Höchstens laufende Arbeit + eine wartende:
 * Wartet schon eine (eingereiht oder angehängt), reicht sie auch für diesen Stand. Läuft gerade eine,
 * wird eine angehängt (ein Stand, der während des Laufs offen wird, geht nicht verloren). Sonst neu.
 * Kurze, blockierende Abfrage der WorkManager-Datenbank.
 */
fun syncPlanen(context: Context): Unit = synchronized(planenSperre) {
    val wm = WorkManager.getInstance(context)
    val zustaende = wm.getWorkInfosForUniqueWork(SYNC_ARBEIT).get().map { it.state }
    if (zustaende.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }) return
    val politik = if (WorkInfo.State.RUNNING in zustaende) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
    val anfrage = OneTimeWorkRequestBuilder<SyncWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    wm.enqueueUniqueWork(SYNC_ARBEIT, politik, anfrage).result.get()
}
