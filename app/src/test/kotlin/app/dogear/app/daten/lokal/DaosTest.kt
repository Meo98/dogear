package app.dogear.app.daten.lokal

import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import app.dogear.shared.BuchFormat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DaosTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), DogearDb::class.java)
        .allowMainThreadQueries()
        .build()
        // Room 2.6: DB auf dem Test-Thread öffnen, sonst kann close() gegen einen trägen Öffner verklemmen.
        .also { it.openHelper.writableDatabase }

    @After
    fun zu() = db.close()

    private fun stand(konto: String, buchId: String, offen: Boolean) =
        LokalerStand(konto, buchId, "{}", 1, offen, offen, null)

    private fun download(buchId: String, erstellt: Long) = Download(
        buchId = buchId, titel = "T $buchId", format = BuchFormat.EPUB, detail = "{}",
        zustand = DownloadZustand.WARTET, anteil = 0f, groesse = 0, fehler = null, erstellt = erstellt,
    )

    @Test
    fun standUpsertUndOffene() = runTest {
        val dao = db.staende()
        dao.speichern(stand("K1", "a", offen = true))
        dao.speichern(stand("K1", "b", offen = false))
        dao.speichern(stand("K2", "a", offen = true))
        assertEquals(listOf("a"), dao.offene("K1").map { it.buchId })
        // Upsert ersetzt dieselbe (konto, buchId)-Zeile.
        dao.speichern(stand("K1", "a", offen = false))
        assertEquals(emptyList(), dao.offene("K1"))
        assertEquals(false, dao.holen("K1", "a")!!.offen)
        assertEquals(true, dao.holen("K2", "a")!!.offen)
        assertNull(dao.holen("K3", "a"))
    }

    @Test
    fun downloadStandLegtNieAn() = runTest {
        val dao = db.downloads()
        assertEquals(0, dao.stand("fehlt", DownloadZustand.LAEDT, 0.5f, 10, null))
        assertNull(dao.holen("fehlt"))
        dao.speichern(download("x", 1))
        assertEquals(1, dao.stand("x", DownloadZustand.FEHLER, 0.5f, 10, "kaputt"))
        val d = dao.holen("x")!!
        assertEquals(DownloadZustand.FEHLER, d.zustand)
        assertEquals("kaputt", d.fehler)
        assertEquals(DownloadZustand.FEHLER, dao.beobachten("x").first()!!.zustand)
        dao.loeschen("x")
        assertNull(dao.beobachten("x").first())
    }

    @Test
    fun alleNeuesteZuerst() = runTest {
        val dao = db.downloads()
        dao.speichern(download("alt", 1))
        dao.speichern(download("neu", 3))
        dao.speichern(download("mitte", 2))
        assertEquals(listOf("neu", "mitte", "alt"), dao.alle().first().map { it.buchId })
    }
}
