package app.liber.server.verwaltung.anbieter

import io.ktor.client.HttpClient
import io.ktor.client.request.parameter

/** Audible-Regionen (Länderendung von `api.audible.<region>`), die Liber kennt. */
private val AUDIBLE_REGIONEN = setOf("de", "com", "co.uk", "fr", "it", "es", "ca", "com.au", "in", "co.jp")

/**
 * Audible-Katalog (inoffiziell, wie ABS, ohne Audnexus), Region als eigene Einstellung (Vorgabe `de`).
 * Nur nutzergetriebene Einzelabfragen ([AnbieterDienst] reiht sie je Anbieter hintereinander).
 * Reihe ist die erste in `series`, Cover das 500-px-Bild.
 */
class AudibleAnbieter(
    private val http: HttpClient,
    region: String = "de",
    basis: String = "https://api.audible.$region",
) : Anbieter {
    override val name = "audible"
    private val basis = basis.trimEnd('/')

    init {
        require(region in AUDIBLE_REGIONEN) { "Unbekannte Audible-Region" }
    }

    override suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer> {
        val antwort = jsonHolen(http, "$basis/1.0/catalog/products") {
            parameter("num_results", 10)
            parameter("products_sort_by", "Relevance")
            parameter("title", titel)
            if (autor.isNotBlank()) parameter("author", autor)
            parameter("response_groups", "contributors,product_desc,product_attrs,media,series")
            parameter("image_sizes", 500)
        }
        return antwort["products"].liste().asSequence().mapNotNull { it.objekt() }.mapNotNull { p ->
            val t = p["title"].text() ?: return@mapNotNull null
            val reihe = p["series"].liste().firstOrNull().objekt()
            AnbieterTreffer(
                titel = t,
                untertitel = p["subtitle"].text(),
                autoren = p["authors"].liste().mapNotNull { it.objekt()?.get("name").text() },
                sprecher = p["narrators"].liste().mapNotNull { it.objekt()?.get("name").text() },
                jahr = jahrAus(p["release_date"].text() ?: p["issue_date"].text()),
                beschreibung = beschreibungAus(p["publisher_summary"].text()),
                asin = p["asin"].text(),
                reihe = reihe?.get("title").text(),
                reihenNummer = reihe?.get("sequence").text(),
                coverUrl = p["product_images"].objekt()?.get("500").text(),
            )
        }.fertig()
    }
}
