package app.dogear.app.start

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchKurz
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class StartDaten(
    val weiter: List<BuchKurz>,
    val neu: List<BuchKurz>,
    val alle: List<BuchKurz>,
)

class StartViewModel(private val api: ServerApi) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<StartDaten>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<StartDaten>> = _zustand.asStateFlow()

    init { laden() }

    fun nochmals() {
        _zustand.value = Laden.Laeuft
        laden()
    }

    /**
     * Stilles Neuladen, z. B. nach der Rückkehr vom Leser: die alte Anzeige bleibt stehen, bis
     * die neuen Daten da sind; ein Fehler ersetzt sie nicht. Läuft schon ein Laden, passiert nichts.
     */
    fun aktualisieren() {
        if (_zustand.value is Laden.Laeuft) return
        viewModelScope.launch {
            val neu = ladeAls { holen() }
            if (neu is Laden.Fertig) _zustand.value = neu
        }
    }

    private suspend fun holen(): StartDaten {
        val weiter = api.weiter()
        val alle = api.bibliothek("alle")
        return StartDaten(weiter, alle.sortedByDescending { it.hinzugefuegt }.take(10), alle)
    }

    private fun laden() {
        viewModelScope.launch { _zustand.value = ladeAls { holen() } }
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = StartViewModel(api) as T
    }
}
