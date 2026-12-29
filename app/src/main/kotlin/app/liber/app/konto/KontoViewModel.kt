package app.liber.app.konto

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.daten.Sitzung
import app.liber.app.ui.Laden
import app.liber.shared.Geraet
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Eingaben und Stand von «Passwort ändern». */
data class PasswortFormular(
    val alt: String = "",
    val neu: String = "",
    val wiederholung: String = "",
    /** Fehler der letzten Änderung, wörtlich vom Server (altes Passwort falsch, zu kurz, zu lang). */
    val fehler: String? = null,
    val laeuft: Boolean = false,
)

/**
 * Eigenes Konto wie `Konto.svelte` im Web (nur unter eigenen Konten, Fähigkeit `konto`): Passwort ändern,
 * angemeldete Geräte abmelden, überall abmelden. [abmelden] ist das normale Abmelden der App (Server, dann lokal);
 * es läuft ausserhalb dieses ViewModels weiter, auch wenn die Seite dabei verschwindet.
 */
class KontoViewModel(
    private val api: ServerApi,
    private val sitzung: Sitzung,
    private val abmelden: () -> Unit,
) : ViewModel() {
    private val _passwort = MutableStateFlow(PasswortFormular())
    val passwort: StateFlow<PasswortFormular> = _passwort.asStateFlow()

    private val _geraete = MutableStateFlow<Laden<List<Geraet>>>(Laden.Laeuft)
    val geraete: StateFlow<Laden<List<Geraet>>> = _geraete.asStateFlow()

    /** IDs der Geräte, deren Abmelden gerade läuft. */
    private val _meldetAb = MutableStateFlow<Set<String>>(emptySet())
    val meldetAb: StateFlow<Set<String>> = _meldetAb.asStateFlow()

    /** Offene Rückfrage «Überall abmelden?». */
    private val _ueberallFrage = MutableStateFlow(false)
    val ueberallFrage: StateFlow<Boolean> = _ueberallFrage.asStateFlow()

    private val _ueberallLaeuft = MutableStateFlow(false)
    val ueberallLaeuft: StateFlow<Boolean> = _ueberallLaeuft.asStateFlow()

    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    private var gestartet = false
    private var ladeLauf: Job? = null

    /** Erst mit der Fähigkeit `konto` (die Seite ruft das dann auf); weitere Aufrufe tun nichts. */
    fun starten() {
        if (gestartet) return
        gestartet = true
        geraeteLaden()
    }

    /** Geräteliste laden; nur die neueste Antwort zählt, eine gezeigte Liste bleibt bei einem Fehler stehen. */
    fun geraeteLaden() {
        gestartet = true
        ladeLauf?.cancel()
        ladeLauf = viewModelScope.launch {
            try {
                _geraete.value = Laden.Fertig(api.geraete())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                if (_geraete.value !is Laden.Fertig) _geraete.value = Laden.Fehler(text(e, "Laden fehlgeschlagen"))
            }
        }
    }

    fun alt(w: String) = _passwort.update { it.copy(alt = w, fehler = null) }
    fun neu(w: String) = _passwort.update { it.copy(neu = w, fehler = null) }
    fun wiederholung(w: String) = _passwort.update { it.copy(wiederholung = w, fehler = null) }

    fun passwortAendern() {
        val p = _passwort.value
        if (p.laeuft) return
        if (p.neu != p.wiederholung) {
            _passwort.update { it.copy(fehler = "Die Wiederholung passt nicht zum neuen Passwort") }
            return
        }
        _passwort.update { it.copy(laeuft = true, fehler = null) }
        viewModelScope.launch {
            try {
                api.passwortAendern(p.alt, p.neu)
                _passwort.value = PasswortFormular()
                _meldung.value = "Passwort geändert"
                // Der Server meldet dabei die anderen Geräte ab.
                if (gestartet) geraeteLaden()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                // Auch ein 403 («Altes Passwort falsch») steht wörtlich da, nicht als «Keine Berechtigung».
                _passwort.update { it.copy(laeuft = false, fehler = text(e, "Ändern fehlgeschlagen")) }
            }
        }
    }

    /**
     * Ein Gerät abmelden und die Liste neu vom Server laden. Dieses Gerät: wie «Abmelden» im Menü (Token
     * widerrufen, Sitzung beenden, zur Anmeldung).
     */
    fun geraetAbmelden(g: Geraet) {
        if (g.diesesGeraet) {
            abmelden()
            return
        }
        if (g.id in _meldetAb.value) return
        _meldetAb.update { it + g.id }
        viewModelScope.launch {
            try {
                api.geraetAbmelden(g.id)
                _meldung.value = "Gerät abgemeldet"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                // 404: schon weg; die Liste ist so oder so veraltet.
                _meldung.value = text(e, "Abmelden fehlgeschlagen")
            } finally {
                _meldetAb.update { it - g.id }
            }
            geraeteLaden()
        }
    }

    fun ueberallFragen() {
        _ueberallFrage.value = true
    }

    fun ueberallAbbrechen() {
        _ueberallFrage.value = false
    }

    /**
     * Widerruft alle Geräte des Kontos, auch dieses, und meldet lokal ab (zur Anmeldung). Scheitert der Widerruf,
     * bleibt die Sitzung bestehen und der Fehler erscheint.
     */
    fun ueberallAbmelden() {
        if (_ueberallLaeuft.value) return
        _ueberallLaeuft.value = true
        viewModelScope.launch {
            try {
                api.ueberallAbmelden()
                // Der Token gilt nicht mehr: nur noch lokal abmelden.
                sitzung.abmelden()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _ueberallFrage.value = false
                _meldung.value = text(e, "Abmelden fehlgeschlagen")
            } finally {
                _ueberallLaeuft.value = false
            }
        }
    }

    fun meldungGezeigt() {
        _meldung.value = null
    }

    private fun text(e: ApiFehler, sonst: String) = e.message?.takeIf { it.isNotEmpty() } ?: sonst

    class Fabrik(
        private val api: ServerApi,
        private val sitzung: Sitzung,
        private val abmelden: () -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = KontoViewModel(api, sitzung, abmelden) as T
    }
}
