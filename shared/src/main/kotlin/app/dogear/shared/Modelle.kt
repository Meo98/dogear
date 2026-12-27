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
    /** Gesamtdauer eines Hörbuchs in Sekunden; für die Restzeit auf der Kachel. */
    val dauerSekunden: Double? = null,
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
    /** Hörbuch: Abspielposition in Sekunden (ABS `currentTime`); sonst null. */
    val sekunden: Double? = null,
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
    /** Hörbuch: Abspielposition in Sekunden; gesetzt = Audio-Fortschritt (E-Book-Felder entfallen). */
    val sekunden: Double? = null,
    /** Hörbuch: Gesamtdauer in Sekunden. */
    val dauer: Double? = null,
)

@Serializable
data class AnmeldeAnfrage(val benutzer: String, val passwort: String)

@Serializable
data class AnmeldeAntwort(val token: String, val benutzer: String)

@Serializable
data class ComicSeite(val index: Int, val name: String)

@Serializable
data class ComicInhalt(val buchId: String, val seiten: List<ComicSeite>)

/** Kapitel eines Hörbuchs; Zeiten in Sekunden ab Buchanfang. */
@Serializable
data class Kapitel(val index: Int, val titel: String, val start: Double, val ende: Double)

/** Eine Audiodatei; `index` = Position in der Spurliste (0-basiert), `start` = Offset im Gesamtbuch. */
@Serializable
data class Spur(val index: Int, val start: Double, val dauer: Double, val mime: String)

@Serializable
data class HoerbuchInhalt(
    val buchId: String,
    val dauer: Double,
    val kapitel: List<Kapitel>,
    val spuren: List<Spur>,
)

@Serializable
data class Fehler(val meldung: String)
