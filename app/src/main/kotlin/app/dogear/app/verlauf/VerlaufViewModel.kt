package app.dogear.app.verlauf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ServerApi
import app.dogear.app.hoeren.restzeitText
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchFormat
import app.dogear.shared.VerlaufEintrag
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [zuletzt]: angefangene Bücher (Reihenfolge wie vom Server), [abgeschlossen]: fertige, neueste zuerst. */
data class VerlaufDaten(val zuletzt: List<VerlaufEintrag>, val abgeschlossen: List<VerlaufEintrag>) {
    val leer get() = zuletzt.isEmpty() && abgeschlossen.isEmpty()
}

private val DATUM = DateTimeFormatter.ofPattern("dd.MM.yyyy")

/** «26.12.2025» in der Zeitzone des Geräts. */
fun datumText(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    DATUM.format(Instant.ofEpochMilli(millis).atZone(zone))

/** Standzeile: «37 % · zuletzt …», «2:14 h übrig · zuletzt …» oder «Abgeschlossen am …». */
fun standZeile(e: VerlaufEintrag, zone: ZoneId = ZoneId.systemDefault()): String {
    e.fertigAm?.let { return "Abgeschlossen am ${datumText(it, zone)}" }
    val zuletzt = "zuletzt ${datumText(e.zuletzt, zone)}"
    val anteil = e.buch.fortschritt
    val dauer = e.buch.dauerSekunden
    val stand = when {
        e.buch.format == BuchFormat.HOERBUCH && dauer != null && anteil != null -> restzeitText(dauer * (1 - anteil))
        anteil != null -> "${(anteil * 100).toInt().coerceIn(0, 100)} %"
        else -> null
    }
    return listOfNotNull(stand, zuletzt).joinToString(" · ")
}

class VerlaufViewModel(private val api: ServerApi) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<VerlaufDaten>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<VerlaufDaten>> = _zustand.asStateFlow()

    init { laden() }

    fun nochmals() {
        _zustand.value = Laden.Laeuft
        laden()
    }

    /** Stilles Neuladen beim Zurückkehren: die alte Anzeige bleibt, ein Fehler ersetzt sie nicht. */
    fun aktualisieren() {
        if (_zustand.value is Laden.Laeuft) return
        viewModelScope.launch {
            val neu = ladenAls()
            if (neu is Laden.Fertig) _zustand.value = neu
        }
    }

    private suspend fun ladenAls(): Laden<VerlaufDaten> = ladeAls {
        val alle = api.verlauf()
        VerlaufDaten(
            zuletzt = alle.filter { it.fertigAm == null },
            abgeschlossen = alle.filter { it.fertigAm != null }.sortedByDescending { it.fertigAm },
        )
    }

    private fun laden() {
        viewModelScope.launch { _zustand.value = ladenAls() }
    }

    class Fabrik(private val api: ServerApi) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = VerlaufViewModel(api) as T
    }
}
