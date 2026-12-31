package app.liber.server.konten

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `X-Forwarded-For` nach dem Umschalten (Entscheid 19): der letzte Eintrag zählt nur als IP-Literal, und einmal je
 * Start sagt das Log, woher die IP für die Anmeldebremse kommt.
 */
class XffTest {

    @Test
    fun xffNurIpLiteral() {
        // Kein Literal (Name, Müll, Kurzform, ausserhalb 0–255): es gilt die Gegenstelle.
        for (x in listOf("unknown", "a.b", "<x>", "localhost", "192.0.2", "192.0.2.256", "1.2.3.4.5", "2001:db8::g", "[2001:db8::1]", "2001:db8::1%")) {
            assertEquals("127.0.0.1", clientIp("127.0.0.1", listOf(x)), x)
        }
        assertEquals("192.0.2.7", clientIp("127.0.0.1", listOf("192.0.2.7")))
        assertEquals("2001:db8::1", clientIp("127.0.0.1", listOf("2001:db8::1")))
        assertEquals("2001:db8::1", clientIp("::1", listOf("2001:db8::1")))
        assertEquals("fe80::1%eth0", clientIp("127.0.0.1", listOf("fe80::1%eth0")))
        // Nur der letzte Eintrag zählt: ist er kein Literal, rückt kein früherer nach.
        assertEquals("127.0.0.1", clientIp("127.0.0.1", listOf("192.0.2.7, unknown")))
        // Eine direkte Gegenstelle bleibt, was sie ist.
        assertEquals("192.0.2.8", clientIp("192.0.2.8", listOf("192.0.2.7")))
    }

    /** Eigener Melder mit eigenem Logger: kein anderer Test hat ihn schon ausgelöst (F24). */
    private fun <T> mitLog(block: (IpQuelleMelder) -> T): List<Pair<Level, String>> {
        val logger = LoggerFactory.getLogger("test.xff.${UUID.randomUUID()}") as Logger
        val mitschnitt = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(mitschnitt)
        try {
            block(IpQuelleMelder(logger))
            return mitschnitt.list.map { it.level to it.formattedMessage }
        } finally {
            logger.detachAppender(mitschnitt)
        }
    }

    @Test
    fun loopbackOhneXffWarntEinmal() {
        val zeilen = mitLog { m ->
            ipQuelleMelden("127.0.0.1", emptyList(), m)
            ipQuelleMelden("127.0.0.1", emptyList(), m)
        }
        assertEquals(listOf(Level.WARN to "Loopback ohne X-Forwarded-For: alle Anfragen teilen einen IP-Zähler"), zeilen)
    }

    @Test
    fun xffMeldetEinmalInfo() {
        val zeilen = mitLog { m ->
            ipQuelleMelden("127.0.0.1", listOf("192.0.2.7"), m)
            ipQuelleMelden("127.0.0.1", emptyList(), m)
            ipQuelleMelden("127.0.0.1", listOf("2001:db8::1"), m)
        }
        assertEquals(listOf(Level.INFO to "IP aus X-Forwarded-For"), zeilen)
    }

    @Test
    fun xffOhneLiteralWarnt() {
        assertEquals(
            listOf(Level.WARN to "Loopback ohne X-Forwarded-For: alle Anfragen teilen einen IP-Zähler"),
            mitLog { m -> ipQuelleMelden("127.0.0.1", listOf("unknown"), m) },
        )
    }

    @Test
    fun direkteGegenstelleMeldetNichts() {
        // Ohne Proxy davor gibt es nichts zu melden; der erste Loopback-Aufruf danach meldet trotzdem.
        val zeilen = mitLog { m ->
            ipQuelleMelden("192.0.2.8", emptyList(), m)
            ipQuelleMelden("127.0.0.1", listOf("192.0.2.7"), m)
        }
        assertEquals(listOf(Level.INFO to "IP aus X-Forwarded-For"), zeilen)
    }
}
