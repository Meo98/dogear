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
import app.dogear.shared.Vorschlaege
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException

data class StartDaten(
    val weiter: List<BuchKurz>,
)

/** Hinweis des Servers, solange er die Vorschläge im Hintergrund erst berechnet (kalter Cache). */
const val WIRD_BERECHNET = "Vorschläge werden berechnet"

fun Vorschlaege.wirdBerechnet() = reihen.isEmpty() && hinweis == WIRD_BERECHNET

class StartViewModel(private val api: ServerApi, downloads: DownloadAblage? = null) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<StartDaten>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<StartDaten>> = _zustand.asStateFlow()

    /** Der letzte Ladeversuch scheiterte, weil der Server nicht erreichbar ist. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    /**
     * Vorschlagsreihen; `null` = lädt noch, gescheitert oder offline. Dann zeigt der Start keine
     * Reihen und keine Meldung; ein Fehler hier ändert [zustand] nie.
     */
    private val _vorschlaege = MutableStateFlow<Vorschlaege?>(null)
    val vorschlaege: StateFlow<Vorschlaege?> = _vorschlaege.asStateFlow()

    /** Der Server hat nach allen Nachfragen immer noch «wird berechnet» gemeldet: der Start zeigt «Nochmals» statt Spinner. */
    private val _berechnungAufgegeben = MutableStateFlow(false)
    val berechnungAufgegeben: StateFlow<Boolean> = _berechnungAufgegeben.asStateFlow()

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
     * Fragt bei kaltem Server-Cache bis zu [max]-mal im Abstand [abstandMs] nach. Ist danach noch
     * nichts da, ist die Berechnung aufgegeben ([berechnungAufgegeben]); ein Abbruch (Start nicht mehr sichtbar) ändert nichts.
     */
    suspend fun nachfragenBisFertig(max: Int, abstandMs: Long) {
        repeat(max) {
            delay(abstandMs)
            vorschlaegeNachladen()
            if (_vorschlaege.value?.wirdBerechnet() != true) return
        }
        if (_vorschlaege.value?.wirdBerechnet() == true) _berechnungAufgegeben.value = true
    }

    /** «Nochmals» unter den Vorschlägen: Platzhalter wieder zulassen und sofort neu fragen. */
    fun vorschlaegeNochmals() {
        _berechnungAufgegeben.value = false
        viewModelScope.launch { vorschlaegeNachladen() }
    }

    /** Holt die Vorschläge neu; ein Fehler lässt den bisherigen Stand stehen. */
    suspend fun vorschlaegeNachladen() {
        try {
            val neu = api.vorschlaege()
            _vorschlaege.value = neu
            if (!neu.wirdBerechnet()) _berechnungAufgegeben.value = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFehler) {
            // Nur die Reihen fehlen; kein Fehlerzustand für den Start.
        }
    }

    /**
     * Stilles Neuladen, z. B. nach der Rückkehr vom Leser: die alte Anzeige bleibt stehen, bis
     * die neuen Daten da sind; ein Fehler ersetzt sie nicht. Läuft schon ein Laden, passiert nichts.
     */
    fun aktualisieren() {
        if (_zustand.value is Laden.Laeuft) return
        viewModelScope.launch {
            val vorschlaege = launch { vorschlaegeNachladen() }
            val neu = ladeAls { holen() }
            if (neu is Laden.Fertig) _zustand.value = neu
            vorschlaege.join()
        }
    }

    private suspend fun holen(): StartDaten {
        try {
            val weiter = api.weiter()
            _offline.value = false
            return StartDaten(weiter)
        } catch (e: ApiFehler.NichtErreichbar) {
            _offline.value = true
            _vorschlaege.value = null
            throw e
        }
    }

    private fun laden() {
        // Vorschläge getrennt und parallel: sie können länger brauchen und dürfen den Start nie blockieren.
        viewModelScope.launch { vorschlaegeNachladen() }
        viewModelScope.launch { _zustand.value = ladeAls { holen() } }
    }

    class Fabrik(private val api: ServerApi, private val downloads: DownloadAblage? = null) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = StartViewModel(api, downloads) as T
    }
}
