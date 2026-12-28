package app.liber.app.hoeren

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EigenerServerTest {
    @Test
    fun tokenNurFuerDenEigenenServer() {
        val server = "https://liber.test:8924/"
        assertTrue(istEigenerServer("https://liber.test:8924/api/buch/b1/spur/0", server))
        assertTrue(istEigenerServer("https://LIBER.test:8924/api/buch/b1/cover", server))
        assertFalse(istEigenerServer("https://liber.test:8925/api/buch/b1/spur/0", server))
        assertFalse(istEigenerServer("http://liber.test:8924/api/buch/b1/spur/0", server))
        assertFalse(istEigenerServer("https://liber.test.boese.test:8924/api", server))
        assertFalse(istEigenerServer("https://boese.test/https://liber.test:8924/", server))
        assertFalse(istEigenerServer("kein url", server))
        // Server unter einem Pfad: nur Adressen darunter.
        assertTrue(istEigenerServer("https://h.test/liber/api/x", "https://h.test/liber"))
        assertFalse(istEigenerServer("https://h.test/liberk/api/x", "https://h.test/liber"))
        assertFalse(istEigenerServer("https://h.test/anders", "https://h.test/liber"))
    }
}
