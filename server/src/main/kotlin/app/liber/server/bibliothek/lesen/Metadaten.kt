package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe

/**
 * Metadaten, wie ein Leser sie aus einer Datei (oder Beigabe wie OPF) holt.
 * Jedes Feld ist optional; was fehlt, bleibt null bzw. leer.
 * `beschreibungHtml` ist ungefiltertes HTML aus der Quelle. Vor dem Speichern wird es mit
 * `htmlZuText` (verwaltung/Regeln.kt) in Klartext gewandelt; Clients bekommen nie HTML (E4).
 * Das macht [zusammenfuehren]: Es füllt [beschreibung] mit dem bereinigten Klartext. Die Leser
 * setzen [beschreibung] nie selbst.
 */
data class Metadaten(
    val titel: String? = null,
    val untertitel: String? = null,
    val autoren: List<String> = emptyList(),
    val sprecher: List<String> = emptyList(),
    val reihen: List<Reihe> = emptyList(),
    val beschreibungHtml: String? = null,
    val isbn: String? = null,
    val asin: String? = null,
    val sprache: String? = null,
    val verlag: String? = null,
    val jahr: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    /** Klartext der Beschreibung, nur nach [zusammenfuehren] gesetzt (E4, E8). */
    val beschreibung: String? = null,
)

/** Ergebnis eines Lesers: Metadaten und, falls gefunden, die rohen Bytes des Covers. */
data class Gelesen(val meta: Metadaten, val cover: ByteArray?) {
    override fun equals(other: Any?): Boolean =
        other is Gelesen && meta == other.meta &&
            (cover?.contentEquals(other.cover) ?: (other.cover == null))

    override fun hashCode(): Int = 31 * meta.hashCode() + (cover?.contentHashCode() ?: 0)
}

/**
 * Die Datei ist kaputt oder nicht das, was sie vorgibt (z. B. kein ZIP, kein OPF). [voruebergehend]: nicht die
 * Datei ist schuld, sondern Zeitüberschreitung oder Unterbrechung; der Scanner liest sie im nächsten Lauf neu.
 */
class UngueltigeDatei(
    val meldung: String,
    ursache: Throwable? = null,
    val voruebergehend: Boolean = false,
) : Exception(meldung, ursache)

/**
 * Der Leser hat gerade keinen freien Platz (begrenzter Pool, E7). Die Datei ist deswegen nicht
 * kaputt: Der Scanner versucht es später erneut und markiert nichts als ungültig (E10).
 */
class LeserAusgelastet(val meldung: String, ursache: Throwable? = null) : Exception(meldung, ursache)
