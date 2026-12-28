package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.ui.Laden
import app.liber.shared.EntfernGrund
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsEintrag
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Gleicher Text wie im Web. */
const val SCAN_GESTARTET = "Scan gestartet – neue und fehlende Bücher erscheinen nach einigen Minuten."

/** Hinweis nach einem angestossenen Scan, mit «Neu laden» daneben (wie im Web). */
const val SCAN_LAEUFT = "Scan läuft – Liste in ein paar Sekunden neu laden"

/**
 * Verwaltung: Übersicht laden, Scan anstossen, fehlende und doppelte Einträge nach Rückfrage entfernen.
 * Verhalten wie die Web-Seite «Verwaltung»; der Server prüft jede Aktion mit den ABS-Rechten des Kontos.
 */
class VerwaltungViewModel(private val api: ServerApi) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<VerwaltungUebersicht>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<VerwaltungUebersicht>> = _zustand.asStateFlow()

    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    /** Offene Rückfrage «Eintrag entfernen?». */
    private val _frage = MutableStateFlow<Pair<VerwaltungsEintrag, EntfernGrund>?>(null)
    val frage: StateFlow<Pair<VerwaltungsEintrag, EntfernGrund>?> = _frage.asStateFlow()

    private val _scannt = MutableStateFlow(false)
    val scannt: StateFlow<Boolean> = _scannt.asStateFlow()

    /** Nach einem angestossenen Scan: Hinweis mit «Neu laden», bis die Liste neu geladen wird. */
    private val _scanGestartet = MutableStateFlow(false)
    val scanGestartet: StateFlow<Boolean> = _scanGestartet.asStateFlow()

    /** Ein Entfernen läuft; der Knopf im Dialog ist dann gesperrt. */
    private val _entfernt = MutableStateFlow(false)
    val entfernt: StateFlow<Boolean> = _entfernt.asStateFlow()

    /** Ein 403: ABS hat ein Recht entzogen, die Rechte sind neu zu laden (die Knöpfe verschwinden dann). */
    private val _rechteVeraltet = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val rechteVeraltet: SharedFlow<Unit> = _rechteVeraltet.asSharedFlow()

    private var ladeLauf: Job? = null
    private var gestartet = false

    /**
     * Erstes Laden, erst wenn die Rechte da sind und irgendein Recht besteht (wie im Web; ohne Recht
     * fragt die App die Übersicht gar nicht ab). Weitere Aufrufe tun nichts.
     */
    fun starten() {
        if (gestartet) return
        gestartet = true
        laden()
    }

    fun nochmals() = laden()

    /** Lädt die Übersicht; nur die neueste Antwort zählt. Eine schon gezeigte Liste bleibt bei einem Fehler stehen. */
    private fun laden() {
        gestartet = true
        _scanGestartet.value = false
        ladeLauf?.cancel()
        ladeLauf = viewModelScope.launch {
            try {
                _zustand.value = Laden.Fertig(api.uebersicht())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                val text = aktionsFehler(e, "Laden fehlgeschlagen")
                if (_zustand.value !is Laden.Fertig) _zustand.value = Laden.Fehler(text)
            }
        }
    }

    fun scannen() {
        if (_scannt.value) return
        _scannt.value = true
        viewModelScope.launch {
            try {
                api.scan()
                _meldung.value = SCAN_GESTARTET
                _scanGestartet.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _meldung.value = aktionsFehler(e, "Scan fehlgeschlagen")
            } finally {
                _scannt.value = false
            }
        }
    }

    fun entfernenFragen(e: VerwaltungsEintrag, grund: EntfernGrund) {
        _frage.value = e to grund
    }

    fun abbrechen() {
        _frage.value = null
    }

    /** Entfernt den erfragten Eintrag. Danach (auch nach 409 «geändert» und 404 «schon weg») neu laden. */
    fun bestaetigen() {
        val (e, grund) = _frage.value ?: return
        if (_entfernt.value) return
        _entfernt.value = true
        viewModelScope.launch {
            try {
                api.eintragEntfernen(e.buch.id, grund)
                _frage.value = null
                _meldung.value = "Eintrag entfernt"
                laden()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: ApiFehler) {
                _frage.value = null
                _meldung.value = aktionsFehler(ex, "Entfernen fehlgeschlagen")
                val status = (ex as? ApiFehler.Server)?.status
                if (status == 409 || status == 404) laden()
            } finally {
                _entfernt.value = false
            }
        }
    }

    fun meldungGezeigt() {
        _meldung.value = null
    }

    /** Wie `aktionsFehler` im Web: ein 403 meldet «Keine Berechtigung» und lässt die Rechte neu laden. */
    private fun aktionsFehler(e: ApiFehler, sonst: String): String {
        if (e is ApiFehler.Server && e.status == 403) {
            _rechteVeraltet.tryEmit(Unit)
            return "Keine Berechtigung"
        }
        return e.message?.takeIf { it.isNotEmpty() } ?: sonst
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = VerwaltungViewModel(api) as T
    }
}
