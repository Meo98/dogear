package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.shared.VerwaltungsRechte
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Verwaltungsrechte des angemeldeten Kontos (vom Server aus den ABS-Rechten bzw. dem eigenen Konto abgeleitet)
 * samt den Fähigkeiten des Servers (`faehigkeiten`). Ohne Rechte blendet die App die Verwaltung aus; der Server
 * prüft trotzdem jede Aktion. Pro Sitzung ein ViewModel.
 */
class RechteViewModel(private val api: ServerApi) : ViewModel() {
    private val _rechte = MutableStateFlow(VerwaltungsRechte.KEINE)
    val rechte: StateFlow<VerwaltungsRechte> = _rechte.asStateFlow()

    /** Wie `rechteDa`/`rechteFehler` im Web: erst nach einer Antwort darf «Keine Berechtigung» erscheinen. */
    private val _stand = MutableStateFlow(RechteStand.LAEDT)
    val stand: StateFlow<RechteStand> = _stand.asStateFlow()

    private var lauf: Job? = null

    /** Fähigkeiten des Servers aus den zuletzt geladenen Rechten (ohne Antwort oder Feld leer). */
    val faehigkeiten: List<String> get() = _rechte.value.faehigkeiten

    /** Wie `kann` im Web: meldet der Server die Fähigkeit [f]? */
    fun kann(f: String): Boolean = _rechte.value.kann(f)

    init { laden() }

    /** Beim Öffnen der Verwaltung: bis zur Antwort weder Liste noch «Keine Berechtigung», dann frisch laden. */
    fun oeffnen() {
        _stand.value = RechteStand.LAEDT
        laden()
    }

    /**
     * Lädt die Rechte neu (z. B. nach einem 403); jeder Fehler heisst [VerwaltungsRechte.KEINE], ohne Meldung.
     * Netz, 5xx oder eine unlesbare Antwort setzen [stand] auf [RechteStand.FEHLER] (Rechte unbekannt, nicht verweigert).
     */
    fun laden() {
        // Nur die neueste Antwort zählt.
        lauf?.cancel()
        lauf = viewModelScope.launch {
            try {
                _rechte.value = api.rechte()
                _stand.value = RechteStand.DA
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _rechte.value = VerwaltungsRechte.KEINE
                _stand.value = if (istLadefehler(e)) RechteStand.FEHLER else RechteStand.DA
            }
        }
    }

    private fun istLadefehler(e: Exception): Boolean = when (e) {
        is ApiFehler.NichtErreichbar -> true
        is ApiFehler.Server -> e.status == null || e.status >= 500
        is ApiFehler -> false
        else -> true
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RechteViewModel(api) as T
    }
}

/** Ladestand der Rechte: noch keine Antwort, Antwort da (auch 403 = keine Rechte) oder Ladefehler. */
enum class RechteStand { LAEDT, DA, FEHLER }
