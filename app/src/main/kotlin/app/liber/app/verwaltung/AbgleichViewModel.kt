package app.liber.app.verwaltung

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.ui.Laden
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.Faehigkeit
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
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

/** Meldungen wörtlich wie im Web (abgleich.svelte.ts). */
const val TREFFER_ABGELAUFEN = "Treffer abgelaufen – bitte neu suchen"
const val UEBERNOMMEN = "Metadaten übernommen"

/** Anzeigenamen der Anbieter wie im Web (`ANBIETER_NAME`). */
val ANBIETER_NAME: Map<String, String> = mapOf(
    "google" to "Google Books",
    "openlibrary" to "Open Library",
    "audible.de" to "Audible.de",
    "itunes" to "iTunes",
)

const val KEINE_TREFFER = "Keine Treffer"
const val KEINE_TREFFER_GOOGLE =
    "Keine Treffer. Google Books begrenzt Anfragen ohne API-Schlüssel – anderen Anbieter versuchen."

/** Häkchen je Treffer, in dieser Reihenfolge an den Server. */
val ABGLEICH_FELDER: Map<TrefferFeld, String> = linkedMapOf(
    TrefferFeld.TITEL to "Titel",
    TrefferFeld.AUTOREN to "Autor",
    TrefferFeld.REIHE to "Reihe",
    TrefferFeld.BESCHREIBUNG to "Beschreibung",
    TrefferFeld.COVER to "Cover",
)

/**
 * Metadaten abgleichen wie `abgleich.svelte.ts` im Web: suchen, einen Treffer wählen, gewählte Felder übernehmen
 * (nie blind den ersten). [stand] ist ABS-`updatedAt` beim Öffnen; ein 409 lässt ihn mit [neuLaden] frisch holen.
 * Pro geöffnetem Blatt ein ViewModel; es sucht beim Anlegen sofort mit Titel und Autor des Buchs.
 */
