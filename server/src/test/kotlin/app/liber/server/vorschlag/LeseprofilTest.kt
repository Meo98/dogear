package app.liber.server.vorschlag

import app.liber.server.abs.AbsFortschritt
import app.liber.server.abs.AbsItem
import app.liber.server.abs.AbsMedia
import app.liber.server.abs.AbsMetadaten
import app.liber.server.abs.zuBuch
import app.liber.server.abs.zuLesestand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LeseprofilTest {

    private fun item(
        id: String,
        autor: String? = null,
        reihe: String? = null,
        genres: List<String> = emptyList(),
    ) = AbsItem(
        id = id,
        media = AbsMedia(AbsMetadaten(title = "T$id", authorName = autor, seriesName = reihe, genres = genres)),
    ).zuBuch()

    private fun fort(
        id: String,
        progress: Double = 0.0,
        fertig: Boolean = false,
        zuletzt: Long = 0,
        fertigAm: Long? = null,
    ) = AbsFortschritt(
        libraryItemId = id, progress = progress, isFinished = fertig, lastUpdate = zuletzt, finishedAt = fertigAm,
    ).zuLesestand()!!

    @Test
    fun fertigZaehltDoppelt() {
        val items = listOf(
            item("a", autor = "Anna", genres = listOf("Krimi")),
            item("b", autor = "Bernd", genres = listOf("Fantasy")),
            item("c", autor = "Bernd", genres = listOf("Fantasy")),
        )
        // Anna: 1 angefangen. Bernd: 1 fertig (2) + 1 angefangen (1) = 3.
        val p = leseprofil(items, listOf(fort("a", 0.2), fort("b", fertig = true), fort("c", 0.5)))
        assertEquals(listOf("Bernd", "Anna"), p.autoren)
        assertEquals(mapOf("Krimi" to 1, "Fantasy" to 3), p.genres)
    }

    @Test
    fun reiheMitNummerGeparst() {
        val items = listOf(
            item("a", reihe = "Discworld #3"),
            item("b", reihe = "Discworld #5"),
            item("c", reihe = "Ohne Nummer"),
        )
        val p = leseprofil(items, listOf(fort("a", 0.1), fort("b", 0.1), fort("c", 0.1)))
        assertEquals(ReihenStand("Discworld", 5.0), p.reihen[0])
        assertEquals(ReihenStand("Ohne Nummer", null), p.reihen[1])
    }

    @Test
    fun ohneFortschrittLeeresProfil() {
        val items = listOf(item("a", autor = "Anna", reihe = "R #1", genres = listOf("Krimi")))
        // Eintrag ohne Fortschritt und Buch ohne Eintrag zählen nicht.
        val p = leseprofil(items, listOf(fort("a")))
        assertEquals(Leseprofil(emptyList(), emptyList(), emptyMap()), p)
        assertEquals(Leseprofil(emptyList(), emptyList(), emptyMap()), leseprofil(items, emptyList()))
    }

    @Test
    fun ebookProgressZaehltAlsAngefangen() {
        val items = listOf(item("a", autor = "Anna"))
        val p = leseprofil(items, listOf(AbsFortschritt(libraryItemId = "a", ebookProgress = 0.3).zuLesestand()!!))
        assertEquals(listOf("Anna"), p.autoren)
    }

    @Test
    fun mehrereAutorenGetrennt() {
        val items = listOf(item("a", autor = "Anna Alt, Bernd Bau"), item("b", autor = "Bernd Bau"))
        val p = leseprofil(items, listOf(fort("a", 0.1), fort("b", 0.1)))
        assertEquals(listOf("Bernd Bau", "Anna Alt"), p.autoren)
    }

    @Test
    fun hoechstensDreiAutoren() {
        val items = (1..5).map { item("i$it", autor = "A$it") }
        val p = leseprofil(items, items.map { fort(it.id, 0.1) })
        assertEquals(3, p.autoren.size)
    }

    @Test
    fun verlaufSortiertUndFertigDatum() {
        val items = listOf(item("a"), item("b"), item("c"), item("d"))
        val v = verlauf(
            items,
            listOf(
                fort("a", 0.4, zuletzt = 100),
                fort("b", 1.0, fertig = true, zuletzt = 300, fertigAm = 290),
                fort("c", zuletzt = 500), // ohne Fortschritt: raus
                fort("d", 0.1, zuletzt = 200, fertigAm = 150), // nicht fertig: fertigAm bleibt null
            ),
        )
        assertEquals(listOf("b", "d", "a"), v.map { it.buch.id })
        assertEquals(290L, v[0].fertigAm)
        assertNull(v[1].fertigAm)
        assertEquals(300L, v[0].zuletzt)
        assertEquals(0.4, v[2].buch.fortschritt)
    }

    @Test
    fun verlaufHoechstens100() {
        val items = (1..120).map { item("i$it") }
        val v = verlauf(items, items.mapIndexed { i, it -> fort(it.id, 0.1, zuletzt = i.toLong()) })
        assertEquals(100, v.size)
        assertEquals("i120", v.first().buch.id)
    }

    @Test
    fun reiheOhneNummerZaehltOhneNummer() {
        // Folge, die keine Zahl ist («1a»), und Reihe ohne Folge: Reihe zählt, aber ohne höchste Nummer.
        val items = listOf(item("a", reihe = "Saga #1a"), item("b", reihe = "Saga"), item("c", reihe = "Andere #2"))
        val p = leseprofil(items, listOf(fort("a", 0.1), fort("b", 0.1), fort("c", 0.1)))
        assertEquals(listOf(ReihenStand("Saga", null), ReihenStand("Andere", 2.0)), p.reihen)
    }

    @Test
    fun folgeNaNUndUnendlichOhneNummer() {
        // «NaN», «Infinity» und «1e999» sind für toDoubleOrNull Zahlen, aber keine Bandnummer.
        for (folge in listOf("NaN", "Infinity", "-Infinity", "1e999")) {
            val items = listOf(item("a", reihe = "Saga #$folge"), item("b", reihe = "Saga #2"))
            val p = leseprofil(items, listOf(fort("a", 0.1), fort("b", 0.1)))
            assertEquals(listOf(ReihenStand("Saga", 2.0)), p.reihen, "Folge «$folge»")
        }
    }
}
