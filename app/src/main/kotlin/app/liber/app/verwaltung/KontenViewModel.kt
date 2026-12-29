package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.ui.Laden
import app.liber.shared.KontoAendern
import app.liber.shared.KontoAnlegen
import app.liber.shared.KontoInfo
import app.liber.shared.VerwaltungsRechte
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Schalter eines Kontos in der Benutzerverwaltung; [titel] wie im Web. */
enum class KontoFeld(val titel: String) {
    ADMIN("Admin"), AENDERN("Ändern"), LOESCHEN("Löschen"), HOCHLADEN("Hochladen"), AKTIV("Aktiv");

    fun von(k: KontoInfo): Boolean = when (this) {
        ADMIN -> k.admin
        AENDERN -> k.aendern
        LOESCHEN -> k.loeschen
        HOCHLADEN -> k.hochladen
        AKTIV -> k.aktiv
    }
}

/** Eingaben von «Konto anlegen». */
data class NeuesKonto(
    val name: String = "",
    val passwort: String = "",
    val admin: Boolean = false,
    val aendern: Boolean = false,
    val loeschen: Boolean = false,
    val hochladen: Boolean = false,
)

/** Offener Dialog «Passwort setzen» für [konto]. */
data class PasswortSetzenDialog(
    val konto: KontoInfo,
    val passwort: String = "",
    val fehler: String? = null,
    val laeuft: Boolean = false,
)

/**
 * Benutzerverwaltung wie `Konten.svelte` im Web (nur Admins unter eigenen Konten, Fähigkeit `konten`): Liste,
 * anlegen, Rechte und aktiv umschalten, Passwort setzen, löschen mit Rückfrage. Ein 409 (letzter Admin, Name
 * vergeben) steht als Meldung da. Die Schalter zeigen immer den Stand des Servers: sie springen erst um, wenn er
 * die Änderung bestätigt. Das eigene Konto [ich] («Du») lässt sich hier weder sperren noch löschen; die eigenen
 * Admin-Rechte abgeben geht nur nach Rückfrage. Nach einer Änderung am eigenen Konto meldet [rechteVeraltet]: die
 * eigenen Rechte neu laden (ebenso bei einem 403).
 */
class KontenViewModel(private val api: ServerApi, private val ich: String?) : ViewModel() {
    private val _konten = MutableStateFlow<Laden<List<KontoInfo>>>(Laden.Laeuft)
    val konten: StateFlow<Laden<List<KontoInfo>>> = _konten.asStateFlow()

    /** Fehler der letzten Aktion (409, 422, …), wörtlich vom Server. */
    private val _fehler = MutableStateFlow<String?>(null)
    val fehler: StateFlow<String?> = _fehler.asStateFlow()

    /** Konten, deren Änderung gerade läuft. */
    private val _laeuft = MutableStateFlow<Set<String>>(emptySet())
    val laeuft: StateFlow<Set<String>> = _laeuft.asStateFlow()

    private val _neu = MutableStateFlow(NeuesKonto())
    val neu: StateFlow<NeuesKonto> = _neu.asStateFlow()

    private val _legtAn = MutableStateFlow(false)
    val legtAn: StateFlow<Boolean> = _legtAn.asStateFlow()

    /** Offene Rückfrage «Konto löschen?». */
    private val _loeschen = MutableStateFlow<KontoInfo?>(null)
    val loeschen: StateFlow<KontoInfo?> = _loeschen.asStateFlow()

    private val _loeschtGerade = MutableStateFlow(false)
    val loeschtGerade: StateFlow<Boolean> = _loeschtGerade.asStateFlow()

    /** Eigenes Konto, dessen Admin-Recht nach Rückfrage abgegeben werden soll. */
    private val _abgeben = MutableStateFlow<KontoInfo?>(null)
    val abgeben: StateFlow<KontoInfo?> = _abgeben.asStateFlow()

    private val _passwortSetzen = MutableStateFlow<PasswortSetzenDialog?>(null)
    val passwortSetzen: StateFlow<PasswortSetzenDialog?> = _passwortSetzen.asStateFlow()

    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    private val _rechteVeraltet = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val rechteVeraltet: SharedFlow<Unit> = _rechteVeraltet.asSharedFlow()

    private var gestartet = false
    private var ladeLauf: Job? = null

    /** Lädt einmal, sobald [r] den Abschnitt erlaubt ([zeigtKonten]); vorher kein Aufruf (kein 503 im Alltag). */
    fun starten(r: VerwaltungsRechte) {
        if (gestartet || !r.zeigtKonten()) return
        gestartet = true
        laden()
    }

    fun laden() {
        gestartet = true
        ladeLauf?.cancel()
        ladeLauf = viewModelScope.launch {
            try {
                _konten.value = Laden.Fertig(api.konten())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                val text = aktionsFehler(e, "Laden fehlgeschlagen")
                if (_konten.value !is Laden.Fertig) _konten.value = Laden.Fehler(text)
            }
        }
    }

