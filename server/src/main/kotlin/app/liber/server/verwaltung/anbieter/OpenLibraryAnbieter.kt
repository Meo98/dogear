package app.liber.server.verwaltung.anbieter

import io.ktor.client.HttpClient
import io.ktor.client.request.parameter

/**
 * Open Library (`search.json`, ohne Schlüssel), die Vorgabe für Bücher und Comics. Cover über
 * `covers.openlibrary.org` aus `cover_i`; als ISBN gilt die erste 13-stellige, sonst die erste.
 */
class OpenLibraryAnbieter(
    private val http: HttpClient,
    basis: String = "https://openlibrary.org",
) : Anbieter {
    override val name = "openlibrary"
    private val basis = basis.trimEnd('/')

    override suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer> {
        val antwort = jsonHolen(http, "$basis/search.json") {
            parameter("title", titel)
            if (autor.isNotBlank()) parameter("author", autor)
            parameter("limit", MAX_TREFFER)
            parameter("fields", "key,title,subtitle,author_name,first_publish_year,isbn,cover_i")
        }
        return antwort["docs"].liste().asSequence().mapNotNull { it.objekt() }.mapNotNull { d ->
            val t = d["title"].text() ?: return@mapNotNull null
            val isbns = d["isbn"].texte()
            AnbieterTreffer(
                titel = t,
                untertitel = d["subtitle"].text(),
                autoren = d["author_name"].texte(),
                jahr = jahrAus(d["first_publish_year"].text()),
                isbn = isbns.firstOrNull { it.length == 13 } ?: isbns.firstOrNull(),
                coverUrl = d["cover_i"].text()?.toLongOrNull()?.takeIf { it > 0 }
                    ?.let { "https://covers.openlibrary.org/b/id/$it-L.jpg" },
            )
        }.fertig()
    }
}
