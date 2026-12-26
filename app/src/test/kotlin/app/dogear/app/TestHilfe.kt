package app.dogear.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File

/** Gemeinsame Bausteine der ViewModel-Tests: angemeldete Sitzung und Api über MockEngine. */
fun testApi(handler: MockRequestHandler): ServerApi {
    val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
    val sitzung = Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
    runBlocking { sitzung.speichern("https://x.test", "TOKEN", "leser") }
    return ServerApi(neuerHttpClient(MockEngine(handler)), sitzung)
}

fun testBuch(nr: Int, format: BuchFormat = BuchFormat.EPUB) = BuchKurz(
    id = "b$nr", titel = "Buch $nr", autor = null, reihe = null,
    format = format, hinzugefuegt = nr.toLong(), fortschritt = null,
)
