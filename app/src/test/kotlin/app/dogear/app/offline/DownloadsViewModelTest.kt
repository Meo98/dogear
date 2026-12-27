package app.dogear.app.offline

import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.work.testing.WorkManagerTestInitHelper
import app.dogear.app.daten.lokal.DogearDb
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadsViewModelTest {
    private val kontext = RuntimeEnvironment.getApplication()
    private lateinit var db: DogearDb
    private lateinit var ablage: DownloadAblage

    @BeforeTest
    fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        WorkManagerTestInitHelper.initializeTestWorkManager(kontext)
        db = Room.inMemoryDatabaseBuilder(kontext, DogearDb::class.java).allowMainThreadQueries().build()
        // Room 2.6: DB auf dem Test-Thread öffnen, sonst kann close() gegen einen trägen Öffner verklemmen.
        db.openHelper.writableDatabase
        ablage = DownloadAblage(kontext, db.downloads())
    }

    private val viewModels = mutableListOf<DownloadsViewModel>()

    @AfterTest
    fun ende() {
        // Laufende Room-Flows der ViewModels zuerst beenden, sonst hängt db.close().
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        db.close()
        File(kontext.filesDir, "downloads").deleteRecursively()
    }

    private fun zeile(nr: Int, groesse: Long, erstellt: Long) {
        val d = BuchDetail(BuchKurz("b$nr", "Buch $nr", null, null, BuchFormat.EPUB, 1, null), null, null, null, 10)
        runBlocking {
            db.downloads().speichern(
                Download(
                    "b$nr", "Buch $nr", BuchFormat.EPUB, DogearJson.encodeToString(BuchDetail.serializer(), d),
                    DownloadZustand.FERTIG, 1f, groesse, null, erstellt,
                ),
            )
        }
    }

    @Test
    fun listeUndBelegt() = runBlocking<Unit> {
        zeile(1, 1_000_000, 1)
        zeile(2, 2_500_000, 2)
        val vm = DownloadsViewModel(ablage).also { viewModels += it }
        val liste = withTimeout(5000) { vm.eintraege.first { it.size == 2 } }
        // Neueste zuerst.
        assertEquals(listOf("b2", "b1"), liste.map { it.buchId })
        assertEquals(3_500_000L, withTimeout(5000) { vm.belegt.first { it > 0 } })
        assertTrue(vm.frei() >= 0) // Robolectric meldet für StatFs 0
    }

    @Test
    fun loeschenRuftAblage() = runBlocking<Unit> {
        zeile(1, 1_000_000, 1)
        val vm = DownloadsViewModel(ablage).also { viewModels += it }
        withTimeout(5000) { vm.eintraege.first { it.size == 1 } }
        vm.loeschen("b1").join()
        withTimeout(5000) { vm.eintraege.first { it.isEmpty() } }
        assertNull(db.downloads().holen("b1"))
    }
}
