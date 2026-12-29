package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.ui.Laden
import app.liber.shared.IgnoriertInfo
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

/** Gründe und Arten der Ignorierliste lesbar (wie `Ignoriert.svelte`). */
private val GRUND = mapOf("fehlt" to "Fehlte", "doppelt" to "Doppelt")
private val ART = mapOf("buecher" to "Bücher", "hoerbuecher" to "Hörbücher")

/** «Fehlte · Bücher · seit 29.12.2026» */
fun ignoriertAngaben(e: IgnoriertInfo, datum: (Long) -> String): String =
    listOf(GRUND[e.grund] ?: e.grund, ART[e.art] ?: e.art, "seit ${datum(e.seit)}").joinToString(" · ")

/**
 * Ignorierliste wie `Ignoriert.svelte` im Web (nur unter eigenen Konten, Fähigkeit `ignorierliste`, Recht admin
 * oder löschen): entfernte Einträge, die der Scan übergeht. «Zurücknehmen» löscht den Eintrag; der Server stösst
 * danach einen Scan an.
 */
class IgnoriertViewModel(private val api: ServerApi) : ViewModel() {
    private val _liste = MutableStateFlow<Laden<List<IgnoriertInfo>>>(Laden.Laeuft)
    val liste: StateFlow<Laden<List<IgnoriertInfo>>> = _liste.asStateFlow()

    /** Einträge, deren Zurücknehmen gerade läuft. */
    private val _laeuft = MutableStateFlow<Set<Long>>(emptySet())
    val laeuft: StateFlow<Set<Long>> = _laeuft.asStateFlow()

    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    /** Ein 403: die Rechte sind neu zu laden. */
    private val _rechteVeraltet = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val rechteVeraltet: SharedFlow<Unit> = _rechteVeraltet.asSharedFlow()

    private var gestartet = false
    private var ladeLauf: Job? = null

    /** Lädt einmal, sobald [r] den Abschnitt erlaubt ([zeigtIgnoriert]); vorher kein Aufruf. */
    fun starten(r: VerwaltungsRechte) {
        if (gestartet || !r.zeigtIgnoriert()) return
        gestartet = true
        laden()
    }

    /** Nach einem Entfernen in der Verwaltung (der Eintrag steht jetzt hier); ohne [starten] nichts. */
    fun neuLaden() {
        if (gestartet) laden()
    }

    fun nochmals() = laden()

    private fun laden() {
        gestartet = true
        ladeLauf?.cancel()
        ladeLauf = viewModelScope.launch {
            try {
                _liste.value = Laden.Fertig(api.ignoriert())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                val text = aktionsFehler(e, "Laden fehlgeschlagen")
                if (_liste.value !is Laden.Fertig) _liste.value = Laden.Fehler(text)
            }
        }
    }

    fun zuruecknehmen(e: IgnoriertInfo) {
        if (e.id in _laeuft.value) return
        _laeuft.update { it + e.id }
        viewModelScope.launch {
            try {
                api.ignoriertZuruecknehmen(e.id)
                _liste.update { l -> if (l is Laden.Fertig) Laden.Fertig(l.wert.filter { it.id != e.id }) else l }
                _meldung.value = "Zurückgenommen – das Buch erscheint nach dem Scan wieder"
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: ApiFehler) {
                _meldung.value = aktionsFehler(ex, "Zurücknehmen fehlgeschlagen")
                laden()
            } finally {
                _laeuft.update { it - e.id }
            }
        }
    }

    fun meldungGezeigt() {
        _meldung.value = null
    }

    private fun aktionsFehler(e: ApiFehler, sonst: String) = aktionsFehlerText(e, sonst) { _rechteVeraltet.tryEmit(Unit) }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = IgnoriertViewModel(api) as T
    }
}
