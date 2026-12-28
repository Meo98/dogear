package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe

/**
 * Metadaten, wie ein Leser sie aus einer Datei (oder Beigabe wie OPF) holt.
 * Jedes Feld ist optional; was fehlt, bleibt null bzw. leer.
 * `beschreibungHtml` ist ungefiltertes HTML aus der Quelle. Vor dem Speichern wird es mit
 * `htmlZuText` (verwaltung/Regeln.kt) in Klartext gewandelt; Clients bekommen nie HTML (E4).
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
)

/** Ergebnis eines Lesers: Metadaten und, falls gefunden, die rohen Bytes des Covers. */
data class Gelesen(val meta: Metadaten, val cover: ByteArray?) {
    override fun equals(other: Any?): Boolean =
        other is Gelesen && meta == other.meta &&
            (cover?.contentEquals(other.cover) ?: (other.cover == null))

    override fun hashCode(): Int = 31 * meta.hashCode() + (cover?.contentHashCode() ?: 0)
}

/** Die Datei ist kaputt oder nicht das, was sie vorgibt (z. B. kein ZIP, kein OPF). */
class UngueltigeDatei(val meldung: String, ursache: Throwable? = null) : Exception(meldung, ursache)
