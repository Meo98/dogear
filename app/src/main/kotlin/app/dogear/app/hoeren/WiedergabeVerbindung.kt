package app.dogear.app.hoeren

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import app.dogear.shared.DogearJson
import app.dogear.shared.HoerbuchInhalt
import app.dogear.shared.Kapitel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

private const val ABFRAGE_TAKT_MS = 500L

/** Längste Wartezeit von [WiedergabeVerbindung.stoppenUndSichern] auf den Dienst (Dienst selbst ~2 s). */
private const val SICHERN_WARTEN_MS = 3_000L

/** Was die Oberfläche über die laufende Wiedergabe wissen muss; Zeiten in Sekunden ab Buchanfang. */
data class WiedergabeZustand(
    val buchId: String? = null,
    val titel: String = "",
    val autor: String? = null,
    val laeuft: Boolean = false,
    val sekunden: Double = 0.0,
    val dauer: Double = 0.0,
    val kapitel: List<Kapitel> = emptyList(),
    val tempo: Float = 1f,
    val fehler: String? = null,
)

/** Was «Nochmals» tut. */
internal sealed interface Nochmals {
    data class Starten(val buchId: String) : Nochmals
    data object AbspielenPause : Nochmals
}

/**
 * Ist ein anderes Buch geladen als das, dessen Start fehlschlug, wird das fehlgeschlagene neu
 * gestartet (nicht das laufende pausiert); sonst wie ▶.
 */
internal fun nochmalsAktion(geladen: String?, zuletztGestartet: String?): Nochmals =
    if (zuletztGestartet != null && geladen != zuletztGestartet) Nochmals.Starten(zuletztGestartet) else Nochmals.AbspielenPause

/**
 * Verbindung der Oberfläche zum [WiedergabeDienst] über einen Media3-[MediaController].
 * Verbindet beim ersten Befehl oder bei [verbinden]; alle Befehle laufen auf dem Hauptthread.
 */
@OptIn(UnstableApi::class)
class WiedergabeVerbindung(context: Context) {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _zustand = MutableStateFlow(WiedergabeZustand())
    val zustand: StateFlow<WiedergabeZustand> = _zustand.asStateFlow()

    private var controller: Deferred<MediaController>? = null
    private var zeitachse: Zeitachse? = null
    private var abfrage: Job? = null

    /** Spielt gerade; eigener Flow, damit das Mitlesen nicht als Beobachter von [zustand] zählt. */
    private val spielt = MutableStateFlow(false)

    /** Stellt die Verbindung her (idempotent), z. B. damit der Mini-Player eine laufende Wiedergabe zeigt. */
    fun verbinden() {
        mit { }
    }

    /** Zuletzt gestartetes Buch, damit «Nochmals» es nach einem Ladefehler neu laden kann. */
    private var zuletztGestartet: String? = null

    fun starten(buchId: String) = mit { c ->
        zuletztGestartet = buchId
        val args = Bundle().apply { putString(EXTRA_BUCH, buchId) }
        c.sendCustomCommand(SessionCommand(AKTION_STARTEN, Bundle.EMPTY), args)
    }

    /** Spielt oder pausiert; nach einem Fehler («Nochmals») bereitet es die Wiedergabe neu vor. */
    fun abspielenPause() = mit { c -> Util.handlePlayPauseButtonAction(c) }

    /** «Nochmals» nach einem Fehler: das fehlgeschlagene Buch neu laden, sonst wie ▶. */
    fun nochmals() {
        when (val a = nochmalsAktion(_zustand.value.buchId, zuletztGestartet)) {
            is Nochmals.Starten -> starten(a.buchId)
            Nochmals.AbspielenPause -> abspielenPause()
        }
    }

    /** Springt an [sekunden] ab Buchanfang, auch über Spurgrenzen. */
    fun springen(sekunden: Double) = mit { c -> springenMit(c, sekunden) }

    fun vor30() = mit { c -> springenMit(c, aktuelleSekunden(c) + 30) }

    fun zurueck30() = mit { c -> springenMit(c, aktuelleSekunden(c) - 30) }

    fun tempo(f: Float) = mit { c -> c.setPlaybackSpeed(f) }

    /** Springt an den Anfang von Kapitel [index]. */
    fun kapitel(index: Int) = mit { c ->
        val k = zeitachse?.kapitel?.getOrNull(index) ?: return@mit
        springenMit(c, k.start)
    }

    /** Pausiert (anders als [abspielenPause] nie ein Start), z. B. für den Schlaftimer. */
    fun pausieren() = mit { c -> c.pause() }

