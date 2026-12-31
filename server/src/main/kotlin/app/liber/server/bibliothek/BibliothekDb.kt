package app.liber.server.bibliothek

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.NichtGefunden
import app.liber.shared.BuchFormat
import app.liber.shared.LiberJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/** Art einer Bibliothekswurzel; in der DB klein geschrieben (`buecher`, `hoerbuecher`). */
enum class WurzelArt { BUECHER, HOERBUECHER }

data class Wurzel(val id: Long, val pfad: Path, val art: WurzelArt)

/**
 * Eine Zeile der Tabelle `buch` mit allem, was [Buch] nicht trägt. `buch.gruppe` ist [wurzelId] als Text,
 * `buch.fehlt == (fehltSeit != null)`. [vonHand] sind die Spaltennamen, die kein Scan überschreibt.
 */
data class BuchZeile(
    val buch: Buch,
    val wurzelId: Long,
    val istDatei: Boolean,
    val dev: Long?,
    val ino: Long?,
    val fingerprint: String?,
    val beschreibungHtml: String?,
    val asin: String?,
    val sprache: String?,
    val verlag: String?,
    val jahr: String?,
    val tags: List<String>,
    val cover: String?,
    val coverHash: String?,
    val gescannt: Long,
    val fehltSeit: Long?,
    val vonHand: Set<String>,
    /** Die ID stammt nicht (sicher) aus ABS; ein Vollscan darf sie auf die ABS-ID umschlüsseln (Fix-Welle C, I1). */
    val absIdOffen: Boolean = false,
    /** Ungültig nur wegen Zeitüberschreitung/Auslastung: ein späterer Lauf (ab [erneutAb]) liest das Buch neu. */
    val erneutLesen: Boolean = false,
    /** Eigene ID, gegen ABS geprüft (mehrdeutig, ABS-ID vergeben oder lokaler Fortschritt): bleibt eigen. */
    val absIdGeprueft: Boolean = false,
    /** Lesungen mit vorübergehendem Fehler seit der letzten Dateiänderung (höchstens 3). */
    val erneutVersuche: Int = 0,
    /** Frühester Zeitpunkt des nächsten Neulesens (ms), nur mit [erneutLesen]. */
    val erneutAb: Long? = null,
)

/** Eine Datei eines Buchs; [art] ist `ebook`, `ebook_neben`, `audio`, `bild`, `beigabe` oder `sonst`. */
data class DateiZeile(val relPfad: String, val dev: Long?, val ino: Long?, val groesse: Long, val mtime: Long, val art: String)

/** Eine Audiospur; [idx] bleibt stabil (App-Downloads), [datei] ist der relpfad im Buch. */
data class SpurZeile(val idx: Int, val datei: String, val start: Double, val dauer: Double, val mime: String)

data class KapitelZeile(val idx: Int, val start: Double, val ende: Double, val titel: String)

/**
 * Ein Eintrag der Ignorierliste (Schema 12, Entscheid 14): Wurzel und relpfad, dazu dev/ino, Grösse und Fingerprint
 * des entfernten Buchs, damit ein anderes Buch am selben Pfad nicht mitgemeint ist. [titel] nur zur Anzeige.
 */
data class Ignoriert(
    val id: Long,
    val wurzelId: Long,
    val relPfad: String,
    val dev: Long?,
    val ino: Long?,
    val groesse: Long?,
    val fingerprint: String?,
    val titel: String?,
    val grund: String,
    val seit: Long,
)

/**
 * Ein Buch zum Schreiben mit [BibliothekDb.speichernStapel]; Felder wie bei [BibliothekDb.speichern].
 * Ist [neuBerechnen] gesetzt, wird die Zeile in der Schreib-Transaktion aus der dann gespeicherten
 * Zeile (null, wenn es keine gibt) neu gebildet, damit inzwischen von Hand gesetzte Felder nicht
 * überschrieben werden; null als Ergebnis heisst «nicht schreiben». Der Suchtext folgt dann der
 * neuen Zeile, [zeile] und [fts] gelten nur ohne [neuBerechnen].
 */
data class Speicherung(
    val zeile: BuchZeile,
    val dateien: List<DateiZeile>,
    val spuren: List<SpurZeile>?,
    val kapitel: List<KapitelZeile>?,
    val fts: FtsText,
    val neuBerechnen: ((BuchZeile?) -> BuchZeile?)? = null,
)

/**
 * Nur der Ort eines unveränderten Buchs (Wurzel, relpfad, Art, dev/ino, Fingerprint, Grösse) samt den
 * Datei-Zeilen; `fehlt_seit` wird gelöscht. Inhalt, Personen, Reihen, Spuren und Suchtext bleiben.
 */
data class Ortsangabe(
    val id: String,
    val wurzelId: Long,
    val relPfad: String,
    val istDatei: Boolean,
    val dev: Long?,
    val ino: Long?,
    val fingerprint: String?,
    val groesse: Long,
    val gescannt: Long,
    val dateien: List<DateiZeile>,
)

/** Schon normalisierter Suchtext je FTS-Spalte (siehe `buch_fts`). */
data class FtsText(val titel: String, val personen: String, val reihe: String, val beschreibung: String)

private const val ROLLE_AUTOR = "autor"

/** Schlüssel in `zustand`: erster vollständiger Vollscan (I3). */
private const val ERSTSCAN = "erstscan_fertig"
private const val ROLLE_SPRECHER = "sprecher"

/**
 * Die eigene Bibliothek in `liber.db` (Schema 7, lokaler Fortschritt ab 8). Nutzt Verbindung und Sperre der [AnfrageDb];
 * blockierend, Aufrufer aus Coroutinen gehen über `Dispatchers.IO`.
 */
class BibliothekDb(private val db: AnfrageDb) {

