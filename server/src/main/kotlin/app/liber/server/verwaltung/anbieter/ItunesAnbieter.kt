package app.liber.server.verwaltung.anbieter

import io.ktor.client.HttpClient
import io.ktor.client.request.parameter

/**
 * iTunes-Suche (Hörbücher, Store de) nur als Vorschau: Das Cover darf gezeigt, aber nie gespeichert werden
 * (Apple erlaubt Artwork nur zur Bewerbung des Store-Inhalts), darum `coverSpeicherbar = false`.
 */
class ItunesAnbieter(
    private val http: HttpClient,
    basis: String = "https://itunes.apple.com",
) : Anbieter {
    override val name = "itunes"
    private val basis = basis.trimEnd('/')

    override suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer> {
        val antwort = jsonHolen(http, "$basis/search") {
            parameter("term", listOf(titel, autor).filter { it.isNotBlank() }.joinToString(" "))
            parameter("entity", "audiobook")
            parameter("media", "audiobook")
            parameter("country", "de")
            parameter("limit", MAX_TREFFER)
        }
        return antwort["results"].liste().asSequence().mapNotNull { it.objekt() }.mapNotNull { r ->
            val t = r["collectionName"].text() ?: return@mapNotNull null
            AnbieterTreffer(
                titel = t,
                autoren = r["artistName"].texte(),
                jahr = jahrAus(r["releaseDate"].text()),
                beschreibung = beschreibungAus(r["description"].text()),
                coverUrl = r["artworkUrl100"].text(),
                coverSpeicherbar = false,
            )
        }.fertig()
    }
}
