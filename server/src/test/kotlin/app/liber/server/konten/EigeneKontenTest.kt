package app.liber.server.konten

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Herkunft
import app.liber.server.backend.NichtAngemeldet
import app.liber.server.backend.ZuVieleVersuche
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Ich
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class EigeneKontenTest {

    private val ordner = Files.createTempDirectory("liber-eigene-konten")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private var jetzt = 1_000_000L
    private val db = KontenDb(anfrageDb, uhr = { jetzt })

    // Aus Python `bcrypt`, cost 8, Präfix `2a` (wie ABS), Passwort `geheim-leser1` (wie in PasswoerterTest).
    private val absHash = "\$2a\$08\$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e"

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    /** Zählt `pruefen` und `dummyPruefen`, rechnet sonst wie der Standard. */
    private class ZaehlPasswoerter(private val innen: Passwoerter = Passwoerter.Standard) : Passwoerter by innen {
        val geprueft = AtomicInteger()
        val dummy = AtomicInteger()
        override fun pruefen(passwort: String, hash: String): Boolean {
            geprueft.incrementAndGet()
            return innen.pruefen(passwort, hash)
        }
        override fun dummyPruefen(passwort: String, wieHash: String?): Boolean {
            dummy.incrementAndGet()
            return innen.dummyPruefen(passwort, wieHash)
        }
    }

    /** Langsam und billig: «Hash» ist `ok:<passwort>`; misst, wie viele Prüfungen gleichzeitig laufen. */
    private class LangsamePasswoerter : Passwoerter {
        private val laufend = AtomicInteger()
        val hoechstens = AtomicInteger()
        override fun hashen(passwort: String) = "ok:$passwort"
        override fun pruefen(passwort: String, hash: String): Boolean {
            val n = laufend.incrementAndGet()
            hoechstens.accumulateAndGet(n, ::maxOf)
            Thread.sleep(80)
            laufend.decrementAndGet()
            return hash == "ok:$passwort"
        }
        override fun brauchtNeuHash(hash: String) = false
        override fun dummyPruefen(passwort: String, wieHash: String?) = false
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun leser(name: String, hash: String = Passwoerter.hashen("geheim-$name")) =
        db.anlegen(name, hash, KontoTyp.NORMAL, Rechte.KEINE)

    private fun eigene(
        passwoerter: Passwoerter = Passwoerter.Standard,
        bremse: Anmeldebremse = Anmeldebremse(uhr = { jetzt }),
        beiTokenAbfrage: () -> Unit = {},
    ) = EigeneKonten(db, bremse, uhr = { jetzt }, passwoerter = passwoerter, beiTokenAbfrage = beiTokenAbfrage)

    private val herkunft = Herkunft("192.0.2.1", "Testgerät")

    @Test
    fun anmeldenUndIch() = runBlocking<Unit> {
        val k = leser("leser1")
        val konten = eigene()
        val antwort = konten.anmelden("Leser1", "geheim-leser1", herkunft)
        assertEquals("leser1", antwort.benutzer)
        assertEquals(43, antwort.token.length)
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(antwort.token))
        assertEquals("leser1", konten.ich(antwort.token).name)
        assertEquals(k.id, konten.ich(antwort.token).id)
        // In der Datenbank steht nur der sha256-Hex, nie der rohe Token.
        val zeile = db.tokens(k.id).single()
        assertEquals(sha256(antwort.token), zeile.hash)
        assertNotEquals(antwort.token, zeile.hash)
        assertEquals("Testgerät", zeile.geraet)
        assertTrue(konten.eigeneTokens)
    }

    @Test
    fun falschesPasswortUndInaktiv() = runBlocking<Unit> {
        val k = leser("leser1")
        val zaehler = ZaehlPasswoerter()
        val konten = eigene(zaehler)
        val alt = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        konten.ich(alt) // füllt den Cache
        assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "geheim-leser2", herkunft) }

        db.aendern(k.id, KontoTyp.NORMAL, Rechte.KEINE, aktiv = false)
        val vorher = zaehler.geprueft.get()
        val e = assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "geheim-leser1", herkunft) }
        assertEquals(vorher + 1, zaehler.geprueft.get(), "inaktiv prüft das Passwort trotzdem")
        assertEquals(0, zaehler.dummy.get())

        // Unbekannter Name: Dummy-Prüfung, gleiche Ausnahme.
        val e2 = assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser9", "geheim-leser9", herkunft) }
        assertEquals(1, zaehler.dummy.get())
        assertEquals(e.message, e2.message)

        konten.kontoVergessen(k.id)
        assertFailsWith<NichtAngemeldet> { konten.ich(alt) }
    }

    @Test
    fun zuLangOhneHashen() = runBlocking<Unit> {
        leser("leser1")
        val zaehler = ZaehlPasswoerter()
        val bremse = Anmeldebremse(uhr = { jetzt }, maxJeName = 1, maxJeIp = 1)
        val konten = eigene(zaehler, bremse)
        assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("l".repeat(65), "geheim-leser1", herkunft) }
        assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "x".repeat(257), herkunft) }
        assertEquals(0, zaehler.geprueft.get())
        assertEquals(0, zaehler.dummy.get())
        // Nichts gezählt: die Bremse (1 Fehlversuch) liesse sonst nicht mehr an.
        assertEquals("leser1", konten.anmelden("leser1", "geheim-leser1", herkunft).benutzer)
    }

    @Test
    fun geraetName() = runBlocking<Unit> {
        val k = leser("leser1")
        val konten = eigene()
        konten.anmelden("leser1", "geheim-leser1", Herkunft("192.0.2.1", "App\u0000\n\t1\u0007"))
        konten.anmelden("leser1", "geheim-leser1", Herkunft("192.0.2.1", "x".repeat(200)))
        konten.anmelden("leser1", "geheim-leser1", Herkunft("192.0.2.1", " \u0001 "))
        konten.anmelden("leser1", "geheim-leser1")
        val geraete = db.tokens(k.id).map { it.geraet }.toSet()
        assertEquals(setOf("App1", "x".repeat(80), "Unbekanntes Gerät"), geraete)
    }

    @Test
    fun bcryptWirdArgon() = runBlocking<Unit> {
        leser("leser1", absHash)
        val konten = eigene()
        konten.anmelden("leser1", "geheim-leser1", herkunft)
        val neu = db.nachName("leser1")!!.second
        assertTrue(neu.startsWith("\$argon2id\$"), neu)
        assertEquals("leser1", konten.anmelden("leser1", "geheim-leser1", herkunft).benutzer)
        assertEquals(neu, db.nachName("leser1")!!.second, "Argon2id mit heutigen Parametern bleibt")
    }

    @Test
    fun hashAlsTokenAbgelehnt() = runBlocking<Unit> {
        leser("leser1")
        val abfragen = AtomicInteger()
        val konten = eigene(beiTokenAbfrage = { abfragen.incrementAndGet() })
        val token = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        val hash = sha256(token)

        assertFailsWith<NichtAngemeldet> { konten.ich(hash) }
        assertFailsWith<NichtAngemeldet> { konten.ich(TOKEN_VERWEIS + hash) }
        for (muell in listOf("", "kurz", token + "x", token.dropLast(1), token.dropLast(1) + "=", token.dropLast(1) + ":")) {
            assertFailsWith<NichtAngemeldet> { konten.ich(muell) }
        }
        assertEquals(0, abfragen.get(), "falsches Format fragt die Datenbank nie")

        assertEquals("leser1", Aufrufer.webVerweis(hash, konten::ichAusVerweis).ich().name)
        assertEquals(1, abfragen.get())
        assertEquals("leser1", konten.ich(token).name) // jetzt aus dem Cache
        assertEquals(1, abfragen.get())
        assertFailsWith<NichtAngemeldet> { konten.ichAusVerweis(sha256("anderer")) }
        assertFailsWith<NichtAngemeldet> { konten.ichAusVerweis(token) }

        val verweis = Aufrufer.webVerweis(hash, konten::ichAusVerweis)
        assertEquals(hash, verweis.tokenHash())
        assertEquals("v:$hash", verweis.schluessel)
        assertEquals(hash, schluesselHash(verweis.schluessel))
        val bearer = Aufrufer(token, konten::ich)
        assertEquals(hash, bearer.tokenHash())
        assertEquals(token, bearer.schluessel)
        assertEquals(hash, schluesselHash(bearer.schluessel))
    }

    @Test
    fun systemNurUeberFabrik() = runBlocking<Unit> {
        val system = Aufrufer.system()
        assertTrue(system.intern)
        assertEquals("", system.token)
        assertEquals(Ich("system", "system"), system.ich())
        assertFalse(Aufrufer("x") { Ich("u", "u") }.intern)
        assertFalse(Aufrufer.webVerweis(sha256("x")) { Ich("u", "u") }.intern)
        // Laufzeitnachweis zur Kompilierregel: öffentlich ist nur `Aufrufer(token, laden)`.
        val oeffentlich = Aufrufer::class.java.constructors.filterNot { it.isSynthetic }
        assertEquals(listOf(2), oeffentlich.map { it.parameterCount })

        val vorher = db.anzahl()
        val konto = eigene().konto(system)
        assertEquals(Rechte.ALLE, konto.rechte())
        assertEquals(vorher, db.anzahl(), "das Systemkonto steht nie in der Datenbank")
    }

    @Test
    fun widerrufLeertCacheSofort() = runBlocking<Unit> {
        val k = leser("leser1")
        val konten = eigene()
        val gehoert = mutableListOf<Set<String>>()
        konten.beimWiderruf { gehoert += it }
        val t = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        val h = sha256(t)
        assertEquals("leser1", konten.ich(t).name)
        assertTrue(db.tokenLoeschen(k.id, h))
        assertEquals("leser1", konten.ich(t).name, "Cache hält ohne Widerruf")
        konten.widerrufen(setOf(h))
        assertFailsWith<NichtAngemeldet> { konten.ich(t) }
        assertEquals(listOf(setOf(h)), gehoert)
    }

    @Test
    fun abmeldenWiderruftNurDiesenToken() = runBlocking<Unit> {
        leser("leser1")
        val konten = eigene()
        val gehoert = mutableListOf<Set<String>>()
        konten.beimWiderruf { gehoert += it }
        val t1 = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        val t2 = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        konten.ich(t1)
        konten.abmelden(Aufrufer(t1, konten::ich))
        assertFailsWith<NichtAngemeldet> { konten.ich(t1) }
        assertEquals("leser1", konten.ich(t2).name)
        assertEquals(listOf(setOf(sha256(t1))), gehoert)
    }

    @Test
    fun cacheLaeuftAb() = runBlocking<Unit> {
        val k = leser("leser1")
        val konten = eigene()
        val t = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        konten.ich(t)
        db.tokenLoeschen(k.id, sha256(t))
        jetzt += 60_001
        assertFailsWith<NichtAngemeldet> { konten.ich(t) }
    }

    /** Ruft in `pruefen` einmal [dazwischen] auf (Passwortwechsel während der Anmeldung). */
    private class DazwischenPasswoerter(
        private val innen: Passwoerter = Passwoerter.Standard,
        var dazwischen: () -> Unit = {},
    ) : Passwoerter by innen {
        override fun pruefen(passwort: String, hash: String): Boolean {
            val ok = innen.pruefen(passwort, hash)
            dazwischen().also { dazwischen = {} }
            return ok
        }
    }

    @Test
    fun passwortwechselWaehrendAnmeldung() = runBlocking<Unit> {
        val k = leser("leser1")
        val pw = DazwischenPasswoerter()
        val konten = eigene(pw)
        val altToken = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        val neu = Passwoerter.hashen("geheim-neu-leser1")
        pw.dazwischen = {
            db.pwHashSetzen(k.id, neu)
            db.tokensLoeschen(k.id)
        }
        assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "geheim-leser1", herkunft) }
        assertEquals(emptyList(), db.tokens(k.id), "kein Token nach dem Wechsel")
        assertEquals(neu, db.nachName("leser1")!!.second)
        assertFailsWith<NichtAngemeldet> { konten.ich(altToken) }
    }

    @Test
    fun passwortwechselWaehrendNeuHash() = runBlocking<Unit> {
        val k = leser("leser1", absHash)
        val pw = DazwischenPasswoerter()
        val konten = eigene(pw)
        val neu = Passwoerter.hashen("geheim-neu-leser1")
        pw.dazwischen = {
            db.pwHashSetzen(k.id, neu)
            db.tokensLoeschen(k.id)
        }
        assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "geheim-leser1", herkunft) }
        assertEquals(neu, db.nachName("leser1")!!.second, "Neu-Hash überschreibt das neue Passwort nicht")
        assertEquals(emptyList(), db.tokens(k.id))
    }

    @Test
    fun sperrenWaehrendAnmeldung() = runBlocking<Unit> {
        val k = leser("leser1")
        val pw = DazwischenPasswoerter()
        val konten = eigene(pw)
        pw.dazwischen = { db.aendern(k.id, KontoTyp.NORMAL, Rechte.KEINE, aktiv = false) }
        assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "geheim-leser1", herkunft) }
        assertEquals(emptyList(), db.tokens(k.id))
    }

    @Test
    fun werfenderHoererStoertNicht() = runBlocking<Unit> {
        val k = leser("leser1")
        val konten = eigene()
        val gehoert = mutableListOf<Set<String>>()
        konten.beimWiderruf { error("Hörer kaputt") }
        konten.beimWiderruf { gehoert += it }
        val t = konten.anmelden("leser1", "geheim-leser1", herkunft).token
        konten.ich(t)
        db.tokenLoeschen(k.id, sha256(t))
        konten.widerrufen(setOf(sha256(t)))
        assertEquals(listOf(setOf(sha256(t))), gehoert)
        assertFailsWith<NichtAngemeldet> { konten.ich(t) }
    }

    @Test
    fun bremseBeimAnmelden() = runBlocking<Unit> {
        leser("leser1")
        val konten = eigene()
        repeat(5) { assertFailsWith<AnmeldungAbgelehnt> { konten.anmelden("leser1", "geheim-falsch", herkunft) } }
        assertFailsWith<ZuVieleVersuche> { konten.anmelden("leser1", "geheim-leser1", herkunft) }
    }

    @Test
    fun hoechstensZweiArgon() = runBlocking<Unit> {
        val pw = LangsamePasswoerter()
        val namen = (1..6).map { "leser$it" }
        namen.forEach { leser(it, pw.hashen("geheim-$it")) }
        val konten = eigene(pw)
        val antworten = namen.map { n ->
            async(Dispatchers.Default) { konten.anmelden(n, "geheim-$n", herkunft) }
        }.awaitAll()
        assertEquals(namen, antworten.map { it.benutzer })
        assertEquals(2, pw.hoechstens.get())
    }
}
