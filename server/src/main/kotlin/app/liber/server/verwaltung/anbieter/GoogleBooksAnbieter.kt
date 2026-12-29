package app.liber.server.verwaltung.anbieter

import io.ktor.client.HttpClient
import io.ktor.client.request.parameter

/**
 * Google Books (`volumes`). Ohne [key] nur, solange die anonyme Quote reicht. Der Key steht nur im Query der
 * Anfrage: [AnbieterFehler] trägt weder URL noch Ursache, und geloggt werden nur Name und Status.
 */
class GoogleBooksAnbieter(
    private val http: HttpClient,
    key: String?,
    basis: String = "https://www.googleapis.com",
) : Anbieter {
    override val name = "google"
    private val key = key?.trim()?.takeIf { it.isNotEmpty() }
    private val basis = basis.trimEnd('/')

    override suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer> {
        val q = buildString {
            append("intitle:").append(titel)
            if (autor.isNotBlank()) append(" inauthor:").append(autor)
        }
        val antwort = jsonHolen(http, "$basis/books/v1/volumes") {
            parameter("q", q)
            parameter("maxResults", MAX_TREFFER)
            if (key != null) parameter("key", key)
        }
        return antwort["items"].liste().asSequence().mapNotNull { it.objekt()?.get("volumeInfo").objekt() }.mapNotNull { v ->
            val t = v["title"].text() ?: return@mapNotNull null
            val kennungen = v["industryIdentifiers"].liste().mapNotNull { it.objekt() }
            fun isbn(typ: String) = kennungen.firstOrNull { it["type"].text() == typ }?.get("identifier").text()
            AnbieterTreffer(
                titel = t,
                untertitel = v["subtitle"].text(),
                autoren = v["authors"].texte(),
                jahr = jahrAus(v["publishedDate"].text()),
                beschreibung = beschreibungAus(v["description"].text()),
                isbn = isbn("ISBN_13") ?: isbn("ISBN_10"),
                // Google liefert oft http; die Vorschau ruft nur https ab.
                coverUrl = v["imageLinks"].objekt()?.get("thumbnail").text()?.replaceFirst(Regex("^http://"), "https://"),
            )
        }.fertig()
    }
}
