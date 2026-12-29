package app.liber.app.daten.sync

import app.liber.app.daten.ServerApi
import app.liber.app.daten.Sitzung
import app.liber.app.daten.Uhrversatz
import app.liber.app.daten.lokal.LokalerStand
import app.liber.app.daten.neuerHttpClient
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.LiberJson
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** Uhrversatz zwischen Handy und Server im Offline-Abgleich (Entscheid 11). */
class UhrversatzTest {
    private val stunde = 3_600_000L
    private val minute = 60_000L

    /** Serverstand zur Serverzeit 10:00. */
    private val serverZeit = Instant.parse("2026-12-29T10:00:00Z").toEpochMilli()

    private fun server(anteil: Double = 0.8) = Fortschritt("b1", anteil, null, false, serverZeit)

    private fun zeile(f: FortschrittSetzen, seit: Long?) = LokalerStand(
        konto = "k", buchId = "b1", fortschritt = LiberJson.encodeToString(FortschrittSetzen.serializer(), f),
        zeit = seit ?: 0, offen = true, vergleichen = true, ausdruecklichSeit = seit,
    )

    private val vonVorn = FortschrittSetzen(0.0, null, vonVorn = true)

    @Test
    fun handyEineStundeNach() {
        // Serveruhr 1 h vor (Versatz +1 h). «Von vorn» 5 min nach dem Serverstand: Handyuhr zeigt 09:05.
        val z = zeile(vonVorn, serverZeit + 5 * minute - stunde)
        assertEquals(SyncEntscheid.Senden, syncEntscheid(z, server(), versatzMs = stunde))
        assertEquals(SyncEntscheid.Verwerfen(server()), syncEntscheid(z, server()))
    }

    @Test
    fun handyEineStundeVor() {
        // Handyuhr 1 h vor (Versatz −1 h). Aktion 5 min vor dem Serverstand: Handyuhr zeigt 10:55.
        val z = zeile(vonVorn, serverZeit - 5 * minute + stunde)
        assertEquals(SyncEntscheid.Verwerfen(server()), syncEntscheid(z, server(), versatzMs = -stunde))
        assertEquals(SyncEntscheid.Senden, syncEntscheid(z, server()))
    }

    @Test
    fun weitererStandUhrfrei() {
        // Ohne ausdrückliche Aktion zählt nur, wer weiter ist; die Uhr spielt keine Rolle.
        val weiter = zeile(FortschrittSetzen(0.9, null), seit = null)
        val zurueck = zeile(FortschrittSetzen(0.5, null), seit = null)
        for (v in listOf(-stunde, 0L, stunde)) {
            assertEquals(SyncEntscheid.Senden, syncEntscheid(weiter, server(), versatzMs = v), "Versatz $v")
            assertEquals(SyncEntscheid.Verwerfen(server()), syncEntscheid(zurueck, server(), versatzMs = v), "Versatz $v")
        }
    }

    @Test
    fun dateHeaderMerken() {
        val u = Uhrversatz()
        val neunUhr = Instant.parse("2026-12-29T09:00:00Z").toEpochMilli()
        assertEquals(0L, u.ms("https://a.test"))
        u.merken("https://a.test", "Tue, 29 Dec 2026 10:00:00 GMT", neunUhr)
        assertEquals(stunde, u.ms("https://a.test"))
        // Kaputter, fehlender oder unplausibler (> 24 h) Header: alter Wert bleibt.
        u.merken("https://a.test", "gestern um drei", neunUhr)
        u.merken("https://a.test", null, neunUhr)
        u.merken("https://a.test", "Thu, 31 Dec 2026 10:00:00 GMT", neunUhr)
        assertEquals(stunde, u.ms("https://a.test"))
        // Gleiche Adresse mit Schrägstrich am Ende zählt als derselbe Server.
        assertEquals(stunde, u.ms("https://a.test/"))
    }

    @Test
    fun jeServerGetrennt() {
        val u = Uhrversatz()
        val neunUhr = Instant.parse("2026-12-29T09:00:00Z").toEpochMilli()
        u.merken("https://a.test", "Tue, 29 Dec 2026 10:00:00 GMT", neunUhr)
        assertEquals(stunde, u.ms("https://a.test"))
        assertEquals(0L, u.ms("https://b.test"))
    }

    @Test
    fun serverApiMerktAusErfolgreicherAntwort() = runBlocking {
        val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
        val s = Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
        s.speichern("https://x.test/", "TOKEN", "leser")
        var status = HttpStatusCode.OK
        var datum = "Tue, 29 Dec 2026 10:00:00 GMT"
        val engine = MockEngine {
            respond("[]", status, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.Date to listOf(datum)))
        }
        val u = Uhrversatz()
        val api = ServerApi(neuerHttpClient(engine), s, u) { Instant.parse("2026-12-29T09:00:00Z").toEpochMilli() }
        api.weiter()
        assertEquals(stunde, u.ms("https://x.test"))
        // Eine Fehlerantwort zählt nicht.
        status = HttpStatusCode.InternalServerError
        datum = "Tue, 29 Dec 2026 11:00:00 GMT"
        runCatching { api.weiter() }
        assertEquals(stunde, u.ms("https://x.test"))
    }
}
