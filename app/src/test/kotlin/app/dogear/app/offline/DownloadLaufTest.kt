package app.dogear.app.offline

import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadDao
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

private class FakeDownloadDao : DownloadDao {
    val zeilen = mutableMapOf<String, Download>()
    override fun alle(): Flow<List<Download>> = emptyFlow()
    override fun beobachten(buchId: String): Flow<Download?> = emptyFlow()
    override suspend fun holen(buchId: String) = zeilen[buchId]
    override suspend fun speichern(d: Download) {
        zeilen[d.buchId] = d
    }

    override suspend fun stand(buchId: String, zustand: DownloadZustand, anteil: Float, groesse: Long, fehler: String?): Int {
        val d = zeilen[buchId] ?: return 0
        zeilen[buchId] = d.copy(zustand = zustand, anteil = anteil, groesse = groesse, fehler = fehler)
        return 1
    }

    override suspend fun loeschen(buchId: String) {
        zeilen.remove(buchId)
    }
}

class DownloadLaufTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dao = FakeDownloadDao()
    private var jetzt = 10_000L
    private val detail = BuchDetail(BuchKurz("b1", "Titel", null, null, BuchFormat.EPUB, 1, null), null, null, null, 10)

    private fun lauf(laden: suspend (BuchDetail, suspend (Float) -> Unit) -> Long) =
        DownloadLauf(dao, tmp.root, { 120_000_000L }, { jetzt }, { _, _ -> }, laden)

    private suspend fun zeile() = dao.speichern(
        Download("b1", "Titel", BuchFormat.EPUB, DogearJson.encodeToString(BuchDetail.serializer(), detail), DownloadZustand.WARTET, 0f, 0, null, 1),
    )

    private fun ordner() = File(tmp.root, "b1").also { it.mkdirs(); File(it, "x").writeText("x") }

    @Test
    fun erfolgSetztFertig() = runTest {
        zeile()
        assertEquals(LaufErgebnis.ERFOLG, lauf { _, a -> a(0.5f); 1234 }.ausfuehren("b1", 0) { false })
        val d = dao.zeilen["b1"]!!
        assertEquals(DownloadZustand.FERTIG, d.zustand)
        assertEquals(1f, d.anteil)
        assertEquals(1234L, d.groesse)
    }

    @Test
    fun nichtErreichbarWiederholtBisFuenf() = runTest {
        zeile()
        val l = lauf { _, _ -> throw ApiFehler.NichtErreichbar }
        for (versuch in 0 until 5) {
            assertEquals(LaufErgebnis.WIEDERHOLEN, l.ausfuehren("b1", versuch) { false })
            assertEquals(DownloadZustand.WARTET, dao.zeilen["b1"]!!.zustand)
        }
        assertEquals(LaufErgebnis.FEHLER, l.ausfuehren("b1", 5) { false })
        assertEquals(DownloadZustand.FEHLER, dao.zeilen["b1"]!!.zustand)
        assertEquals("Server nicht erreichbar", dao.zeilen["b1"]!!.fehler)
    }

    @Test
    fun fehlerMeldungen() = runTest {
        val faelle = listOf<Pair<Exception, String>>(
            ApiFehler.AnmeldungAbgelaufen to "Anmeldung abgelaufen",
            ZuWenigSpeicher(120_000_000L) to "Zu wenig Speicher (frei: 120 MB)",
            IOException("write failed: ENOSPC (No space left on device)") to "Zu wenig Speicher (frei: 120 MB)",
            ApiFehler.Server("Kaputt") to "Kaputt",
        )
        for ((fehler, meldung) in faelle) {
            zeile()
            assertEquals(LaufErgebnis.FEHLER, lauf { _, _ -> throw fehler }.ausfuehren("b1", 0) { false })
            assertEquals(DownloadZustand.FEHLER, dao.zeilen["b1"]!!.zustand)
            assertEquals(meldung, dao.zeilen["b1"]!!.fehler)
        }
    }

    @Test
    fun geloeschteZeileBeendetUndRaeumtAuf() = runTest {
        zeile()
        val o = ordner()
        val ergebnis = lauf { _, a ->
            dao.loeschen("b1")
            a(0.3f)
            error("darf nicht weiterlaufen")
        }.ausfuehren("b1", 0) { false }
        assertEquals(LaufErgebnis.ERFOLG, ergebnis)
        assertFalse(o.exists())
        assertNull(dao.zeilen["b1"])
    }

    @Test
    fun fehlendeZeileRaeumtAuf() = runTest {
        val o = ordner()
        assertEquals(LaufErgebnis.ERFOLG, lauf { _, _ -> error("nicht laden") }.ausfuehren("b1", 0) { false })
        assertFalse(o.exists())
    }

    @Test
    fun abbruchDurchAppUeberschreibtNeuerenLaufNicht() = runTest {
        zeile()
        val l = lauf { _, _ ->
            // Der neue Lauf (REPLACE) hat die Zeile inzwischen übernommen.
            dao.stand("b1", DownloadZustand.LAEDT, 0.7f, 0, null)
            throw CancellationException("ersetzt")
        }
        assertFailsWith<CancellationException> { l.ausfuehren("b1", 0) { true } }
        assertEquals(DownloadZustand.LAEDT, dao.zeilen["b1"]!!.zustand)
        assertEquals(0.7f, dao.zeilen["b1"]!!.anteil)
    }

    @Test
    fun abbruchDurchSystemWartet() = runTest {
        zeile()
        val l = lauf { _, a -> a(0.4f); throw CancellationException("Netz weg") }
        assertFailsWith<CancellationException> { l.ausfuehren("b1", 0) { false } }
        assertEquals(DownloadZustand.WARTET, dao.zeilen["b1"]!!.zustand)
        assertEquals(0.4f, dao.zeilen["b1"]!!.anteil)
    }

    @Test
    fun abbruchNachLoeschenRaeumtAuf() = runTest {
        zeile()
        val o = ordner()
        val l = lauf { _, _ -> dao.loeschen("b1"); throw CancellationException("gelöscht") }
        assertFailsWith<CancellationException> { l.ausfuehren("b1", 0) { true } }
        assertFalse(o.exists())
    }
}
