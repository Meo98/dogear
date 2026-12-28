package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ServerApi
import app.liber.shared.VerwaltungsRechte
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Verwaltungsrechte des angemeldeten Kontos (vom Server aus den ABS-Rechten abgeleitet). Ohne Rechte
 * blendet die App die Verwaltung aus; der Server prüft trotzdem jede Aktion. Pro Sitzung ein ViewModel.
 */
class RechteViewModel(private val api: ServerApi) : ViewModel() {
    private val _rechte = MutableStateFlow(VerwaltungsRechte.KEINE)
    val rechte: StateFlow<VerwaltungsRechte> = _rechte.asStateFlow()

    private var lauf: Job? = null

    init { laden() }

    /** Lädt die Rechte neu (z. B. nach einem 403); jeder Fehler heisst [VerwaltungsRechte.KEINE], ohne Meldung. */
    fun laden() {
        // Nur die neueste Antwort zählt.
        lauf?.cancel()
        lauf = viewModelScope.launch {
            _rechte.value = try {
                api.rechte()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VerwaltungsRechte.KEINE
            }
        }
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RechteViewModel(api) as T
    }
}
