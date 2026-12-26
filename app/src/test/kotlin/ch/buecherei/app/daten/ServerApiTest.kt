package ch.buecherei.app.daten

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ServerApiTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun sitzung(): Sitzung {
        val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
        return Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
    }

    @Test
    fun `401 meldet ab`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test", "TOKEN", "leser")
        val engine = MockEngine { respond("""{"meldung":"Anmeldung abgelaufen"}""", HttpStatusCode.Unauthorized, json) }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { api.weiter() }
        assertNull(s.zustand.first())
    }

    @Test
    fun `bearer wird gesetzt`() = runBlocking {
        val s = sitzung()
        s.speichern("https://x.test/", "TOKEN", "leser")
        var auth: String? = null
        var url: String? = null
        val engine = MockEngine { req ->
            auth = req.headers[HttpHeaders.Authorization]
            url = req.url.toString()
            respond("[]", HttpStatusCode.OK, json)
        }
        val api = ServerApi(neuerHttpClient(engine), s)

        assertEquals(emptyList(), api.weiter())
        assertEquals("Bearer TOKEN", auth)
        assertEquals("https://x.test/api/weiter", url)
    }
}
