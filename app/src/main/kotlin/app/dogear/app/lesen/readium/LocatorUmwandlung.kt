package app.dogear.app.lesen.readium

import app.dogear.shared.FortschrittSetzen
import org.json.JSONException
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator

/** Readium-Locator als ABS-Fortschritt: Anteil 0..1 und der Locator unverändert als JSON. */
fun locatorSpeichern(locator: Locator): FortschrittSetzen = FortschrittSetzen(
    anteil = locator.locations.totalProgression ?: 0.0,
    locator = locator.toJSON().toString(),
)

/** Gespeicherten Locator lesen; fehlt er, ist er kaputt oder gehört er zum Comic-Leser → null. */
fun locatorLaden(json: String?): Locator? {
    if (json.isNullOrBlank()) return null
    return try {
        Locator.fromJSON(JSONObject(json))
    } catch (e: JSONException) {
        null
    }
}
