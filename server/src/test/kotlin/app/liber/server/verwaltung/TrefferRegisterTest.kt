package app.liber.server.verwaltung

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Treffer-Register: zufällige IDs, gebunden an Benutzer und Buch, 30 min gültig, Überlauf verdrängt die ältesten. */
class TrefferRegisterTest {

    private val t1 = AbsTreffer(title = "Die Verwandlung", author = "Franz Kafka", cover = "https://books.google.com/a")
    private val t2 = AbsTreffer(title = "Der Process")
    private val t3 = AbsTreffer(title = "Das Schloss")

    @Test
    fun ablegenHolen() {
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
        val id = reg.ablegen("usr_1", "li_1", t1)
        assertEquals(t1, reg.holen("usr_1", "li_1", id))
        // Ohne Buch (Vorschau) wird das Buch nicht verglichen.
        assertEquals(t1, reg.holen("usr_1", null, id))
        assertNull(reg.holen("usr_1", "li_1", "gibtEsNicht"))
    }

    @Test
    fun nach30MinWeg() {
        var jetzt = 1_000_000L
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() }, uhr = { jetzt })
        val id = reg.ablegen("usr_1", "li_1", t1)
        jetzt += 30 * 60_000 - 1
        assertEquals(t1, reg.holen("usr_1", "li_1", id))
        jetzt += 1
        assertNull(reg.holen("usr_1", "li_1", id))
        assertNull(reg.holen("usr_1", null, id))
    }

    @Test
    fun fremderBenutzerNull() {
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
        val id = reg.ablegen("usr_1", "li_1", t1)
        assertNull(reg.holen("usr_2", "li_1", id))
        assertNull(reg.holen("usr_2", null, id))
    }

    @Test
    fun anderesBuchNull() {
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
        val id = reg.ablegen("usr_1", "li_1", t1)
        assertNull(reg.holen("usr_1", "li_2", id))
    }

    @Test
    fun ueberlaufAeltesteZuerst() {
        var jetzt = 0L
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() }, uhr = { jetzt++ }, maxProBenutzer = 2)
        val a = reg.ablegen("usr_1", "li_1", t1)
        val b = reg.ablegen("usr_1", "li_1", t2)
        val c = reg.ablegen("usr_1", "li_1", t3)
        assertNull(reg.holen("usr_1", "li_1", a))
        assertEquals(t2, reg.holen("usr_1", "li_1", b))
        assertEquals(t3, reg.holen("usr_1", "li_1", c))
        // Die Grenze gilt je Benutzer: ein anderer verdrängt nichts.
        val d = reg.ablegen("usr_2", "li_1", t1)
        assertEquals(t2, reg.holen("usr_1", "li_1", b))
        assertEquals(t1, reg.holen("usr_2", "li_1", d))
    }

    @Test
    fun idIst22ZeichenBase64Url() {
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
        val ids = (1..50).map { reg.ablegen("usr_1", "li_1", t1) }
        ids.forEach { assertTrue(Regex("[A-Za-z0-9_-]{22}").matches(it), it) }
        assertEquals(ids.size, ids.toSet().size)
        assertNotEquals(ids[0], ids[1])
    }

    @Test
    fun beschreibungGekappt() {
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
        val lang = AbsTreffer(title = "Lang", description = "a".repeat(30_000))
        val id = reg.ablegen("usr_1", "li_1", lang)
        assertEquals(20_000, reg.holen("usr_1", "li_1", id)!!.description!!.length)
        // Ein Surrogatpaar wird an der Grenze nicht zerschnitten.
        val emoji = AbsTreffer(title = "Emoji", description = "a".repeat(19_999) + "\uD83D\uDCDA" + "b")
        val e = reg.holen("usr_1", "li_1", reg.ablegen("usr_1", "li_1", emoji))!!.description!!
        assertEquals("a".repeat(19_999), e)
    }

    @Test
    fun falscheIdLaengeNull() {
        val reg = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
        val id = reg.ablegen("usr_1", "li_1", t1)
        assertNull(reg.holen("usr_1", "li_1", id + "A"))
        assertNull(reg.holen("usr_1", "li_1", id.dropLast(1)))
        assertNull(reg.holen("usr_1", null, ""))
    }
}
