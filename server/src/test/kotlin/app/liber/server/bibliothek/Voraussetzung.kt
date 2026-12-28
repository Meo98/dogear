package app.liber.server.bibliothek

import org.junit.Assume.assumeTrue
import kotlin.test.fail

/**
 * Bricht einen Test ab, wenn [programm] fehlt: normalerweise übersprungen,
 * mit `LIBER_TESTS_STRENG=1` (Nix-Check, CI) dagegen rot, damit ein fehlendes
 * Werkzeug dort nicht still Tests verschluckt.
 */
fun braucht(programm: String) {
    val vorhanden = Werkzeuge.vorhanden(programm)
    if (System.getenv("LIBER_TESTS_STRENG") == "1") {
        if (!vorhanden) fail("$programm fehlt")
    } else {
        assumeTrue("$programm fehlt", vorhanden)
    }
}
