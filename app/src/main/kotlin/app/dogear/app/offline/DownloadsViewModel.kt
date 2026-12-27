package app.dogear.app.offline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.lokal.Download
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Downloads-Seite: alle heruntergeladenen (und ladenden) Bücher, belegter und freier Platz. */
class DownloadsViewModel(private val downloads: DownloadAblage) : ViewModel() {
    /** Neueste zuerst. */
    val eintraege: StateFlow<List<Download>> =
        downloads.alle().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Summe der Grössen in Bytes. */
    val belegt: StateFlow<Long> = downloads.belegt().stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    /** Freier Platz im App-Speicher in Bytes (jedes Mal neu gemessen). */
    fun frei(): Long = downloads.frei()

    fun loeschen(buchId: String): Job = viewModelScope.launch { downloads.loeschen(buchId) }

    class Fabrik(private val downloads: DownloadAblage) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = DownloadsViewModel(downloads) as T
    }
}
