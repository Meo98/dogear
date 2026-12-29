package app.liber.server.konten

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.NichtGefunden
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KontenDbTest {

    private val ordner = Files.createTempDirectory("liber-konten")
    private val db = AnfrageDb(ordner.resolve("liber.db"))
    private var jetzt = 1_000_000L
    private val konten = KontenDb(db, uhr = { jetzt })

    private val alleRechte = Rechte(admin = true, aendern = true, loeschen = true, hochladen = true)

    @AfterTest
    fun aufraeumen() {
        db.close()
        ordner.toFile().deleteRecursively()
    }

    private fun admin(name: String, k: KontenDb = konten) = k.anlegen(name, "hash-$name", KontoTyp.ADMIN, alleRechte)
    private fun leser(name: String) = konten.anlegen(name, "hash-$name", KontoTyp.NORMAL, Rechte.KEINE)

    private fun zeilen(sql: String, vararg werte: String): Int = synchronized(db) {
        db.verbindung.prepareStatement(sql).use { ps ->
            werte.forEachIndexed { i, w -> ps.setString(i + 1, w) }
            ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
    }

    private fun ausfuehren(sql: String, vararg werte: Any) = synchronized(db) {
        db.verbindung.prepareStatement(sql).use { ps ->
            werte.forEachIndexed { i, w ->
                when (w) {
                    is String -> ps.setString(i + 1, w)
                    is Long -> ps.setLong(i + 1, w)
                    is Int -> ps.setInt(i + 1, w)
                    else -> error("Typ")
                }
            }
            ps.executeUpdate()
        }
    }

    @Test
    fun nameCaseInsensitiv() {
        konten.anlegen("Leser1", "h", KontoTyp.NORMAL, Rechte.KEINE)
        assertFailsWith<NameVergeben> { konten.anlegen("leser1", "h", KontoTyp.NORMAL, Rechte.KEINE) }
        assertFailsWith<NameVergeben> { konten.anlegen(" LESER1 ", "h", KontoTyp.NORMAL, Rechte.KEINE) }
        val (konto, hash) = konten.nachName("LESER1")!!
        assertEquals("Leser1", konto.name)
        assertEquals("h", hash)
        assertEquals(1, konten.anzahl())
        assertNull(konten.nachName("leser2"))
    }

    @Test
    fun nameRegeln() {
        assertNull(nameFehler("leser1"))
        assertNull(nameFehler("  Zoë.b_c-2 "))
        assertEquals(UNGUELTIGER_NAME, nameFehler(""))
        assertEquals(UNGUELTIGER_NAME, nameFehler("   "))
        assertEquals(UNGUELTIGER_NAME, nameFehler("leser 1"))
        assertEquals(UNGUELTIGER_NAME, nameFehler("leser1@beispiel"))
        assertEquals(UNGUELTIGER_NAME, nameFehler("a".repeat(65)))
        assertNull(nameFehler("a".repeat(64)))
        assertEquals("zoë", nameKlein(" ZOË "))
    }

    @Test
    fun letzterAdminBleibt() {
        val a = admin("admin1")
        val l = leser("leser1")
        assertFailsWith<LetzterAdmin> { konten.aendern(a.id, KontoTyp.NORMAL, alleRechte, aktiv = true) }
        assertFailsWith<LetzterAdmin> { konten.aendern(a.id, KontoTyp.ADMIN, alleRechte, aktiv = false) }
        assertFailsWith<LetzterAdmin> { konten.loeschen(a.id) }
        assertEquals(KontoTyp.ADMIN, konten.nachId(a.id)!!.typ)
        assertTrue(konten.nachId(a.id)!!.aktiv)
        // Ein normales Konto zählt nicht, lässt sich aber frei ändern.
        assertTrue(konten.aendern(l.id, KontoTyp.NORMAL, Rechte.KEINE, aktiv = false).let { !it.aktiv })

        val b = admin("admin2")
        val herab = konten.aendern(a.id, KontoTyp.NORMAL, Rechte(false, true, false, false), aktiv = true)
        assertEquals(KontoTyp.NORMAL, herab.typ)
        assertTrue(herab.darfAendern)
        assertFailsWith<LetzterAdmin> { konten.aendern(b.id, KontoTyp.ADMIN, alleRechte, aktiv = false) }
        val c = admin("admin3")
        konten.aendern(b.id, KontoTyp.ADMIN, alleRechte, aktiv = false)
        assertFailsWith<LetzterAdmin> { konten.loeschen(c.id) }
        konten.aendern(b.id, KontoTyp.ADMIN, alleRechte, aktiv = true)
        konten.loeschen(c.id)
        assertNull(konten.nachId(c.id))
        assertFailsWith<NichtGefunden> { konten.aendern("gibt-es-nicht", KontoTyp.NORMAL, Rechte.KEINE, aktiv = true) }
    }

    /**
     * Review Focus 4. Der Haken zwischen Prüfung und Änderung wartet kurz auf den anderen Faden: Liegt beides unter
     * derselben Sperre und Transaktion, kommt der andere Faden gar nicht hin (Wartezeit verstreicht); liegen sie
     * getrennt, prüfen beide «es bleibt ein Admin» und stufen sich danach gegenseitig herab.
     */
    @Test
    fun letzterAdminAuchBeiGleichzeitigemAendern() {
        repeat(3) { runde ->
            val beidePruefen = CountDownLatch(2)
            val k = KontenDb(db, uhr = { jetzt }, nachPruefung = {
                beidePruefen.countDown()
                beidePruefen.await(300, TimeUnit.MILLISECONDS)
            })
            val a = admin("admin-a$runde", k)
            val b = admin("admin-b$runde", k)
            val start = CountDownLatch(1)
            val geworfen = AtomicInteger()
            val fremd = AtomicInteger()
            val faeden = listOf(a to b, b to a).map { (ich, anderer) ->
                thread {
                    start.await()
                    try {
                        k.aendern(anderer.id, KontoTyp.NORMAL, Rechte.KEINE, aktiv = true)
                    } catch (_: LetzterAdmin) {
                        geworfen.incrementAndGet()
                    } catch (_: Throwable) {
                        fremd.incrementAndGet()
                    }
                    ich.id
                }
            }
            start.countDown()
            faeden.forEach { it.join(10_000) }
            assertEquals(0, fremd.get())
            assertEquals(1, geworfen.get(), "Runde $runde: genau einer wirft")
            assertEquals(1, zeilen("SELECT count(*) FROM benutzer WHERE typ = 'admin' AND aktiv = 1"), "Runde $runde")
            // Für die nächste Runde: alle Admins ausser einem weg, damit wieder genau zwei neue gegeneinander laufen.
            ausfuehren("DELETE FROM benutzer")
        }
    }

    @Test
    fun kontoLoeschenRaeumtAuf() {
        admin("admin1")
        val l = leser("leser1")
        val anderer = leser("leser2")
        konten.tokenAnlegen(l.id, "hash-t1", "Testgerät")
        konten.tokenAnlegen(anderer.id, "hash-t2", "Testgerät")
        ausfuehren("INSERT INTO wurzel (id, pfad, art) VALUES (1, '/tmp/liber-test-wurzel', 'buecher')")
        ausfuehren(
            "INSERT INTO buch (id, wurzel, relpfad, ist_datei, format, titel, hinzugefuegt, geaendert, gescannt) " +
                "VALUES ('buch-1', 1, 'erfunden.epub', 1, 'EPUB', 'Erfundenes Buch', 1, 1, 1)",
        )
        for (id in listOf(l.id, anderer.id)) {
            ausfuehren(
                "INSERT INTO fortschritt (benutzer, buch, anteil, begonnen, aktualisiert) VALUES (?, 'buch-1', 0.5, 1, 1)", id,
            )
            ausfuehren("INSERT INTO fortschritt_lokal (benutzer, buch, anteil, aktualisiert) VALUES (?, 'buch-1', 0.5, 1)", id)
            db.anlegen(id, "quelle-1", "Erfundenes Buch", listOf("Erfundene Autorin"), app.liber.shared.Art.BUCH, null)
            ausfuehren("INSERT INTO lieblingsgenre (benutzer, schluessel, rang) VALUES (?, 'krimi', 1)", id)
            ausfuehren("INSERT INTO vorschlag_cache (benutzer, json, erstellt) VALUES (?, '[]', 1)", id)
            db.sperren(id, "quelle-1", "angebot-1")
        }
        ausfuehren(
            "INSERT INTO web_sitzung (hash, abs_token, benutzer, erstellt, zuletzt, token_hash) VALUES ('s1', '', ?, 1, 1, 'hash-t1')",
            l.id,
        )
        ausfuehren(
            "INSERT INTO web_sitzung (hash, abs_token, benutzer, erstellt, zuletzt, token_hash) VALUES ('s2', '', ?, 1, 1, 'hash-t2')",
            anderer.id,
        )

        assertEquals(setOf("hash-t1"), konten.loeschen(l.id))

        for (tabelle in listOf("token", "fortschritt", "fortschritt_lokal", "anfrage", "lieblingsgenre", "vorschlag_cache", "gesperrt", "web_sitzung")) {
            assertEquals(0, zeilen("SELECT count(*) FROM $tabelle WHERE benutzer = ?", l.id), tabelle)
            assertEquals(1, zeilen("SELECT count(*) FROM $tabelle WHERE benutzer = ?", anderer.id), tabelle)
        }
        assertEquals(0, zeilen("SELECT count(*) FROM web_sitzung WHERE token_hash = 'hash-t1'"))
        assertNull(konten.nachId(l.id))
        assertNull(konten.tokenKonto("hash-t1"))
        assertEquals(anderer.id, konten.tokenKonto("hash-t2")!!.id)
        assertFailsWith<NichtGefunden> { konten.loeschen(l.id) }
    }

    @Test
    fun tokensLoeschenAusser() {
        val l = leser("leser1")
        konten.tokenAnlegen(l.id, "hash-t1", "Gerät 1")
        jetzt += 1
        konten.tokenAnlegen(l.id, "hash-t2", "Gerät 2")
        jetzt += 1
        konten.tokenAnlegen(l.id, "hash-t3", "Gerät 3")
        assertEquals(listOf("hash-t3", "hash-t2", "hash-t1"), konten.tokens(l.id).map { it.hash })
        assertEquals(setOf("hash-t1", "hash-t3"), konten.tokensLoeschen(l.id, ausser = "hash-t2"))
        assertEquals(listOf("hash-t2"), konten.tokens(l.id).map { it.hash })
        assertFalse(konten.tokenLoeschen("anderes-konto", "hash-t2"))
        assertTrue(konten.tokenLoeschen(l.id, "hash-t2"))
        assertFalse(konten.tokenLoeschen(l.id, "hash-t2"))
        assertEquals(emptySet(), konten.tokensLoeschen(l.id))
    }

    @Test
    fun rechteRegel() {
        val a = admin("admin1")
        assertEquals(Rechte(true, true, true, true), a.rechte())
        val l = konten.anlegen("leser1", "h", KontoTyp.NORMAL, Rechte(admin = false, aendern = true, loeschen = false, hochladen = false))
        assertEquals(Rechte(admin = false, aendern = true, loeschen = false, hochladen = false), l.rechte())
        // Ein Admin-Schalter in den Rechten macht ein normales Konto nicht zum Admin.
        val l2 = konten.anlegen("leser2", "h", KontoTyp.NORMAL, alleRechte.copy(loeschen = false, hochladen = false))
        assertFalse(l2.rechte().admin)
        admin("admin2")
        val inaktiv = konten.aendern(a.id, KontoTyp.ADMIN, alleRechte, aktiv = false)
        assertEquals(Rechte.KEINE, inaktiv.rechte())
        assertEquals(Rechte.KEINE, konten.nachId(a.id)!!.rechte())
    }

    @Test
    fun zuletztGenutztGedrosselt() {
        val l = leser("leser1")
        konten.tokenAnlegen(l.id, "hash-t1", "Gerät 1")
        val stunde = 60L * 60 * 1000

        fun schreibvorgaenge(block: () -> Unit): Int {
            val vor = zeilen("SELECT total_changes()")
            block()
            return zeilen("SELECT total_changes()") - vor
        }

        assertEquals(1, schreibvorgaenge { konten.tokenGenutzt("hash-t1", jetzt); konten.tokenGenutzt("hash-t1", jetzt + stunde - 1) })
        assertEquals(jetzt, konten.tokens(l.id).single().zuletztGenutzt)
        assertEquals(1, schreibvorgaenge { konten.tokenGenutzt("hash-t1", jetzt + stunde) })

        assertEquals(1, schreibvorgaenge { konten.gesehen(l.id, jetzt); konten.gesehen(l.id, jetzt + 10) })
        assertEquals(jetzt, konten.nachId(l.id)!!.zuletztGesehen)
        assertEquals(1, schreibvorgaenge { konten.gesehen(l.id, jetzt + stunde) })
    }

    @Test
    fun anlegenLesenUndPasswort() {
        val l = konten.anlegen("leser1", "hash-alt", KontoTyp.NORMAL, Rechte.KEINE, id = "id-leser1")
        assertEquals("id-leser1", l.id)
        assertEquals(jetzt, l.erstellt)
        assertNull(l.zuletztGesehen)
        assertTrue(l.aktiv)
        assertEquals(l, konten.nachId("id-leser1"))
        konten.pwHashSetzen(l.id, "hash-neu")
        assertEquals("hash-neu", konten.nachName("leser1")!!.second)
        admin("admin1")
        assertEquals(listOf("leser1", "admin1").sorted(), konten.alle().map { it.name }.sorted())
        assertEquals(2, konten.anzahl())
        konten.tokenAnlegen(l.id, "hash-t1", "Gerät 1")
        assertEquals(TokenZeile("hash-t1", "Gerät 1", jetzt, null), konten.tokens(l.id).single())
        assertNull(konten.tokenKonto("unbekannt"))
    }

    @Test
    fun anmeldungAbschliessenNurMitAltemHash() {
        val k = leser("leser1")
        assertTrue(konten.anmeldungAbschliessen(k.id, "hash-leser1", "neu-1", "t1", "Gerät", jetzt))
        assertEquals("neu-1", konten.nachName("leser1")!!.second)
        assertEquals(listOf("t1"), konten.tokens(k.id).map { it.hash })
        assertEquals(jetzt, konten.nachId(k.id)!!.zuletztGesehen)

        // Alter Hash stimmt nicht mehr: nichts geändert.
        assertFalse(konten.anmeldungAbschliessen(k.id, "hash-leser1", "neu-2", "t2", "Gerät", jetzt))
        assertEquals("neu-1", konten.nachName("leser1")!!.second)
        assertEquals(listOf("t1"), konten.tokens(k.id).map { it.hash })

        // Ohne Neu-Hash bleibt der Hash; inaktiv: abgelehnt.
        assertTrue(konten.anmeldungAbschliessen(k.id, "neu-1", null, "t3", "Gerät", jetzt))
        assertEquals("neu-1", konten.nachName("leser1")!!.second)
        konten.aendern(k.id, KontoTyp.NORMAL, Rechte.KEINE, aktiv = false)
        assertFalse(konten.anmeldungAbschliessen(k.id, "neu-1", null, "t4", "Gerät", jetzt))
        assertEquals(setOf("t1", "t3"), konten.tokens(k.id).map { it.hash }.toSet())
    }
}