    private val textListe = ListSerializer(String.serializer())
    private val verbindung get() = db.verbindung

    /** Die Wurzel zu [pfad] (absolut, normalisiert); legt sie an, falls neu. Eine geänderte [art] wird übernommen. */
    fun wurzel(pfad: Path, art: WurzelArt): Wurzel = synchronized(db) {
        val normal = pfad.toAbsolutePath().normalize()
        val artText = art.name.lowercase()
        verbindung.prepareStatement(
            "INSERT INTO wurzel (pfad, art) VALUES (?, ?) ON CONFLICT (pfad) DO UPDATE SET art = excluded.art",
        ).use { ps ->
            ps.setString(1, normal.toString())
            ps.setString(2, artText)
            ps.executeUpdate()
        }
        val id = verbindung.prepareStatement("SELECT id FROM wurzel WHERE pfad = ?").use { ps ->
            ps.setString(1, normal.toString())
            ps.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
        }
        Wurzel(id, normal, art)
    }

    /** Alle Buchzeilen, wahlweise nur einer Wurzel; auch fehlende. */
    fun zeilen(wurzelId: Long? = null): List<BuchZeile> = synchronized(db) {
        if (wurzelId == null) {
            buchZeilen("SELECT * FROM buch ORDER BY wurzel, relpfad")
        } else {
            buchZeilen("SELECT * FROM buch WHERE wurzel = ? ORDER BY relpfad", wurzelId)
        }
    }

    fun zeile(id: String): BuchZeile? = synchronized(db) {
        buchZeilen("SELECT * FROM buch WHERE id = ?", id).firstOrNull()
    }

    /** Alle Bücher, neueste zuerst (wie ABS), auch fehlende. */
    fun alle(): List<Buch> = synchronized(db) {
        buchZeilen("SELECT * FROM buch ORDER BY hinzugefuegt DESC, id").map { it.buch }
    }

    fun dateien(id: String): List<DateiZeile> = synchronized(db) {
        liste("SELECT * FROM datei WHERE buch = ? ORDER BY relpfad", id) { rs ->
            DateiZeile(rs.getString("relpfad"), rs.langOderNull("dev"), rs.langOderNull("ino"), rs.getLong("groesse"), rs.getLong("mtime"), rs.getString("art"))
        }
    }

    fun spuren(id: String): List<SpurZeile> = synchronized(db) {
        liste("SELECT * FROM spur WHERE buch = ? ORDER BY idx", id) { rs ->
            SpurZeile(rs.getInt("idx"), rs.getString("datei"), rs.getDouble("start"), rs.getDouble("dauer"), rs.getString("mime"))
        }
    }

    fun kapitel(id: String): List<KapitelZeile> = synchronized(db) {
        liste("SELECT * FROM kapitel WHERE buch = ? ORDER BY idx", id) { rs ->
            KapitelZeile(rs.getInt("idx"), rs.getDouble("start"), rs.getDouble("ende"), rs.getString("titel"))
        }
    }

    /**
     * Schreibt [z] samt Personen und Reihen (aus `z.buch`), [dateien] und Suchtext in einer Transaktion.
     * [spuren] bzw. [kapitel] null heisst: gespeicherte Zeilen bleiben unverändert.
     */
    fun speichern(z: BuchZeile, dateien: List<DateiZeile>, spuren: List<SpurZeile>?, kapitel: List<KapitelZeile>?, fts: FtsText) {
        synchronized(db) {
            transaktion { allesSchreiben(z, dateien, spuren, kapitel, fts) }
        }
    }

    /**
     * Wie [speichern], aber alle [liste] in einer Transaktion (E9: der Scanner schreibt stapelweise,
     * damit nicht jedes Buch einen eigenen Commit mit `synchronous = FULL` kostet).
     */
    fun speichernStapel(liste: List<Speicherung>) {
        if (liste.isEmpty()) return
        synchronized(db) {
            transaktion {
                for (s in liste) {
                    val f = s.neuBerechnen
                    if (f == null) {
                        allesSchreiben(s.zeile, s.dateien, s.spuren, s.kapitel, s.fts)
                    } else {
                        val z = f(buchZeilen("SELECT * FROM buch WHERE id = ?", s.zeile.buch.id).firstOrNull()) ?: continue
                        allesSchreiben(z, s.dateien, s.spuren, s.kapitel, ftsText(z.buch))
                    }
                }
            }
        }
    }

    /**
     * Änderung von Hand (Entscheid 13 und 20): liest die Zeile [id], bildet mit [aendern] die neue und schreibt sie samt
     * Personen, Reihen und Suchtext, alles unter der Sperre des Scanners in einer Transaktion. Dateien, Spuren und
     * Kapitel bleiben. Eine unbekannte ID wirft [NichtGefunden]; ist [stand] gesetzt und ungleich `geaendert`, wird
     * nichts geschrieben und das Ergebnis ist null. Ändert [aendern] nichts, bleibt auch `geaendert` stehen; sonst wird
     * es `max(jetzt, alt + 1)`. Gibt die gespeicherte Zeile.
     */
    fun vonHandAendern(id: String, stand: Long?, jetzt: Long, aendern: (BuchZeile) -> BuchZeile): BuchZeile? = synchronized(db) {
        var ergebnis: BuchZeile? = null
        transaktion {
            val alt = buchZeilen("SELECT * FROM buch WHERE id = ?", id).firstOrNull() ?: throw NichtGefunden()
            if (stand != null && alt.buch.geaendert != stand) return@transaktion
            val neu = aendern(alt)
            require(neu.buch.id == id) { "Änderung für ein anderes Buch" }
            if (neu == alt) {
                ergebnis = alt
                return@transaktion
            }
            val z = neu.copy(buch = neu.buch.copy(geaendert = maxOf(jetzt, alt.buch.geaendert + 1)))
            inhaltSchreiben(z, ftsText(z.buch))
            ergebnis = z
        }
        ergebnis
    }

