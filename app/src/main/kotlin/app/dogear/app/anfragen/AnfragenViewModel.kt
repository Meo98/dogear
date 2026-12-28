package app.dogear.app.anfragen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.suche.Anforderer
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.Anfrage
import app.dogear.shared.AnfrageStand
import app.dogear.shared.Fund
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Text des Stand-Chips: Wartet / Lädt 42 % / Fertig / In der Bibliothek / Fehlgeschlagen. */
fun standText(a: Anfrage): String = when (a.stand) {
    AnfrageStand.WARTET -> "Wartet"
    AnfrageStand.LAEDT -> a.fortschritt?.let { "Lädt ${(it * 100).toInt().coerceIn(0, 100)} %" } ?: "Lädt"
    AnfrageStand.FERTIG -> "Fertig"
    AnfrageStand.IN_BIBLIOTHEK -> "In der Bibliothek"
    AnfrageStand.FEHLGESCHLAGEN -> "Fehlgeschlagen"
}

/**
 * «Andere Version» bei einer fehlgeschlagenen Anfrage mit Quelle, z. B. nach «Falsches Buch» oder
 * wenn das Laden scheiterte: die Angebote derselben Quelle öffnen und selbst wählen.
 */
fun andereVersionMoeglich(a: Anfrage): Boolean =
    a.stand == AnfrageStand.FEHLGESCHLAGEN && a.quelleId.isNotBlank()

/** [intervall] in Millisekunden: Abstand der Aktualisierung, solange der Bildschirm sichtbar ist. */
class AnfragenViewModel(private val api: ServerApi, private val intervall: Long = 10_000) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<List<Anfrage>>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<List<Anfrage>>> = _zustand.asStateFlow()

    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    private var schleife: Job? = null

    /** Angebote-Blatt und Anfordern wie in Suche und Detail. */
    val anforderer = Anforderer(api, viewModelScope)

    /** Bildschirm sichtbar: sofort laden, dann alle [intervall] ms; unsichtbar: Schleife beenden. */
    fun sichtbar(ja: Boolean) {
        schleife?.cancel()
        schleife = if (!ja) null else viewModelScope.launch {
            while (true) {
                aktualisieren()
                delay(intervall)
            }
        }
    }

    fun nochmalsLaden() {
        _zustand.value = Laden.Laeuft
        viewModelScope.launch { aktualisieren() }
    }

    /** Stilles Neuladen: eine alte Liste bleibt bei einem Fehler stehen. */
    private suspend fun aktualisieren() {
        val neu = ladeAls { api.anfragen() }
        if (neu is Laden.Fertig || _zustand.value !is Laden.Fertig) _zustand.value = neu
    }

    /** Anfragen, deren «Nochmals» gerade läuft (Doppeltipp-Sperre). */
    private val laufendeNochmals = mutableSetOf<Long>()

    /** «Nochmals» bei einer fehlgeschlagenen, wiederholbaren Anfrage; ein zweiter Tipp währenddessen zählt nicht. */
    fun nochmals(a: Anfrage) {
        if (!a.nochmalsMoeglich || !laufendeNochmals.add(a.id)) return
        viewModelScope.launch {
            try {
                api.nochmals(a.id)
                aktualisieren()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _meldung.value = e.message ?: "Nochmals fehlgeschlagen"
            } finally {
                laufendeNochmals.remove(a.id)
            }
        }
    }

    fun meldungGezeigt() { _meldung.value = null }

    /** Öffnet das Angebote-Blatt zur Quelle der Anfrage (Titel/Autoren aus der Anfrage). */
    fun andereVersion(a: Anfrage) {
        if (!andereVersionMoeglich(a)) return
        anforderer.blattOeffnen(Fund(a.quelleId, a.titel, a.autoren, null, null, null), a.art)
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AnfragenViewModel(api) as T
    }
}
