package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.ui.Laden
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Feldnamen aus «Ungültig: <feld>» (Server) und ihre Beschriftung im Formular, wie im Web. */
val BEARBEITEN_FELDER: Map<String, String> = linkedMapOf(
    "titel" to "Titel",
    "autoren" to "Autor",
    "reihe" to "Reihe",
    "reihenNummer" to "Nr.",
    "beschreibung" to "Beschreibung",
)

/** Eingabegrenzen wie am Server (Regeln.kt); das Formular lässt nicht mehr Zeichen zu. */
const val MAX_TITEL = 300
const val MAX_AUTOREN = 10
const val MAX_AUTOR = 200
const val MAX_REIHE = 200
const val MAX_NUMMER = 20
const val MAX_BESCHREIBUNG = 20_000

/** Das Autorenfeld fasst 10 Autoren zu je 200 Zeichen samt «, » dazwischen. */
const val MAX_AUTOR_FELD = MAX_AUTOREN * MAX_AUTOR + (MAX_AUTOREN - 1) * 2

/** «Autor» im Formular: an Komma getrennt, getrimmt, Leere fallen weg (V5). */
fun autorenAus(text: String): List<String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

private val DATEI_ENDUNGEN = listOf(".epub", ".pdf", ".cbr", ".cbz", ".mp3", ".m4b", ".m4a")

/** Sieht der Titel wie ein Dateiname aus? Regel wie `siehtWieDateinameAus` im Server (verwaltung/Regeln.kt). */
fun siehtWieDateinameAus(titel: String): Boolean {
    val t = titel.trim()
    val ohneLeerzeichen = !t.contains(' ')
    return (ohneLeerzeichen && t.contains('_')) ||
        DATEI_ENDUNGEN.any { t.endsWith(it, ignoreCase = true) } ||
        (ohneLeerzeichen && t.count { it in "_.-" } >= 2)
}

/** Bereinigter Titel für einen Dateinamen-Titel (Endung weg, `_` zu Leerzeichen); sonst null. */
fun titelVorschlag(titel: String): String? {
    if (!siehtWieDateinameAus(titel)) return null
    var t = titel.trim()
    DATEI_ENDUNGEN.firstOrNull { t.endsWith(it, ignoreCase = true) }?.let { t = t.dropLast(it.length) }
    val sauber = t.replace('_', ' ').replace(Regex(" {2,}"), " ").trim()
    return sauber.takeIf { it.isNotEmpty() && it != titel }
}

private fun leerZuNull(s: String): String? = s.trim().ifEmpty { null }

private val UNGUELTIG = Regex("^Ungültig: (\\w+)$")

/**
 * Text für den Fehler einer Verwaltungsaktion wie `aktionsFehler` im Web: ein 403 heisst «Keine Berechtigung»
 * und [rechteVeraltet] lässt die Rechte neu laden; sonst die Meldung des Servers oder [sonst].
 */
internal fun aktionsFehlerText(e: ApiFehler, sonst: String, rechteVeraltet: () -> Unit): String {
    if (e is ApiFehler.Server && e.status == 403) {
        rechteVeraltet()
        return "Keine Berechtigung"
    }
    return e.message?.takeIf { it.isNotEmpty() } ?: sonst
}

/**
 * Buch bearbeiten wie das `BearbeitenBlatt` im Web: Titel (roh, wie in ABS), Autoren, Reihe, Nr. und Beschreibung.
 * Gespeichert wird mit dem beim Laden gelesenen `stand`; hat sich das Buch inzwischen geändert (409), bleibt das
 * Formular gefüllt und [neuLaden] holt den aktuellen Stand.
 */
