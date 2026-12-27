package app.dogear.server.vorschlag

import app.dogear.shared.Fund

/**
 * Ein Buchvorschlag aus einer Quelle. [fund] ist gesetzt, wenn die Quelle schon Shelfmark ist;
 * dann gibt es kein Auflösen.
 */
data class Kandidat(
    val titel: String,
    val autoren: List<String>,
    val jahr: Int?,
    val quelle: String,
    val fund: Fund? = null,
)

/** Eine Quelle ist nicht erreichbar oder hat falsch geantwortet. */
class QuellenFehler(meldung: String, ursache: Throwable? = null) : Exception(meldung, ursache)

/**
 * Woher «Beliebt in <Genre>» kommt. Neue Quellen sind weitere Implementierungen und stehen in
 * `VORSCHLAG_QUELLEN`; die Reihenfolge dort ist die Rangfolge. Fehler: [QuellenFehler].
 */
interface VorschlagQuelle {
    val name: String
    suspend fun beliebtIn(genre: Genre, sprache: String?, limit: Int): List<Kandidat>
}
