package app.dogear.app.hoeren

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EigenerServerTest {
    @Test
    fun tokenNurFuerDenEigenenServer() {
        val server = "https://dogear.test:8924/"
        assertTrue(istEigenerServer("https://dogear.test:8924/api/buch/b1/spur/0", server))
        assertTrue(istEigenerServer("https://DOGEAR.test:8924/api/buch/b1/cover", server))
        assertFalse(istEigenerServer("https://dogear.test:8925/api/buch/b1/spur/0", server))
        assertFalse(istEigenerServer("http://dogear.test:8924/api/buch/b1/spur/0", server))
        assertFalse(istEigenerServer("https://dogear.test.boese.test:8924/api", server))
        assertFalse(istEigenerServer("https://boese.test/https://dogear.test:8924/", server))
        assertFalse(istEigenerServer("kein url", server))
        // Server unter einem Pfad: nur Adressen darunter.
        assertTrue(istEigenerServer("https://h.test/dogear/api/x", "https://h.test/dogear"))
        assertFalse(istEigenerServer("https://h.test/dogeark/api/x", "https://h.test/dogear"))
        assertFalse(istEigenerServer("https://h.test/anders", "https://h.test/dogear"))
    }
}
