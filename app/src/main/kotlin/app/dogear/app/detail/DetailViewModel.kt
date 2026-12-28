package app.dogear.app.detail

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.sync.FortschrittWeg
import app.dogear.app.offline.DownloadAblage
import app.dogear.app.suche.Anforderer
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchDetail
import app.dogear.shared.FortschrittSetzen
import app.dogear.shared.Fund
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Offene Rückfrage vor dem Löschen aus der Bibliothek. */
enum class LoeschFrage {
    /** «Aus Bibliothek löschen»: Buch und Dateien endgültig weg. */
    LOESCHEN,

    /** «Falsches Buch»: löschen, geladene Version sperren, andere wählen. */
    FALSCH,
}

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

    /** Anfordern einer anderen Version nach «Falsches Buch» (Blatt «Andere Version»). */
    val anforderer = Anforderer(api, viewModelScope)

    private val _frage = MutableStateFlow<LoeschFrage?>(null)
    val frage: StateFlow<LoeschFrage?> = _frage.asStateFlow()

    /** Löschen läuft am Server; Menü und Dialog sind solange gesperrt. */
    private val _loescht = MutableStateFlow(false)
    val loescht: StateFlow<Boolean> = _loescht.asStateFlow()

    /** Buch ist aus der Bibliothek gelöscht; das Detail schliesst sich (nach dem Blatt, falls offen). */
    private val _geloescht = MutableStateFlow(false)
    val geloescht: StateFlow<Boolean> = _geloescht.asStateFlow()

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

    fun loeschenFragen() {
        if (!_loescht.value && !_geloescht.value) _frage.value = LoeschFrage.LOESCHEN
    }

    /** Nur für Bücher, die dieses Konto über Dogear angefordert hat (sonst gibt es keine Version zu sperren). */
    fun falschFragen() {
        val d = (_zustand.value as? Laden.Fertig)?.wert ?: return
        if (d.ausAnfrage && !_loescht.value && !_geloescht.value) _frage.value = LoeschFrage.FALSCH
    }

    fun frageAbbrechen() { _frage.value = null }

    /**
     * Bestätigt die offene [frage]: [vorher] beendet eine laufende Wiedergabe dieses Buchs (samt letztem
     * Speichern, solange es das Buch noch gibt), dann löscht der Server. Danach fällt der lokale Download weg;
     * der lokale Lesestand bleibt. Bei «Falsches Buch» öffnet sich das Blatt mit den übrigen Versionen.
     */
    fun bestaetigen(vorher: suspend () -> Unit = {}): Job = viewModelScope.launch {
        val frage = _frage.value ?: return@launch
        val d = (_zustand.value as? Laden.Fertig)?.wert ?: return@launch
        _frage.value = null
        _loescht.value = true
        try {
            vorher()
            val falsch = when (frage) {
                LoeschFrage.LOESCHEN -> { api.buchLoeschen(id); null }
                LoeschFrage.FALSCH -> api.falschesBuch(id)
            }
            // Am Server ist das Buch jetzt weg: lokales Aufräumen darf das nicht mehr kippen.
            try {
                downloads.loeschen(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DogearDownload", "Lokaler Download nach dem Löschen nicht entfernt", e)
            }
            if (falsch != null) {
                // Titel/Autoren der Anfrage (das gesuchte Buch); ältere Server liefern sie nicht.
                val fund = if (falsch.titel.isNotBlank()) {
                    Fund(falsch.quelleId, falsch.titel, falsch.autoren, null, null, null)
                } else {
                    Fund(falsch.quelleId, d.kurz.titel, listOfNotNull(d.kurz.autor), null, null, null)
                }
                anforderer.blattOeffnen(fund, falsch.art)
            }
            _geloescht.value = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFehler) {
            _meldung.value = e.message ?: "Löschen fehlgeschlagen"
        } finally {
            _loescht.value = false
        }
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
