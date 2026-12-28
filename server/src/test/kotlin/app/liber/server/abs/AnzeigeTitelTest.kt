package app.liber.server.abs

import app.liber.server.bibliothek.anzeigeTitel
import kotlin.test.Test
import kotlin.test.assertEquals

class AnzeigeTitelTest {

    @Test
    fun unterstricheOhneLeerzeichenWerdenLeerzeichen() {
        assertEquals(
            "Die Stadt der Träumenden Bücher 01 - Buchhaim (c2c)",
            anzeigeTitel("Die_Stadt_der_Träumenden_Bücher_01_-_Buchhaim_(c2c)"),
        )
        // Mehrfach-Unterstriche fallen zu einem Leerzeichen zusammen, Ränder weg.
        assertEquals("A B", anzeigeTitel("_A__B_"))
    }

    @Test
    fun titelMitLeerzeichenBleibtUnveraendert() {
        // Echter Titel mit Gender-Gap.
        assertEquals("Jede_ Frau", anzeigeTitel("Jede_ Frau"))
        assertEquals("Die Verwandlung", anzeigeTitel("Die Verwandlung"))
        assertEquals("Mort", anzeigeTitel("Mort"))
    }

    @Test
    fun nurUnterstricheBleibenStehen() {
        assertEquals("___", anzeigeTitel("___"))
    }

    @Test
    fun buchKurzZeigtBereinigtenTitel() {
        val item = AbsItem(id = "li_1", media = AbsMedia(metadata = AbsMetadaten(title = "Die_Stadt_der_Träumenden_Bücher_01_-_Buchhaim_(c2c)")))
        assertEquals("Die Stadt der Träumenden Bücher 01 - Buchhaim (c2c)", item.zuKurz(null).titel)
    }
}
