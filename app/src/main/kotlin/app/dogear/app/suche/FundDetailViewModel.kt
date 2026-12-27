package app.dogear.app.suche

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ServerApi

/** Dünne Hülle: gibt dem Fund-Detail ausserhalb der Suche (z. B. vom Start) einen eigenen [Anforderer]. */
class FundDetailViewModel(api: ServerApi) : ViewModel() {
    val anforderer = Anforderer(api, viewModelScope)

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = FundDetailViewModel(api) as T
    }
}
