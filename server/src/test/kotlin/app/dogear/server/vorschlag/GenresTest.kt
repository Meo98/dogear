package app.dogear.server.vorschlag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GenresTest {

    @Test
    fun epicFantasyIstFantasy() {
        assertEquals("fantasy", genreAus("Epic Fantasy")?.schluessel)
        assertEquals("krimi", genreAus("Krimi")?.schluessel)
        assertEquals("science-fiction", genreAus("Science-Fiction")?.schluessel)
        assertEquals("thriller", genreAus("Mystery & Thriller")?.schluessel)
    }

    @Test
    fun unbekanntesGenreNull() {
        assertNull(genreAus("Kochbuch"))
        assertNull(genreAus(""))
    }

    @Test
    fun jedesGenreHatThemen() {
        assertEquals(GENRES.size, GENRES.map { it.schluessel }.toSet().size)
        GENRES.forEach { assert(it.olThemen.isNotEmpty() && it.suchwort.isNotBlank()) { it.schluessel } }
        assertEquals(listOf("Kriminalroman", "mystery"), GENRES.first { it.schluessel == "krimi" }.olThemen)
    }
}
