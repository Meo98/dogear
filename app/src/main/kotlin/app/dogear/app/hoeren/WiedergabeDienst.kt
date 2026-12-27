package app.dogear.app.hoeren

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.dogear.app.App
import app.dogear.app.MainActivity
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.Sitzung
import app.dogear.shared.DogearJson
import app.dogear.shared.HoerbuchInhalt
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import kotlin.coroutines.cancellation.CancellationException

/** Eigener Befehl der App an den Dienst: Hörbuch laden und abspielen. */
internal const val AKTION_STARTEN = "app.dogear.hoeren.STARTEN"

// Schlüssel im Befehl und in den Session-Extras (Dienst → WiedergabeVerbindung).
internal const val EXTRA_BUCH = "buchId"
internal const val EXTRA_TITEL = "titel"
internal const val EXTRA_AUTOR = "autor"
internal const val EXTRA_INHALT = "inhalt"
internal const val EXTRA_FEHLER = "fehler"

private const val SPRUNG_MS = 30_000L
private const val POSITION_TAKT_MS = 1_000L

/**
 * true, wenn [url] zum Dogear-Server [serverUrl] gehört (gleiches Schema, Host, Port und
 * darunterliegender Pfad). Nur dorthin darf das Token gehen.
 */
internal fun istEigenerServer(url: String, serverUrl: String): Boolean {
    val u = url.toHttpUrlOrNull() ?: return false
    val s = serverUrl.trim().toHttpUrlOrNull() ?: return false
    if (u.scheme != s.scheme || u.host != s.host || u.port != s.port) return false
    val basis = s.encodedPath.trimEnd('/') + "/"
    return u.encodedPath.startsWith(basis) || u.encodedPath == basis.trimEnd('/')
}

/** Setzt den Bearer-Header nur für Anfragen an den eigenen Server; das Token wird nie geloggt. */
private class EigenerServerAuth(private val sitzung: Sitzung) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val anfrage = chain.request()
        // Läuft auf einem Lade-Thread des Players, nicht auf dem Hauptthread.
        val z = runBlocking { sitzung.zustand.first() }
        if (z == null || !istEigenerServer(anfrage.url.toString(), z.serverUrl)) return chain.proceed(anfrage)
        return chain.proceed(anfrage.newBuilder().header("Authorization", "Bearer ${z.token}").build())
    }
}

/** Das geladene Hörbuch mit seiner Zeitachse und dem Fortschritts-Speicherer. */
private class GeladenesBuch(
    val id: String,
    val titel: String,
    val autor: String?,
    val inhalt: HoerbuchInhalt,
    val zeitachse: Zeitachse,
    val fortschritt: HoerFortschritt,
)

/**
 * Spielt Hörbücher im Hintergrund ab (Sperrbildschirm, Kopfhörer, Benachrichtigung über
 * Media3). Die Spuren eines Buchs bilden eine Playlist; die Oberfläche spricht über
 * [WiedergabeVerbindung] mit dem Dienst.
 */
@OptIn(UnstableApi::class)
class WiedergabeDienst : MediaSessionService() {
    private lateinit var app: App
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null

