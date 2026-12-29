package app.liber.shared

import kotlinx.serialization.Serializable

/**
 * Was der angemeldete Benutzer in der Verwaltung darf; abgeleitet aus seinen ABS-Rechten bzw. seinem eigenen Konto.
 * `coverImBuchordner`: ABS speichert Cover im Buchordner (`storeCoverWithItem`); dann bietet Liber keine Cover an.
 * `absWebUrl`: Adresse der ABS-Weboberfläche für Dinge, die Liber nicht selbst kann; null = keine.
 * `faehigkeiten`: Werte aus [Faehigkeit], die der Server zusätzlich kann (nur unter eigenen Konten, sonst leer).
 */
@Serializable
data class VerwaltungsRechte(
    val admin: Boolean,
    val aendern: Boolean,
    val loeschen: Boolean,
    val hochladen: Boolean,
    val coverImBuchordner: Boolean,
    val absWebUrl: String?,
    val faehigkeiten: List<String> = emptyList(),
) {
    companion object {
        /** Ohne Anmeldung oder ohne passende ABS-Rechte. */
        val KEINE = VerwaltungsRechte(false, false, false, false, false, null)
    }
}

/** Ein Buch in einer Verwaltungsliste. `pfad` ist der ABS-`relPath` im Bibliotheksordner. */
@Serializable
data class VerwaltungsEintrag(
    val buch: BuchKurz,
    val pfad: String,
    /** ABS findet die Dateien nicht mehr (`isMissing`). */
    val fehlt: Boolean,
    /** ABS hält den Eintrag für ungültig (`isInvalid`). */
    val ungueltig: Boolean,
)

/** Übersicht der Verwaltung: fehlende Bücher, Gruppen von Doppelten, Bücher mit Dateinamen als Titel. */
@Serializable
data class VerwaltungUebersicht(
    val fehlend: List<VerwaltungsEintrag>,
    val doppelt: List<List<VerwaltungsEintrag>>,
    val dateinamenTitel: List<VerwaltungsEintrag>,
)

/** Warum ein Buch entfernt werden darf. */
@Serializable
enum class EntfernGrund { FEHLT, DOPPELT }

/** Bearbeitbare Metadaten eines Buchs. `stand` ist ABS-`updatedAt` in ms (gegen gleichzeitiges Ändern). */
@Serializable
data class MetadatenStand(
    val buchId: String,
    val titel: String,
    val autoren: List<String>,
    val reihe: String?,
    val reihenNummer: String?,
    val beschreibung: String?,
    val stand: Long,
)

/** Neue Metadaten; `stand` muss dem gelesenen [MetadatenStand.stand] entsprechen. */
@Serializable
data class MetadatenAendern(
    val titel: String,
    val autoren: List<String>,
    val reihe: String?,
    val reihenNummer: String?,
    val beschreibung: String?,
    val stand: Long,
)

/**
 * Ein Suchtreffer eines Metadaten-Anbieters. Der Server merkt sich den vollen Treffer unter
 * `trefferId`; nach aussen geht keine URL, nur ob ein Cover da ist.
 */
@Serializable
data class Treffer(
    val trefferId: String,
    val anbieter: String,
    val titel: String,
    val untertitel: String?,
    val autoren: String?,
    val jahr: String?,
    val reihe: String?,
    val reihenNummer: String?,
    val beschreibung: String?,
    val hatCover: Boolean,
)

/** Felder, die aus einem Treffer übernommen werden können. */
@Serializable
enum class TrefferFeld { TITEL, AUTOREN, REIHE, BESCHREIBUNG, COVER }

/** Gewählte Felder eines gespeicherten Treffers übernehmen; `stand` wie bei [MetadatenAendern]. */
@Serializable
data class TrefferUebernehmen(
    val trefferId: String,
    val felder: List<TrefferFeld>,
    val stand: Long,
)

/**
 * Metadaten-Anbieter, die ABS selbst abfragt (Wert von `provider` in `/api/search/books`). Open Library zuerst:
 * die Vorgabe für Bücher und Comics (Audible.de für Hörbücher).
 */
val METADATEN_ANBIETER: List<String> = listOf("openlibrary", "google", "audible.de", "itunes")
