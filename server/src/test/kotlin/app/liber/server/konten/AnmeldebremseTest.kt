package app.liber.server.konten

import app.liber.server.backend.ZuVieleVersuche
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnmeldebremseTest {

    private var jetzt = 1_000_000L
    private val fenster = 15 * 60_000L
    private val bremse = Anmeldebremse(uhr = { jetzt })

    private fun fehlschlaege(name: String, ip: String, anzahl: Int, b: Anmeldebremse = bremse) =
        repeat(anzahl) { b.versuchen(name, ip).fehlschlag() }

    private fun frei(name: String, ip: String, b: Anmeldebremse = bremse): Boolean =
        try {
            b.versuchen(name, ip).erfolg()
            true
        } catch (_: ZuVieleVersuche) {
            false
        }

    @Test
    fun nameNachFuenfGesperrt() {
        fehlschlaege("leser1", "192.0.2.1", 5)
        val e = assertFailsWith<ZuVieleVersuche> { bremse.versuchen("Leser1", "192.0.2.9") }
        assertEquals(1_000_000L + fenster, e.bisMs)
        assertEquals("Zu viele Versuche – bitte später noch einmal", e.message)
        // Ein anderer Name von derselben IP geht weiter (IP-Grenze ist 20).
        assertTrue(frei("leser2", "192.0.2.1"))
        jetzt += fenster
        assertTrue(frei("leser1", "192.0.2.9"))
    }

    @Test
    fun nameNfcUndRandLeerzeichen() {
        fehlschlaege(" LESER1 ", "192.0.2.1", 5)
        assertFalse(frei("leser1", "192.0.2.2"))
    }

    @Test
    fun erfolgLoeschtName() {
        fehlschlaege("leser1", "192.0.2.1", 4)
        bremse.versuchen("leser1", "192.0.2.1").erfolg()
        fehlschlaege("leser1", "192.0.2.1", 4)
        assertTrue(frei("leser1", "192.0.2.1"))
    }

    @Test
    fun ipNachZwanzigGesperrt() {
        // Je Name höchstens 4 Fehlschläge, damit nur die IP-Grenze greift.
        for (i in 1..5) fehlschlaege("leser$i", "192.0.2.1", 4)
        val e = assertFailsWith<ZuVieleVersuche> { bremse.versuchen("admin1", "192.0.2.1") }
        assertEquals(1_000_000L + fenster, e.bisMs)
        jetzt += fenster
        assertTrue(frei("admin1", "192.0.2.1"))
    }

    @Test
    fun eineIpSperrtNichtDieAndere() {
        for (i in 1..5) fehlschlaege("leser$i", "192.0.2.1", 4)
        assertFalse(frei("admin1", "192.0.2.1"))
        assertTrue(frei("admin1", "192.0.2.2"))
    }

    @Test
    fun erfolgZaehltNichtFuerIp() {
        repeat(30) { bremse.versuchen("leser1", "192.0.2.1").erfolg() }
        assertTrue(frei("leser2", "192.0.2.1"))
    }

    @Test
    fun versuchNurEinmalGezaehlt() {
        val v = bremse.versuchen("leser1", "192.0.2.1")
        v.fehlschlag()
        v.fehlschlag()
        v.erfolg()
        fehlschlaege("leser1", "192.0.2.1", 3)
        // 1 + 3 = 4 Fehlschläge: der fünfte Versuch ist noch erlaubt.
        assertTrue(frei("leser1", "192.0.2.1"))
    }

    @Test
    fun offeneReservierungZaehlt() {
        val offen = List(5) { bremse.versuchen("leser1", "192.0.2.1") }
        assertFailsWith<ZuVieleVersuche> { bremse.versuchen("leser1", "192.0.2.1") }
        offen.first().erfolg()
        // Erfolg löscht den Namenszähler; die übrigen vier zählen in einem neuen: der fünfte Versuch geht.
        offen.drop(1).forEach { it.fehlschlag() }
        assertTrue(frei("leser1", "192.0.2.1"))
    }

    @Test
    fun parallelNichtUeberLimit() = runBlocking {
        val b = Anmeldebremse()
        val start = CompletableDeferred<Unit>()
        val bekommen = AtomicInteger()
        val laeufe = List(50) { i ->
            async(Dispatchers.IO) {
                start.await()
                try {
                    val v = b.versuchen("leser1", "192.0.2.${i % 3 + 1}")
                    bekommen.incrementAndGet()
                    v.fehlschlag()
                } catch (_: ZuVieleVersuche) {
                }
            }
        }
        start.complete(Unit)
        laeufe.awaitAll()
        assertTrue(bekommen.get() <= 5, "bekommen: ${bekommen.get()}")
        assertEquals(5, bekommen.get())
    }

    @Test
    fun tokenZaehltNurVerschiedene() {
        repeat(30) { bremse.tokenUnbekannt("192.0.2.1", "a".repeat(64)) }
        assertNull(bremse.tokenGesperrtBis("192.0.2.1"))
        for (i in 1..19) bremse.tokenUnbekannt("192.0.2.1", "hash-$i")
        // 1 + 19 = 20 verschiedene.
        assertEquals(1_000_000L + fenster, bremse.tokenGesperrtBis("192.0.2.1"))
        assertNull(bremse.tokenGesperrtBis("192.0.2.2"))
        // Die Anmeldung von derselben IP zählt einen anderen Zähler.
        assertTrue(frei("leser1", "192.0.2.1"))
        jetzt += fenster
        assertNull(bremse.tokenGesperrtBis("192.0.2.1"))
    }

    @Test
    fun tokenFensterGleitet() {
        for (i in 1..10) bremse.tokenUnbekannt("192.0.2.1", "alt-$i")
        jetzt += 10 * 60_000L
        for (i in 1..10) bremse.tokenUnbekannt("192.0.2.1", "neu-$i")
        assertEquals(1_000_000L + fenster, bremse.tokenGesperrtBis("192.0.2.1"))
        // Die ersten zehn fallen aus dem Fenster, die zehn neuen bleiben: frei.
        jetzt = 1_000_000L + fenster
        assertNull(bremse.tokenGesperrtBis("192.0.2.1"))
    }

    @Test
    fun speicherBegrenzt() {
        val b = Anmeldebremse(uhr = { jetzt }, maxSchluessel = 3)
        // Namen: "leser1" gesperrt, dann vier weitere Namen von je eigener IP → "leser1" fällt heraus.
        fehlschlaege("leser1", "192.0.2.1", 5, b)
        assertFalse(frei("leser1", "192.0.2.50", b))
        for (i in 2..5) b.versuchen("leser$i", "192.0.2.$i").fehlschlag()
        assertEquals(3, b.anzahlNamen())
        assertEquals(3, b.anzahlIps())
        assertTrue(frei("leser1", "192.0.2.60", b))

        // IPs: 192.0.2.100 gesperrt, dann vier weitere IPs → die erste fällt heraus.
        val c = Anmeldebremse(uhr = { jetzt }, maxJeName = 100, maxSchluessel = 3)
        fehlschlaege("leser1", "192.0.2.100", 20, c)
        assertFalse(frei("leser1", "192.0.2.100", c))
        for (i in 101..104) c.versuchen("leser1", "192.0.2.$i").fehlschlag()
        assertEquals(3, c.anzahlIps())
        assertTrue(frei("leser1", "192.0.2.100", c))

        // Tokens: 192.0.2.200 gesperrt, dann vier weitere IPs → die erste fällt heraus.
        val d = Anmeldebremse(uhr = { jetzt }, maxSchluessel = 3)
        for (i in 1..20) d.tokenUnbekannt("192.0.2.200", "hash-$i")
        assertNotNull(d.tokenGesperrtBis("192.0.2.200"))
        for (i in 201..204) d.tokenUnbekannt("192.0.2.$i", "hash-x")
        assertEquals(3, d.anzahlTokenIps())
        assertNull(d.tokenGesperrtBis("192.0.2.200"))
    }

    @Test
    fun istLoopbackOhneNamensaufloesung() {
        for (a in listOf(
            "127.0.0.1", "127.255.0.9", "::1", "0:0:0:0:0:0:0:1", "[::1]", "::ffff:127.0.0.1",
            "0:0:0:0:0:ffff:127.0.0.1", "::ffff:7f00:1", "::1%lo",
        )) assertTrue(istLoopback(a), a)
        for (a in listOf(
            "localhost", "192.0.2.8", "128.0.0.1", "::2", "::ffff:192.0.2.8", "1:0:0:0:0:0:0:1", "127.0.0",
            "127.0.0.256", "", "abc", "::ffff:127.0.0.1.5", "1::2::3", "::127.0.0.1",
        )) assertFalse(istLoopback(a), a)
    }

    @Test
    fun ipAusForwardedNurVonLoopback() {
        val xff = listOf("198.51.100.7, 192.0.2.5")
        assertEquals("192.0.2.5", clientIp("127.0.0.1", xff))
        assertEquals("192.0.2.5", clientIp("::1", xff))
        assertEquals("192.0.2.5", clientIp("0:0:0:0:0:0:0:1", xff))
        assertEquals("192.0.2.5", clientIp("::ffff:127.0.0.1", xff))
        assertEquals("192.0.2.8", clientIp("192.0.2.8", xff))
        // Mehrere Header: der letzte Eintrag des letzten zählt.
        assertEquals("192.0.2.6", clientIp("127.0.0.1", listOf("198.51.100.7", "192.0.2.5 , 192.0.2.6")))
        // Ohne (brauchbaren) Header bleibt die Gegenstelle.
        assertEquals("127.0.0.1", clientIp("127.0.0.1", emptyList()))
        assertEquals("127.0.0.1", clientIp("127.0.0.1", listOf(" , ")))
    }
}