class AbgleichViewModel(
    private val api: ServerApi,
    val buch: BuchKurz,
    private var stand: Long,
    rechte: VerwaltungsRechte,
) : ViewModel() {
    val titel = MutableStateFlow(buch.titel)
    val autor = MutableStateFlow(buch.autor.orEmpty())

    // Open Library für Bücher und Comics: Google Books liefert ohne API-Schlüssel oft nichts (429).
    private val _anbieter = MutableStateFlow(if (buch.format == BuchFormat.HOERBUCH) "audible.de" else "openlibrary")
    val anbieter: StateFlow<String> = _anbieter.asStateFlow()

    /** Ergebnis der Suche; null = (noch) nicht gesucht, z. B. ohne Titel. */
    private val _treffer = MutableStateFlow<Laden<List<Treffer>>?>(null)
    val treffer: StateFlow<Laden<List<Treffer>>?> = _treffer.asStateFlow()

    /** Meldung zum Übernehmen (409, 422, 502, abgelaufen …); bleibt, bis neu gesucht oder übernommen wird. */
    private val _fehler = MutableStateFlow<String?>(null)
    val fehler: StateFlow<String?> = _fehler.asStateFlow()

    private val _uebernimmt = MutableStateFlow(false)
    val uebernimmt: StateFlow<Boolean> = _uebernimmt.asStateFlow()

    /** 409 beim Übernehmen: der `stand` ist überholt; «Neu laden» holt ihn frisch, dann erneut übernehmen. */
    private val _veraltet = MutableStateFlow(false)
    val veraltet: StateFlow<Boolean> = _veraltet.asStateFlow()

    /** «Neu laden» läuft. */
    private val _laedtStand = MutableStateFlow(false)
    val laedtStand: StateFlow<Boolean> = _laedtStand.asStateFlow()

    /** Übernommen: das Blatt schliesst sich, der Aufrufer lädt neu (mit [uebernommen]). */
    private val _fertig = MutableStateFlow(false)
    val fertig: StateFlow<Boolean> = _fertig.asStateFlow()

    /** Die übernommenen Felder, gesetzt mit [fertig] (bei COVER lädt das Detail das Bild neu). */
    var uebernommen: List<TrefferFeld> = emptyList()
        private set

    /** Ein 403 oder 409: die Rechte sind neu zu laden (frische Rechte blenden das Cover-Häkchen aus). */
    private val _rechteVeraltet = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val rechteVeraltet: SharedFlow<Unit> = _rechteVeraltet.asSharedFlow()

    private val _rechte = MutableStateFlow(rechte)

    /** Häkchen «Cover» nur mit Hochladerecht und wenn ABS Cover nicht im Buchordner ablegt. */
    private val _coverSichtbar = MutableStateFlow(coverRecht(rechte))
    val coverSichtbar: StateFlow<Boolean> = _coverSichtbar.asStateFlow()

    /** Vom Benutzer geänderte Häkchen je `trefferId`; fehlt ein Eintrag, gilt die Vorgabe. */
    private val _wahl = MutableStateFlow<Map<String, Set<TrefferFeld>>>(emptyMap())
    val wahl: StateFlow<Map<String, Set<TrefferFeld>>> = _wahl.asStateFlow()

    private var suchLauf: Job? = null
    /** Zählt Suchen: nur die Antwort der neuesten zählt. */
    private var suchNr = 0

    init { suchen() }

    /** Neu geladene Rechte übernehmen. */
    fun rechteSetzen(r: VerwaltungsRechte) {
        _rechte.value = r
        _coverSichtbar.value = coverRecht(r)
    }

    /**
     * Libers eigene Anbieter (Fähigkeit `eigene_anbieter`) übernehmen kein iTunes-Cover (Lizenz); die Vorschau bleibt.
     * Unter ABS übernimmt ABS es wie bisher.
     */
    fun nurVorschau(t: Treffer): Boolean = t.anbieter == "itunes" && _rechte.value.kann(Faehigkeit.EIGENE_ANBIETER)

    fun erlaubt(t: Treffer, f: TrefferFeld): Boolean =
        f != TrefferFeld.COVER || (_coverSichtbar.value && t.hatCover && !nurVorschau(t))

    /** Gewählte Felder des Treffers in Feldreihenfolge; Vorgabe: alle erlaubten. */
    fun gewaehlt(t: Treffer): List<TrefferFeld> {
        val wahl = _wahl.value[t.trefferId]
        return ABGLEICH_FELDER.keys.filter { (wahl == null || it in wahl) && erlaubt(t, it) }
    }

    fun umschalten(t: Treffer, f: TrefferFeld, an: Boolean) {
        val neu = gewaehlt(t).toMutableSet().apply { if (an) add(f) else remove(f) }
        _wahl.update { it + (t.trefferId to neu) }
    }

    /** Sucht mit Titel, Autor und Anbieter; eine laufende Suche wird abgebrochen. */
    fun suchen() {
        suchLauf?.cancel()
        val nr = ++suchNr
        _fehler.value = null
        // Neue Suche, neue Treffer-IDs: alte Häkchen vergessen.
        _wahl.value = emptyMap()
        val t = titel.value.trim()
        if (t.isEmpty()) {
            suchLauf = null
            _treffer.value = null
            return
        }
        val a = autor.value.trim()
        val anbieter = _anbieter.value
        _treffer.value = Laden.Laeuft
        suchLauf = viewModelScope.launch {
            val ergebnis: Laden<List<Treffer>> = try {
                Laden.Fertig(api.treffer(buch.id, anbieter, t, a))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                Laden.Fehler(fehlerText(e, "Suche fehlgeschlagen"))
            }
            if (nr == suchNr) _treffer.value = ergebnis
        }
    }

    /** Text bei leerer Trefferliste; ABS beantwortet ein Google-429 mit einer leeren Liste. */
    fun keineTrefferText(): String = if (_anbieter.value == "google") KEINE_TREFFER_GOOGLE else KEINE_TREFFER

    fun anbieterWaehlen(a: String) {
        if (a == _anbieter.value) return
        _anbieter.value = a
        suchen()
    }

    /** Übernimmt die gewählten (und erlaubten) Felder des Treffers; ohne Felder geschieht nichts. */
    fun uebernehmen(trefferId: String, felder: List<TrefferFeld>) {
        if (_uebernimmt.value || _laedtStand.value || _fertig.value) return
        val t = (_treffer.value as? Laden.Fertig)?.wert?.firstOrNull { it.trefferId == trefferId }
        // Cover nur mit Recht und Bild; unbekannter Treffer (z. B. eben neu gesucht): nur ohne Cover.
        val gesendet = ABGLEICH_FELDER.keys.filter { f ->
            f in felder && (if (t != null) erlaubt(t, f) else f != TrefferFeld.COVER)
        }
        if (gesendet.isEmpty()) return
        _uebernimmt.value = true
        _fehler.value = null
        viewModelScope.launch {
            try {
                api.abgleichen(buch.id, TrefferUebernehmen(trefferId, gesendet, stand))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _uebernimmt.value = false
                val status = (e as? ApiFehler.Server)?.status
                if (status == 404) {
                    // Treffer nach 30 min verfallen: gleich neu suchen, die Meldung bleibt stehen.
                    suchen()
                    _fehler.value = TREFFER_ABGELAUFEN
                    return@launch
                }
                // 409 heisst «inzwischen geändert» oder «Cover liegen in ABS im Buchordner».
                _fehler.value = fehlerText(e, "Übernehmen fehlgeschlagen")
                if (status == 409) {
                    _rechteVeraltet.tryEmit(Unit)
                    _veraltet.value = true
                }
                return@launch
            }
            uebernommen = gesendet
            _uebernimmt.value = false
            _fertig.value = true
        }
    }

    /** Nach einem 409: den aktuellen `stand` holen; Suche und Treffer bleiben, danach erneut übernehmen. */
    fun neuLaden() {
        if (_laedtStand.value || _uebernimmt.value) return
        _laedtStand.value = true
        viewModelScope.launch {
            try {
                stand = api.metadaten(buch.id).stand
                _veraltet.value = false
                _fehler.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                _fehler.value = fehlerText(e, "Laden fehlgeschlagen")
            } finally {
                _laedtStand.value = false
            }
        }
    }

    private fun fehlerText(e: ApiFehler, sonst: String) = aktionsFehlerText(e, sonst) { _rechteVeraltet.tryEmit(Unit) }

    private fun coverRecht(r: VerwaltungsRechte) = r.hochladen && !r.coverImBuchordner

    class Fabrik(
        private val api: ServerApi,
        private val buch: BuchKurz,
        private val stand: Long,
        private val rechte: VerwaltungsRechte,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AbgleichViewModel(api, buch, stand, rechte) as T
    }
}
