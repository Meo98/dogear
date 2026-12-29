package app.liber.app.anmelden

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.BuildConfig
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.daten.Sitzung
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AnmeldenZustand(
    val serverUrl: String = BuildConfig.STANDARD_SERVER,
    val benutzer: String = "",
    val passwort: String = "",
    val laeuft: Boolean = false,
    val meldung: String? = null,
)

/**
 * Text zu einem Anmeldefehler; bei 429 mit `Retry-After` die Wartezeit in ganzen Minuten (aufgerundet, mindestens 1),
 * sonst die Meldung des Servers (wie `fehlerText` in `Anmelden.svelte`).
 */
internal fun fehlerText(e: ApiFehler): String? {
    val warten = (e as? ApiFehler.Server)?.takeIf { it.status == 429 }?.retryAfterS
    if (warten != null) return "Zu viele Versuche – bitte in ${maxOf(1L, (warten + 59) / 60)} min noch einmal"
    return e.message
}

class AnmeldenViewModel(private val api: ServerApi, private val sitzung: Sitzung) : ViewModel() {
    private val _zustand = MutableStateFlow(AnmeldenZustand())
    val zustand: StateFlow<AnmeldenZustand> = _zustand.asStateFlow()

    init {
        // Nach dem Abmelden die bisherige Adresse vorbelegen, solange noch nichts eingetippt ist.
        viewModelScope.launch {
            val letzter = sitzung.letzterServer.first() ?: return@launch
            _zustand.update { if (it.serverUrl == BuildConfig.STANDARD_SERVER) it.copy(serverUrl = letzter) else it }
        }
    }

    fun serverUrl(w: String) = _zustand.update { it.copy(serverUrl = w, meldung = null) }
    fun benutzer(w: String) = _zustand.update { it.copy(benutzer = w, meldung = null) }
    fun passwort(w: String) = _zustand.update { it.copy(passwort = w, meldung = null) }

    fun anmelden() {
        val z = _zustand.value
        if (z.laeuft) return
        if (z.serverUrl.isBlank() || z.benutzer.isBlank() || z.passwort.isEmpty()) {
            _zustand.update { it.copy(meldung = "Bitte alle Felder ausfüllen") }
            return
        }
        _zustand.update { it.copy(laeuft = true, meldung = null) }
        viewModelScope.launch {
            try {
                val antwort = api.anmelden(z.serverUrl, z.benutzer.trim(), z.passwort)
                sitzung.speichern(z.serverUrl.trim().trimEnd('/'), antwort.token, antwort.benutzer)
                _zustand.update { it.copy(laeuft = false, passwort = "") }
            } catch (e: ApiFehler) {
                _zustand.update { it.copy(laeuft = false, meldung = fehlerText(e)) }
            }
        }
    }

    class Fabrik(private val api: ServerApi, private val sitzung: Sitzung) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AnmeldenViewModel(api, sitzung) as T
    }
}
