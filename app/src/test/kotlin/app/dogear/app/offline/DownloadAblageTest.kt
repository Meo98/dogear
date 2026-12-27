package app.dogear.app.offline

import androidx.room.Room
import androidx.work.testing.WorkManagerTestInitHelper
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.app.daten.lokal.DogearDb
import app.dogear.app.daten.lokal.LokalerStand
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadAblageTest {
    private val kontext = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(kontext, DogearDb::class.java).allowMainThreadQueries().build()
        .also { it.openHelper.writableDatabase }
    private val ablage = DownloadAblage(kontext, db.downloads())

    private val detail = BuchDetail(BuchKurz("b1", "Titel", null, null, BuchFormat.EPUB, 1, null), null, null, null, 10)

    @Before
    fun vor() {
        WorkManagerTestInitHelper.initializeTestWorkManager(kontext)
    }

    @After
    fun zu() {
        db.close()
        File(kontext.filesDir, "downloads").deleteRecursively()
    }

    private suspend fun zeile(zustand: DownloadZustand, groesse: Long = 0) = db.downloads().speichern(
        Download(
            "b1", "Titel", BuchFormat.EPUB, DogearJson.encodeToString(BuchDetail.serializer(), detail),
            zustand, 0.5f, groesse, null, 1,
        ),
    )

    private fun ablegen(): File {
        val ordner = File(kontext.filesDir, "downloads/b1").also { it.mkdirs() }
        File(ordner, "buch.epub").writeText("EPUB")
        File(ordner, "cover.jpg").writeText("COVER")
        return ordner
    }

    @Test
    fun verwaisteOrdnerWerdenWeggeraeumt() = runTest {
        // b1 hat eine Zeile (bleibt), b2 nicht (z. B. Löschen durch Absturz unterbrochen).
        val behalten = ablegen()
        zeile(DownloadZustand.FERTIG)
        val waise = File(kontext.filesDir, "downloads/b2").also { it.mkdirs() }
        File(waise, "buch.epub").writeText("ALT")
        ablage.verwaisteWegraeumen()
        assertFalse(waise.exists())
        assertTrue(File(behalten, "buch.epub").isFile)
    }

    @Test
    fun wegraeumenOhneOrdnerGeht() = runTest {
        ablage.verwaisteWegraeumen()
    }

    @Test
    fun nurFertigGiltAlsLokal() = runTest {
        ablegen()
        zeile(DownloadZustand.LAEDT)
        assertNull(ablage.buchDatei("b1"))
        assertNull(ablage.detail("b1"))
        // Cover gibt es schon während des Ladens.
        assertNotNull(ablage.cover("b1"))
        zeile(DownloadZustand.FERTIG)
        assertEquals("EPUB", assertNotNull(ablage.buchDatei("b1")).readText())
        assertEquals(detail, ablage.detail("b1"))
    }

    @Test
    fun ohneZeileNichtsLokal() = runTest {
        ablegen()
        assertNull(ablage.buchDatei("b1"))
        assertNull(ablage.cover("b1"))
    }

    @Test
    fun loeschenEntferntOrdnerAberKeinenStand() = runTest {
        val ordner = ablegen()
        zeile(DownloadZustand.FERTIG, groesse = 9)
        val stand = LokalerStand("K1", "b1", "{}", 1, false, false, null)
        db.staende().speichern(stand)
        assertEquals(9L, ablage.belegt().first())

        ablage.loeschen("b1")

        assertFalse(ordner.exists())
        assertNull(db.downloads().holen("b1"))
        assertEquals(stand, db.staende().holen("K1", "b1"))
        assertEquals(0L, ablage.belegt().first())
    }

    @Test
    fun startenLegtWartendeZeileAn() = runTest {
        ablage.starten(detail)
        val d = assertNotNull(db.downloads().holen("b1"))
        assertEquals(DownloadZustand.WARTET, d.zustand)
        assertEquals("Titel", d.titel)
        assertEquals(detail, DogearJson.decodeFromString(BuchDetail.serializer(), d.detail))
    }

    @Test
    fun groesseText() {
        assertEquals("< 1 MB", app.dogear.app.offline.groesseText(999_999))
        assertEquals("123 MB", app.dogear.app.offline.groesseText(123_400_000))
        assertEquals("1.2 GB", app.dogear.app.offline.groesseText(1_234_000_000))
    }
}
