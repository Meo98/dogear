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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.dogear.app.App
import app.dogear.app.MainActivity
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.Sitzung
import app.dogear.shared.DogearJson
import app.dogear.shared.Fortschritt
import app.dogear.shared.HoerbuchInhalt
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import kotlin.coroutines.cancellation.CancellationException

/** Eigener Befehl der App an den Dienst: Hörbuch laden und abspielen. */
internal const val AKTION_STARTEN = "app.dogear.hoeren.STARTEN"

/** Eigener Befehl: anhalten, Playlist leeren und erst antworten, wenn das letzte Speichern durch ist. */
internal const val AKTION_STOPPEN_SICHERN = "app.dogear.hoeren.STOPPEN_SICHERN"

// Schlüssel im Befehl und in den Session-Extras (Dienst → WiedergabeVerbindung).
internal const val EXTRA_BUCH = "buchId"
internal const val EXTRA_TITEL = "titel"
internal const val EXTRA_AUTOR = "autor"
internal const val EXTRA_INHALT = "inhalt"
internal const val EXTRA_FEHLER = "fehler"

private const val SPRUNG_MS = 30_000L
private const val POSITION_TAKT_MS = 1_000L

/** Höchstens so lange wartet der Dienst beim Beenden auf das letzte Speichern. */
private const val ENDE_SPEICHERN_MS = 2_000L

/** Höchstens so lange verzögert die Server-Abfrage ▶ nach einer langen Pause. */
private const val STAND_PRUEFEN_MS = 3_000L

/** Knöpfe für Systemoberflächen (Sperrbildschirm, Benachrichtigung): ±30 s statt Datei-Sprung. */
@OptIn(UnstableApi::class)
private fun sprungKnoepfe(): List<CommandButton> = listOf(
    CommandButton.Builder(CommandButton.ICON_SKIP_BACK_30)
        .setPlayerCommand(Player.COMMAND_SEEK_BACK)
        .setDisplayName("30 s zurück")
        .setSlots(CommandButton.SLOT_BACK)
        .build(),
    CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
        .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
        .setDisplayName("30 s vor")
        .setSlots(CommandButton.SLOT_FORWARD)
        .build(),
)

/** Wer sich mit der Session verbinden darf. */
internal enum class Zugang {
    /** Diese App (gleiche UID), auch Media3s eigener Benachrichtigungs-Controller. */
    EIGEN,

    /** Vom System vertraut (Sperrbildschirm, Bluetooth, Systemoberfläche): nur steuern. */
    VERTRAUT,

    /**
     * Andere Apps, z. B. Medien-Widgets. Media3 hält sie oft für unvertraut, obwohl sie
     * Benachrichtigungszugriff haben (Dogear sieht ihr Paket wegen der Paket-Sichtbarkeit nicht):
     * nur abspielen, anhalten, springen und lesen, was gerade läuft.
     */
    FREMD,
}

internal fun zugang(uid: Int, eigeneUid: Int, vertraut: Boolean): Zugang = when {
    uid == eigeneUid -> Zugang.EIGEN
    vertraut -> Zugang.VERTRAUT
    else -> Zugang.FREMD
}

/** Befehle und Sichtbarkeit der Extras für einen Controller. */
internal class VerbindungsBefehle(
    val sitzung: SessionCommands,
    val spieler: Player.Commands,
    val extrasErlaubt: Boolean,
)

/**
 * Für [Zugang.FREMD]: Weiter/Zurück und Vor/Zurück springen über [HoerSpieler] ±30 s, nie ganze Dateien.
 * Funktion statt Konstante: Player.Commands braucht Android-Klassen, diese Datei laden aber auch reine JVM-Tests.
 */
private fun fremdeSpielerBefehle(): Player.Commands = Player.Commands.Builder().addAll(
    Player.COMMAND_PLAY_PAUSE,
    Player.COMMAND_PREPARE,
    Player.COMMAND_STOP,
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    Player.COMMAND_SEEK_BACK,
    Player.COMMAND_SEEK_FORWARD,
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
    Player.COMMAND_GET_METADATA,
).build()

