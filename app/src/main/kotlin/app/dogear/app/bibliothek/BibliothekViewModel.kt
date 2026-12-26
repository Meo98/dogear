package app.dogear.app.bibliothek

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchKurz
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Filter-Chips; `typ` ist der Abfrageparameter des Servers (`null` = alle). */
enum class BibliothekFilter(val titel: String, val typ: String?) {
    ALLE("Alle", null),
    BUECHER("Bücher", "buecher"),
    HOERBUECHER("Hörbücher", "hoerbuecher"),
}

class BibliothekViewModel(private val api: ServerApi) : ViewModel() {
    private val _filter = MutableStateFlow(BibliothekFilter.ALLE)
    val filter: StateFlow<BibliothekFilter> = _filter.asStateFlow()

    private val _zustand = MutableStateFlow<Laden<List<BuchKurz>>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<List<BuchKurz>>> = _zustand.asStateFlow()

    private var auftrag: Job? = null

    init { laden() }

    fun filter(neu: BibliothekFilter) {
        if (neu == _filter.value) return
        _filter.value = neu
        laden()
    }

    fun nochmals() = laden()

    /** Stilles Neuladen (Rückkehr vom Leser): alte Liste bleibt sichtbar, Fehler ersetzen sie nicht. */
    fun aktualisieren() {
        if (_zustand.value is Laden.Laeuft) return
        val typ = _filter.value.typ
        auftrag?.cancel()
        auftrag = viewModelScope.launch {
            val neu = ladeAls { api.bibliothek(typ) }
            if (neu is Laden.Fertig) _zustand.value = neu
        }
    }

    private fun laden() {
        _zustand.value = Laden.Laeuft
        val typ = _filter.value.typ
        // Ein schneller Filterwechsel darf die Antwort des alten nicht darüberschreiben.
        auftrag?.cancel()
        auftrag = viewModelScope.launch { _zustand.value = ladeAls { api.bibliothek(typ) } }
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = BibliothekViewModel(api) as T
    }
}
