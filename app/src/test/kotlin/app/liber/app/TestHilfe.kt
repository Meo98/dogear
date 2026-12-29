package app.liber.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ServerApi
import app.liber.app.daten.Sitzung
import app.liber.app.daten.neuerHttpClient
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import java.io.File

/** Gemeinsame Bausteine der ViewModel-Tests: angemeldete Sitzung und Api über MockEngine. */
fun testApi(handler: MockRequestHandler): ServerApi = testApi(testSitzung(), handler)

/** Wie [testApi], aber mit einer Sitzung, die der Test selbst prüfen kann (z. B. nach dem Abmelden). */
fun testApi(sitzung: Sitzung, handler: MockRequestHandler): ServerApi =
    ServerApi(neuerHttpClient(MockEngine(handler)), sitzung)

/** Angemeldete Sitzung (`https://x.test`, Token `TOKEN`, Benutzer `leser`) in einer eigenen Temp-Datei. */
fun testSitzung(): Sitzung {
    val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
    val sitzung = Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
    runBlocking { sitzung.speichern("https://x.test", "TOKEN", "leser") }
    return sitzung
}

fun testBuch(nr: Int, format: BuchFormat = BuchFormat.EPUB) = BuchKurz(
    id = "b$nr", titel = "Buch $nr", autor = null, reihe = null,
    format = format, hinzugefuegt = nr.toLong(), fortschritt = null,
)

/**
 * Für @AfterTest: erst alle Coroutines der [viewModels] beenden und abwarten, dann resetMain. Sonst kehrt
 * ein noch laufender Aufruf (z. B. withContext(IO) im HTTP-Client) nach resetMain auf Dispatchers.Main
 * zurück, und «Dispatchers.Main is used concurrently with setting it» bzw. «… accessed after
 * Dispatchers.resetMain()» trifft diesen oder einen späteren Test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun beendenUndMainZuruecksetzen(viewModels: List<ViewModel>) {
    runBlocking { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
    Dispatchers.resetMain()
}
