package app.dogear.app.suche

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.Fund
import app.dogear.shared.Suchergebnis
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [entprellung] in Millisekunden: so lange muss die Eingabe ruhen, bevor gesucht wird. */
class SucheViewModel(private val api: ServerApi, private val entprellung: Long = 400) : ViewModel() {
    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text.asStateFlow()

    /** `null` = noch nichts gesucht (leeres Feld). */
    private val _ergebnis = MutableStateFlow<Laden<Suchergebnis>?>(null)
    val ergebnis: StateFlow<Laden<Suchergebnis>?> = _ergebnis.asStateFlow()

    val anforderer = Anforderer(api, viewModelScope)

    /** Fund, dessen Detail gerade offen ist; `null` = Trefferliste. */
    private val _fundOffen = MutableStateFlow<Fund?>(null)
    val fundOffen: StateFlow<Fund?> = _fundOffen.asStateFlow()

    fun fundOeffnen(f: Fund) { _fundOffen.value = f }

    fun fundSchliessen() { _fundOffen.value = null }

    private var suchAuftrag: Job? = null

    fun textAendern(neu: String) {
        _text.value = neu
        suchAuftrag?.cancel()
        if (neu.isBlank()) {
            _ergebnis.value = null
            return
        }
        suchAuftrag = viewModelScope.launch {
            delay(entprellung)
            suchen(neu.trim())
        }
    }

    fun nochmals() {
        val t = _text.value.trim()
        if (t.isEmpty()) return
        suchAuftrag?.cancel()
        suchAuftrag = viewModelScope.launch { suchen(t) }
    }

    private suspend fun suchen(t: String) {
        _ergebnis.value = Laden.Laeuft
        _ergebnis.value = ladeAls { api.suche(t) }
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SucheViewModel(api) as T
    }
}
