package app.liber.app.lesen.readium

import app.liber.shared.FortschrittSetzen
import org.json.JSONException
import kotlin.coroutines.cancellation.CancellationException
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.mediatype.MediaType

/** Ab diesem Gesamtfortschritt gilt ein EPUB als fertig gelesen. */
const val FERTIG_AB = 0.99

/**
 * Readium-Locator als ABS-Fortschritt: Anteil 0..1 und der Locator unverändert als JSON.
 * `fertig` ist nur true oder null, nie false (siehe [FortschrittSetzen.fertig]): ein EPUB ab
 * [FERTIG_AB], ein PDF erst auf der letzten Seite ([seiten], wie im Web). Ohne bekannte Seitenzahl
 * wird ein PDF nie fertig, denn totalProgression ist dort (Seite - 1) / Seiten und erreicht 1 nie.
 */
fun locatorSpeichern(locator: Locator, seiten: Int? = null): FortschrittSetzen {
    val anteil = locator.locations.totalProgression ?: 0.0
    val fertig = if (locator.mediaType.matches(MediaType.PDF)) {
        val seite = locator.locations.position
        seiten != null && seite != null && seite >= seiten
    } else {
        anteil >= FERTIG_AB
    }
    return FortschrittSetzen(
        anteil = anteil,
        locator = locator.toJSON().toString(),
        fertig = if (fertig) true else null,
    )
}

/** Längere Textstellen werden nicht gespeichert (sie gingen in jede Speicherung und Warteschlange). */
const val TEXTSTELLE_MAX = 300

/** So viel Umfeld vor und nach der Textstelle geht mit. */
private const val UMFELD_MAX = 60

/**
 * Ergänzt [aktuell] um die Textstelle des ersten sichtbaren Elements ([sichtbar]), damit der
 * Web-Leser genau dort weiterliest. Nur bei gleichem Kapitel und nicht leerem Text bis
 * [TEXTSTELLE_MAX] Zeichen (sonst reicht die Progression); das Umfeld wird auf [UMFELD_MAX] Zeichen
 * gekürzt. Die Positionen (progression, position, totalProgression) bleiben immer die von [aktuell].
 */
fun mitTextstelle(aktuell: Locator, sichtbar: Locator?): Locator {
    if (sichtbar == null || sichtbar.href != aktuell.href) return aktuell
    val text = sichtbar.text
    val highlight = text.highlight
    if (highlight.isNullOrBlank() || highlight.length > TEXTSTELLE_MAX) return aktuell
    return aktuell.copy(
        text = Locator.Text(
            before = text.before?.takeLast(UMFELD_MAX),
            highlight = highlight,
            after = text.after?.take(UMFELD_MAX),
        ),
    )
}

/**
 * Holt die erste sichtbare Stelle über [holen] (`firstVisibleElementLocator`). Ein Fehler der WebView
 * ergibt null, damit das Sammeln der Stellen und damit das Speichern weiterläuft; ein Abbruch bleibt einer.
 */
suspend fun ersteSichtbareStelle(holen: suspend () -> Locator?): Locator? =
    try {
        holen()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

/** Gespeicherten Locator lesen; fehlt er, ist er kaputt oder gehört er zum Comic-Leser → null. */
fun locatorLaden(json: String?): Locator? {
    if (json.isNullOrBlank()) return null
    return try {
        Locator.fromJSON(JSONObject(json))
    } catch (e: JSONException) {
        null
    }
}