    private val dienstScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Eigener Scope fürs Speichern: wird mit dem Dienst nicht abgebrochen, damit die letzte Position ankommt. */
    private val speicherScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var buch: GeladenesBuch? = null
    private var fehler: String? = null
    private var ladeJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        app = application as App
        val http = OkHttpClient.Builder().addInterceptor(EigenerServerAuth(app.sitzung)).build()
        val quelle = OkHttpDataSource.Factory(http)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(quelle))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(SPRUNG_MS)
            .setSeekForwardIncrementMs(SPRUNG_MS)
            .build()
        player.addListener(Beobachter())
        val oeffnen = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setCallback(Rueckrufe())
            // Cover über dieselbe Quelle, damit auch dort der Header nur zum eigenen Server geht.
            .setBitmapLoader(CacheBitmapLoader(DataSourceBitmapLoader.Builder(this).setDataSourceFactory(quelle).build()))
            .setSessionActivity(oeffnen)
            .build()
        dienstScope.launch {
            while (isActive) {
                delay(POSITION_TAKT_MS)
                positionMelden()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // App weggewischt: sofort speichern; läuft nichts, beendet sich der Dienst (Media3-Standard).
        positionMelden()
        buch?.fortschritt?.beenden()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        positionMelden()
        buch?.fortschritt?.beenden()
        session?.release()
        session = null
        player.release()
        dienstScope.cancel()
        super.onDestroy()
    }

    private fun positionMelden() {
        val b = buch ?: return
        if (player.mediaItemCount == 0) return
        val sekunden = b.zeitachse.zuGesamt(player.currentMediaItemIndex, player.currentPosition)
        b.fortschritt.position(sekunden, b.zeitachse.dauer, player.isPlaying)
    }

    private fun starten(buchId: String) {
        val b = buch
        if (b != null && b.id == buchId && player.mediaItemCount > 0) {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
            return
        }
        ladeJob?.cancel()
        ladeJob = dienstScope.launch {
            try {
                laden(buchId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                // 401 hat die ServerApi schon abgemeldet.
                fehlerSetzen(e.message ?: "Server nicht erreichbar")
            }
        }
    }

    private suspend fun laden(buchId: String) {
        val api = app.api
        val inhalt = api.hoerbuch(buchId)
        val detail = api.buch(buchId)
        val stand = try {
            api.fortschritt(buchId)
        } catch (e: ApiFehler.AnmeldungAbgelaufen) {
            throw e
        } catch (e: ApiFehler) {
            // Ohne Position lässt sich trotzdem hören.
            null
        }
        if (inhalt.spuren.isEmpty()) {
            fehlerSetzen("Keine Audiodateien")
            return
        }
        val cover = android.net.Uri.parse(api.coverUrl(buchId))
        val metadaten = MediaMetadata.Builder()
            .setTitle(detail.kurz.titel)
            .setArtist(detail.kurz.autor)
            .setAlbumTitle(detail.kurz.titel)
            .setArtworkUri(cover)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
            .build()
        val eintraege = inhalt.spuren.map { spur ->
            MediaItem.Builder()
                .setMediaId("$buchId/${spur.index}")
                .setUri(api.spurUrl(buchId, spur.index))
                .setMimeType(spur.mime)
                .setMediaMetadata(metadaten)
                .build()
        }
        val achse = Zeitachse(inhalt.spuren, inhalt.kapitel)
        // Fertig gehörte Bücher beginnen von vorn.
        val start = stand?.takeUnless { it.fertig }?.sekunden ?: 0.0

        // Das bisherige Buch zuerst sichern.
        positionMelden()
        buch?.fortschritt?.beenden()
        buch = GeladenesBuch(
            id = buchId,
            titel = detail.kurz.titel,
            autor = detail.kurz.autor,
            inhalt = inhalt,
            zeitachse = achse,
            fortschritt = HoerFortschritt(
                speichern = { api.fortschrittSetzen(buchId, it) },
                uhr = SystemClock::elapsedRealtime,
                scope = speicherScope,
            ),
        )
        fehler = null
        extrasSenden()
        val (spur, ms) = achse.zuSpur(start)
        player.setMediaItems(eintraege, spur, ms)
        player.prepare()
        player.play()
    }

    private fun fehlerSetzen(text: String?) {
        if (fehler == text) return
        fehler = text
        extrasSenden()
    }

    private fun extras(): Bundle = Bundle().apply {
        buch?.let {
            putString(EXTRA_BUCH, it.id)
            putString(EXTRA_TITEL, it.titel)
            putString(EXTRA_AUTOR, it.autor)
            putString(EXTRA_INHALT, DogearJson.encodeToString(HoerbuchInhalt.serializer(), it.inhalt))
        }
        putString(EXTRA_FEHLER, fehler)
    }

    private fun extrasSenden() {
        session?.setSessionExtras(extras())
    }

    private inner class Beobachter : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                positionMelden()
                buch?.fortschritt?.pause()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                positionMelden()
                buch?.fortschritt?.sprung()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> fehlerSetzen(null)
                Player.STATE_ENDED -> buch?.let {
                    // Ende der letzten Spur: fertig, unabhängig von kleinen Dauer-Abweichungen.
                    it.fortschritt.position(it.zeitachse.dauer, it.zeitachse.dauer, laeuft = false)
                    it.fortschritt.pause()
                }
                else -> Unit
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // Playlist geleert (Stopp): kein Buch mehr geladen.
            if (player.mediaItemCount == 0 && buch != null) {
                buch = null
                extrasSenden()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            positionMelden()
            fehlerSetzen(fehlerText(error))
            if (anmeldungAbgelaufen(error)) {
                // Kein erneuter Versuch: stoppen und zur Anmeldung.
                player.stop()
                dienstScope.launch { app.sitzung.abmelden() }
            }
        }
    }

    private inner class Rueckrufe : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // Den eigenen Lade-Befehl dürfen nur Controller dieser App senden.
            val befehle = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply {
                if (controller.packageName == packageName) add(SessionCommand(AKTION_STARTEN, Bundle.EMPTY))
            }.build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(befehle)
                .setSessionExtras(extras())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction != AKTION_STARTEN) {
                return super.onCustomCommand(session, controller, customCommand, args)
            }
            val id = args.getString(EXTRA_BUCH)
                ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            starten(id)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }
}
