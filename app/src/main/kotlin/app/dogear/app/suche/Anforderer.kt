package app.dogear.app.suche

import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Laden
import app.dogear.app.ui.ladeAls
import app.dogear.shared.AnfordernAnfrage
import app.dogear.shared.Angebot
import app.dogear.shared.Art
import app.dogear.shared.Fund
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

const val ANGEFORDERT_MELDUNG = "Angefordert – du findest es unter Meine Anfragen"

/** Offenes «Andere Version»-Blatt: Fund, gewählte Art und die geladenen Angebote. */
data class Blatt(val fund: Fund, val art: Art, val angebote: Laden<List<Angebot>>)

/** Dialog «Schon in deiner Bibliothek»: das vorhandene Buch und die zurückgestellte Anforderung. */
data class SchonVorhanden(val buchId: String, val fund: Fund, val art: Art, val angebotId: String?)

/** Schlüssel einer Anforderung: `quelleId|ART`. */
fun anforderSchluessel(fund: Fund, art: Art) = "${fund.quelleId}|${art.name}"

/** Anfordern eines Funds samt Blatt «Andere Version» und Dialog «Schon in deiner Bibliothek»; von Suche und Fund-Detail geteilt. */
class Anforderer(private val api: ServerApi, private val scope: CoroutineScope) {
    /** Einmalige Meldung für die Snackbar; [meldungGezeigt] löscht sie. */
    private val _meldung = MutableStateFlow<String?>(null)
    val meldung: StateFlow<String?> = _meldung.asStateFlow()

    /** Schlüssel (`quelleId|art`) der gerade laufenden Anforderungen; sperrt Doppeltipps. */
    private val _anfordernd = MutableStateFlow<Set<String>>(emptySet())
    val anfordernd: StateFlow<Set<String>> = _anfordernd.asStateFlow()

    /** Schlüssel der in dieser Sitzung erfolgreich angeforderten Funde. */
    private val _angefordert = MutableStateFlow<Set<String>>(emptySet())
    val angefordert: StateFlow<Set<String>> = _angefordert.asStateFlow()

    private val _blatt = MutableStateFlow<Blatt?>(null)
    val blatt: StateFlow<Blatt?> = _blatt.asStateFlow()

    private val _schonVorhanden = MutableStateFlow<SchonVorhanden?>(null)
    val schonVorhanden: StateFlow<SchonVorhanden?> = _schonVorhanden.asStateFlow()

    private var blattAuftrag: Job? = null

    fun anfordern(fund: Fund, art: Art, angebotId: String? = null, trotzdem: Boolean = false) {
        val schluessel = anforderSchluessel(fund, art)
        if (schluessel in _anfordernd.value) return
        _anfordernd.update { it + schluessel }
        scope.launch {
            _meldung.value = try {
                api.anfordern(AnfordernAnfrage(fund.quelleId, art, angebotId, trotzdem, warnungOk = true))
                _angefordert.update { it + schluessel }
                ANGEFORDERT_MELDUNG
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler.SchonVorhanden) {
                _schonVorhanden.value = SchonVorhanden(e.buchId, fund, art, angebotId)
                null
            } catch (e: ApiFehler) {
                e.message ?: "Anfordern fehlgeschlagen"
            } finally {
                _anfordernd.update { it - schluessel }
            }
        }
    }

    /** «Trotzdem anfordern» im Dialog: schliesst ihn und schickt die Anforderung mit `trotzdem`. */
    fun trotzdemAnfordern() {
        val d = _schonVorhanden.value ?: return
        _schonVorhanden.value = null
        anfordern(d.fund, d.art, d.angebotId, trotzdem = true)
    }

    fun vorhandenSchliessen() { _schonVorhanden.value = null }

    fun meldungGezeigt() { _meldung.value = null }

    fun blattOeffnen(fund: Fund, art: Art = Art.BUCH) = angeboteLaden(fund, art)

    fun blattArt(art: Art) {
        val b = _blatt.value ?: return
        if (b.art != art) angeboteLaden(b.fund, art)
    }

    fun blattNochmals() {
        val b = _blatt.value ?: return
        angeboteLaden(b.fund, b.art)
    }

    fun blattSchliessen() {
        blattAuftrag?.cancel()
        _blatt.value = null
    }

    private fun angeboteLaden(fund: Fund, art: Art) {
        blattAuftrag?.cancel()
        _blatt.value = Blatt(fund, art, Laden.Laeuft)
        blattAuftrag = scope.launch {
            val l = ladeAls { api.angebote(fund.quelleId, art) }
            _blatt.update { if (it?.fund == fund && it.art == art) it.copy(angebote = l) else it }
        }
    }
}