    /**
     * Ersetzt Spuren und Kapitel von [id] in einer Transaktion (Übernahme der ABS-Spurfolge, Entscheid 10). Sind beide
     * schon so gespeichert, wird nichts geschrieben (F14). `geaendert` bleibt. true, wenn geschrieben wurde.
     */
    fun spurenSetzen(id: String, spuren: List<SpurZeile>, kapitel: List<KapitelZeile>): Boolean = synchronized(db) {
        var geschrieben = false
        transaktion {
            if (spuren(id) == spuren && kapitel(id) == kapitel) return@transaktion
            spurenUndKapitelSchreiben(id, spuren, kapitel)
            geschrieben = true
        }
        geschrieben
    }

    /** Führt den Ort unveränderter Bücher nach ([Ortsangabe]), alle in einer Transaktion; fehlende IDs werden übergangen. */
    fun ortNachfuehrenStapel(liste: List<Ortsangabe>) {
        if (liste.isEmpty()) return
        synchronized(db) {
            transaktion {
                verbindung.prepareStatement(
                    "UPDATE buch SET wurzel = ?, relpfad = ?, ist_datei = ?, dev = ?, ino = ?, fingerprint = ?, groesse = ?, " +
                        "gescannt = ?, fehlt_seit = NULL WHERE id = ?",
                ).use { ps ->
                    for (o in liste) {
                        ps.setLong(1, o.wurzelId); ps.setString(2, o.relPfad); ps.setInt(3, if (o.istDatei) 1 else 0)
                        ps.langOderNull(4, o.dev); ps.langOderNull(5, o.ino); ps.setString(6, o.fingerprint)
                        ps.setLong(7, o.groesse); ps.setLong(8, o.gescannt); ps.setString(9, o.id)
                        if (ps.executeUpdate() == 0) continue
                        dateienSchreiben(o.id, o.dateien)
                    }
                }
            }
        }
    }

    private fun allesSchreiben(z: BuchZeile, dateien: List<DateiZeile>, spuren: List<SpurZeile>?, kapitel: List<KapitelZeile>?, fts: FtsText) {
        inhaltSchreiben(z, fts)
        val id = z.buch.id
        dateienSchreiben(id, dateien)
        spurenUndKapitelSchreiben(id, spuren, kapitel)
    }

    /** Ersetzt [spuren] bzw. [kapitel] von [id]; null lässt die gespeicherten Zeilen stehen. */
    private fun spurenUndKapitelSchreiben(id: String, spuren: List<SpurZeile>?, kapitel: List<KapitelZeile>?) {
        if (spuren != null) {
            loeschen("spur", id)
            verbindung.prepareStatement("INSERT INTO spur (buch, idx, datei, start, dauer, mime) VALUES (?, ?, ?, ?, ?, ?)").use { ps ->
                for (s in spuren) {
                    ps.setString(1, id); ps.setInt(2, s.idx); ps.setString(3, s.datei)
                    ps.setDouble(4, s.start); ps.setDouble(5, s.dauer); ps.setString(6, s.mime)
                    ps.executeUpdate()
                }
            }
        }
        if (kapitel != null) {
            loeschen("kapitel", id)
            verbindung.prepareStatement("INSERT INTO kapitel (buch, idx, start, ende, titel) VALUES (?, ?, ?, ?, ?)").use { ps ->
                for (k in kapitel) {
                    ps.setString(1, id); ps.setInt(2, k.idx); ps.setDouble(3, k.start); ps.setDouble(4, k.ende); ps.setString(5, k.titel)
                    ps.executeUpdate()
                }
            }
        }
    }

    /** Schreibt die Zeile [z] samt Personen, Reihen und Suchtext ([fts]); Dateien, Spuren und Kapitel bleiben. */
    private fun inhaltSchreiben(z: BuchZeile, fts: FtsText) {
        buchSchreiben(z)
        val id = z.buch.id
        loeschen("buch_person", id)
        verbindung.prepareStatement("INSERT INTO buch_person (buch, name, rolle, pos) VALUES (?, ?, ?, ?)").use { ps ->
            for ((rolle, namen) in listOf(ROLLE_AUTOR to z.buch.autoren, ROLLE_SPRECHER to z.buch.sprecher)) {
                namen.forEachIndexed { pos, name ->
                    ps.setString(1, id); ps.setString(2, name); ps.setString(3, rolle); ps.setInt(4, pos)
                    ps.executeUpdate()
                }
            }
        }
        loeschen("buch_reihe", id)
        verbindung.prepareStatement("INSERT INTO buch_reihe (buch, name, folge, pos) VALUES (?, ?, ?, ?)").use { ps ->
            z.buch.reihen.forEachIndexed { pos, r ->
                ps.setString(1, id); ps.setString(2, r.name); ps.setString(3, r.folge); ps.setInt(4, pos)
                ps.executeUpdate()
            }
        }
        // FTS-Zeilen über die rowid (= buch.nr) ersetzen; ein DELETE über die Spalte `buch` wäre ein Tabellenscan.
        val nr = verbindung.prepareStatement("SELECT nr FROM buch WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
        }
        for (tabelle in listOf("buch_fts", "buch_tri")) {
            verbindung.prepareStatement("DELETE FROM $tabelle WHERE rowid = ?").use { ps ->
                ps.setLong(1, nr)
                ps.executeUpdate()
            }
        }
        verbindung.prepareStatement(
            "INSERT INTO buch_fts (rowid, buch, titel, personen, reihe, beschreibung) VALUES (?, ?, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setLong(1, nr); ps.setString(2, id); ps.setString(3, fts.titel); ps.setString(4, fts.personen)
            ps.setString(5, fts.reihe); ps.setString(6, fts.beschreibung)
            ps.executeUpdate()
        }
        // Teilwort-Suche (E13): gleicher Suchtext ohne Beschreibung.
        verbindung.prepareStatement("INSERT INTO buch_tri (rowid, titel, personen, reihe) VALUES (?, ?, ?, ?)").use { ps ->
            ps.setLong(1, nr); ps.setString(2, fts.titel); ps.setString(3, fts.personen); ps.setString(4, fts.reihe)
            ps.executeUpdate()
        }
    }

