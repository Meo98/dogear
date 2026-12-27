package app.dogear.app.daten.sync

import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.lokal.LokalerStand
import app.dogear.app.daten.lokal.StandDao
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Server-Attrappe: hält einen Stand pro Buch, kann «offline» gehen. */
private class FakeServer(private val uhr: () -> Long) : FortschrittServer {
    val staende = mutableMapOf<String, Fortschritt>()
    val gesendet = mutableListOf<Pair<String, FortschrittSetzen>>()
    var erreichbar = true

    override suspend fun fortschritt(id: String): Fortschritt? {
        if (!erreichbar) throw ApiFehler.NichtErreichbar
        return staende[id]
    }

    override suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen) {
        if (!erreichbar) throw ApiFehler.NichtErreichbar
        gesendet += id to f
        staende[id] = Fortschritt(id, f.anteil, f.locator, f.fertig == true, uhr(), f.sekunden)
    }
}

private class FakeStandDao : StandDao {
    val zeilen = mutableMapOf<Pair<String, String>, LokalerStand>()
    override suspend fun holen(konto: String, buchId: String) = zeilen[konto to buchId]
    override suspend fun offene(konto: String) = zeilen.values.filter { it.konto == konto && it.offen }
    override suspend fun speichern(s: LokalerStand) {
        zeilen[s.konto to s.buchId] = s
    }
}

class FortschrittSpeicherTest {
    private var jetzt = 1000L
    private val server = FakeServer { jetzt }
    private val dao = FakeStandDao()
    private var konto: String? = "K1"
    private var anstoesse = 0
    private val speicher = FortschrittSpeicher(server, dao, { konto }, { jetzt }, { anstoesse++ })

    private fun serverStand(anteil: Double, zeit: Long = jetzt) {
        server.staende["b1"] = Fortschritt("b1", anteil, null, false, zeit)
    }

    private fun zeile(k: String = "K1") = dao.zeilen[k to "b1"]

    @Test
    fun onlineGehtDirektAuchRueckwaerts() = runTest {
        serverStand(0.8)
        speicher.schreiben("b1", FortschrittSetzen(0.2, null))
        assertEquals(0.2, server.staende["b1"]!!.anteil)
        assertFalse(zeile()!!.offen)
    }

