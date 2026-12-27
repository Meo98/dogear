package app.dogear.app.lesen.comic

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.sync.FortschrittWeg
import app.dogear.shared.ComicInhalt
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException

/** Wartezeit nach dem letzten Blättern, bevor die Position gespeichert wird. */
private const val SPEICHER_VERZOEGERUNG_MS = 2000L

/** Seite aus dem Locator; kaputt, fremd oder ausserhalb von 0 until anzahl → 0. */
internal fun seiteAusLocator(locator: String?, anzahl: Int): Int {
    if (locator == null) return 0
    return try {
        val o = Json.parseToJsonElement(locator).jsonObject
        if (o["typ"]?.jsonPrimitive?.content != "comic") return 0
        val s = o["seite"]?.jsonPrimitive?.int ?: return 0
        if (s in 0 until anzahl) s else 0
    } catch (e: Exception) {
        0
    }
}

/**
 * Zustand `Fertig` trägt die Seitenzahl. [seite] ist die zuletzt sichtbare Seite (0-basiert).
 * Den Inhalt liefert [inhaltLaden] (`ComicQuelle::inhalt`, lokal zuerst); die Position geht über
 * [fortschritt] (online direkt, offline lokal mit späterem Abgleich). Gespeichert wird in [speicherScope], damit eine Anfrage beim Schliessen des Lesers nicht
 * mit dem ViewModel abgebrochen wird.
 */
class ComicReaderViewModel(
    private val fortschritt: FortschrittWeg,
    private val inhaltLaden: suspend (String) -> ComicInhalt,
    private val buchId: String,
    private val speicherScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<Int>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<Int>> = _zustand.asStateFlow()

    private val _seite = MutableStateFlow(0)
    val seite: StateFlow<Int> = _seite.asStateFlow()

    private var anzahl = 0
    private var gespeicherteSeite = -1
    private var wartend: Job? = null

    init { laden() }

    fun nochmals() {
        _zustand.value = Laden.Laeuft
        laden()
    }

    private fun laden() {
        viewModelScope.launch {
            _zustand.value = ladeAls {
                val inhalt = inhaltLaden(buchId)
                anzahl = inhalt.seiten.size
                val locator = try {
                    fortschritt.lesen(buchId)?.locator
                } catch (e: ApiFehler) {
                    // Ohne Position lässt sich trotzdem lesen.
                    null
                }
                val start = seiteAusLocator(locator, anzahl)
                _seite.value = start
                gespeicherteSeite = start
                anzahl
            }
        }
    }

    /** Die zuletzt sichtbare Seite hat sich geändert; Speichern folgt nach kurzer Ruhe. */
    fun seiteGewechselt(neu: Int) {
        if (anzahl == 0 || neu !in 0 until anzahl) return
        _seite.value = neu
        wartend?.cancel()
        wartend = speicherScope.launch {
            delay(SPEICHER_VERZOEGERUNG_MS)
            speichern(neu)
        }
    }

    /** Beim Verlassen des Lesers: sofort speichern, falls noch etwas offen ist. */
    fun speichernJetzt() {
        if (anzahl == 0) return
        wartend?.cancel()
        val s = _seite.value
        wartend = speicherScope.launch { speichern(s) }
    }

    private suspend fun speichern(s: Int) {
        if (s == gespeicherteSeite) return
        try {
            fortschritt.schreiben(
                buchId,
                // Letzte Seite → fertig; sonst null statt false, damit ABS ein fertiges Buch nicht zurücksetzt.
                FortschrittSetzen(comicAnteil(s, anzahl), comicLocator(s), fertig = if (s == anzahl - 1) true else null),
            )
            gespeicherteSeite = s
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Netz weg oder Serverfehler: beim nächsten Blättern oder Verlassen noch einmal versuchen.
        }
    }

    class Fabrik(
        private val fortschritt: FortschrittWeg,
        private val quelle: ComicQuelle,
        private val buchId: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ComicReaderViewModel(fortschritt, quelle::inhalt, buchId) as T
    }
}
