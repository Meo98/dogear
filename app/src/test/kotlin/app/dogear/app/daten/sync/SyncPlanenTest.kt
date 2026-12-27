package app.dogear.app.daten.sync

import android.content.Context
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Hält den Lauf an, bis der Test ihn freigibt (Zustand RUNNING nachstellen). */
class HaltenderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        gestartet.countDown()
        freigabe.await(30, TimeUnit.SECONDS)
        return Result.success()
    }

    companion object {
        lateinit var gestartet: CountDownLatch
        lateinit var freigabe: CountDownLatch
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncPlanenTest {
    private val k = RuntimeEnvironment.getApplication()

    private fun arbeiten() = WorkManager.getInstance(k).getWorkInfosForUniqueWork("fortschritt-sync").get()

    @Test
    fun vieleAnstoesseWaehrendEingereihtEineArbeit() {
        WorkManagerTestInitHelper.initializeTestWorkManager(k)
        // Ohne Netz (Testumgebung) bleibt die Arbeit eingereiht; jede Speicherung offline stösst erneut an.
        repeat(50) { syncPlanen(k) }
        val a = arbeiten()
        assertEquals(1, a.size)
        assertEquals(WorkInfo.State.ENQUEUED, a.single().state)
    }

    @Test
    fun anstossWaehrendLaufEinNachfolger() {
        val pool = Executors.newCachedThreadPool()
        WorkManagerTestInitHelper.initializeTestWorkManager(k, Configuration.Builder().setExecutor(pool).build())
        HaltenderWorker.gestartet = CountDownLatch(1)
        HaltenderWorker.freigabe = CountDownLatch(1)
        try {
            WorkManager.getInstance(k).enqueueUniqueWork(
                "fortschritt-sync", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<HaltenderWorker>().build(),
            ).result.get()
            assertTrue(HaltenderWorker.gestartet.await(10, TimeUnit.SECONDS))
            // Während des Laufs neu offene Stände: genau ein Nachfolger, nicht einer pro Anstoss.
            repeat(5) { syncPlanen(k) }
            val a = arbeiten()
            assertEquals(2, a.size, "$a")
            assertEquals(1, a.count { it.state == WorkInfo.State.RUNNING })
            assertEquals(1, a.count { it.state == WorkInfo.State.BLOCKED })
        } finally {
            HaltenderWorker.freigabe.countDown()
            pool.shutdown()
        }
    }
}