    fun lautstaerke(f: Float) = mit { c -> c.volume = f.coerceIn(0f, 1f) }

    /** Hält an und leert die Playlist; der Dienst speichert die Position beim Anhalten. */
    fun stoppen() = mit { c ->
        c.pause()
        c.stop()
        c.clearMediaItems()
    }

    /**
     * Wie [stoppen], kehrt aber erst zurück, wenn der Dienst die letzte Position gespeichert hat
     * (höchstens ~2 s; ohne Verbindung sofort). Vor dem Zurücksetzen des Fortschritts nötig.
     * Antwortet der Dienst nicht, gibt der Aufrufer nach [SICHERN_WARTEN_MS] trotzdem auf.
     */
    suspend fun stoppenUndSichern() {
        try {
            withTimeoutOrNull(SICHERN_WARTEN_MS) {
                val c = verbindung().await()
                c.sendCustomCommand(SessionCommand(AKTION_STOPPEN_SICHERN, Bundle.EMPTY), Bundle.EMPTY).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keine Verbindung: es läuft nichts, das noch speichern könnte.
        }
    }

    private fun springenMit(c: MediaController, sekunden: Double) {
        val a = zeitachse ?: return
        val (spur, ms) = a.zuSpur(sekunden)
        c.seekTo(spur, ms)
    }

    private fun aktuelleSekunden(c: MediaController): Double =
        zeitachse?.zuGesamt(c.currentMediaItemIndex, c.currentPosition) ?: 0.0

    private fun mit(block: (MediaController) -> Unit) {
        scope.launch {
            val c = try {
                verbindung().await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                controller = null
                _zustand.update { it.copy(fehler = "Wiedergabe nicht möglich") }
                return@launch
            }
            block(c)
        }
    }

    private fun verbindung(): Deferred<MediaController> = controller ?: scope.async {
        val token = SessionToken(context, ComponentName(context, WiedergabeDienst::class.java))
        val c = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) = extrasLesen(extras)

                override fun onDisconnected(controller: MediaController) {
                    abfrage?.cancel()
                    abfrage = null
                    spielt.value = false
                    this@WiedergabeVerbindung.controller = null
                    zeitachse = null
                    _zustand.value = WiedergabeZustand()
                }
            })
            .buildAsync()
            .await()
        c.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = aktualisieren(c)
        })
        extrasLesen(c.sessionExtras)
        aktualisieren(c)
        abfrage?.cancel()
        abfrage = scope.launch {
            // Die Position läuft ohne Ereignisse weiter: nachführen, aber nur solange etwas
            // spielt oder die Oberfläche den Zustand beobachtet.
            combine(spielt, _zustand.subscriptionCount.map { it > 0 }) { a, b -> a || b }
                .distinctUntilChanged()
                .collectLatest { noetig ->
                    while (noetig && isActive && c.isConnected) {
                        delay(ABFRAGE_TAKT_MS)
                        aktualisieren(c)
                    }
                }
        }
        c
    }.also { controller = it }

    private fun extrasLesen(extras: Bundle) {
        val fehler = extras.getString(EXTRA_FEHLER)
        val buchId = extras.getString(EXTRA_BUCH)
        val inhalt = extras.getString(EXTRA_INHALT)?.let {
            try {
                DogearJson.decodeFromString(HoerbuchInhalt.serializer(), it)
            } catch (e: Exception) {
                null
            }
        }
        if (buchId == null || inhalt == null) {
            zeitachse = null
            _zustand.update { WiedergabeZustand(tempo = it.tempo, fehler = fehler) }
            return
        }
        val achse = Zeitachse(inhalt.spuren, inhalt.kapitel)
        zeitachse = achse
        _zustand.update {
            it.copy(
                buchId = buchId,
                titel = extras.getString(EXTRA_TITEL).orEmpty(),
                autor = extras.getString(EXTRA_AUTOR),
                dauer = achse.dauer,
                kapitel = inhalt.kapitel,
                fehler = fehler,
            )
        }
    }

    private fun aktualisieren(c: MediaController) {
        spielt.value = c.isPlaying
        val a = zeitachse
        _zustand.update {
            it.copy(
                laeuft = !Util.shouldShowPlayButton(c),
                sekunden = if (a != null && c.mediaItemCount > 0) a.zuGesamt(c.currentMediaItemIndex, c.currentPosition) else it.sekunden,
                tempo = c.playbackParameters.speed,
            )
        }
    }
}
