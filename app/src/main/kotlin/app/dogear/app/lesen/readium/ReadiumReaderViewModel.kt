package app.dogear.app.lesen.readium

import androidx.fragment.app.FragmentFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.BuchFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.readium.adapter.pdfium.navigator.PdfiumEngineProvider
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.pdf.PdfNavigatorFactory
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import kotlin.coroutines.cancellation.CancellationException

/** Wartezeit nach dem letzten Blättern, bevor die Position zum Server geht. */
private const val SPEICHER_VERZOEGERUNG_MS = 2000L

/**
 * Öffnet ein EPUB oder PDF und hält die Leseposition. Gespeichert wird wie im Comic-Leser in
 * [speicherScope], damit eine Anfrage beim Schliessen nicht mit dem ViewModel abgebrochen wird.
 */
class ReadiumReaderViewModel(
    private val api: ServerApi,
    private val buchId: String,
    val format: BuchFormat,
    /** Lädt und öffnet das Buch (`Publikationen::oeffnen`); im Test ersetzbar. */
    private val oeffnen: suspend (buchId: String, endung: String) -> Publication,
    private val einstellungsSpeicher: LeseEinstellungenSpeicher,
    private val speicherScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : ViewModel() {
    private val _zustand = MutableStateFlow<Laden<Publication>>(Laden.Laeuft)
    val zustand: StateFlow<Laden<Publication>> = _zustand.asStateFlow()

    private val _einstellungen = MutableStateFlow(einstellungsSpeicher.laden())
    val einstellungen: StateFlow<LeseEinstellungen> = _einstellungen.asStateFlow()

    /** Zuletzt sichtbare Stelle; null, solange nichts geladen ist. */
    private val _locator = MutableStateFlow<Locator?>(null)
    val locator: StateFlow<Locator?> = _locator.asStateFlow()

    private var gespeichert: String? = null
    private var wartend: Job? = null

    init { laden() }

    fun nochmals() {
        _zustand.value = Laden.Laeuft
        laden()
    }

    private fun laden() {
        viewModelScope.launch {
            _zustand.value = ladeAls {
                val endung = if (format == BuchFormat.PDF) "pdf" else "epub"
                val publikation = oeffnen(buchId, endung)
                val gespeicherterLocator = try {
                    api.fortschritt(buchId)?.locator
                } catch (e: ApiFehler) {
                    // Ohne Position lässt sich trotzdem lesen.
                    null
                }
                val start = locatorLaden(gespeicherterLocator)
                _locator.value = start
                gespeichert = start?.let { locatorSpeichern(it).locator }
                publikation
            }
        }
    }

    /**
     * Fabrik für den Navigator. Er beginnt an der zuletzt bekannten Stelle, damit auch ein nach dem
     * Drehen neu erzeugter Navigator dort weiterliest.
     */
    @OptIn(ExperimentalReadiumApi::class)
    fun navigatorFabrik(publikation: Publication): FragmentFactory =
        if (format == BuchFormat.PDF) {
            PdfNavigatorFactory(publikation, PdfiumEngineProvider())
                .createFragmentFactory(initialLocator = _locator.value)
        } else {
            EpubNavigatorFactory(publikation)
                .createFragmentFactory(
                    initialLocator = _locator.value,
                    initialPreferences = _einstellungen.value.alsEpubPreferences(),
                )
        }

    /** Der Navigator meldet eine neue Stelle; gespeichert wird nach kurzer Ruhe. */
    fun locatorGewechselt(neu: Locator) {
        if (_zustand.value !is Laden.Fertig) return
        // Ohne Gesamtfortschritt (z. B. erste Meldung des PDF-Navigators) würde der Anteil auf 0 fallen.
        if (neu.locations.totalProgression == null) return
        _locator.value = neu
        wartend?.cancel()
        wartend = speicherScope.launch {
            delay(SPEICHER_VERZOEGERUNG_MS)
            speichern(neu)
        }
    }

    /** Beim Verlassen des Lesers: sofort speichern, falls noch etwas offen ist. */
    fun speichernJetzt() {
        val l = _locator.value ?: return
        wartend?.cancel()
        wartend = speicherScope.launch { speichern(l) }
    }

    fun einstellungenAendern(neu: LeseEinstellungen) {
        _einstellungen.value = neu
        einstellungsSpeicher.speichern(neu)
    }

    private suspend fun speichern(l: Locator) {
        val f = locatorSpeichern(l)
        if (f.locator == gespeichert) return
        try {
            api.fortschrittSetzen(buchId, f)
            gespeichert = f.locator
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Netz weg oder Serverfehler: beim nächsten Blättern oder Verlassen noch einmal versuchen.
        }
    }

    override fun onCleared() {
        (_zustand.value as? Laden.Fertig)?.wert?.close()
    }

    class Fabrik(
        private val api: ServerApi,
        private val buchId: String,
        private val format: BuchFormat,
        private val publikationen: Publikationen,
        private val einstellungsSpeicher: LeseEinstellungenSpeicher,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ReadiumReaderViewModel(api, buchId, format, publikationen::oeffnen, einstellungsSpeicher) as T
    }
}
