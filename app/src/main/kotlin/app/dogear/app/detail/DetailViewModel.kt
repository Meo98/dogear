package app.dogear.app.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchDetail
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class DetailViewModel(private val api: ServerApi, private val id: String) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<BuchDetail>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<BuchDetail>> = _zustand.asStateFlow()

    private var auftrag: Job? = null

    init { laden() }

    fun nochmals() {
        _zustand.value = Laden.Laeuft
        laden()
    }

    /** Stilles Neuladen nach dem Lesen (Fortschritt, «Weiterlesen»). */
    fun aktualisieren() {
        if (_zustand.value is Laden.Laeuft) return
        auftrag?.cancel()
        auftrag = viewModelScope.launch {
            val neu = ladeAls { api.buch(id) }
            if (neu is Laden.Fertig) _zustand.value = neu
        }
    }

    private fun laden() {
        viewModelScope.launch { _zustand.value = ladeAls { api.buch(id) } }
    }

    class Fabrik(private val api: ServerApi, private val id: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = DetailViewModel(api, id) as T
    }
}
