package app.dogear.server.vorschlag

import app.dogear.server.anfrage.AnfrageDb
import app.dogear.shared.Fund
import app.dogear.shared.VorschlagReihe
import app.dogear.shared.Vorschlaege
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VorschlagSpeicherTest {

    private val db = AnfrageDb(Files.createTempDirectory("dogear-vorschlag").resolve("dogear.db"))
    private val speicher = VorschlagSpeicher(db)

    @AfterTest
    fun schliessen() = db.close()

    private val mort = Fund("hardcover:1", "Mort", listOf("Terry Pratchett"), null, 1987, null, "Discworld", 4.0)
    private fun vorschlaege(erstellt: Long) = Vorschlaege(listOf(VorschlagReihe("Für dich", null, listOf(mort))), erstellt, null)

    @Test
    fun genresSetzenLeertCache() {
        speicher.cacheSetzen("usr_a", vorschlaege(1000))
        assertNotNull(speicher.cache("usr_a"))
        speicher.genresSetzen("usr_a", listOf("krimi", "fantasy"))
        assertNull(speicher.cache("usr_a"))
        assertEquals(listOf("krimi", "fantasy"), speicher.genres("usr_a"))
        // Ersetzen, nicht anhängen; Rang bleibt die Reihenfolge.
        speicher.genresSetzen("usr_a", listOf("horror"))
        assertEquals(listOf("horror"), speicher.genres("usr_a"))
    }

    @Test
    fun genresUndCacheProBenutzerGetrennt() {
        speicher.genresSetzen("usr_a", listOf("krimi"))
        speicher.genresSetzen("usr_b", listOf("fantasy", "humor"))
        speicher.cacheSetzen("usr_a", vorschlaege(1000))
        speicher.cacheSetzen("usr_b", vorschlaege(2000))
        speicher.genresSetzen("usr_b", listOf("humor"))
        assertEquals(listOf("krimi"), speicher.genres("usr_a"))
        assertEquals(listOf("humor"), speicher.genres("usr_b"))
        val (v, erstellt) = assertNotNull(speicher.cache("usr_a"))
        assertEquals(1000L, erstellt)
        assertEquals(mort, v.reihen.single().funde.single())
        assertNull(speicher.cache("usr_b"))
        assertEquals(emptyList(), speicher.genres("usr_c"))
    }

    @Test
    fun aufloesungMitUndOhneTreffer() {
        speicher.merken("mort|terry pratchett", mort)
        speicher.merken("nichts|niemand", null)
        val (f, _) = assertNotNull(speicher.holen("mort|terry pratchett"))
        assertEquals(mort, f)
        val (leer, _) = assertNotNull(speicher.holen("nichts|niemand"))
        assertNull(leer)
        assertNull(speicher.holen("unbekannt|x"))
    }
}
