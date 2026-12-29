package app.liber.server.konten

import com.password4j.Argon2Function
import com.password4j.types.Argon2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasswoerterTest {

    // Aus Python `bcrypt`, cost 8, Präfix `2a` (wie ABS).
    private val absHash = "\$2a\$08\$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e"

    @Test
    fun bcryptAusAbsPasst() {
        assertTrue(Passwoerter.pruefen("geheim-leser1", absHash))
    }

    @Test
    fun bcryptFalschesPasswortRot() {
        assertFalse(Passwoerter.pruefen("geheim-leser2", absHash))
    }

    @Test
    fun argonRundweg() {
        val hash = Passwoerter.hashen("geheim-leser1")
        assertTrue(hash.startsWith("\$argon2id\$v=19\$m=19456,t=2,p=1\$"), hash)
        assertTrue(Passwoerter.pruefen("geheim-leser1", hash))
        assertFalse(Passwoerter.pruefen("geheim-leser2", hash))
        assertNotEquals(hash, Passwoerter.hashen("geheim-leser1"))
    }

    @Test
    fun leerNieGueltig() {
        assertFalse(Passwoerter.pruefen("", Passwoerter.hashen("x")))
        assertFalse(Passwoerter.pruefen("geheim-leser1", ""))
        assertFalse(Passwoerter.pruefen("a", "kaputt"))
    }

    @Test
    fun neuHashNurFuerBcryptUndSchwachesArgon() {
        assertTrue(Passwoerter.brauchtNeuHash(absHash))
        val schwach = Argon2Function.getInstance(4096, 1, 1, 32, Argon2.ID, 19).hash("geheim-leser1").result
        assertTrue(schwach.startsWith("\$argon2id\$v=19\$m=4096,t=1,p=1\$"), schwach)
        assertTrue(Passwoerter.brauchtNeuHash(schwach))
        assertFalse(Passwoerter.brauchtNeuHash(Passwoerter.hashen("geheim-leser1")))
    }

    @Test
    fun passwortRegeln() {
        assertEquals(PASSWORT_ZU_KURZ, Passwoerter.passwortFehler("1234567"))
        assertEquals(PASSWORT_ZU_KURZ, Passwoerter.passwortFehler("        "))
        assertEquals(PASSWORT_ZU_KURZ, Passwoerter.passwortFehler(""))
        assertEquals(PASSWORT_ZU_LANG, Passwoerter.passwortFehler("a".repeat(257)))
        assertNull(Passwoerter.passwortFehler("a".repeat(256)))
        assertNull(Passwoerter.passwortFehler("geheim-leser1"))
    }

    @Test
    fun dummyPruefenIstNieGueltigUndWirftNicht() {
        // Ohne Vorlage gegen den Argon2id-Dummy, mit Vorlage gegen einen Dummy desselben Verfahrens.
        assertFalse(Passwoerter.dummyPruefen("geheim-leser1"))
        assertFalse(Passwoerter.dummyPruefen("geheim-leser1", absHash))
        assertFalse(Passwoerter.dummyPruefen("geheim-leser1", "\$2b\$08\$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e"))
        assertFalse(Passwoerter.dummyPruefen("geheim-leser1", Passwoerter.hashen("geheim-leser1")))
        assertFalse(Passwoerter.dummyPruefen("", "kaputt"))
        assertFalse(Passwoerter.dummyPruefen("geheim-leser1", "\$2a\$99\$kaputt"))
    }

    @Test
    fun eigeneInstanzLaesstSichEinsetzen() {
        // Task 5a ersetzt die Prüfung durch eine zählende; das Interface muss das erlauben.
        var gezaehlt = 0
        val zaehlend = object : Passwoerter by Passwoerter.Standard {
            override fun pruefen(passwort: String, hash: String): Boolean {
                gezaehlt++
                return Passwoerter.Standard.pruefen(passwort, hash)
            }
        }
        assertTrue(zaehlend.pruefen("geheim-leser1", absHash))
        assertEquals(1, gezaehlt)
    }
}
