package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.Buch
import app.liber.shared.BuchFormat
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.Ignoriert
import app.liber.server.bibliothek.Wurzel
import app.liber.server.bibliothek.WurzelArt
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class IdentitaetTest {
    private val ordner: Path = Files.createTempDirectory("liber-identitaet")
    private val wurzel = Wurzel(1, ordner, WurzelArt.BUECHER)

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    private fun zeile(
        id: String,
        relPfad: String,
        dev: Long? = 2049,
        ino: Long? = null,
        fingerprint: String? = null,
        istDatei: Boolean = true,
        wurzelId: Long = 1,
        fehltSeit: Long? = null,
        groesse: Long? = 100,
    ) = BuchZeile(
        buch = Buch(
            id = id, titel = id, untertitel = null, autoren = emptyList(), sprecher = emptyList(),
            reihen = emptyList(), format = BuchFormat.EPUB, hinzugefuegt = 1, geaendert = 1, dauer = null,
            groesse = groesse, beschreibung = null, isbn = null, genres = emptyList(), gruppe = wurzelId.toString(),
            relPfad = relPfad, fehlt = fehltSeit != null, ungueltig = false,
        ),
        wurzelId = wurzelId, istDatei = istDatei, dev = dev, ino = ino, fingerprint = fingerprint,
        beschreibungHtml = null, asin = null, sprache = null, verlag = null, jahr = null, tags = emptyList(),
        cover = null, coverHash = null, gescannt = 1, fehltSeit = fehltSeit, vonHand = emptySet(),
    )

    private fun kandidat(relPfad: String, dev: Long? = 2049, ino: Long? = null, groesse: Long = 100, istDatei: Boolean = true): Kandidat {
        val pfad = ordner.resolve(relPfad)
        val datei = GefundeneDatei(relPfad.substringAfterLast('/'), pfad, DateiArt.EBOOK, groesse, 1, dev, ino)
        return Kandidat(wurzel, relPfad, istDatei, pfad, dev, ino, listOf(datei))
    }

    /** Bestand, in dem nur die Pfade aus [vorhanden] noch existieren. */
    private fun bestand(
        zeilen: List<BuchZeile>,
        vorhanden: Set<String> = emptySet(),
        ignoriert: List<Ignoriert> = emptyList(),
        gesehen: Set<String> = emptySet(),
    ) = Bestand(zeilen, ignoriert, false, gesehen) { it.buch.relPfad in vorhanden }

    /** Eintrag der Ignorierliste (Etappe-1-Regel: nur Pfad und dev/ino zählen). */
    private fun ignoriertEintrag(pfad: String, dev: Long?, ino: Long?) = Ignoriert(0, 1, pfad, dev, ino, null, null, null, "entfernt", 0)

    private val keinFp: () -> String = { error("Fingerprint darf hier nicht berechnet werden") }

    @Test
    fun pfadGewinnt() {
        // Gleiche ino und gleicher Fingerprint bei einem fehlenden Buch: der Pfad entscheidet trotzdem.
        val b = bestand(
            listOf(
                zeile("fehlend", "Alt.epub", ino = 5, fingerprint = "100:aa"),
                zeile("hier", "Buch.epub", ino = 9),
            ),
            vorhanden = setOf("Buch.epub"),
        )
        assertEquals(Zuordnung.Bekannt("hier", Treffer.PFAD), zuordnen(kandidat("Buch.epub", ino = 5), b, keinFp))
    }

    @Test
    fun pfadNurInDerselbenWurzel() {
        val b = bestand(listOf(zeile("andere", "Buch.epub", wurzelId = 2, ino = 7)), vorhanden = setOf("Buch.epub"))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Buch.epub", ino = 8), b) { "100:xx" })
    }

    @Test
    fun verschobenUeberInode() {
        val b = bestand(listOf(zeile("a", "Alt/Buch.epub", ino = 42, fingerprint = "100:aa")))
        assertEquals(Zuordnung.Bekannt("a", Treffer.INODE), zuordnen(kandidat("Neu/Buch.epub", ino = 42), b, keinFp))
        // Auch über fehlt_seit markierte Bücher, deren Pfad nicht mehr existiert.
        val c = bestand(listOf(zeile("a", "Alt/Buch.epub", ino = 42, fehltSeit = 5)))
        assertEquals(Zuordnung.Bekannt("a", Treffer.INODE), zuordnen(kandidat("Neu/Buch.epub", ino = 42), c, keinFp))
    }

    @Test
    fun inodeNurMitGleichemGeraet() {
        val b = bestand(listOf(zeile("a", "Alt.epub", dev = 1, ino = 42)))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", dev = 2, ino = 42), b) { "100:xx" })
    }

    @Test
    fun inodeNurUnterFehlenden() {
        val b = bestand(listOf(zeile("a", "Da.epub", ino = 42, fingerprint = "100:aa")), vorhanden = setOf("Da.epub"))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", ino = 42), b) { "100:aa" })
    }

    @Test
    fun zurueckgekehrtesBuchWirdNichtGestohlen() {
        // fehlt_seit gesetzt, aber der Pfad existiert wieder: sein eigener Kandidat holt es über PFAD.
        val b = bestand(listOf(zeile("a", "Da.epub", ino = 42, fingerprint = "100:aa", fehltSeit = 5)), vorhanden = setOf("Da.epub"))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Kopie.epub", ino = 43), b) { "100:aa" })
        assertEquals(Zuordnung.Bekannt("a", Treffer.PFAD), zuordnen(kandidat("Da.epub", ino = 42), b, keinFp))
    }

    @Test
    fun wiederverwendeteInodeMitAndererGroesseNeu() {
        // Gelöschte Datei, neue fremde Datei bekommt dieselbe ino: Grösse passt nicht, also kein Treffer.
        val b = bestand(listOf(zeile("a", "Weg.epub", ino = 42, fingerprint = "5000:aa")))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Fremd.epub", ino = 42, groesse = 100), b) { "100:bb" })
    }

    @Test
    fun ordnerUndDateiWerdenNichtVerwechselt() {
        val b = bestand(listOf(zeile("ordner", "Hoerbuch", ino = 42, fingerprint = "100:aa", istDatei = false)))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Datei.epub", ino = 42), b) { "100:aa" })
    }

    @Test
    fun zweiFehlendeGleicheInodeFaelltAufFingerprint() {
        val b = bestand(
            listOf(
                zeile("a", "A.epub", ino = 42, fingerprint = "100:aa"),
                zeile("b", "B.epub", ino = 42, fingerprint = "100:bb"),
            ),
        )
        assertEquals(Zuordnung.Bekannt("b", Treffer.FINGERPRINT), zuordnen(kandidat("C.epub", ino = 42), b) { "100:bb" })
    }

    @Test
    fun kopiertUeberFingerprint() {
        val b = bestand(listOf(zeile("a", "Alt.epub", ino = 1, fingerprint = "100:aa")))
        assertEquals(Zuordnung.Bekannt("a", Treffer.FINGERPRINT), zuordnen(kandidat("Kopie.epub", ino = 2), b) { "100:aa" })
    }

    @Test
    fun zweiFehlendeGleicherFingerprintNeu() {
        val b = bestand(
            listOf(
                zeile("a", "A.epub", ino = 1, fingerprint = "100:aa"),
                zeile("b", "B.epub", ino = 2, fingerprint = "100:aa"),
            ),
        )
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("C.epub", ino = 3), b) { "100:aa" })
    }

    @Test
    fun leererFingerprintTrifftNie() {
        val b = bestand(listOf(zeile("a", "Leer", ino = 1, fingerprint = "0:", istDatei = false)))
        val k = Kandidat(wurzel, "Anders", false, ordner.resolve("Anders"), 2049, 2, emptyList())
        assertEquals(Zuordnung.Neu, zuordnen(k, b, keinFp))
    }

    @Test
    fun schonGesehenWirdNichtDoppeltVergeben() {
        val zeilen = listOf(zeile("a", "Alt.epub", ino = 42, fingerprint = "100:aa"))
        val gesehen = mutableSetOf<String>()
        val b = Bestand(zeilen, emptyList(), false, gesehen) { false }
        assertEquals(Zuordnung.Bekannt("a", Treffer.INODE), zuordnen(kandidat("Neu.epub", ino = 42), b, keinFp))
        gesehen += "a"
        // Zweiter Kandidat mit gleicher ino bzw. gleichem Fingerprint bekommt die ID nicht nochmals.
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Hardlink.epub", ino = 42), b) { "100:aa" })
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Kopie.epub", ino = 7), b) { "100:aa" })
        // Auch ein von Anfang an übergebenes `gesehen` zählt.
        val c = bestand(zeilen, gesehen = setOf("a"))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", ino = 42), c) { "100:aa" })
    }

    @Test
    fun ignoriertUeberPfadUndInode() {
        val zeilen = listOf(zeile("a", "Buch.epub", ino = 42), zeile("b", "Alt.epub", ino = 43, fingerprint = "100:aa"))
        val ignoriert = listOf(ignoriertEintrag("Buch.epub", null, null), ignoriertEintrag("Sonstwo", 2049, 43))
        val b = bestand(zeilen, vorhanden = setOf("Buch.epub"), ignoriert = ignoriert)
        // Pfad steht auf der Liste: Ignoriert, obwohl ein Pfadtreffer möglich wäre.
        assertEquals(Zuordnung.Ignoriert, zuordnen(kandidat("Buch.epub", ino = 42), b, keinFp))
        // (dev, ino) steht auf der Liste, Pfad egal.
        assertEquals(Zuordnung.Ignoriert, zuordnen(kandidat("Umbenannt.epub", ino = 43), b, keinFp))
        // Absoluter Pfad wird ebenfalls erkannt.
        val c = bestand(emptyList(), ignoriert = listOf(ignoriertEintrag(ordner.resolve("X.epub").toString(), null, null)))
        assertEquals(Zuordnung.Ignoriert, zuordnen(kandidat("X.epub", ino = 1), c, keinFp))
        // Anderes Gerät mit gleicher ino ist nicht ignoriert.
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Y.epub", dev = 9, ino = 43), b) { "100:zz" })
    }

    @Test
    fun fingerprintNurBeiBedarfBerechnet() {
        var aufrufe = 0
        val fp = { aufrufe++; "100:aa" }
        val zeilen = listOf(
            zeile("hier", "Da.epub", ino = 1, fingerprint = "100:aa"),
            zeile("weg", "Weg.epub", ino = 2, fingerprint = "100:aa"),
            zeile("gross", "Gross.epub", ino = 3, fingerprint = "999:aa"),
        )
        val b = bestand(zeilen, vorhanden = setOf("Da.epub"))
        zuordnen(kandidat("Da.epub", ino = 1), b, fp) // Pfad
        zuordnen(kandidat("Verschoben.epub", ino = 2), b, fp) // Inode
        zuordnen(kandidat("Anders.epub", ino = 9, groesse = 55), b, fp) // keine fehlende Grösse 55
        assertEquals(0, aufrufe)
        assertEquals(Zuordnung.Bekannt("weg", Treffer.FINGERPRINT), zuordnen(kandidat("Kopie.epub", ino = 9), b, fp))
        assertEquals(1, aufrufe)
        // Ohne fehlende Bücher wird nie gerechnet.
        zuordnen(kandidat("Neu.epub", ino = 10), bestand(listOf(zeilen[0]), vorhanden = setOf("Da.epub")), fp)
        assertEquals(1, aufrufe)
    }

    @Test
    fun kopieVorVerschobenemOriginalStiehltNicht() {
        // Original verschoben (gleiche ino), Kopie liegt in der Sortierung davor: das Original behält die ID.
        val b = bestand(listOf(zeile("a", "Alt/Buch.epub", ino = 42, fingerprint = "100:aa")))
        var aufrufe = 0
        val ergebnis = zuordnenAlle(listOf(kandidat("A-Kopie.epub", ino = 7), kandidat("Z/Buch.epub", ino = 42)), b) {
            aufrufe++; "100:aa"
        }
        assertEquals(listOf(Zuordnung.Neu, Zuordnung.Bekannt("a", Treffer.INODE)), ergebnis)
        // Die ID ist nach Durchgang 2 vergeben, die Kopie braucht keinen Fingerprint mehr.
        assertEquals(0, aufrufe)
    }

    @Test
    fun pfadVorInodeUeberAlleKandidaten() {
        // Kandidat 1 hat die ino von "b", Kandidat 2 liegt auf dem Pfad von "b": der Pfad gewinnt.
        val b = Bestand(listOf(zeile("b", "B.epub", ino = 42, fingerprint = "100:aa")), emptyList(), false, emptySet()) { false }
        val ergebnis = zuordnenAlle(listOf(kandidat("A.epub", ino = 42), kandidat("B.epub", ino = 99)), b) { "100:aa" }
        assertEquals(listOf(Zuordnung.Neu, Zuordnung.Bekannt("b", Treffer.PFAD)), ergebnis)
    }

    @Test
    fun zuordnenAlleVergibtJedeIdEinmal() {
        val b = bestand(listOf(zeile("a", "Alt.epub", ino = 1, fingerprint = "100:aa")))
        val ergebnis = zuordnenAlle(listOf(kandidat("K1.epub", ino = 5), kandidat("K2.epub", ino = 6)), b) { "100:aa" }
        assertEquals(listOf(Zuordnung.Bekannt("a", Treffer.FINGERPRINT), Zuordnung.Neu), ergebnis)
    }

    @Test
    fun nurLeereDateienSindNeu() {
        val leer = "0:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val b = bestand(listOf(zeile("a", "Alt.epub", ino = 42, fingerprint = leer, groesse = 0)))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", ino = 42, groesse = 0), b, keinFp))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", ino = 43, groesse = 0), b, keinFp))
    }

    @Test
    fun inodeOhneFingerprintPrueftBuchGroesse() {
        val passt = bestand(listOf(zeile("a", "Alt.epub", ino = 42, groesse = 100)))
        assertEquals(Zuordnung.Bekannt("a", Treffer.INODE), zuordnen(kandidat("Neu.epub", ino = 42), passt, keinFp))
        val anders = bestand(listOf(zeile("a", "Alt.epub", ino = 42, groesse = 5000)))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", ino = 42), anders, keinFp))
        val ohne = bestand(listOf(zeile("a", "Alt.epub", ino = 42, groesse = null)))
        assertEquals(Zuordnung.Neu, zuordnen(kandidat("Neu.epub", ino = 42), ohne, keinFp))
    }

    @Test
    fun pfadTrifftSchonVergebeneIdWirft() {
        val b = bestand(listOf(zeile("hier", "Da.epub", ino = 1)), vorhanden = setOf("Da.epub"), gesehen = setOf("hier"))
        assertFailsWith<IllegalStateException> { zuordnen(kandidat("Da.epub", ino = 1), b, keinFp) }
        val c = bestand(listOf(zeile("hier", "Da.epub", ino = 1)), vorhanden = setOf("Da.epub"))
        assertFailsWith<IllegalStateException> { zuordnenAlle(listOf(kandidat("Da.epub"), kandidat("Da.epub")), c) { "x" } }
    }

    private fun datei(name: String, bytes: ByteArray): GefundeneDatei {
        val p = ordner.resolve(name)
        Files.write(p, bytes)
        return GefundeneDatei(name, p, DateiArt.EBOOK, bytes.size.toLong(), 1, null, null)
    }

    private fun sha(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun fingerprintErsteUndLetzte64KiB() {
        val inhalt = Random(42).nextBytes(1024 * 1024)
        val vorher = fingerprint(listOf(datei("buch.epub", inhalt)))
        assertEquals(vorher, fingerprint(listOf(datei("buch.epub", inhalt))), "deterministisch")
        val erwartet = sha(inhalt.copyOfRange(0, 65536) + inhalt.copyOfRange(inhalt.size - 65536, inhalt.size))
        assertEquals("${inhalt.size}:$erwartet", vorher)

        val mitte = inhalt.copyOf().also { it[512 * 1024] = (it[512 * 1024] + 1).toByte() }
        assertEquals(vorher, fingerprint(listOf(datei("buch.epub", mitte))))

        val ende = inhalt.copyOf().also { it[inhalt.size - 100] = (it[inhalt.size - 100] + 1).toByte() }
        assertNotEquals(vorher, fingerprint(listOf(datei("buch.epub", ende))))
    }

    @Test
    fun fingerprintKleineDateiGanzUndGroessteDatei() {
        val klein = Random(1).nextBytes(100 * 1024)
        val winzig = Random(2).nextBytes(10)
        val dateien = listOf(datei("b.mp3", winzig), datei("a.mp3", klein))
        assertEquals("${klein.size + winzig.size}:${sha(klein)}", fingerprint(dateien))
        // Reihenfolge der Liste spielt keine Rolle.
        assertEquals(fingerprint(dateien), fingerprint(dateien.reversed()))
        // Umbenennen ändert nichts (nur Grössen und Inhalt zählen).
        assertEquals(fingerprint(listOf(datei("a.mp3", klein))), fingerprint(listOf(datei("z.mp3", klein))))
        assertEquals("0:", fingerprint(emptyList()))
    }

    @Test
    fun fingerprintGleichstandDeterministisch() {
        val x = Random(3).nextBytes(2000)
        val y = Random(4).nextBytes(2000)
        val fp = fingerprint(listOf(datei("x.mp3", x), datei("y.mp3", y)))
        assertEquals(fp, fingerprint(listOf(datei("y.mp3", y), datei("x.mp3", x))))
        assertTrue(fp.startsWith("4000:"))
    }
}
