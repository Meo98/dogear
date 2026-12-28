package app.liber.app.lesen.readium

import androidx.fragment.app.FragmentFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.sync.FortschrittWeg
import app.liber.app.ui.Laden
import app.liber.app.ui.ladeAls
import app.liber.shared.BuchFormat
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
import org.readium.r2.shared.publication.services.positions
import kotlin.coroutines.cancellation.CancellationException

/** Wartezeit nach dem letzten Blättern, bevor die Position gespeichert wird. */
private const val SPEICHER_VERZOEGERUNG_MS = 2000L

/** So lange nach der Wahl im Inhaltsverzeichnis zählt die nächste neue Stelle als dessen Ziel. */
private const val INHALT_SPRUNG_FRIST_MS = 3000L

/**
 * Öffnet ein EPUB oder PDF und hält die Leseposition. Gelesen und gespeichert wird über [fortschritt]
 * (online direkt, offline lokal mit späterem Abgleich). Gespeichert wird wie im Comic-Leser in
 * [speicherScope], damit eine Anfrage beim Schliessen nicht mit dem ViewModel abgebrochen wird.
 */
class ReadiumReaderViewModel(
    private val fortschritt: FortschrittWeg,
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

    /** Seitenzahl eines PDFs (für «fertig» auf der letzten Seite); bei EPUB null. */
    @Volatile private var seiten: Int? = null
    private var wartend: Job? = null

    /** Ein Eintrag im Inhaltsverzeichnis wurde gewählt; die nächste neue Stelle entscheidet, ob es zurückging. */
    @Volatile private var inhaltSprung = false
    private var inhaltAblauf: Job? = null

    /** Zähler der Sprünge zurück über das Inhaltsverzeichnis; liegt er über [gespeicherterSprung], wartet einer aufs Speichern. */
    @Volatile private var sprungNr = 0
    @Volatile private var gespeicherterSprung = 0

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
                if (format == BuchFormat.PDF) {
                    seiten = publikation.metadata.numberOfPages ?: publikation.positions().size.takeIf { it > 0 }
                }
                val gespeicherterLocator = try {
                    fortschritt.lesen(buchId)?.locator
                } catch (e: ApiFehler) {
                    // Ohne Position lässt sich trotzdem lesen.
                    null
                }
                val start = locatorLaden(gespeicherterLocator)
                _locator.value = start
                gespeichert = start?.let { locatorSpeichern(it, seiten).locator }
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

    /**
     * Der Leser hat im Inhaltsverzeichnis einen Eintrag gewählt. Führt die nächste neue Stelle zurück,
     * gilt das als ausdrückliche Aktion: sie ersetzt auch einen weiteren Stand anderswo.
     */
    fun inhaltGewaehlt() {
        inhaltSprung = true
        // Meldet der Navigator nie eine neue Stelle (go() ohne Wirkung), darf der Sprung nicht für spätere Seiten gelten.
        inhaltAblauf?.cancel()
        inhaltAblauf = speicherScope.launch {
            delay(INHALT_SPRUNG_FRIST_MS)
            inhaltSprung = false
        }
    }

    /**
     * Der Navigator meldet eine neue Stelle; gespeichert wird nach kurzer Ruhe. [sichtbar] ist das erste
     * sichtbare Element (nur EPUB); seine Textstelle geht mit, damit der Web-Leser genau dort weiterliest.
     */
    fun locatorGewechselt(aktuell: Locator, sichtbar: Locator? = null) {
        if (_zustand.value !is Laden.Fertig) return
        // Ohne Gesamtfortschritt (z. B. erste Meldung des PDF-Navigators) würde der Anteil auf 0 fallen.
        val gesamt = aktuell.locations.totalProgression ?: return
        val neu = mitTextstelle(aktuell, sichtbar)
        val bisher = _locator.value?.locations?.totalProgression
        // Dieselbe Stelle nochmals gemeldet: der Sprung aus dem Inhaltsverzeichnis steht noch aus.
        if (inhaltSprung && gesamt != bisher) {
            inhaltSprung = false
            inhaltAblauf?.cancel()
            if (bisher != null && gesamt < bisher) sprungNr++
        }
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
        val f = locatorSpeichern(l, seiten)
        val nr = sprungNr
        val ausdruecklich = nr != gespeicherterSprung
        if (f.locator == gespeichert && !ausdruecklich) return
        try {
            fortschritt.schreiben(buchId, f, ausdruecklich)
            gespeicherterSprung = nr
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
        private val fortschritt: FortschrittWeg,
        private val buchId: String,
        private val format: BuchFormat,
        private val publikationen: Publikationen,
        private val einstellungsSpeicher: LeseEinstellungenSpeicher,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ReadiumReaderViewModel(fortschritt, buchId, format, publikationen::oeffnen, einstellungsSpeicher) as T
    }
}
