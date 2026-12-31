package app.liber.server.konten

import app.liber.server.anfrage.AnfrageDb
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `KontenDb.uebernehmen` (Etappe 3, Entscheid 5): Upsert über die ABS-ID, `$argon2id$` bleibt, sonst GLEICH. */
class KontenUebernahmeTest {

    private val db = AnfrageDb(Files.createTempDirectory("liber-konten-uebernahme").resolve("liber.db"))
    private val konten = KontenDb(db, uhr = { 1_000L })

    @AfterTest
    fun zu() = db.close()

    private val bcrypt = "\$2a\$08\$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e"
    private val leserRechte = Rechte(admin = false, aendern = true, loeschen = false, hochladen = false)

    @Test
    fun uebernehmenUpsertUndArgonBleibt() {
        assertEquals(Uebernommen.NEU, konten.uebernehmen("u-1", " Leser1 ", bcrypt, KontoTyp.NORMAL, leserRechte, aktiv = true))
        val (konto, hash) = konten.nachName("leser1")!!
        assertEquals("u-1", konto.id)
        assertEquals("Leser1", konto.name)
        assertEquals(bcrypt, hash)
        assertEquals(1_000L, konto.erstellt)

        assertEquals(Uebernommen.GLEICH, konten.uebernehmen("u-1", "Leser1", bcrypt, KontoTyp.NORMAL, leserRechte, aktiv = true))

        // Nach der ersten Anmeldung steht ein Argon2id-Hash: Ein zweiter Lauf mit bcrypt lässt ihn stehen.
        val argon = Passwoerter.hashen("geheim-leser1")
        konten.pwHashSetzen("u-1", argon)
        assertEquals(Uebernommen.GLEICH, konten.uebernehmen("u-1", "Leser1", bcrypt, KontoTyp.NORMAL, leserRechte, aktiv = true))
        assertEquals(argon, konten.nachName("leser1")!!.second)
        assertTrue(argon.startsWith("\$argon2id\$"))

        // Andere Rechte oder inaktiv: GEAENDERT, der Argon-Hash bleibt.
        assertEquals(Uebernommen.GEAENDERT, konten.uebernehmen("u-1", "Leser1", bcrypt, KontoTyp.NORMAL, Rechte.KEINE, aktiv = false))
        val neu = konten.nachId("u-1")!!
        assertEquals(false, neu.aktiv)
        assertEquals(false, neu.darfAendern)
        assertEquals(argon, konten.nachName("leser1")!!.second)
        assertEquals(1_000L, neu.erstellt)
    }

    @Test
    fun andereIdMitGleichemNamenWirft() {
        konten.anlegen("Leser1", "h", KontoTyp.NORMAL, Rechte.KEINE, id = "liber-eigen")
        assertFailsWith<NameVergeben> { konten.uebernehmen("u-1", "leser1", bcrypt, KontoTyp.NORMAL, Rechte.KEINE, aktiv = true) }
        assertEquals(1, konten.anzahl())
    }

    @Test
    fun neuerBcryptHashOhneArgonWirdUebernommen() {
        konten.uebernehmen("u-1", "leser1", bcrypt, KontoTyp.NORMAL, Rechte.KEINE, aktiv = true)
        val anderer = "\$2a\$08\$" + "a".repeat(53)
        assertEquals(Uebernommen.GEAENDERT, konten.uebernehmen("u-1", "leser1", anderer, KontoTyp.NORMAL, Rechte.KEINE, aktiv = true))
        assertEquals(anderer, konten.nachName("leser1")!!.second)
    }
}
