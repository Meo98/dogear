package app.dogear.app.daten.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.lokal.LokalerStand
import app.dogear.app.daten.lokal.StandDao
import app.dogear.app.daten.neuerHttpClient
import app.dogear.shared.FortschrittSetzen
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Speicher über die echte [ServerApi]: ein Gateway-Fehler (Proxy erreicht den Server nicht) gilt als offline. */
class FortschrittUeberApiTest {
    private class Dao : StandDao {
        val zeilen = mutableMapOf<Pair<String, String>, LokalerStand>()
        override suspend fun holen(konto: String, buchId: String) = zeilen[konto to buchId]
        override suspend fun offene(konto: String) = zeilen.values.filter { it.konto == konto && it.offen }
        override suspend fun speichern(s: LokalerStand) {
            zeilen[s.konto to s.buchId] = s
        }
    }

    private val dao = Dao()
    private var anstoesse = 0

    private suspend fun speicher(status: HttpStatusCode): FortschrittSpeicher {
        val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
        val s = Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
        s.speichern("https://x.test", "TOKEN", "leser")
        val api = ServerApi(neuerHttpClient(MockEngine { respond("<html>Bad Gateway</html>", status) }), s)
        return FortschrittSpeicher(api, dao, { "K1" }, { 1000L }, { anstoesse++ })
    }

    @Test
    fun `schreiben bei 502 503 504 bleibt offen`() = runBlocking {
        for (status in listOf(HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable, HttpStatusCode.GatewayTimeout)) {
            dao.zeilen.clear()
            speicher(status).schreiben("b1", FortschrittSetzen(0.4, "loc"))
            val z = assertNotNull(dao.zeilen["K1" to "b1"], "$status")
            assertTrue(z.offen, "$status")
            assertEquals(0.4, z.alsFortschritt().anteil)
        }
        assertEquals(3, anstoesse)
    }

    @Test
    fun `lesen bei 502 liefert lokale zeile und vergleicht`() = runBlocking {
        dao.speichern(LokalerStand("K1", "b1", """{"anteil":0.3,"locator":null}""", 500, false, false, null))
        val f = assertNotNull(speicher(HttpStatusCode.BadGateway).lesen("b1"))
        assertEquals(0.3, f.anteil)
        assertTrue(dao.zeilen["K1" to "b1"]!!.vergleichen)
    }
}