    /** Das Konto der angemeldeten Sitzung. */
    fun istIch(k: KontoInfo): Boolean = ich != null && k.name == ich

    fun neu(n: NeuesKonto) {
        _neu.value = n
    }

    fun anlegen() {
        if (_legtAn.value) return
        val n = _neu.value
        _fehler.value = null
        _legtAn.value = true
        viewModelScope.launch {
            try {
                val info = api.kontoAnlegen(KontoAnlegen(n.name.trim(), n.passwort, n.admin, n.aendern, n.loeschen, n.hochladen))
                _konten.update { if (it is Laden.Fertig) Laden.Fertig(it.wert + info) else it }
                _neu.value = NeuesKonto()
                _meldung.value = "Konto «${info.name}» angelegt"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _fehler.value = aktionsFehler(e, "Anlegen fehlgeschlagen")
            } finally {
                _legtAn.value = false
            }
        }
    }

    /** Ein Schalter von [k]; das eigene Admin-Recht abgeben fragt erst nach, das eigene Konto sperren geht nicht. */
    fun umschalten(k: KontoInfo, feld: KontoFeld, wert: Boolean) {
        if (k.id in _laeuft.value) return
        if (istIch(k)) {
            if (feld == KontoFeld.AKTIV) return
            if (feld == KontoFeld.ADMIN && !wert) {
                _abgeben.value = k
                return
            }
        }
        senden(k, feld, wert)
    }

    fun abgebenBestaetigt() {
        val k = _abgeben.value ?: return
        _abgeben.value = null
        senden(k, KontoFeld.ADMIN, false)
    }

    fun abgebenAbbrechen() {
        _abgeben.value = null
    }

    private fun senden(k: KontoInfo, feld: KontoFeld, wert: Boolean) {
        val a = KontoAendern(
            admin = if (feld == KontoFeld.ADMIN) wert else k.admin,
            aendern = if (feld == KontoFeld.AENDERN) wert else k.aendern,
            loeschen = if (feld == KontoFeld.LOESCHEN) wert else k.loeschen,
            hochladen = if (feld == KontoFeld.HOCHLADEN) wert else k.hochladen,
            aktiv = if (feld == KontoFeld.AKTIV) wert else k.aktiv,
        )
        _fehler.value = null
        _laeuft.update { it + k.id }
        viewModelScope.launch {
            try {
                val info = api.kontoAendern(k.id, a)
                _konten.update { l -> if (l is Laden.Fertig) Laden.Fertig(l.wert.map { if (it.id == info.id) info else it }) else l }
                // Eigene Rechte geändert: Verwaltung und Menü richten sich nach den frischen Rechten.
                if (istIch(k)) _rechteVeraltet.tryEmit(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _fehler.value = aktionsFehler(e, "Ändern fehlgeschlagen")
            } finally {
                _laeuft.update { it - k.id }
            }
        }
    }

    fun loeschenFragen(k: KontoInfo) {
        if (!istIch(k)) _loeschen.value = k
    }

    fun loeschenAbbrechen() {
        _loeschen.value = null
    }

    fun loeschenBestaetigt() {
        val k = _loeschen.value ?: return
        if (_loeschtGerade.value) return
        _loeschtGerade.value = true
        _fehler.value = null
        viewModelScope.launch {
            try {
                api.kontoLoeschen(k.id)
                _konten.update { l -> if (l is Laden.Fertig) Laden.Fertig(l.wert.filter { it.id != k.id }) else l }
                _meldung.value = "Konto «${k.name}» gelöscht"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _fehler.value = aktionsFehler(e, "Löschen fehlgeschlagen")
            } finally {
                _loeschen.value = null
                _loeschtGerade.value = false
            }
        }
    }

    fun passwortFragen(k: KontoInfo) {
        _passwortSetzen.value = PasswortSetzenDialog(k)
    }

    fun passwortEingabe(w: String) = _passwortSetzen.update { it?.copy(passwort = w, fehler = null) }

    fun passwortAbbrechen() {
        _passwortSetzen.value = null
    }

    fun passwortSetzenBestaetigt() {
        val d = _passwortSetzen.value ?: return
        if (d.laeuft) return
        _passwortSetzen.value = d.copy(laeuft = true, fehler = null)
        viewModelScope.launch {
            try {
                api.kontoPasswortSetzen(d.konto.id, d.passwort)
                _passwortSetzen.value = null
                _meldung.value = "Passwort gesetzt"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _passwortSetzen.update { it?.copy(laeuft = false, fehler = aktionsFehler(e, "Setzen fehlgeschlagen")) }
            }
        }
    }

    fun meldungGezeigt() {
        _meldung.value = null
    }

    private fun aktionsFehler(e: ApiFehler, sonst: String) = aktionsFehlerText(e, sonst) { _rechteVeraltet.tryEmit(Unit) }

    class Fabrik(private val api: ServerApi, private val ich: String?) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = KontenViewModel(api, ich) as T
    }
}
