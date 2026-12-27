package app.dogear.server.vorschlag

import app.dogear.server.anfrage.normalisiert

/**
 * Ein Genre im festen Katalog. Der Name ist deutsch, das [suchwort] englisch (Hardcover-Daten sind meist
 * englisch). [synonyme] stehen normalisiert (siehe `normalisiert()`); [olThemen] sind Open-Library-Subjects.
 */
data class Genre(
    val schluessel: String,
    val name: String,
    val suchwort: String,
    val synonyme: Set<String>,
    val olThemen: List<String>,
)

val GENRES: List<Genre> = listOf(
    Genre("fantasy", "Fantasy", "fantasy", setOf("fantasy"), listOf("fantasy")),
    Genre("science-fiction", "Science-Fiction", "science fiction", setOf("science fiction"), listOf("science_fiction")),
    Genre("krimi", "Krimi", "mystery", setOf("krimi", "mystery"), listOf("Kriminalroman", "mystery")),
    Genre("thriller", "Thriller", "thriller", setOf("thriller"), listOf("Thriller", "suspense")),
    Genre("horror", "Horror", "horror", setOf("horror"), listOf("Horror", "horror")),
    Genre("liebesroman", "Liebesroman", "romance", setOf("liebesroman", "romance"), listOf("Liebesroman", "romance")),
    Genre(
        "historisch", "Historischer Roman", "historical fiction",
        setOf("historischer roman", "historical fiction"), listOf("Historischer Roman", "historical_fiction"),
    ),
    Genre(
        "jugendbuch", "Jugendbuch", "young adult",
        setOf("jugendbuch", "young adult"), listOf("Jugendbuch", "young_adult_fiction"),
    ),
    Genre("klassiker", "Klassiker", "classics", setOf("klassiker", "classics"), listOf("Klassiker", "classics")),
    Genre("sachbuch", "Sachbuch", "nonfiction", setOf("sachbuch", "nonfiction"), listOf("Sachbuch", "nonfiction")),
    Genre("biografie", "Biografie", "biography", setOf("biografie", "biography"), listOf("Biografie", "biography")),
    Genre("humor", "Humor", "humor", setOf("humor"), listOf("Humor", "humor")),
    Genre(
        "comic", "Comics & Graphic Novels", "graphic novel",
        setOf("comics graphic novels", "graphic novel"), listOf("Comics", "graphic_novels"),
    ),
    Genre("philosophie", "Philosophie", "philosophy", setOf("philosophie", "philosophy"), listOf("Philosophie", "philosophy")),
)

/**
 * Das Genre zu einem ABS-Genre-Text: genaues Synonym oder Synonym als ganzes Wort darin
 * (z. B. «Epic Fantasy» → fantasy). Bei mehreren Treffern gewinnt das längste Synonym.
 */
fun genreAus(absGenre: String): Genre? {
    val text = normalisiert(absGenre)
    if (text.isEmpty()) return null
    val gepolstert = " $text "
    return GENRES
        .mapNotNull { g ->
            val laenge = g.synonyme.filter { " $it " in gepolstert }.maxOfOrNull { it.length }
            laenge?.let { g to it }
        }
        .maxByOrNull { it.second }
        ?.first
}
