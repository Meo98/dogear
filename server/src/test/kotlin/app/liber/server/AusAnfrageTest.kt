package app.liber.server

import app.liber.server.abs.AbsFehler
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.NichtAngemeldet
import app.liber.server.backend.ZuVieleVersuche
import app.liber.server.bibliothek.Aufrufer
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** Der Menüpunkt «aus Anfrage» schluckt Ausfälle, aber keine Anmeldefehler eigener Konten (401/429). */
class AusAnfrageTest {
    private val ordner = Files.createTempDirectory("liber-aus-anfrage")
    private val db = AnfrageDb(ordner.resolve("liber.db"))
    private val id = "0f8e2a64-1111-4c1e-9d55-000000000001"

    @AfterTest
    fun aufraeumen() {
        db.close()
        ordner.toFile().deleteRecursively()
    }

    @Test
    fun absAusfallKostetNurDenMenuepunkt() = runBlocking {
        // Wie bisher unter `abs` und im Hybrid: ein ABS-Fehler aus ich() heisst «nicht aus einer Anfrage».
        assertFalse(ausAnfrage(Aufrufer("T") { throw AbsFehler(500, "kaputt") }, db, id))
        assertFalse(ausAnfrage(Aufrufer("T") { throw AbsFehler(401, "abgelaufen") }, db, id))
    }

    @Test
    fun anmeldefehlerGehenWeiter() = runBlocking {
        assertFailsWith<NichtAngemeldet> { ausAnfrage(Aufrufer("T") { throw NichtAngemeldet() }, db, id) }
        assertFailsWith<ZuVieleVersuche> { ausAnfrage(Aufrufer("T") { throw ZuVieleVersuche(99) }, db, id) }
        Unit
    }
}
