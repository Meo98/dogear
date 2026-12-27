package app.dogear.app.hoeren

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/** Die 401-Antwort in der Ursachenkette von [e], falls vorhanden. */
private fun antwort401(e: Throwable?): HttpDataSource.InvalidResponseCodeException? =
    generateSequence(e) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull { it.responseCode == 401 }

/** true, wenn eine Spur mit 401 abgelehnt wurde: Wiedergabe stoppt, kein neuer Versuch. */
fun anmeldungAbgelaufen(e: PlaybackException): Boolean = antwort401(e.cause) != null

/**
 * true, wenn die 401-Antwort vom eigenen Server [serverUrl] kam; nur dann wird abgemeldet.
 * Ein 401 einer fremden Adresse sagt nichts über die Dogear-Sitzung.
 */
fun sitzungAbgelaufen(e: PlaybackException, serverUrl: String?): Boolean {
    val antwort = antwort401(e.cause) ?: return false
    return serverUrl != null && istEigenerServer(antwort.dataSpec.uri.toString(), serverUrl)
}

/** Meldung für die Oberfläche zu einem Wiedergabefehler. */
fun fehlerText(e: PlaybackException): String = when {
    anmeldungAbgelaufen(e) -> "Anmeldung abgelaufen"
    // 2000–2999: Ein-/Ausgabe (Netz weg, Zeitüberschreitung, HTTP-Fehler, ...)
    e.errorCode in 2000..2999 -> "Server nicht erreichbar"
    else -> "Wiedergabe nicht möglich"
}

/** Wie der Media3-Standard, aber 401 wird nicht wiederholt: der Fehler soll sofort ankommen. */
@OptIn(UnstableApi::class)
class SpurLadeFehlerPolitik : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (antwort401(loadErrorInfo.exception) != null) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}
