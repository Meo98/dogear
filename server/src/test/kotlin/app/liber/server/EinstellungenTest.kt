package app.liber.server

import kotlin.test.Test
import kotlin.test.assertEquals

class EinstellungenTest {

    @Test
    fun portAusLiberPort() {
        assertEquals(9001, Einstellungen.ausUmgebung(mapOf("LIBER_PORT" to "9001", "DOGEAR_PORT" to "9002")).port)
    }

    @Test
    fun alterNameDogearPortGiltWeiter() {
        assertEquals(9002, Einstellungen.ausUmgebung(mapOf("DOGEAR_PORT" to "9002")).port)
    }

    @Test
    fun ohnePortVorgabe8095() {
        assertEquals(8095, Einstellungen.ausUmgebung(emptyMap()).port)
    }
}
