package app.dogear.server.vorschlag

import app.dogear.server.quelle.ShelfmarkClient
import app.dogear.server.quelle.ShelfmarkFehler

/** Ausweichquelle: beliebteste Shelfmark-Treffer zum Suchwort des Genres (kein echter Genre-Filter). */
class ShelfmarkQuelle(private val shelfmark: ShelfmarkClient) : VorschlagQuelle {
    override val name = "shelfmark"

    override suspend fun beliebtIn(genre: Genre, sprache: String?, limit: Int): List<Kandidat> =
        try {
            shelfmark.beliebt(genre.suchwort, limit).map { Kandidat(it.titel, it.autoren, it.jahr, name, it) }
        } catch (e: ShelfmarkFehler) {
            throw QuellenFehler("Shelfmark: ${e.message}", e)
        }
}