    @Test
    fun offlineWirdOffenUndStoesstSyncAn() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.3, null))
        val z = assertNotNull(zeile())
        assertTrue(z.offen)
        assertTrue(z.vergleichen)
        assertEquals(1, anstoesse)
    }

    @Test
    fun offlineHinterServerVerwirft() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.3, null))
        // Anderes Gerät liest inzwischen weiter.
        jetzt = 2000
        serverStand(0.8)
        server.erreichbar = true
        speicher.abgleichen()
        assertEquals(0.8, server.staende["b1"]!!.anteil)
        assertTrue(server.gesendet.isEmpty())
        val z = zeile()!!
        assertFalse(z.offen)
        assertTrue(z.vergleichen)
        assertEquals(0.8, speicher.lesenLokal(z).anteil)
    }

    @Test
    fun nachVerwerfenKeinDirektesUeberschreiben() = runTest {
        offlineHinterServerVerwirft()
        jetzt = 3000
        speicher.schreiben("b1", FortschrittSetzen(0.31, null))
        assertEquals(0.8, server.staende["b1"]!!.anteil)
        assertFalse(zeile()!!.offen)
    }

    @Test
    fun lesenBeendetVergleich() = runTest {
        offlineHinterServerVerwirft()
        assertEquals(0.8, speicher.lesen("b1")!!.anteil)
        assertFalse(zeile()!!.vergleichen)
        speicher.schreiben("b1", FortschrittSetzen(0.2, null))
        assertEquals(0.2, server.staende["b1"]!!.anteil)
    }

    @Test
    fun lesenOfflineLiefertLokal() = runTest {
        server.erreichbar = false
        jetzt = 1234
        speicher.schreiben("b1", FortschrittSetzen(0.4, "loc", sekunden = 12.0))
        val f = assertNotNull(speicher.lesen("b1"))
        assertEquals(Fortschritt("b1", 0.4, "loc", false, 1234, 12.0), f)
    }

    @Test
    fun lesenOhneAllesWirft() = runTest {
        server.erreichbar = false
        assertFailsWith<ApiFehler.NichtErreichbar> { speicher.lesen("b1") }
    }

    @Test
    fun lesenGleichtOffeneZuerstAb() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.6, null))
        serverStand(0.4)
        server.erreichbar = true
        assertEquals(0.6, speicher.lesen("b1")!!.anteil)
        assertFalse(zeile()!!.offen)
    }

    @Test
    fun abmeldenBehaeltOffene() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.5, null))
        server.erreichbar = true
        konto = null
        speicher.abgleichen()
        assertTrue(server.gesendet.isEmpty())
        assertTrue(zeile()!!.offen)
        konto = "K1"
        speicher.abgleichen()
        assertEquals(listOf("b1" to FortschrittSetzen(0.5, null)), server.gesendet)
        assertFalse(zeile()!!.offen)
    }

    @Test
    fun anmeldungAbgelaufenWirdOffen() = runTest {
        val abgelaufen = object : FortschrittServer {
            override suspend fun fortschritt(id: String): Fortschritt? = throw ApiFehler.AnmeldungAbgelaufen
            override suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen) = throw ApiFehler.AnmeldungAbgelaufen
        }
        val s = FortschrittSpeicher(abgelaufen, dao, { "K1" }, { jetzt }, { anstoesse++ })
        s.schreiben("b1", FortschrittSetzen(0.5, null))
        assertTrue(zeile()!!.offen)
        assertEquals(1, anstoesse)
    }

    @Test
    fun anderesKontoSynctNicht() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.5, null))
        server.erreichbar = true
        konto = "K2"
        speicher.abgleichen()
        assertTrue(server.gesendet.isEmpty())
        assertTrue(zeile("K1")!!.offen)
        assertNull(zeile("K2"))
    }

    @Test
    fun abgleichenWirftNichtErreichbar() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.5, null))
        assertFailsWith<ApiFehler.NichtErreichbar> { speicher.abgleichen() }
        assertTrue(zeile()!!.offen)
    }

    @Test
    fun merkenOhneServerStandLegtAnfangAn() = runTest {
        speicher.merken("b1", null)
        val z = assertNotNull(zeile())
        assertFalse(z.offen)
        assertEquals(0L, z.zeit)
        server.erreichbar = false
        assertEquals(Fortschritt("b1", 0.0, null, false, 0, 0.0), speicher.lesen("b1"))
    }

    @Test
    fun merkenUeberschreibtOffeneNicht() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.5, null))
        speicher.merken("b1", Fortschritt("b1", 0.9, null, false, 5))
        assertTrue(zeile()!!.offen)
        assertEquals(0.5, speicher.lesenLokal(zeile()!!).anteil)
    }

    @Test
    fun vonVornOfflineSetztServerZurueckUndBehaeltPosition() = runTest {
        server.staende["b1"] = Fortschritt("b1", 1.0, null, true, 500)
        server.erreichbar = false
        jetzt = 2000
        speicher.schreiben("b1", FortschrittSetzen(0.0, null, vonVorn = true), ausdruecklich = true)
        jetzt = 2100
        speicher.schreiben("b1", FortschrittSetzen(0.05, "loc"))
        server.erreichbar = true
        jetzt = 3000
        speicher.abgleichen()
        assertEquals(
            listOf("b1" to FortschrittSetzen(0.0, null, vonVorn = true), "b1" to FortschrittSetzen(0.05, "loc")),
            server.gesendet,
        )
        assertEquals(0.05, server.staende["b1"]!!.anteil)
        assertNull(zeile()!!.ausdruecklichSeit)
    }

    private fun FortschrittSpeicher.lesenLokal(z: LokalerStand) = z.alsFortschritt()
}
