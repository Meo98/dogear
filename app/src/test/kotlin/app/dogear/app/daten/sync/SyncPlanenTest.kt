package app.dogear.app.daten.sync

import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncPlanenTest {
    @Test
    fun zweiterAnstossWirdAngehaengtStattVerworfen() {
        val k = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(k)
        // Ohne Netz (Testumgebung) bleibt die erste Arbeit eingereiht; ein neuer Anstoss darf nicht verloren gehen.
        syncPlanen(k)
        syncPlanen(k)
        val arbeiten = WorkManager.getInstance(k).getWorkInfosForUniqueWork("fortschritt-sync").get()
        assertEquals(2, arbeiten.size)
        assertEquals(1, arbeiten.count { it.state == WorkInfo.State.BLOCKED })
    }
}