    private fun dateienSchreiben(id: String, dateien: List<DateiZeile>) {
        loeschen("datei", id)
        verbindung.prepareStatement(
            "INSERT INTO datei (buch, relpfad, dev, ino, groesse, mtime, art) VALUES (?, ?, ?, ?, ?, ?, ?)",
        ).use { ps ->
            for (d in dateien) {
                ps.setString(1, id); ps.setString(2, d.relPfad); ps.langOderNull(3, d.dev); ps.langOderNull(4, d.ino)
                ps.setLong(5, d.groesse); ps.setLong(6, d.mtime); ps.setString(7, d.art)
                ps.executeUpdate()
            }
        }
    }

    /** Markiert [ids] als fehlend seit [seit]; ein schon gesetztes `fehlt_seit` bleibt stehen. */
    fun fehltSetzen(ids: Collection<String>, seit: Long) {
        if (ids.isEmpty()) return
        synchronized(db) {
            transaktion {
                verbindung.prepareStatement("UPDATE buch SET fehlt_seit = ? WHERE id = ? AND fehlt_seit IS NULL").use { ps ->
                    for (id in ids) {
                        ps.setLong(1, seit); ps.setString(2, id)
                        ps.executeUpdate()
                    }
                }
            }
        }
    }

    /** Alle Wurzeln, nach ID. */
    fun wurzeln(): List<Wurzel> = synchronized(db) {
        liste("SELECT id, pfad, art FROM wurzel ORDER BY id") { rs ->
            Wurzel(rs.getLong(1), Path.of(rs.getString(2)), WurzelArt.valueOf(rs.getString(3).uppercase()))
        }
    }

    /** Die Ignorierliste, älteste zuerst. */
    fun ignoriert(): List<Ignoriert> = synchronized(db) {
        liste("SELECT * FROM ignoriert ORDER BY id") { it.ignoriert() }
    }

    /**
     * Setzt das Buch [z] auf die Ignorierliste (Wurzel, relpfad, dev/ino, Grösse, Fingerprint, Titel); ein schon
     * vorhandener Eintrag am selben Ort wird ersetzt und behält seine ID. Gibt die ID des Eintrags.
     */
    fun ignorieren(z: BuchZeile, grund: String, seit: Long): Long = synchronized(db) {
        verbindung.prepareStatement(
            "INSERT INTO ignoriert (wurzel, relpfad, dev, ino, groesse, fingerprint, titel, grund, seit) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT (wurzel, relpfad) DO UPDATE SET dev = excluded.dev, ino = excluded.ino, groesse = excluded.groesse, " +
                "fingerprint = excluded.fingerprint, titel = excluded.titel, grund = excluded.grund, seit = excluded.seit",
        ).use { ps ->
            ps.setLong(1, z.wurzelId); ps.setString(2, z.buch.relPfad); ps.langOderNull(3, z.dev); ps.langOderNull(4, z.ino)
            ps.langOderNull(5, z.buch.groesse); ps.setString(6, z.fingerprint); ps.setString(7, z.buch.titel)
            ps.setString(8, grund); ps.setLong(9, seit)
            ps.executeUpdate()
        }
        liste("SELECT id FROM ignoriert WHERE wurzel = ? AND relpfad = ?", z.wurzelId, z.buch.relPfad) { it.getLong(1) }.single()
    }

    /**
     * [ignorieren] und [buchLoeschen] in einer Transaktion (Eintrag entfernen): Scheitert das Löschen, bleibt auch
     * kein Eintrag auf der Ignorierliste. Gibt die ID des Eintrags.
     */
    fun ignorierenUndLoeschen(z: BuchZeile, grund: String, seit: Long): Long = synchronized(db) {
        var eintrag = 0L
        transaktion {
            eintrag = ignorieren(z, grund, seit)
            buchLoeschen(z.buch.id)
        }
        eintrag
    }

    /** Löscht den Eintrag [id] der Ignorierliste; gibt ihn zurück, null wenn es ihn nicht gab. */
    fun ignoriertEntfernen(id: Long): Ignoriert? = synchronized(db) {
        val e = liste("SELECT * FROM ignoriert WHERE id = ?", id) { it.ignoriert() }.firstOrNull() ?: return@synchronized null
        verbindung.prepareStatement("DELETE FROM ignoriert WHERE id = ?").use { ps ->
            ps.setLong(1, id)
            ps.executeUpdate()
        }
        e
    }

