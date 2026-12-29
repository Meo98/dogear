package app.liber.server.anfrage

import kotlin.test.Test
import kotlin.test.assertEquals

/** Abbildung alter Ignorier-Pfade auf Wurzeln (Schema 12 und Übergang in `BibliothekDb.ignorieren`). */
class IgnoriertZieleTest {

    private val wurzeln = listOf(1L to "/w/b", 2L to "/w/h", 3L to "/w/b/tief/")

    @Test
    fun laengstesPraefixGewinnt() {
        assertEquals(listOf(1L to "Autor/Buch"), ignoriertZiele("/w/b/Autor/Buch", wurzeln))
        // /w/b/tief/ (mit abschliessendem /) ist länger als /w/b und gewinnt.
        assertEquals(listOf(3L to "X.epub"), ignoriertZiele("/w/b/tief/X.epub", wurzeln))
    }

    @Test
    fun aehnlichesPraefixZaehltNicht() {
        assertEquals(emptyList(), ignoriertZiele("/w/bb/Fremd.epub", wurzeln))
        assertEquals(emptyList(), ignoriertZiele("/anderswo/X.epub", wurzeln))
        // Die Wurzel selbst ist kein Eintrag.
        assertEquals(emptyList(), ignoriertZiele("/w/b/", wurzeln))
    }

    @Test
    fun relativerPfadGiltFuerJedeWurzel() {
        assertEquals(listOf(1L to "Datei.epub", 2L to "Datei.epub", 3L to "Datei.epub"), ignoriertZiele("Datei.epub", wurzeln))
        assertEquals(emptyList(), ignoriertZiele("Datei.epub", emptyList()))
    }
}
