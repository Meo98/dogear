package app.dogear.app.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.sync.FortschrittWeg
import app.dogear.app.offline.DownloadAblage
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchDetail
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

class DetailViewModel(
    private val api: ServerApi,
    private val downloads: DownloadAblage,
    private val fortschritt: FortschrittWeg,
    private val id: String,
) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<BuchDetail>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<BuchDetail>> = _zustand.asStateFlow()

    /** Zeile des Downloads dieses Buchs; null, solange keiner angelegt ist. */
    val download: StateFlow<Download?> = downloads.beobachten(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var auftrag: Job? = null

    /** Kurze Meldung (Snackbar), z. B. wenn «Von vorn» am Server scheitert. */
    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    fun meldungGezeigt() { _meldung.value = null }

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
            val neu = ladeAls { holen() }
            if (neu is Laden.Fertig) _zustand.value = neu
        }
    }

    private fun laden() {
        viewModelScope.launch { _zustand.value = ladeAls { holen() } }
    }

    /** Vom Server; ohne Verbindung aus dem fertigen Download (mit dem lokalen Lesestand). */
    private suspend fun holen(): BuchDetail =
        try {
            api.buch(id)
        } catch (e: ApiFehler.NichtErreichbar) {
            val lokal = downloads.detail(id) ?: throw e
            val stand = try {
                fortschritt.lesen(id)
            } catch (f: CancellationException) {
                throw f
            } catch (f: Exception) {
                null
            }
            if (stand == null) lokal else lokal.copy(kurz = lokal.kurz.copy(fortschritt = stand.anteil))
        }

    /** Startet den Download des geladenen Buchs (Zeile «wartet», Arbeit eingereiht). */
    fun herunterladen(): Job = viewModelScope.launch {
        val d = (_zustand.value as? Laden.Fertig)?.wert ?: return@launch
        downloads.starten(d)
    }

    /** Bricht einen laufenden Download ab bzw. löscht den fertigen; der Lesestand bleibt. */
    fun loeschen(vorher: suspend () -> Unit = {}): Job = viewModelScope.launch {
        vorher()
        downloads.loeschen(id)
    }

    /** «Von vorn beginnen»: setzt den Fortschritt ausdrücklich auf Anfang zurück. */
    fun vonVorn(istHoerbuch: Boolean, vorher: suspend () -> Unit = {}): Job = viewModelScope.launch {
        // Läuft das Hörbuch, muss zuerst dessen letztes Speichern durch sein, sonst überschreibt es das Zurücksetzen.
        vorher()
        try {
            fortschritt.schreiben(
                id,
                FortschrittSetzen(anteil = 0.0, locator = null, sekunden = if (istHoerbuch) 0.0 else null, vonVorn = true),
                ausdruecklich = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFehler) {
            // Der Server lehnt ab. Bleibt der Stand lokal offen, reicht der Abgleich ihn nach; sonst ist er verloren.
            _meldung.value = if (offenBleibt()) {
                "Zurücksetzen wird nachgeholt"
            } else {
                "Zurücksetzen fehlgeschlagen: ${e.message ?: "Serverfehler"}"
            }
        }
        aktualisieren()
    }

    private suspend fun offenBleibt(): Boolean =
        try {
            fortschritt.offen(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

    class Fabrik(
        private val api: ServerApi,
        private val downloads: DownloadAblage,
        private val fortschritt: FortschrittWeg,
        private val id: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = DetailViewModel(api, downloads, fortschritt, id) as T
    }
}
