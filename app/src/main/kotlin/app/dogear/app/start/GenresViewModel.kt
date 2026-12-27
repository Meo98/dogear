package app.dogear.app.start

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.GenreWahl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** So viele Lieblingsgenres sind höchstens wählbar (wie auf dem Server). */
const val MAX_GENRES = 8

class GenresViewModel(private val api: ServerApi) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<List<GenreWahl>>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<List<GenreWahl>>> = _zustand.asStateFlow()

    /** Nach erfolgreichem Speichern `true`; der Bildschirm kehrt dann zum Start zurück. */
    private val _gespeichert = MutableStateFlow(false)
    val gespeichert: StateFlow<Boolean> = _gespeichert.asStateFlow()

    /** Meldung eines gescheiterten Speicherns; wird beim nächsten Umschalten gelöscht. */
    private val _fehler = MutableStateFlow<String?>(null)
    val fehler: StateFlow<String?> = _fehler.asStateFlow()

    /** Gewählte Schlüssel in der Reihenfolge der Wahl (Rangfolge für den Server). */
    private var reihenfolge: List<String> = emptyList()
    private var speichert = false

    init { laden() }

    fun nochmals() {
        _zustand.value = Laden.Laeuft
        laden()
    }

    private fun laden() {
        viewModelScope.launch {
            val l = ladeAls { api.genres() }
            if (l is Laden.Fertig) reihenfolge = l.wert.filter { it.gewaehlt }.map { it.schluessel }
            _zustand.value = l
        }
    }

    fun umschalten(schluessel: String) {
        val liste = (_zustand.value as? Laden.Fertig)?.wert ?: return
        if (liste.none { it.schluessel == schluessel }) return
        if (schluessel in reihenfolge) reihenfolge = reihenfolge - schluessel
        else if (reihenfolge.size < MAX_GENRES) reihenfolge = reihenfolge + schluessel
        else return
        _fehler.value = null
        _zustand.value = Laden.Fertig(liste.map { it.copy(gewaehlt = it.schluessel in reihenfolge) })
    }

    fun speichern() {
        if (speichert || _zustand.value !is Laden.Fertig) return
        speichert = true
        viewModelScope.launch {
            try {
                api.genresSetzen(reihenfolge)
                _gespeichert.value = true
            } catch (e: ApiFehler) {
                _fehler.update { e.message ?: "Speichern fehlgeschlagen" }
            } finally {
                speichert = false
            }
        }
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = GenresViewModel(api) as T
    }
}