    /**
     * Löscht die Zeile [id] aus `buch`; Dateien, Spuren, Kapitel, Personen, Reihen und Fortschritt folgen per Kaskade,
     * der Suchtext über den Trigger `buch_suche_loeschen`. Die Dateien auf der Platte bleiben.
     */
    fun buchLoeschen(id: String) = synchronized(db) {
        verbindung.prepareStatement("DELETE FROM buch WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
        Unit
    }

    private fun ResultSet.ignoriert(): Ignoriert = Ignoriert(
        id = getLong("id"),
        wurzelId = getLong("wurzel"),
        relPfad = getString("relpfad"),
        dev = langOderNull("dev"),
        ino = langOderNull("ino"),
        groesse = langOderNull("groesse"),
        fingerprint = getString("fingerprint"),
        titel = getString("titel"),
        grund = getString("grund"),
        seit = getLong("seit"),
    )

    /**
     * Buch-IDs zum FTS5-Ausdruck [ausdruck] (schon escaped, siehe `Suche.kt`), beste zuerst. Die ID kommt
     * über `buch.nr` aus `buch`, nicht aus der FTS-Spalte `buch`: so stimmt sie auch nach einer Umschreibung.
     * Gewichte Titel 10, Personen 5, Reihe 3, Beschreibung 1; die erste 0 gehört zur Spalte `buch`
     * (UNINDEXED, zählt in `bm25` trotzdem als Spalte).
     */
    fun suchen(ausdruck: String, max: Int = 200): List<String> = synchronized(db) {
        liste(
            "SELECT b.id FROM buch_fts JOIN buch b ON b.nr = buch_fts.rowid WHERE buch_fts MATCH ? " +
                "ORDER BY bm25(buch_fts, 0.0, 10.0, 5.0, 3.0, 1.0) LIMIT ?",
            ausdruck, max.toLong(),
        ) { rs -> rs.getString(1) }
    }

    /**
     * Buch-IDs zu [s] (E13): zuerst die Wortanfang-Treffer aus `buch_fts` wie [suchen] mit Zeichenkette, dann
     * die übrigen Teilwort-Treffer aus `buch_tri` (alle langen Wörter irgendwo im Text, die kurzen als
     * Wortanfang), je beste zuerst, ohne Doppel, höchstens [max].
     */
    fun suchen(s: Suchausdruck, max: Int = 200): List<String> = synchronized(db) {
        val treffer = LinkedHashSet(suchen(s.wortanfang, max))
        if (s.teilwort == null || treffer.size >= max) return@synchronized treffer.toList()
        val kurz = if (s.kurz == null) "" else " AND buch_tri.rowid IN (SELECT rowid FROM buch_fts WHERE buch_fts MATCH ?)"
        val werte = listOfNotNull(s.teilwort, s.kurz) + (max + treffer.size).toLong()
        val teil = liste(
            "SELECT b.id FROM buch_tri JOIN buch b ON b.nr = buch_tri.rowid WHERE buch_tri MATCH ?$kurz " +
                "ORDER BY bm25(buch_tri, 10.0, 5.0, 3.0) LIMIT ?",
            *werte.toTypedArray(),
        ) { rs -> rs.getString(1) }
        for (id in teil) {
            if (treffer.size >= max) break
            treffer.add(id)
        }
        treffer.toList()
    }

    private fun buchSchreiben(z: BuchZeile) {
        val b = z.buch
        val spalten = listOf(
            "wurzel", "relpfad", "ist_datei", "dev", "ino", "fingerprint", "groesse", "format", "titel", "untertitel",
            "beschreibung_html", "beschreibung", "isbn", "asin", "sprache", "verlag", "jahr", "genres", "tags", "dauer",
            "cover", "cover_hash", "hinzugefuegt", "geaendert", "gescannt", "fehlt_seit", "ungueltig", "von_hand",
            "abs_id_offen", "erneut_lesen", "erneut_versuche", "erneut_ab",
        )
        // Upsert statt REPLACE: REPLACE löscht die alte Zeile, und die Kaskade nähme Spuren und Kapitel mit.
        val sql = "INSERT INTO buch (id, ${spalten.joinToString()}) VALUES (?${", ?".repeat(spalten.size)}) " +
            "ON CONFLICT (id) DO UPDATE SET ${spalten.joinToString { "$it = excluded.$it" }}"
        verbindung.prepareStatement(sql).use { ps ->
            var i = 0
            ps.setString(++i, b.id)
            ps.setLong(++i, z.wurzelId)
            ps.setString(++i, b.relPfad)
            ps.setInt(++i, if (z.istDatei) 1 else 0)
            ps.langOderNull(++i, z.dev)
            ps.langOderNull(++i, z.ino)
            ps.setString(++i, z.fingerprint)
            ps.langOderNull(++i, b.groesse)
            ps.setString(++i, b.format.name)
            ps.setString(++i, b.titel)
            ps.setString(++i, b.untertitel)
            ps.setString(++i, z.beschreibungHtml)
            ps.setString(++i, b.beschreibung)
            ps.setString(++i, b.isbn)
            ps.setString(++i, z.asin)
            ps.setString(++i, z.sprache)
            ps.setString(++i, z.verlag)
            ps.setString(++i, z.jahr)
            ps.setString(++i, LiberJson.encodeToString(textListe, b.genres))
            ps.setString(++i, LiberJson.encodeToString(textListe, z.tags))
            if (b.dauer == null) ps.setNull(++i, Types.REAL) else ps.setDouble(++i, b.dauer)
            ps.setString(++i, z.cover)
            ps.setString(++i, z.coverHash)
            ps.setLong(++i, b.hinzugefuegt)
            ps.setLong(++i, b.geaendert)
            ps.setLong(++i, z.gescannt)
            ps.langOderNull(++i, z.fehltSeit)
            ps.setInt(++i, if (b.ungueltig) 1 else 0)
            ps.setString(++i, LiberJson.encodeToString(textListe, z.vonHand.toList()))
            ps.setInt(++i, if (!z.absIdOffen) 0 else if (z.absIdGeprueft) 2 else 1)
            ps.setInt(++i, if (z.erneutLesen) 1 else 0)
            ps.setInt(++i, z.erneutVersuche)
            ps.langOderNull(++i, z.erneutAb)
            ps.executeUpdate()
        }
    }

    /** Liest Buchzeilen samt Personen und Reihen (je eine Abfrage für alle, in `pos`-Reihenfolge). */
    private fun buchZeilen(sql: String, vararg werte: Any): List<BuchZeile> {
        val roh = liste(sql, *werte) { rs -> rs.ohnePersonen() }
        if (roh.isEmpty()) return emptyList()
        val ids = roh.map { it.buch.id }
        val personen = HashMap<String, MutableList<Pair<String, String>>>()
        val reihen = HashMap<String, MutableList<Reihe>>()
        // Bei einem Buch gezielt, sonst alles lesen und zuordnen (vermeidet lange IN-Listen).
        val filter = if (ids.size == 1) " WHERE buch = ?" else ""
        val param: Array<Any> = if (ids.size == 1) arrayOf(ids[0]) else emptyArray()
        liste("SELECT buch, name, rolle FROM buch_person$filter ORDER BY buch, rolle, pos", *param) { rs ->
            personen.getOrPut(rs.getString(1)) { mutableListOf() }.add(rs.getString(3) to rs.getString(2))
        }
        liste("SELECT buch, name, folge FROM buch_reihe$filter ORDER BY buch, pos", *param) { rs ->
            reihen.getOrPut(rs.getString(1)) { mutableListOf() }.add(Reihe(rs.getString(2), rs.getString(3)))
        }
        return roh.map { z ->
            val p = personen[z.buch.id].orEmpty()
            z.copy(
                buch = z.buch.copy(
                    autoren = p.filter { it.first == ROLLE_AUTOR }.map { it.second },
                    sprecher = p.filter { it.first == ROLLE_SPRECHER }.map { it.second },
                    reihen = reihen[z.buch.id].orEmpty(),
                ),
            )
        }
    }

    /** Spalten von `buch`; Personen und Reihen ergänzt [buchZeilen]. */
    private fun ResultSet.ohnePersonen(): BuchZeile {
        val wurzelId = getLong("wurzel")
        val fehltSeit = langOderNull("fehlt_seit")
        return BuchZeile(
            buch = Buch(
                id = getString("id"),
                titel = getString("titel"),
                untertitel = getString("untertitel"),
                autoren = emptyList(),
                sprecher = emptyList(),
                reihen = emptyList(),
                format = BuchFormat.entries.firstOrNull { it.name == getString("format") } ?: BuchFormat.ANDERES,
                hinzugefuegt = getLong("hinzugefuegt"),
                geaendert = getLong("geaendert"),
                dauer = getDouble("dauer").takeUnless { wasNull() },
                groesse = langOderNull("groesse"),
                beschreibung = getString("beschreibung"),
                isbn = getString("isbn"),
                genres = LiberJson.decodeFromString(textListe, getString("genres")),
                gruppe = wurzelId.toString(),
                relPfad = getString("relpfad"),
                fehlt = fehltSeit != null,
                ungueltig = getInt("ungueltig") != 0,
            ),
            wurzelId = wurzelId,
            istDatei = getInt("ist_datei") != 0,
            dev = langOderNull("dev"),
            ino = langOderNull("ino"),
            fingerprint = getString("fingerprint"),
            beschreibungHtml = getString("beschreibung_html"),
            asin = getString("asin"),
            sprache = getString("sprache"),
            verlag = getString("verlag"),
            jahr = getString("jahr"),
            tags = LiberJson.decodeFromString(textListe, getString("tags")),
            cover = getString("cover"),
            coverHash = getString("cover_hash"),
            gescannt = getLong("gescannt"),
            fehltSeit = fehltSeit,
            vonHand = LiberJson.decodeFromString(textListe, getString("von_hand")).toSet(),
            absIdOffen = getInt("abs_id_offen") != 0,
            erneutLesen = getInt("erneut_lesen") != 0,
            absIdGeprueft = getInt("abs_id_offen") == 2,
            erneutVersuche = getInt("erneut_versuche"),
            erneutAb = langOderNull("erneut_ab"),
        )
    }

    /** Ob schon einmal ein vollständiger Vollscan durchlief (Hybrid-Weiche, I3; Tabelle `zustand`). */
    fun erstscanFertig(): Boolean = synchronized(db) {
        liste("SELECT 1 FROM zustand WHERE schluessel = ?", ERSTSCAN) { 1 }.isNotEmpty()
    }

    /** Merkt, dass ein vollständiger Vollscan durchlief (bleibt gesetzt). */
    fun erstscanFertigSetzen(jetzt: Long) = synchronized(db) {
        verbindung.prepareStatement("INSERT OR IGNORE INTO zustand (schluessel, wert) VALUES (?, ?)").use { ps ->
            ps.setString(1, ERSTSCAN); ps.setString(2, jetzt.toString())
            ps.executeUpdate()
        }
        Unit
    }

    /**
     * Wie lange der Kandidat [relPfad] in Wurzel [wurzelId] schon auf ein ABS-Item wartet (ms), gezählt nur über
     * Prüfungen mit erreichbarem ABS (I1): Beim ersten Mal 0, danach kommt die Zeit seit der letzten erfolgreichen
     * Prüfung dazu; war die Uhr pausiert ([wartenPausieren]), läuft sie erst ab [jetzt] wieder.
     */
    fun gewartet(wurzelId: Long, relPfad: String, jetzt: Long): Long = synchronized(db) {
        var ergebnis = 0L
        transaktion {
            verbindung.prepareStatement(
                "INSERT OR IGNORE INTO wartet_auf_abs (wurzel, relpfad, erstmals, gewartet, zuletzt) VALUES (?, ?, ?, 0, NULL)",
            ).use { ps ->
                ps.setLong(1, wurzelId); ps.setString(2, relPfad); ps.setLong(3, jetzt)
                ps.executeUpdate()
            }
            verbindung.prepareStatement(
                "UPDATE wartet_auf_abs SET gewartet = gewartet + CASE WHEN zuletzt IS NULL THEN 0 ELSE MAX(0, ? - zuletzt) END, " +
                    "zuletzt = ? WHERE wurzel = ? AND relpfad = ?",
            ).use { ps ->
                ps.setLong(1, jetzt); ps.setLong(2, jetzt); ps.setLong(3, wurzelId); ps.setString(4, relPfad)
                ps.executeUpdate()
            }
            ergebnis = liste("SELECT gewartet FROM wartet_auf_abs WHERE wurzel = ? AND relpfad = ?", wurzelId, relPfad) { it.getLong(1) }.single()
        }
        ergebnis
    }

    /** ABS ist nicht erreichbar: Der Kandidat wird gemerkt, seine Wartezeit steht still (I1). */
    fun wartenPausieren(wurzelId: Long, relPfad: String, jetzt: Long) = synchronized(db) {
        transaktion {
            verbindung.prepareStatement(
                "INSERT OR IGNORE INTO wartet_auf_abs (wurzel, relpfad, erstmals, gewartet, zuletzt) VALUES (?, ?, ?, 0, NULL)",
            ).use { ps ->
                ps.setLong(1, wurzelId); ps.setString(2, relPfad); ps.setLong(3, jetzt)
                ps.executeUpdate()
            }
            verbindung.prepareStatement("UPDATE wartet_auf_abs SET zuletzt = NULL WHERE wurzel = ? AND relpfad = ?").use { ps ->
                ps.setLong(1, wurzelId); ps.setString(2, relPfad)
                ps.executeUpdate()
            }
        }
    }

    /** Alle wartenden Kandidaten als (Wurzel, relpfad). */
    fun wartende(): List<Pair<Long, String>> = synchronized(db) {
        liste("SELECT wurzel, relpfad FROM wartet_auf_abs ORDER BY wurzel, relpfad") { it.getLong(1) to it.getString(2) }
    }

    /** Entfernt [eintraege] aus `wartet_auf_abs` und dazu jeden Eintrag, dessen Pfad schon ein Buch hat. */
    fun wartendeEntfernen(eintraege: Collection<Pair<Long, String>>) = synchronized(db) {
        transaktion {
            verbindung.prepareStatement("DELETE FROM wartet_auf_abs WHERE wurzel = ? AND relpfad = ?").use { ps ->
                for ((w, rel) in eintraege) {
                    ps.setLong(1, w); ps.setString(2, rel)
                    ps.executeUpdate()
                }
            }
            verbindung.createStatement().use { st ->
                st.executeUpdate(
                    "DELETE FROM wartet_auf_abs WHERE EXISTS (SELECT 1 FROM buch b WHERE b.wurzel = wartet_auf_abs.wurzel " +
                        "AND b.relpfad = wartet_auf_abs.relpfad)",
                )
            }
        }
    }

    /** ABS meldet für das Buch [id] genau diese ID: Sie gilt nun als übernommen (`abs_id_offen = 0`). */
    fun absIdBestaetigen(id: String) = synchronized(db) {
        verbindung.prepareStatement("UPDATE buch SET abs_id_offen = 0 WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
        Unit
    }

    /** Die eigene ID von [id] ist gegen ABS geprüft und bleibt eigen (`abs_id_offen = 2`): kein nächtlicher ABS-Abgleich. */
    fun absIdGeprueftSetzen(id: String) = synchronized(db) {
        verbindung.prepareStatement("UPDATE buch SET abs_id_offen = 2 WHERE id = ? AND abs_id_offen = 1").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
        Unit
    }

    /** Ob irgendein Benutzer für [buchId] einen lokalen Lesestand hat. */
    fun hatLokalenFortschritt(buchId: String): Boolean = synchronized(db) {
        liste("SELECT 1 FROM fortschritt_lokal WHERE buch = ? LIMIT 1", buchId) { 1 }.isNotEmpty()
    }

    /**
     * Schlüsselt das Buch [alt] (ID nicht aus ABS, ohne lokalen Fortschritt) auf die ABS-ID [neu] um, in einer
     * Transaktion: `buch.nr` bleibt (Suche folgt über die rowid), Kindtabellen folgen per Kaskade, die Spalte
     * `buch_fts.buch` und `anfrage.buch_id` werden nachgeführt (E6). false (nichts geändert), wenn [neu] schon
     * vergeben ist, [alt] fehlt, seine ID schon übernommen ist oder es lokalen Fortschritt gibt.
     * [auchGeprueft]: auch eine gegen ABS geprüfte eigene ID (`abs_id_offen = 2`) wird umgeschlüsselt; das nutzt die
     * Übernahme, weil ABS dort die Quelle ist (F8).
     */
    fun umschluesseln(alt: String, neu: String, auchGeprueft: Boolean = false): Boolean = synchronized(db) {
        var ok = false
        transaktion {
            val frei = liste("SELECT 1 FROM buch WHERE id = ?", neu) { 1 }.isEmpty()
            val offen = if (auchGeprueft) "abs_id_offen IN (1, 2)" else "abs_id_offen = 1"
            val nr = liste("SELECT nr FROM buch WHERE id = ? AND $offen", alt) { it.getLong(1) }.singleOrNull()
            val fortschritt = liste("SELECT 1 FROM fortschritt_lokal WHERE buch = ? LIMIT 1", alt) { 1 }.isNotEmpty()
            if (!frei || nr == null || fortschritt) return@transaktion
            verbindung.prepareStatement("UPDATE buch SET id = ?, abs_id_offen = 0 WHERE nr = ?").use { ps ->
                ps.setString(1, neu); ps.setLong(2, nr)
                ps.executeUpdate()
            }
            verbindung.prepareStatement("UPDATE buch_fts SET buch = ? WHERE rowid = ?").use { ps ->
                ps.setString(1, neu); ps.setLong(2, nr)
                ps.executeUpdate()
            }
            verbindung.prepareStatement("UPDATE anfrage SET buch_id = ? WHERE buch_id = ?").use { ps ->
                ps.setString(1, neu); ps.setString(2, alt)
                ps.executeUpdate()
            }
            ok = true
        }
        ok
    }

    /** Lokaler Lesestand von [benutzer] (ABS-Benutzer-ID) für [buchId]; null = keiner (E19). */
    fun lokalerFortschritt(benutzer: String, buchId: String): Lesestand? = synchronized(db) {
        liste("SELECT * FROM fortschritt_lokal WHERE benutzer = ? AND buch = ?", benutzer, buchId) { it.lesestand() }.firstOrNull()
    }

    /** Alle lokalen Lesestände von [benutzer], zuletzt geänderte zuerst. */
    fun lokaleFortschritte(benutzer: String): List<Lesestand> = synchronized(db) {
        liste("SELECT * FROM fortschritt_lokal WHERE benutzer = ? ORDER BY aktualisiert DESC, buch", benutzer) { it.lesestand() }
    }

    /** Schreibt den lokalen Lesestand [l] von [benutzer]; das Buch muss in `buch` stehen (Fremdschlüssel). */
    fun lokalSetzen(benutzer: String, l: Lesestand) = synchronized(db) {
        verbindung.prepareStatement(
            "INSERT INTO fortschritt_lokal (benutzer, buch, anteil, locator, fertig, fertig_am, sekunden, aktualisiert) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (benutzer, buch) DO UPDATE SET anteil = excluded.anteil, " +
                "locator = excluded.locator, fertig = excluded.fertig, fertig_am = excluded.fertig_am, " +
                "sekunden = excluded.sekunden, aktualisiert = excluded.aktualisiert",
        ).use { ps ->
            ps.setString(1, benutzer)
            ps.setString(2, l.buchId)
            ps.setDouble(3, l.anteil)
            if (l.locator == null) ps.setNull(4, Types.VARCHAR) else ps.setString(4, l.locator)
            ps.setInt(5, if (l.fertig) 1 else 0)
            ps.langOderNull(6, l.fertigAm)
            if (l.sekunden == null) ps.setNull(7, Types.REAL) else ps.setDouble(7, l.sekunden)
            ps.setLong(8, l.aktualisiert)
            ps.executeUpdate()
        }
        Unit
    }

    /**
     * Liest den lokalen Stand von [benutzer] für [buchId], bildet mit [neu] den nächsten und schreibt ihn, alles unter
     * einer Sperre: Gleichzeitiges Setzen verliert nichts (z. B. «fertig»). Wirft [neu], wird nichts geschrieben.
     */
    fun lokalAendern(benutzer: String, buchId: String, neu: (Lesestand?) -> Lesestand): Lesestand = synchronized(db) {
        val l = neu(lokalerFortschritt(benutzer, buchId))
        require(l.buchId == buchId) { "Lesestand für ein anderes Buch" }
        lokalSetzen(benutzer, l)
        l
    }

    private fun ResultSet.lesestand(): Lesestand = Lesestand(
        buchId = getString("buch"),
        anteil = getDouble("anteil"),
        locator = getString("locator"),
        fertig = getInt("fertig") != 0,
        fertigAm = langOderNull("fertig_am"),
        sekunden = getDouble("sekunden").takeUnless { wasNull() },
        aktualisiert = getLong("aktualisiert"),
    )

    private fun loeschen(tabelle: String, id: String) {
        verbindung.prepareStatement("DELETE FROM $tabelle WHERE buch = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
    }

    private inline fun transaktion(block: () -> Unit) {
        verbindung.autoCommit = false
        try {
            block()
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    private fun <T> liste(sql: String, vararg werte: Any, lesen: (ResultSet) -> T): List<T> =
        verbindung.prepareStatement(sql).use { ps ->
            werte.forEachIndexed { i, w ->
                when (w) {
                    is String -> ps.setString(i + 1, w)
                    is Long -> ps.setLong(i + 1, w)
                    else -> error("Unbekannter Parametertyp")
                }
            }
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(lesen(rs)) } }
        }

    private fun ResultSet.langOderNull(spalte: String): Long? = getLong(spalte).takeUnless { wasNull() }

    private fun PreparedStatement.langOderNull(i: Int, wert: Long?) {
        if (wert == null) setNull(i, Types.INTEGER) else setLong(i, wert)
    }
}

private val umschluesselnLog = LoggerFactory.getLogger("app.liber.server.bibliothek.Umschluesseln")

/**
 * Schlüsselt [alt] samt Cover-Ordner auf [neu] um, in der Reihenfolge des Scanners (I1, F13): zuerst zieht der
 * Cover-Ordner um, dann die Zeile ([BibliothekDb.umschluesseln]); scheitert die Zeile, zieht der Ordner zurück.
 * [wo] steht nur im Log (relpfad, nie absolut). true = umgeschlüsselt; sonst ist nichts geändert.
 */
internal fun umschluesselnMitCover(
    db: BibliothekDb,
    cover: CoverAblage,
    alt: String,
    neu: String,
    wo: String,
    auchGeprueft: Boolean = false,
): Boolean {
    try {
        cover.umbenennen(alt, neu)
    } catch (e: Exception) {
        umschluesselnLog.warn("Cover von {} nicht umgezogen ({}): ID bleibt", wo, e.toString())
        return false
    }
    val ok = try {
        db.umschluesseln(alt, neu, auchGeprueft)
    } catch (e: Exception) {
        umschluesselnLog.error("Umschlüsseln von {} gescheitert", wo, e)
        false
    }
    if (!ok) {
        runCatching { cover.umbenennen(neu, alt) }.onFailure { umschluesselnLog.error("Cover von {} nicht zurückgezogen", wo, it) }
    }
    return ok
}
