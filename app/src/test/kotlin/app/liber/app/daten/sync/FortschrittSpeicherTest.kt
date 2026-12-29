package app.liber.app.daten.sync

import app.liber.app.daten.ApiFehler
import app.liber.app.daten.lokal.LokalerStand
import app.liber.app.daten.lokal.StandDao
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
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

    /** Lesen kehrt nie zurück (Server im Funkloch, TCP hängt). */
    var haengt = false

    /** Setzen kehrt nie zurück (PUT hängt). */
    var setzenHaengt = false

    /** Jedes Setzen wirft diesen Fehler. */
    var setzenWirft: ApiFehler? = null

    /** Läuft bei jedem erfolgreichen Setzen (z. B. um nebenläufiges Schreiben zu simulieren). */
    var beimSetzen: suspend (String) -> Unit = {}

    override suspend fun fortschritt(id: String): Fortschritt? {
        if (haengt) kotlinx.coroutines.awaitCancellation()
        if (!erreichbar) throw ApiFehler.NichtErreichbar
        return staende[id]
    }

    override suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen) {
        if (setzenHaengt) kotlinx.coroutines.awaitCancellation()
        if (!erreichbar) throw ApiFehler.NichtErreichbar
        setzenWirft?.let { throw it }
        gesendet += id to f
        staende[id] = Fortschritt(id, f.anteil, f.locator, f.fertig == true, uhr(), f.sekunden)
        beimSetzen(id)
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
    fun abgebrochenerPutLaesstNeuestenStandOffen() = runTest {
        serverStand(0.1)
        speicher.lesen("b1")
        server.setzenHaengt = true
        val lauf = launch { speicher.schreiben("b1", FortschrittSetzen(0.6, "neu")) }
        advanceUntilIdle()
        // Prozess stirbt bzw. Speichern wird abgebrochen, während der PUT hängt.
        lauf.cancelAndJoin()
        val z = assertNotNull(zeile())
        assertTrue(z.offen)
        assertEquals(0.6, z.alsFortschritt().anteil)
        assertEquals("neu", z.alsFortschritt().locator)
        // Vergleichen bleibt, wie es war: die nächste Speicherung geht wieder direkt.
        assertFalse(z.vergleichen)
        // Der offene Stand wird nachgereicht, falls die App jetzt nicht weiterspeichert.
        assertEquals(1, anstoesse)
        assertTrue(speicher.offen("b1"))
        server.setzenHaengt = false
        speicher.schreiben("b1", FortschrittSetzen(0.2, null))
        assertEquals(0.2, server.staende["b1"]!!.anteil)
        assertFalse(zeile()!!.offen)
    }

    @Test
    fun serverFehlerBeimDirektenSchreibenBleibtOffenUndStoesstAn() = runTest {
        serverStand(0.1)
        assertFalse(speicher.offen("b1"))
        server.setzenWirft = ApiFehler.Server("kaputt")
        // «Von vorn» kommt nach dem Server-Stand.
        jetzt = 2000
        assertFailsWith<ApiFehler.Server> { speicher.schreiben("b1", FortschrittSetzen(0.0, null, vonVorn = true), ausdruecklich = true) }
        val z = assertNotNull(zeile())
        assertTrue(z.offen)
        assertTrue(z.setzen().vonVorn)
        assertEquals(1, anstoesse)
        assertTrue(speicher.offen("b1"))
        // Server wieder heil: der Abgleich reicht das Zurücksetzen nach.
        server.setzenWirft = null
        speicher.abgleichen()
        assertEquals(0.0, server.staende["b1"]!!.anteil)
        assertFalse(speicher.offen("b1"))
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
    fun offlineHinterServerVerwirft() = runTest { offlineHinterServer() }

    /** Offline 0.3, Server inzwischen 0.8, Abgleich verwirft. */
    private suspend fun offlineHinterServer() {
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
        assertEquals(0.8, z.alsFortschritt().anteil)
    }

    @Test
    fun nachVerwerfenKeinDirektesUeberschreiben() = runTest {
        offlineHinterServer()
        jetzt = 3000
        speicher.schreiben("b1", FortschrittSetzen(0.31, null))
        assertEquals(0.8, server.staende["b1"]!!.anteil)
        assertFalse(zeile()!!.offen)
    }

    @Test
    fun lesenBeendetVergleich() = runTest {
        offlineHinterServer()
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
    fun lesenHaengtFaelltNachViermalSekundenAufLokalZurueck() = runTest {
        server.erreichbar = false
        jetzt = 1234
        speicher.schreiben("b1", FortschrittSetzen(0.4, "loc", sekunden = 12.0))
        server.erreichbar = true
        server.haengt = true
        val f = assertNotNull(speicher.lesen("b1"))
        assertEquals(0.4, f.anteil)
        assertEquals(4000L, testScheduler.currentTime)
        // Wie offen geöffnet: diese Sitzung vergleicht.
        assertTrue(zeile()!!.vergleichen)
    }

    @Test
    fun lesenHaengtOhneLokaleZeileWirftNichtErreichbar() = runTest {
        server.haengt = true
        assertFailsWith<ApiFehler.NichtErreichbar> { speicher.lesen("b1") }
        assertEquals(4000L, testScheduler.currentTime)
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
        assertEquals(0.5, zeile()!!.alsFortschritt().anteil)
    }

    @Test
    fun abgleichRechnetUhrversatzDesKontosEin() = runTest {
        // Handyuhr 1 s nach: «Von vorn» um 2000 (Handy) ist Serverzeit 3000, also jünger als der Serverstand 2500.
        val mitVersatz = FortschrittSpeicher(
            server, dao, { konto }, { jetzt }, { anstoesse++ },
            versatzMs = { k -> if (k == "K1") 1000L else 0L },
        )
        server.staende["b1"] = Fortschritt("b1", 1.0, null, true, 500)
        server.erreichbar = false
        jetzt = 2000
        mitVersatz.schreiben("b1", FortschrittSetzen(0.0, null, vonVorn = true), ausdruecklich = true)
        server.staende["b1"] = Fortschritt("b1", 1.0, null, true, 2500)
        server.erreichbar = true
        mitVersatz.abgleichen()
        assertFalse(server.staende["b1"]!!.fertig)
        assertEquals(0.0, server.staende["b1"]!!.anteil)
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

    @Test
    fun offlineGeoeffnetDannOnlineVergleicht() = runTest {
        speicher.schreiben("b1", FortschrittSetzen(0.2, null))
        speicher.lesen("b1")
        // Offline geöffnet: lokale Zeile.
        server.erreichbar = false
        assertEquals(0.2, speicher.lesen("b1")!!.anteil)
        assertTrue(zeile()!!.vergleichen)
        // Anderes Gerät liest weiter, dann kommt das Netz zurück.
        server.erreichbar = true
        jetzt = 2000
        serverStand(0.8)
        jetzt = 3000
        speicher.schreiben("b1", FortschrittSetzen(0.31, null))
        assertEquals(0.8, server.staende["b1"]!!.anteil)
    }

    @Test
    fun lesenTrotzServerFehlerBeimNachreichen() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.6, null))
        serverStand(0.4)
        server.erreichbar = true
        server.setzenWirft = ApiFehler.Server("kaputt")
        // Der weitere Stand (lokal 0.6) öffnet, sonst überschriebe die nächste Speicherung ihn.
        assertEquals(0.6, speicher.lesen("b1")!!.anteil)
        // Der offene Stand bleibt für später.
        assertTrue(zeile()!!.offen)
        assertEquals(0.6, zeile()!!.alsFortschritt().anteil)
    }

    @Test
    fun lesenTrotzServerFehlerNimmtWeiterenServerStand() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.3, null))
        serverStand(0.7)
        server.erreichbar = true
        server.setzenWirft = ApiFehler.Server("kaputt")
        assertEquals(0.7, speicher.lesen("b1")!!.anteil)
    }

    @Test
    fun kaputteZeileBeimSchreibenGiltAlsFehlend() = runTest {
        val meldungen = mutableListOf<String>()
        val s = FortschrittSpeicher(server, dao, { "K1" }, { jetzt }, { anstoesse++ }, protokoll = { meldungen += it })
        dao.speichern(LokalerStand("K1", "b1", "kaputt", jetzt, true, true, null))
        s.schreiben("b1", FortschrittSetzen(0.5, null))
        assertEquals(0.5, server.staende["b1"]!!.anteil)
        assertEquals(0.5, zeile()!!.alsFortschritt().anteil)
        assertFalse(zeile()!!.offen)
        assertTrue(meldungen.isNotEmpty())
    }

    @Test
    fun kaputteZeileBeimLesenGiltAlsFehlend() = runTest {
        val meldungen = mutableListOf<String>()
        val s = FortschrittSpeicher(server, dao, { "K1" }, { jetzt }, { anstoesse++ }, protokoll = { meldungen += it })
        dao.speichern(LokalerStand("K1", "b1", "kaputt", jetzt, true, true, null))
        serverStand(0.4)
        assertEquals(0.4, s.lesen("b1")!!.anteil)
        // Durch den Server-Stand ersetzt.
        assertEquals(0.4, zeile()!!.alsFortschritt().anteil)
        assertTrue(meldungen.isNotEmpty())
    }

    @Test
    fun kaputteZeileOfflineWieKeineZeile() = runTest {
        dao.speichern(LokalerStand("K1", "b1", "kaputt", jetzt, true, true, null))
        server.erreichbar = false
        assertFailsWith<ApiFehler.NichtErreichbar> { speicher.lesen("b1") }
    }

    @Test
    fun abgleichenNimmtWaehrendDesLaufsGeschriebeneMit() = runTest {
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.5, null))
        server.erreichbar = true
        // Während b1 gesendet wird, entsteht offline ein Stand für b2.
        server.beimSetzen = { id ->
            if (id == "b1") dao.speichern(LokalerStand("K1", "b2", LiberJsonText.setzen(0.3), jetzt, true, true, null))
        }
        speicher.abgleichen()
        assertEquals(listOf("b1", "b2"), server.gesendet.map { it.first })
        assertFalse(dao.zeilen["K1" to "b2"]!!.offen)
    }

    @Test
    fun kaputteZeileHaeltAndereNichtAuf() = runTest {
        dao.speichern(LokalerStand("K1", "b0", "kaputt", jetzt, true, true, null))
        server.erreichbar = false
        speicher.schreiben("b1", FortschrittSetzen(0.5, null))
        server.erreichbar = true
        speicher.abgleichen()
        assertEquals(listOf("b1"), server.gesendet.map { it.first })
        assertTrue(dao.zeilen["K1" to "b0"]!!.offen)
    }

    @Test
    fun zweiterPutScheitertNachZuruecksetzen() = runTest {
        server.staende["b1"] = Fortschritt("b1", 1.0, null, true, 500)
        server.erreichbar = false
        jetzt = 2000
        speicher.schreiben("b1", FortschrittSetzen(0.0, null, vonVorn = true), ausdruecklich = true)
        jetzt = 2100
        speicher.schreiben("b1", FortschrittSetzen(0.05, "loc"))
        server.erreichbar = true
        jetzt = 3000
        // Rücksetzen gelingt, dann reisst das Netz.
        server.beimSetzen = { server.erreichbar = false }
        assertFailsWith<ApiFehler.NichtErreichbar> { speicher.abgleichen() }
        assertFalse(server.staende["b1"]!!.fertig)
        val z = zeile()!!
        assertTrue(z.offen)
        assertFalse(z.setzen().vonVorn)
        // Netz zurück: nur noch die Position, kein zweites Rücksetzen.
        server.beimSetzen = {}
        server.erreichbar = true
        jetzt = 4000
        speicher.abgleichen()
        assertEquals(
            listOf("b1" to FortschrittSetzen(0.0, null, vonVorn = true), "b1" to FortschrittSetzen(0.05, "loc")),
            server.gesendet,
        )
        assertEquals(0.05, server.staende["b1"]!!.anteil)
        assertFalse(zeile()!!.offen)
    }
}

private object LiberJsonText {
    fun setzen(anteil: Double) = app.liber.shared.LiberJson.encodeToString(
        FortschrittSetzen.serializer(), FortschrittSetzen(anteil, null),
    )
}