class BearbeitenViewModel(private val api: ServerApi, private val id: String) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<MetadatenStand>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<MetadatenStand>> = _zustand.asStateFlow()

    val titel = MutableStateFlow("")
    val autor = MutableStateFlow("")
    val reihe = MutableStateFlow("")
    val nummer = MutableStateFlow("")
    val beschreibung = MutableStateFlow("")

    /** Speichern läuft. */
    private val _laeuft = MutableStateFlow(false)
    val laeuft: StateFlow<Boolean> = _laeuft.asStateFlow()

    /** 400: das vom Server (oder schon von der App) genannte ungültige Feld, ein Schlüssel von [BEARBEITEN_FELDER]. */
    private val _fehlerFeld = MutableStateFlow<String?>(null)
    val fehlerFeld: StateFlow<String?> = _fehlerFeld.asStateFlow()

    /** 409: inzwischen geändert; das Formular bleibt, «Neu laden» holt den neuen Stand. Text in [meldung]. */
    private val _konflikt = MutableStateFlow(false)
    val konflikt: StateFlow<Boolean> = _konflikt.asStateFlow()

    /** Text zum Konflikt oder zu einem anderen Fehler beim Speichern (z. B. 403, 503 Prüfmodus). */
    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    /** Gespeichert: der Bildschirm schliesst sich, das Detail lädt neu. */
    private val _gespeichert = MutableStateFlow(false)
    val gespeichert: StateFlow<Boolean> = _gespeichert.asStateFlow()

    /** Ein 403: ABS hat ein Recht entzogen, die Rechte sind neu zu laden. */
    private val _rechteVeraltet = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val rechteVeraltet: SharedFlow<Unit> = _rechteVeraltet.asSharedFlow()

    /** Zählt Ladungen: ein spätes Speichern-Ergebnis nach «Neu laden» zählt nicht mehr. */
    private var auftrag = 0
    private var ladeLauf: Job? = null

    init { laden() }

    /** «Neu laden» (nach 409) bzw. «Nochmals» nach einem Ladefehler. */
    fun neuLaden() = laden()

    private fun laden() {
        val nr = ++auftrag
        ladeLauf?.cancel()
        _zustand.value = Laden.Laeuft
        _konflikt.value = false
        _fehlerFeld.value = null
        _meldung.value = null
        ladeLauf = viewModelScope.launch {
            try {
                val m = api.metadaten(id)
                if (nr == auftrag) fuellen(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                if (nr == auftrag) _zustand.value = Laden.Fehler(fehlerText(e, "Laden fehlgeschlagen"))
            }
        }
    }

    private fun fuellen(m: MetadatenStand) {
        titel.value = m.titel
        autor.value = m.autoren.joinToString(", ")
        reihe.value = m.reihe.orEmpty()
        nummer.value = m.reihenNummer.orEmpty()
        beschreibung.value = m.beschreibung.orEmpty()
        _zustand.value = Laden.Fertig(m)
    }

    /** Übernimmt den bereinigten Titel ins Feld; gespeichert wird erst mit [speichern]. */
    fun vorschlagUebernehmen() {
        titelVorschlag(titel.value)?.let { titel.value = it }
    }

    fun speichern() {
        val stand = (_zustand.value as? Laden.Fertig)?.wert?.stand ?: return
        if (_laeuft.value) return
        _konflikt.value = false
        _fehlerFeld.value = null
        _meldung.value = null
        val autoren = autorenAus(autor.value)
        // Mehr als 10 Autoren oder einen über 200 Zeichen lehnt der Server ab; das spart den Umweg.
        if (autoren.size > MAX_AUTOREN || autoren.any { it.length > MAX_AUTOR }) {
            _fehlerFeld.value = "autoren"
            return
        }
        val aenderung = MetadatenAendern(
            titel = titel.value.trim(),
            autoren = autoren,
            reihe = leerZuNull(reihe.value),
            reihenNummer = leerZuNull(nummer.value),
            // Unverändert genau so zurück, damit der Server sie als gleich erkennt (ABS-HTML bleibt).
            beschreibung = beschreibung.value.takeIf { it.isNotBlank() },
            stand = stand,
        )
        val nr = auftrag
        _laeuft.value = true
        viewModelScope.launch {
            try {
                api.metadatenSetzen(id, aenderung)
                if (nr == auftrag) _gespeichert.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                if (nr != auftrag) return@launch
                val status = (e as? ApiFehler.Server)?.status
                val feld = if (status == 400) UNGUELTIG.matchEntire(e.message.orEmpty())?.groupValues?.get(1) else null
                when {
                    status == 409 -> {
                        _konflikt.value = true
                        _meldung.value = fehlerText(e, "Inzwischen geändert – bitte neu laden")
                    }
                    feld != null && feld in BEARBEITEN_FELDER -> _fehlerFeld.value = feld
                    else -> _meldung.value = fehlerText(e, "Speichern fehlgeschlagen")
                }
            } finally {
                _laeuft.value = false
            }
        }
    }

    private fun fehlerText(e: ApiFehler, sonst: String) = aktionsFehlerText(e, sonst) { _rechteVeraltet.tryEmit(Unit) }

    class Fabrik(private val api: ServerApi, private val id: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = BearbeitenViewModel(api, id) as T
    }
}
