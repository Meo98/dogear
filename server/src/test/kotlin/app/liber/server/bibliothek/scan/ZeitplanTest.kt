package app.liber.server.bibliothek.scan

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ZeitplanTest {
    private val zuerich = ZoneId.of("Europe/Zurich")
    private val halbVier = LocalTime.of(3, 30)

    private fun zeit(t: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(t), zuerich)

    @Test
    fun vorDerUhrzeitHeute() {
        assertEquals(zeit("2026-12-28T03:30"), naechsterLauf(zeit("2026-12-28T01:15"), halbVier))
    }

    @Test
    fun nachDerUhrzeitMorgen() {
        assertEquals(zeit("2026-12-29T03:30"), naechsterLauf(zeit("2026-12-28T14:00"), halbVier))
        // Genau zur Uhrzeit ist der heutige Lauf vorbei, sonst liefe er doppelt.
        assertEquals(zeit("2026-12-29T03:30"), naechsterLauf(zeit("2026-12-28T03:30"), halbVier))
        // Über den Monats- und Jahreswechsel.
        assertEquals(zeit("2027-01-01T03:30"), naechsterLauf(zeit("2026-12-31T23:59"), halbVier))
    }

    @Test
    fun zeitumstellungMaerz() {
        // 2026-03-29: In Zürich springt die Uhr von 02:00 auf 03:00, 02:30 gibt es nicht.
        val n = naechsterLauf(zeit("2026-03-28T12:00"), LocalTime.of(2, 30))
        assertEquals(ZonedDateTime.parse("2026-03-29T03:30+02:00[Europe/Zurich]"), n)
        // Der Tag hat nur 23 Stunden: von 12:00 bis 03:30 CEST sind es 14,5 h.
        assertEquals(Duration.ofMinutes(14 * 60 + 30), Duration.between(zeit("2026-03-28T12:00"), n))
        // Am Tag danach wieder normal, um 02:30.
        assertEquals(zeit("2026-03-30T02:30"), naechsterLauf(n, LocalTime.of(2, 30)))
    }

    @Test
    fun startScanNachVerzug() = runBlocking {
        val ordner = Files.createTempDirectory("liber-zeitplan")
        val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val db = BibliothekDb(anfrageDb)
            val pfad = Files.createDirectories(ordner.resolve("buecher"))
            val w = db.wurzel(pfad, WurzelArt.BUECHER)
            TestMedien.epub(pfad.resolve("Start.epub"), titel = "Start")
            val scanner = Scanner(db, listOf(w), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")))

            Zeitplan(scanner, halbVier, zuerich, scope, startVerzugMs = 100).starten()

            withTimeout(10_000) { while (db.zeilen().isEmpty()) delay(50) }
            assertEquals("Start", db.zeilen().single().buch.titel)
        } finally {
            scope.cancel()
            anfrageDb.close()
            ordner.toFile().deleteRecursively()
        }
    }

    @Test
    fun zweimalStartenEinLauf() = runBlocking {
        val ordner = Files.createTempDirectory("liber-zeitplan")
        val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val db = BibliothekDb(anfrageDb)
            val w = db.wurzel(Files.createDirectories(ordner.resolve("buecher")), WurzelArt.BUECHER)
            val scanner = Scanner(db, listOf(w), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")))
            val plan = Zeitplan(scanner, halbVier, zuerich, scope, startVerzugMs = 60_000)
            assertSame(plan.starten(), plan.starten())
        } finally {
            scope.cancel()
            anfrageDb.close()
            ordner.toFile().deleteRecursively()
        }
    }

    @Test
    fun uhrsprungLoestLaufAus() = runBlocking {
        val ordner = Files.createTempDirectory("liber-zeitplan")
        val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val db = BibliothekDb(anfrageDb)
            val pfad = Files.createDirectories(ordner.resolve("buecher"))
            val w = db.wurzel(pfad, WurzelArt.BUECHER)
            val scanner = Scanner(db, listOf(w), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")))
            val uhr = java.util.concurrent.atomic.AtomicReference(zeit("2026-12-28T01:00"))
            val plan = Zeitplan(scanner, halbVier, zuerich, scope, startVerzugMs = 0)
            plan.jetzt = { uhr.get() }
            plan.abschnittMs = 50
            plan.starten()
            // Der Startscan läuft über die leere Wurzel; danach schläft der Plan in 50-ms-Abschnitten.
            delay(300)
            TestMedien.epub(pfad.resolve("Nacht.epub"), titel = "Nacht")
            delay(300)
            assertEquals(0, db.zeilen().size, "vor 03:30 kein Lauf")

            // Die Uhr springt (Suspend, Zeitkorrektur): der nächste Abschnitt merkt es.
            uhr.set(zeit("2026-12-28T03:31"))
            withTimeout(10_000) { while (db.zeilen().isEmpty()) delay(50) }
            assertEquals("Nacht", db.zeilen().single().buch.titel)
        } finally {
            scope.cancel()
            anfrageDb.close()
            ordner.toFile().deleteRecursively()
        }
    }
}