internal fun verbindungsBefehle(z: Zugang): VerbindungsBefehle = when (z) {
    Zugang.EIGEN -> VerbindungsBefehle(
        sitzung = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            .add(SessionCommand(AKTION_STARTEN, Bundle.EMPTY))
            .add(SessionCommand(AKTION_STOPPEN_SICHERN, Bundle.EMPTY)).build(),
        spieler = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
        extrasErlaubt = true,
    )
    // Vertraute dürfen spielen, pausieren und springen, aber keine eigenen Adressen in die Playlist legen.
    Zugang.VERTRAUT -> VerbindungsBefehle(
        sitzung = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
        spieler = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            .remove(Player.COMMAND_SET_MEDIA_ITEM)
            .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .build(),
        extrasErlaubt = false,
    )
    // Fremde: nur die Liste oben, keine Session-Befehle (auch keine AKTION_*), keine Extras.
    Zugang.FREMD -> VerbindungsBefehle(
        sitzung = SessionCommands.EMPTY,
        spieler = fremdeSpielerBefehle(),
        extrasErlaubt = false,
    )
}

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

    /** Was die Session nach aussen zeigt: [player] mit ±30 s für Systemtasten. */
    private lateinit var spieler: HoerSpieler
    private var session: MediaSession? = null

    private val dienstScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Eigener Scope fürs Speichern: wird mit dem Dienst nicht abgebrochen, damit die letzte Position ankommt. */
    private val speicherScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var buch: GeladenesBuch? = null
    private var fehler: String? = null
    private var ladeJob: Job? = null

    /** Seit wann (elapsedRealtime) angehalten; null = spielt oder frisch geladen. */
    private var pausiertSeit: Long? = null

    /** Läuft gerade: Server-Stand vor ▶ holen. */
    private var pruefJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        app = application as App
        val http = OkHttpClient.Builder().addInterceptor(EigenerServerAuth(app.sitzung)).build()
        // Heruntergeladene Spuren und Cover als Datei (ohne Header), alles andere über OkHttp mit EigenerServerAuth.
        val quelle = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(http))
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(quelle).setLoadErrorHandlingPolicy(SpurLadeFehlerPolitik()))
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
        spieler = HoerSpieler(player, achse = { buch?.zeitachse }, vorAbspielen = ::vorAbspielen, beiPause = { pruefJob?.cancel() })
        val oeffnen = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, spieler)
            .setCallback(Rueckrufe())
            .setMediaButtonPreferences(sprungKnoepfe())
            // Cover über dieselbe Quelle, damit auch dort der Header nur zum eigenen Server geht.
            .setBitmapLoader(CacheBitmapLoader(DataSourceBitmapLoader.Builder(this).setDataSourceFactory(quelle).build()))
            .setSessionActivity(oeffnen)
            .build()
        setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                fehlerSetzen("Wiedergabe konnte nicht im Hintergrund starten – bitte App öffnen")
            }
        })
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
        endeSichern()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        endeSichern()
        session?.release()
        session = null
        player.release()
        dienstScope.cancel()
        super.onDestroy()
    }

    /**
     * Letzte Position sichern und kurz darauf warten. Best effort: höchstens 2 s, danach geht
     * es ohne Bestätigung weiter (Android kann den Prozess ohnehin jederzeit beenden).
     */
    private fun endeSichern() {
        positionMelden()
        val job = buch?.fortschritt?.beenden() ?: return
        runBlocking { withTimeoutOrNull(ENDE_SPEICHERN_MS) { job.join() } }
    }

    private fun positionMelden() {
        val b = buch ?: return
        if (player.mediaItemCount == 0) return
        val sekunden = b.zeitachse.zuGesamt(player.currentMediaItemIndex, player.currentPosition)
        b.fortschritt.position(sekunden, b.zeitachse.dauer, player.isPlaying)
    }

    /** Hält an, leert die Playlist und meldet erst zurück, wenn das letzte Speichern durch ist (höchstens 2 s). */
    private fun stoppenSichern(): ListenableFuture<SessionResult> {
        val antwort = SettableFuture.create<SessionResult>()
        dienstScope.launch {
            val b = buch
            positionMelden()
            player.pause()
            player.stop()
            player.clearMediaItems()
            if (b != null) {
                withTimeoutOrNull(ENDE_SPEICHERN_MS) {
                    b.fortschritt.beenden()?.join()
                    b.fortschritt.abwarten()
                }
            }
            antwort.set(SessionResult(SessionResult.RESULT_SUCCESS))
        }
        return antwort
    }

    private fun starten(buchId: String) {
        val b = buch
        if (b != null && b.id == buchId && player.mediaItemCount > 0) {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            spieler.play()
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

    /** Lädt das Hörbuch: aus einem fertigen Download ohne Netz, sonst vom Server. */
    private suspend fun laden(buchId: String) {
        val api = app.api
        val downloads = app.downloads
        val inhalt = downloads.hoerbuch(buchId) ?: api.hoerbuch(buchId)
        val detail = downloads.detail(buchId) ?: api.buch(buchId)
        if (inhalt.spuren.isEmpty()) {
            fehlerSetzen("Keine Audiodateien")
            return
        }
        val achse = Zeitachse(inhalt.spuren, inhalt.kapitel)
        // Ohne lesbaren Fortschritt nicht abspielen: sonst begänne es bei 0 und überschriebe ihn.
        // Offline liefert der Fortschritt-Speicher den lokalen Stand.
        val start = when (val s = startStand(achse.dauer) { app.fortschritt.lesen(buchId) }) {
            is StartStand.Bei -> s.sekunden
            StartStand.NichtLesbar -> {
                fehlerSetzen("Fortschritt konnte nicht geladen werden")
                return
            }
        }
        val cover = downloads.cover(buchId)?.let { android.net.Uri.fromFile(it) } ?: android.net.Uri.parse(api.coverUrl(buchId))
        val metadaten = MediaMetadata.Builder()
            .setTitle(detail.kurz.titel)
            .setArtist(detail.kurz.autor)
            .setAlbumTitle(detail.kurz.titel)
            .setArtworkUri(cover)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
            .build()
        val eintraege = inhalt.spuren.map { spur ->
            val lokal = downloads.spur(buchId, spur.index)
            MediaItem.Builder()
                .setMediaId("$buchId/${spur.index}")
                .setUri(lokal?.let { android.net.Uri.fromFile(it) } ?: android.net.Uri.parse(api.spurUrl(buchId, spur.index)))
                .setMimeType(spur.mime)
                .setMediaMetadata(metadaten)
                .build()
        }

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
                speichern = { f, ausdruecklich -> app.fortschritt.schreiben(buchId, f, ausdruecklich) },
                uhr = SystemClock::elapsedRealtime,
                scope = speicherScope,
                startSekunden = start,
            ),
        )
        pruefJob?.cancel()
        pausiertSeit = null
        fehler = null
        extrasSenden()
        val (spur, ms) = achse.zuSpur(start)
        player.setMediaItems(eintraege, spur, ms)
        player.prepare()
        player.play()
    }

    /**
     * Vor ▶: War das Buch über eine Minute pausiert, zuerst den Stand über den Fortschritt-Speicher holen
     * (offene Offline-Stände werden dabei zuerst nachgereicht, sonst spränge es auf den alten Server-Stand); wurde
     * anderswo weitergehört (mehr als 5 s anders als eigener Stand und Position), dorthin springen. Schlägt die
     * Abfrage fehl, geht es an der eigenen Position weiter.
     */
    private fun vorAbspielen(abspielen: () -> Unit) {
        val b = buch
        val pausiert = pausiertSeit?.let { SystemClock.elapsedRealtime() - it }
        if (b == null || player.mediaItemCount == 0 || !standPruefen(pausiert)) {
            abspielen()
            return
        }
        if (pruefJob?.isActive == true) return
        pruefJob = dienstScope.launch {
            val server = try {
                withTimeoutOrNull(STAND_PRUEFEN_MS) { app.fortschritt.lesen(b.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (buch !== b) return@launch
            val lokal = b.zeitachse.zuGesamt(player.currentMediaItemIndex, player.currentPosition)
            val ziel = fremdeSekunden(server, b.fortschritt.zuletztGespeichertSek, lokal)
            if (server != null && ziel != null) {
                b.fortschritt.standUebernommen(ziel)
                val (spur, ms) = b.zeitachse.zuSpur(ziel)
                player.seekTo(spur, ms)
            }
            pausiertSeit = null
            abspielen()
        }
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

    /** Extras (Buch, Kapitel, Fehler) gehen nur an Controller dieser App. */
    private fun extrasSenden() {
        val s = session ?: return
        val e = extras()
        for (c in s.connectedControllers) {
            if (c.uid == android.os.Process.myUid()) s.setSessionExtras(c, e)
        }
    }

    private inner class Beobachter : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            pausiertSeit = if (playWhenReady) null else pausiertSeit ?: SystemClock.elapsedRealtime()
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
                val b = buch ?: return
                // Alte und neue Gesamtzeit: ein weiter Sprung zurück (Kapitel) gilt als ausdrücklich.
                val von = b.zeitachse.zuGesamt(oldPosition.mediaItemIndex, oldPosition.positionMs)
                val nach = b.zeitachse.zuGesamt(newPosition.mediaItemIndex, newPosition.positionMs)
                b.fortschritt.sprung(von, nach)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> fehlerSetzen(null)
                Player.STATE_ENDED -> buch?.let {
                    // Ende der letzten Spur: nur hier gilt das Buch als fertig gehört.
                    it.fortschritt.ende(it.zeitachse.dauer)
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
                // Kein erneuter Versuch: stoppen; abmelden nur, wenn der eigene Server abgelehnt hat.
                player.stop()
                dienstScope.launch {
                    val z = app.sitzung.zustand.first()
                    if (sitzungAbgelaufen(error, z?.serverUrl)) app.sitzung.abmelden()
                }
            }
        }
    }

    private inner class Rueckrufe : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // Nach UID, nicht nach Paketname (der ist vom Aufrufer behauptet).
            val z = zugang(controller.uid, android.os.Process.myUid(), controller.isTrusted)
            val befehle = verbindungsBefehle(z)
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(befehle.sitzung)
                .setAvailablePlayerCommands(befehle.spieler)
                .setSessionExtras(if (befehle.extrasErlaubt) extras() else Bundle.EMPTY)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val bekannt = customCommand.customAction == AKTION_STARTEN || customCommand.customAction == AKTION_STOPPEN_SICHERN
            if (!bekannt) {
                return super.onCustomCommand(session, controller, customCommand, args)
            }
            if (controller.uid != android.os.Process.myUid()) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (customCommand.customAction == AKTION_STOPPEN_SICHERN) return stoppenSichern()
            val id = args.getString(EXTRA_BUCH)
                ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            starten(id)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }
}
