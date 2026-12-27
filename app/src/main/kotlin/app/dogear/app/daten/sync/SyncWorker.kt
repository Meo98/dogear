package app.dogear.app.daten.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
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

/**
 * Nachreichen einplanen; läuft, sobald irgendein Netz da ist. Läuft schon eine Arbeit, wird die neue
 * angehängt (ein Stand, der während des Laufs offen wird, geht nicht verloren); eine gescheiterte wird ersetzt.
 */
fun syncPlanen(context: Context) {
    val anfrage = OneTimeWorkRequestBuilder<SyncWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(SYNC_ARBEIT, ExistingWorkPolicy.APPEND_OR_REPLACE, anfrage)
}
