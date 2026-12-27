package app.dogear.app.lesen.readium

import app.dogear.shared.FortschrittSetzen
import org.json.JSONException
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator

/** Ab diesem Gesamtfortschritt gilt ein EPUB/PDF als fertig gelesen. */
const val FERTIG_AB = 0.99

/**
 * Readium-Locator als ABS-Fortschritt: Anteil 0..1 und der Locator unverändert als JSON.
 * `fertig` ist nur true (ab [FERTIG_AB]) oder null, nie false (siehe [FortschrittSetzen.fertig]).
 */
fun locatorSpeichern(locator: Locator): FortschrittSetzen {
    val anteil = locator.locations.totalProgression ?: 0.0
    return FortschrittSetzen(
        anteil = anteil,
        locator = locator.toJSON().toString(),
        fertig = if (anteil >= FERTIG_AB) true else null,
    )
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
