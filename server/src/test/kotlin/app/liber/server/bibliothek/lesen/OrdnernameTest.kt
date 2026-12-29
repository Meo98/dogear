package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OrdnernameTest {

    @Test
    fun autorReiheTitel() {
        val m = ausOrdnername("Walter Moers/Zamonien/Rumo", istDatei = false)
        assertEquals("Rumo", m.titel)
        assertEquals(listOf("Walter Moers"), m.autoren)
        assertEquals(listOf(Reihe("Zamonien", null)), m.reihen)
    }

    @Test
    fun autorTitel() {
        val m = ausOrdnername("Ada Beispiel/Das Leuchtfeuer", istDatei = false)
        assertEquals("Das Leuchtfeuer", m.titel)
        assertEquals(listOf("Ada Beispiel"), m.autoren)
        assertEquals(emptyList(), m.reihen)
    }

    @Test
    fun nurTitel() {
        val ordner = ausOrdnername("Das Leuchtfeuer", istDatei = false)
        assertEquals("Das Leuchtfeuer", ordner.titel)
        assertEquals(emptyList(), ordner.autoren)
        // Eine Datei in der Wurzel: ohne Endung, nur die letzte Endung fällt weg.
        val datei = ausOrdnername("Das Leuchtfeuer.v2.epub", istDatei = true)
        assertEquals("Das Leuchtfeuer.v2", datei.titel)
        // Mehr als drei Ebenen: nur die untersten drei zählen.
        val tief = ausOrdnername("Sammlung/Ada Beispiel/Leuchtturm/Das Leuchtfeuer", istDatei = false)
        assertEquals(listOf("Ada Beispiel"), tief.autoren)
        assertEquals(listOf(Reihe("Leuchtturm", null)), tief.reihen)
    }

    @Test
    fun reiheNummerTitelMuster() {
        val m = ausOrdnername("Walter Moers/Die Stadt der Träumenden Bücher 01 - Buchhaim", istDatei = false)
        assertEquals("Buchhaim", m.titel)
        assertEquals(listOf(Reihe("Die Stadt der Träumenden Bücher", "1")), m.reihen)
        // Komma als Dezimaltrenner, auch bei einer Datei in der Wurzel.
        val datei = ausOrdnername("Leuchtturm 2,5 - Zwischenspiel.epub", istDatei = true)
        assertEquals("Zwischenspiel", datei.titel)
        assertEquals(listOf(Reihe("Leuchtturm", "2.5")), datei.reihen)
        // Mit Reihenordner: Folgenummer in den ABS-Formen und «Band».
        for ((ordner, folge) in listOf(
            "Vol. 3 - Rumo" to "3", "Band 3 - Rumo" to "3", "Book 3 - Rumo" to "3",
            "3. Rumo" to "3", "03 - Rumo" to "3", "0.5 - Rumo" to "0.5",
        )) {
            val r = ausOrdnername("Walter Moers/Zamonien/$ordner", istDatei = false)
            assertEquals("Rumo", r.titel, ordner)
            assertEquals(listOf(Reihe("Zamonien", folge)), r.reihen, ordner)
        }
        // Eine Zahl im Titel ohne Trenner bleibt Titel (wie ABS «101 Dalmations»).
        val zahl = ausOrdnername("Ada Beispiel/Zamonien/101 Dalmatiner", istDatei = false)
        assertEquals("101 Dalmatiner", zahl.titel)
        assertEquals(listOf(Reihe("Zamonien", null)), zahl.reihen)
    }

    @Test
    fun asinUndSprecherHeraus() {
        val m = ausOrdnername("Ada Beispiel/Das Leuchtfeuer [B0015T963C] {Bert Sprecher & Carla Stimme}", istDatei = false)
        assertEquals("Das Leuchtfeuer", m.titel)
        assertEquals("B0015T963C", m.asin)
        assertEquals(listOf("Bert Sprecher", "Carla Stimme"), m.sprecher)
        // Keine ASIN (beginnt nicht mit B0) bleibt im Titel.
        val keine = ausOrdnername("Ada Beispiel/Das Leuchtfeuer [1234567890]", istDatei = false)
        assertEquals("Das Leuchtfeuer [1234567890]", keine.titel)
        assertNull(keine.asin)
    }

    @Test
    fun jahrVorne() {
        assertEquals("2019" to "Das Leuchtfeuer", ausOrdnername("Ada Beispiel/2019 - Das Leuchtfeuer", false).let { it.jahr to it.titel })
        assertEquals("2019" to "Das Leuchtfeuer", ausOrdnername("Ada Beispiel/(2019) - Das Leuchtfeuer", false).let { it.jahr to it.titel })
        assertEquals("2019" to "Das Leuchtfeuer", ausOrdnername("Ada Beispiel/(2019) Das Leuchtfeuer", false).let { it.jahr to it.titel })
        // Mit Reihenordner: Jahr und Folge zusammen.
        val beide = ausOrdnername("Walter Moers/Zamonien/1999 - Band 2 - Rumo", istDatei = false)
        assertEquals("1999", beide.jahr)
        assertEquals("Rumo", beide.titel)
        assertEquals(listOf(Reihe("Zamonien", "2")), beide.reihen)
        // Wie ABS (`getPublishedYear`, ` * - *`): vor dem Strich braucht es ein Leerzeichen, danach nicht.
        assertEquals("2019" to "Das Leuchtfeuer", ausOrdnername("Ada Beispiel/2019 -Das Leuchtfeuer", false).let { it.jahr to it.titel })
        assertEquals("2019" to "Das Leuchtfeuer", ausOrdnername("Ada Beispiel/ 2019  -  Das Leuchtfeuer", false).let { it.jahr to it.titel })
        assertEquals(null to "2019-Das Leuchtfeuer", ausOrdnername("Ada Beispiel/2019-Das Leuchtfeuer", false).let { it.jahr to it.titel })
        // Ein Titel, der nur eine Jahreszahl ist, bleibt.
        val titel = ausOrdnername("George Orwell/1984", istDatei = false)
        assertEquals("1984", titel.titel)
        assertNull(titel.jahr)
    }

    @Test
    fun nachnameVorname() {
        assertEquals(listOf("Walter Moers"), ausOrdnername("Moers, Walter/Rumo", false).autoren)
        // Wie ABS `parseNameString` (E26): erstes Stück ohne Leerschlag ist ein Nachname, auch bei zwei Vornamen.
        assertEquals(listOf("Walter Hans Moers"), ausOrdnername("Moers, Walter Hans/Rumo", false).autoren)
    }

    @Test
    fun zweiAutorenMitUnd() {
        assertEquals(listOf("Ada Beispiel", "Bert Muster"), ausOrdnername("Ada Beispiel & Bert Muster/Rumo", false).autoren)
        assertEquals(listOf("Walter Moers", "Cornelia Funke"), ausOrdnername("Moers, Walter; Funke, Cornelia/Rumo", false).autoren)
    }

    @Test
    fun unterstricheBleiben() {
        val m = ausOrdnername("Die_Stadt_der_Träumenden_Bücher.epub", istDatei = true)
        assertEquals("Die_Stadt_der_Träumenden_Bücher", m.titel)
    }
}
