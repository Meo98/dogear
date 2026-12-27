package app.dogear.app.hoeren

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// PlaybackException und DataSpec brauchen echte Android-Klassen (SystemClock, Uri), darum Robolectric.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WiedergabeFehlerTest {
    private val spec = DataSpec(Uri.parse("https://x.test/api/buch/b1/spur/0"))

    @Test
    fun spur401StopptMitMeldung() {
        val ursache = HttpDataSource.InvalidResponseCodeException(
            401, "Unauthorized", null, emptyMap(), spec, ByteArray(0),
        )
        val e = PlaybackException("Quelle", ursache, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertEquals("Anmeldung abgelaufen", fehlerText(e))
        assertTrue(anmeldungAbgelaufen(e))
    }

    @Test
    fun spur401VonFremdemServerMeldetNichtAb() {
        val ursache = HttpDataSource.InvalidResponseCodeException(
            401, "Unauthorized", null, emptyMap(), spec, ByteArray(0),
        )
        val e = PlaybackException("Quelle", ursache, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertTrue(sitzungAbgelaufen(e, "https://x.test"))
        assertFalse(sitzungAbgelaufen(e, "https://anderer.test"))
        assertFalse(sitzungAbgelaufen(e, null))
    }

    @Test
    fun ladefehler401WirdNichtWiederholt() {
        val politik = SpurLadeFehlerPolitik()
        fun info(fehler: java.io.IOException) = LoadErrorHandlingPolicy.LoadErrorInfo(
            LoadEventInfo(LoadEventInfo.getNewId(), spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), fehler, 1,
        )
        val e401 = HttpDataSource.InvalidResponseCodeException(401, "Unauthorized", null, emptyMap(), spec, ByteArray(0))
        assertEquals(C.TIME_UNSET, politik.getRetryDelayMsFor(info(e401)))
        // Andere Fehler wiederholt der Player wie üblich.
        val e503 = HttpDataSource.InvalidResponseCodeException(503, "Busy", null, emptyMap(), spec, ByteArray(0))
        assertTrue(politik.getRetryDelayMsFor(info(e503)) != C.TIME_UNSET)
        assertTrue(politik.getRetryDelayMsFor(info(IOException("weg"))) != C.TIME_UNSET)
    }

    @Test
    fun netzfehlerWirdMeldung() {
        val ohneNetz = PlaybackException(
            "Quelle",
            HttpDataSource.HttpDataSourceException(
                UnknownHostException("x.test"), spec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            ),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        assertEquals("Server nicht erreichbar", fehlerText(ohneNetz))
        assertFalse(anmeldungAbgelaufen(ohneNetz))

        val zeitUeberschreitung = PlaybackException(
            "Quelle", IOException("timeout"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
        assertEquals("Server nicht erreichbar", fehlerText(zeitUeberschreitung))

        // Andere HTTP-Fehler (z. B. 502 vom Proxy) sind ebenfalls «nicht erreichbar», kein Abmelden.
        val e502 = PlaybackException(
            "Quelle",
            HttpDataSource.InvalidResponseCodeException(502, "Bad Gateway", null, emptyMap(), spec, ByteArray(0)),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
        assertEquals("Server nicht erreichbar", fehlerText(e502))
        assertFalse(anmeldungAbgelaufen(e502))
    }

    @Test
    fun sonstigerFehler() {
        val e = PlaybackException("kaputt", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertEquals("Wiedergabe nicht möglich", fehlerText(e))
        assertFalse(anmeldungAbgelaufen(e))
    }
}
