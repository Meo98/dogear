package app.dogear.shared

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Gemeinsames JSON-Format für Server und App. */
val DogearJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
enum class BuchFormat {
    EPUB, PDF, CBR, CBZ, HOERBUCH, ANDERES;

    companion object {
        /** Ordnet eine Dateiendung (ohne Punkt, Gross-/Kleinschreibung egal) einem Format zu. */
        fun ausEndung(endung: String?): BuchFormat = when (endung?.lowercase()) {
            "epub" -> EPUB
            "pdf" -> PDF
            "cbr" -> CBR
            "cbz" -> CBZ
            else -> ANDERES
        }
    }
}

@Serializable
data class BuchKurz(
    val id: String,
    val titel: String,
    val autor: String?,
    val reihe: String?,
    val format: BuchFormat,
    val hinzugefuegt: Long,
    val fortschritt: Double?,
)

@Serializable
data class BuchDetail(
    val kurz: BuchKurz,
    val beschreibung: String?,
    val seiten: Int?,
    val dauerSekunden: Double?,
    val dateiGroesse: Long?,
)

@Serializable
data class Fortschritt(
    val buchId: String,
    val anteil: Double,
    val locator: String?,
    val fertig: Boolean,
    val aktualisiert: Long,
)

@Serializable
data class FortschrittSetzen(
    val anteil: Double,
    val locator: String?,
    /**
     * true = Buch fertig gelesen; null = nichts dazu sagen. Kein false: ABS 2.38 setzt bei
     * isFinished:false einen fertigen Eintrag auf progress 0 und finishedAt null zurück.
     */
    val fertig: Boolean? = null,
)

@Serializable
data class AnmeldeAnfrage(val benutzer: String, val passwort: String)

@Serializable
data class AnmeldeAntwort(val token: String, val benutzer: String)

@Serializable
data class ComicSeite(val index: Int, val name: String)

@Serializable
data class ComicInhalt(val buchId: String, val seiten: List<ComicSeite>)

@Serializable
data class Fehler(val meldung: String)
