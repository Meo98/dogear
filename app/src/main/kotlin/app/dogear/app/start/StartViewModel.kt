package app.dogear.app.start

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.app.offline.DownloadAblage
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException

data class StartDaten(
    val weiter: List<BuchKurz>,
    val neu: List<BuchKurz>,
    val alle: List<BuchKurz>,
)

class StartViewModel(private val api: ServerApi, downloads: DownloadAblage? = null) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<StartDaten>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<StartDaten>> = _zustand.asStateFlow()

    /** Der letzte Ladeversuch scheiterte, weil der Server nicht erreichbar ist. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    /** Fertig heruntergeladene Bücher (für den Start ohne Verbindung), neueste zuerst. */
    val heruntergeladen: StateFlow<List<BuchKurz>> = (downloads?.alle() ?: flowOf(emptyList()))
        .map { liste ->
            liste.filter { it.zustand == DownloadZustand.FERTIG }.mapNotNull {
                try {
                    DogearJson.decodeFromString(BuchDetail.serializer(), it.detail).kurz
                } catch (e: SerializationException) {
                    null
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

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
        try {
            val weiter = api.weiter()
            val alle = api.bibliothek("alle")
            _offline.value = false
            return StartDaten(weiter, alle.sortedByDescending { it.hinzugefuegt }.take(10), alle)
        } catch (e: ApiFehler.NichtErreichbar) {
            _offline.value = true
            throw e
        }
    }

    private fun laden() {
        viewModelScope.launch { _zustand.value = ladeAls { holen() } }
    }

    class Fabrik(private val api: ServerApi, private val downloads: DownloadAblage? = null) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = StartViewModel(api, downloads) as T
    }
}
