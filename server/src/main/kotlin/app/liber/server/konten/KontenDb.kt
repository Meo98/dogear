package app.liber.server.konten

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.NichtGefunden
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** `zuletzt_gesehen` und `zuletzt_genutzt` werden höchstens so oft je Zeile geschrieben. */
private const val ZULETZT_TAKT_MS = 60L * 60 * 1000

/** Präfix der eigenen Hashes; ein solcher bleibt bei einer erneuten Übernahme stehen (Entscheid 5). */
private const val ARGON_PRAEFIX = "\$argon2id\$"

/** Ergebnis von [KontenDb.uebernehmen]. */
enum class Uebernommen { NEU, GEAENDERT, GLEICH }

private const val KONTO_SPALTEN =
    "id, name, typ, darf_aendern, darf_loeschen, darf_hochladen, aktiv, erstellt, zuletzt_gesehen"

/**
 * Eigene Konten und ihre Tokens in der Anfrage-Datenbank (`benutzer`, `token` ab Schema 12). Nutzt Verbindung und
 * Sperre der [AnfrageDb] (`synchronized(db)`); blockierend, Aufrufer aus Coroutinen gehen über `Dispatchers.IO`.
 * Tokens stehen nur als sha256-Hex hier (Entscheid 2), das Hashen macht der Aufrufer.
 *
 * Schutz des letzten Admins: Prüfung und Änderung laufen unter derselben Sperre in einer Transaktion, damit zwei
 * Admins, die sich gleichzeitig herabstufen, sperren oder löschen, nie beide durchkommen.
 */
class KontenDb(
    private val db: AnfrageDb,
    private val uhr: () -> Long = System::currentTimeMillis,
    /** Nur für Tests: läuft zwischen der Admin-Prüfung und der Änderung (Rot-Nachweis der Gleichzeitigkeit). */
    private val nachPruefung: () -> Unit = {},
) {
    private val verbindung get() = db.verbindung

    fun anzahl(): Int = synchronized(db) {
        verbindung.createStatement().use { st -> st.executeQuery("SELECT count(*) FROM benutzer").use { it.next(); it.getInt(1) } }
    }

    /** Legt ein Konto an; der Name wird NFC und getrimmt gespeichert. Wirft [NameVergeben] bei gleichem [nameKlein]. */
    fun anlegen(
        name: String,
        pwHash: String,
        typ: KontoTyp,
        rechte: Rechte,
        id: String = UUID.randomUUID().toString(),
    ): Konto {
        val anzeige = Normalizer.normalize(name, Normalizer.Form.NFC).trim()
        val klein = nameKlein(name)
        val jetzt = uhr()
        synchronized(db) {
            val vergeben = verbindung.prepareStatement("SELECT 1 FROM benutzer WHERE name_klein = ?").use { ps ->
                ps.setString(1, klein)
                ps.executeQuery().use { it.next() }
            }
            if (vergeben) throw NameVergeben()
            verbindung.prepareStatement(
                "INSERT INTO benutzer (id, name, name_klein, pw_hash, typ, darf_aendern, darf_loeschen, darf_hochladen, aktiv, erstellt) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?)",
            ).use { ps ->
                ps.setString(1, id)
                ps.setString(2, anzeige)
                ps.setString(3, klein)
                ps.setString(4, pwHash)
                ps.setString(5, typ.spalte())
                ps.setBoolean(6, rechte.aendern)
                ps.setBoolean(7, rechte.loeschen)
                ps.setBoolean(8, rechte.hochladen)
                ps.setLong(9, jetzt)
                ps.executeUpdate()
            }
        }
        return Konto(id, anzeige, typ, rechte.aendern, rechte.loeschen, rechte.hochladen, true, jetzt, null)
    }

    /**
     * Übernahme aus ABS (Etappe 3, Entscheid 5): legt das Konto [id] an oder gleicht es an (Upsert über die ID). Der
     * Name wird wie bei [anlegen] NFC und getrimmt gespeichert. Ein anderes Konto mit gleichem `name_klein` wirft
     * [NameVergeben]. Ein schon gespeicherter `$argon2id$`-Hash bleibt stehen (jünger als der bcrypt-Hash aus ABS),
     * `erstellt` und `zuletzt_gesehen` bleiben. Ist alles gleich, wird nichts geschrieben ([Uebernommen.GLEICH], F14).
     * Den Schutz des letzten Admins prüft der Aufrufer vorher für den ganzen Lauf.
     */
    fun uebernehmen(id: String, name: String, pwHash: String, typ: KontoTyp, rechte: Rechte, aktiv: Boolean): Uebernommen {
        val anzeige = Normalizer.normalize(name, Normalizer.Form.NFC).trim()
        val klein = nameKlein(name)
        return synchronized(db) {
            transaktion {
                val vergeben = verbindung.prepareStatement("SELECT 1 FROM benutzer WHERE name_klein = ? AND id <> ?").use { ps ->
                    ps.setString(1, klein)
                    ps.setString(2, id)
                    ps.executeQuery().use { it.next() }
                }
                if (vergeben) throw NameVergeben()
                val alt = verbindung.prepareStatement("SELECT $KONTO_SPALTEN, pw_hash FROM benutzer WHERE id = ?").use { ps ->
                    ps.setString(1, id)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.konto() to rs.getString("pw_hash") else null }
                }
                if (alt == null) {
                    anlegenRoh(id, anzeige, klein, pwHash, typ, rechte, aktiv, uhr())
                    return@transaktion Uebernommen.NEU
                }
                val (konto, altHash) = alt
                val hash = if (altHash.startsWith(ARGON_PRAEFIX)) altHash else pwHash
                val gleich = konto.name == anzeige && hash == altHash && konto.typ == typ && konto.aktiv == aktiv &&
                    konto.darfAendern == rechte.aendern && konto.darfLoeschen == rechte.loeschen &&
                    konto.darfHochladen == rechte.hochladen
                if (gleich) return@transaktion Uebernommen.GLEICH
                verbindung.prepareStatement(
                    "UPDATE benutzer SET name = ?, name_klein = ?, pw_hash = ?, typ = ?, darf_aendern = ?, darf_loeschen = ?, " +
                        "darf_hochladen = ?, aktiv = ? WHERE id = ?",
                ).use { ps ->
                    ps.setString(1, anzeige)
                    ps.setString(2, klein)
                    ps.setString(3, hash)
                    ps.setString(4, typ.spalte())
                    ps.setBoolean(5, rechte.aendern)
                    ps.setBoolean(6, rechte.loeschen)
                    ps.setBoolean(7, rechte.hochladen)
                    ps.setBoolean(8, aktiv)
                    ps.setString(9, id)
                    ps.executeUpdate()
                }
                Uebernommen.GEAENDERT
            }
        }
    }

    private fun anlegenRoh(id: String, anzeige: String, klein: String, pwHash: String, typ: KontoTyp, rechte: Rechte, aktiv: Boolean, jetzt: Long) {
        verbindung.prepareStatement(
            "INSERT INTO benutzer (id, name, name_klein, pw_hash, typ, darf_aendern, darf_loeschen, darf_hochladen, aktiv, erstellt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, anzeige)
            ps.setString(3, klein)
            ps.setString(4, pwHash)
            ps.setString(5, typ.spalte())
            ps.setBoolean(6, rechte.aendern)
            ps.setBoolean(7, rechte.loeschen)
            ps.setBoolean(8, rechte.hochladen)
            ps.setBoolean(9, aktiv)
            ps.setLong(10, jetzt)
            ps.executeUpdate()
        }
    }

    /** Konto samt `pw_hash` zum Namen (ohne Gross-/Kleinschreibung), auch inaktive. */
    fun nachName(name: String): Pair<Konto, String>? = synchronized(db) {
        verbindung.prepareStatement("SELECT $KONTO_SPALTEN, pw_hash FROM benutzer WHERE name_klein = ?").use { ps ->
            ps.setString(1, nameKlein(name))
            ps.executeQuery().use { rs -> if (rs.next()) rs.konto() to rs.getString("pw_hash") else null }
        }
    }

    fun nachId(id: String): Konto? = synchronized(db) { kontoMitId(id) }

    /** Alle Konten nach Name. */
    fun alle(): List<Konto> = synchronized(db) {
        verbindung.prepareStatement("SELECT $KONTO_SPALTEN FROM benutzer ORDER BY name_klein").use { ps ->
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.konto()) } }
        }
    }

    /** Neuer Passwort-Hash; wirft [NichtGefunden], wenn es das Konto nicht gibt. Tokens bleiben (widerrufen macht der Aufrufer). */
    fun pwHashSetzen(id: String, hash: String) {
        val n = synchronized(db) {
            verbindung.prepareStatement("UPDATE benutzer SET pw_hash = ? WHERE id = ?").use { ps ->
                ps.setString(1, hash)
                ps.setString(2, id)
                ps.executeUpdate()
            }
        }
        if (n == 0) throw NichtGefunden()
    }

    /**
     * Setzt Typ, Rechte (`aendern`, `loeschen`, `hochladen`; `admin` folgt aus [typ]) und Aktiv-Schalter.
     * [LetzterAdmin], wenn damit das letzte aktive Admin-Konto wegfiele; [NichtGefunden] ohne Konto.
     * Tokens eines gesperrten Kontos widerruft der Aufrufer.
     */
    fun aendern(id: String, typ: KontoTyp, rechte: Rechte, aktiv: Boolean): Konto = synchronized(db) {
        transaktion {
            val alt = kontoMitId(id) ?: throw NichtGefunden()
            if (alt.istAktiverAdmin() && !(typ == KontoTyp.ADMIN && aktiv)) adminPruefen(id)
            verbindung.prepareStatement(
                "UPDATE benutzer SET typ = ?, darf_aendern = ?, darf_loeschen = ?, darf_hochladen = ?, aktiv = ? WHERE id = ?",
            ).use { ps ->
                ps.setString(1, typ.spalte())
                ps.setBoolean(2, rechte.aendern)
                ps.setBoolean(3, rechte.loeschen)
                ps.setBoolean(4, rechte.hochladen)
                ps.setBoolean(5, aktiv)
                ps.setString(6, id)
                ps.executeUpdate()
            }
            alt.copy(typ = typ, darfAendern = rechte.aendern, darfLoeschen = rechte.loeschen, darfHochladen = rechte.hochladen, aktiv = aktiv)
        }
    }

    /**
     * Löscht das Konto und alle seine Zeilen (Entscheid 9): Tokens samt Web-Sitzungen, `fortschritt`,
     * `fortschritt_lokal`, `anfrage`, `gesperrt`, `lieblingsgenre`, `vorschlag_cache`. Liefert die Hashes der
     * entfernten Tokens (für den Widerruf im Cache). [LetzterAdmin] beim letzten aktiven Admin, [NichtGefunden] ohne Konto.
     */
    fun loeschen(id: String): Set<String> = synchronized(db) {
        transaktion {
            val alt = kontoMitId(id) ?: throw NichtGefunden()
            if (alt.istAktiverAdmin()) adminPruefen(id)
            val hashes = tokenHashes(id)
            // Web-Sitzungen über den Token (die Kaskade täte es auch) und über den Benutzer (ältere Sitzungen ohne Token).
            ausfuehren("DELETE FROM web_sitzung WHERE token_hash IN (SELECT hash FROM token WHERE benutzer = ?) OR benutzer = ?", id, id)
            for (tabelle in listOf("token", "fortschritt", "fortschritt_lokal", "anfrage", "gesperrt", "lieblingsgenre", "vorschlag_cache")) {
                ausfuehren("DELETE FROM $tabelle WHERE benutzer = ?", id)
            }
            ausfuehren("DELETE FROM benutzer WHERE id = ?", id)
            hashes
        }
    }

    /** Merkt [jetzt] als letzte Anmeldung/Nutzung, höchstens einmal je Stunde (sonst kein Schreibvorgang). */
    fun gesehen(id: String, jetzt: Long) {
        synchronized(db) {
            verbindung.prepareStatement(
                "UPDATE benutzer SET zuletzt_gesehen = ? WHERE id = ? AND (zuletzt_gesehen IS NULL OR zuletzt_gesehen <= ?)",
            ).use { ps ->
                ps.setLong(1, jetzt)
                ps.setString(2, id)
                ps.setLong(3, jetzt - ZULETZT_TAKT_MS)
                ps.executeUpdate()
            }
        }
    }

    /** Wie [gesehen], für den Token [hash]. */
    fun tokenGenutzt(hash: String, jetzt: Long) {
        synchronized(db) {
            verbindung.prepareStatement(
                "UPDATE token SET zuletzt_genutzt = ? WHERE hash = ? AND (zuletzt_genutzt IS NULL OR zuletzt_genutzt <= ?)",
            ).use { ps ->
                ps.setLong(1, jetzt)
                ps.setString(2, hash)
                ps.setLong(3, jetzt - ZULETZT_TAKT_MS)
                ps.executeUpdate()
            }
        }
    }

    fun tokenAnlegen(benutzer: String, hash: String, geraet: String) {
        val jetzt = uhr()
        synchronized(db) {
            verbindung.prepareStatement("INSERT INTO token (hash, benutzer, geraet, erstellt) VALUES (?, ?, ?, ?)").use { ps ->
                ps.setString(1, hash)
                ps.setString(2, benutzer)
                ps.setString(3, geraet)
                ps.setLong(4, jetzt)
                ps.executeUpdate()
            }
        }
    }

    /**
     * Schliesst eine Anmeldung ab, aber nur, wenn das Konto noch aktiv ist und noch [alterHash] hat (geprüft wurde
     * ausserhalb der Sperre): dann [neuerHash] setzen (falls nicht null), Token [tokenHash] anlegen und [jetzt] als
     * gesehen merken, alles in einer Transaktion. false = inzwischen gesperrt, gelöscht oder neues Passwort; dann
     * bleibt alles, wie es ist.
     */
    fun anmeldungAbschliessen(
        id: String,
        alterHash: String,
        neuerHash: String?,
        tokenHash: String,
        geraet: String,
        jetzt: Long,
    ): Boolean = synchronized(db) {
        transaktion {
            val passt = verbindung.prepareStatement("SELECT 1 FROM benutzer WHERE id = ? AND pw_hash = ? AND aktiv = 1").use { ps ->
                ps.setString(1, id)
                ps.setString(2, alterHash)
                ps.executeQuery().use { it.next() }
            }
            if (passt) {
                if (neuerHash != null) ausfuehren("UPDATE benutzer SET pw_hash = ? WHERE id = ? AND pw_hash = ?", neuerHash, id, alterHash)
                verbindung.prepareStatement("INSERT INTO token (hash, benutzer, geraet, erstellt) VALUES (?, ?, ?, ?)").use { ps ->
                    ps.setString(1, tokenHash)
                    ps.setString(2, id)
                    ps.setString(3, geraet)
                    ps.setLong(4, jetzt)
                    ps.executeUpdate()
                }
                verbindung.prepareStatement("UPDATE benutzer SET zuletzt_gesehen = ? WHERE id = ?").use { ps ->
                    ps.setLong(1, jetzt)
                    ps.setString(2, id)
                    ps.executeUpdate()
                }
            }
            passt
        }
    }

    /**
     * Passwort ändern: nur wenn das Konto noch aktiv ist, noch [alterHash] hat (geprüft wurde ausserhalb der Sperre)
     * und der Token [behalten] noch dazugehört. Dann [neuerHash] setzen und alle anderen Tokens des Kontos entfernen,
     * in einer Transaktion. Liefert die Hashes der entfernten Tokens; null = inzwischen gesperrt, gelöscht, abgemeldet
     * oder anderes Passwort, dann bleibt alles, wie es ist.
     */
    fun passwortWechseln(id: String, alterHash: String, neuerHash: String, behalten: String): Set<String>? = synchronized(db) {
        transaktion {
            val passt = verbindung.prepareStatement(
                "SELECT 1 FROM benutzer b JOIN token t ON t.benutzer = b.id WHERE b.id = ? AND b.pw_hash = ? AND b.aktiv = 1 AND t.hash = ?",
            ).use { ps ->
                ps.setString(1, id)
                ps.setString(2, alterHash)
                ps.setString(3, behalten)
                ps.executeQuery().use { it.next() }
            }
            if (!passt) return@transaktion null
            ausfuehren("UPDATE benutzer SET pw_hash = ? WHERE id = ? AND pw_hash = ?", neuerHash, id, alterHash)
            val weg = tokenHashes(id) - behalten
            verbindung.prepareStatement("DELETE FROM token WHERE hash = ?").use { ps ->
                for (h in weg) {
                    ps.setString(1, h)
                    ps.executeUpdate()
                }
            }
            weg
        }
    }

    /** Das Konto zum Token-Hash, auch ein inaktives (die Prüfung macht der Aufrufer); null = unbekannt. */
    fun tokenKonto(hash: String): Konto? = synchronized(db) {
        verbindung.prepareStatement(
            "SELECT ${KONTO_SPALTEN.split(", ").joinToString { "b.$it" }} FROM token t JOIN benutzer b ON b.id = t.benutzer WHERE t.hash = ?",
        ).use { ps ->
            ps.setString(1, hash)
            ps.executeQuery().use { rs -> if (rs.next()) rs.konto() else null }
        }
    }

    /** Tokens des Kontos, neueste zuerst. */
    fun tokens(benutzer: String): List<TokenZeile> = synchronized(db) {
        verbindung.prepareStatement(
            "SELECT hash, geraet, erstellt, zuletzt_genutzt FROM token WHERE benutzer = ? ORDER BY erstellt DESC, rowid DESC",
        ).use { ps ->
            ps.setString(1, benutzer)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(TokenZeile(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4).takeUnless { rs.wasNull() }))
                    }
                }
            }
        }
    }

    /** Entfernt den Token nur, wenn er [benutzer] gehört; true = entfernt. Seine Web-Sitzung fällt mit (Kaskade). */
    fun tokenLoeschen(benutzer: String, hash: String): Boolean = synchronized(db) {
        ausfuehren("DELETE FROM token WHERE benutzer = ? AND hash = ?", benutzer, hash) > 0
    }

    /** Entfernt alle Tokens des Kontos ausser [ausser] und liefert ihre Hashes. */
    fun tokensLoeschen(benutzer: String, ausser: String? = null): Set<String> = synchronized(db) {
        transaktion {
            val weg = tokenHashes(benutzer) - setOfNotNull(ausser)
            verbindung.prepareStatement("DELETE FROM token WHERE hash = ?").use { ps ->
                for (h in weg) {
                    ps.setString(1, h)
                    ps.executeUpdate()
                }
            }
            weg
        }
    }

    /** Wirft [LetzterAdmin], wenn ausser [id] kein aktives Admin-Konto bleibt; danach der Test-Haken. */
    private fun adminPruefen(id: String) {
        val andere = verbindung.prepareStatement(
            "SELECT count(*) FROM benutzer WHERE typ = 'admin' AND aktiv = 1 AND id <> ?",
        ).use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { it.next(); it.getInt(1) }
        }
        if (andere == 0) throw LetzterAdmin()
        nachPruefung()
    }

    private fun tokenHashes(benutzer: String): Set<String> =
        verbindung.prepareStatement("SELECT hash FROM token WHERE benutzer = ?").use { ps ->
            ps.setString(1, benutzer)
            ps.executeQuery().use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } }
        }

    private fun kontoMitId(id: String): Konto? =
        verbindung.prepareStatement("SELECT $KONTO_SPALTEN FROM benutzer WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.konto() else null }
        }

    private fun ausfuehren(sql: String, vararg werte: String): Int =
        verbindung.prepareStatement(sql).use { ps: PreparedStatement ->
            werte.forEachIndexed { i, w -> ps.setString(i + 1, w) }
            ps.executeUpdate()
        }

    /** Nur unter `synchronized(db)` aufrufen. */
    private inline fun <T> transaktion(block: () -> T): T {
        verbindung.autoCommit = false
        try {
            val ergebnis = block()
            verbindung.commit()
            return ergebnis
        } catch (e: Throwable) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    private fun Konto.istAktiverAdmin() = aktiv && typ == KontoTyp.ADMIN

    private fun KontoTyp.spalte() = name.lowercase(Locale.ROOT)

    private fun ResultSet.konto(): Konto = Konto(
        id = getString("id"),
        name = getString("name"),
        typ = if (getString("typ") == "admin") KontoTyp.ADMIN else KontoTyp.NORMAL,
        darfAendern = getBoolean("darf_aendern"),
        darfLoeschen = getBoolean("darf_loeschen"),
        darfHochladen = getBoolean("darf_hochladen"),
        aktiv = getBoolean("aktiv"),
        erstellt = getLong("erstellt"),
        zuletztGesehen = getLong("zuletzt_gesehen").takeUnless { wasNull() },
    )
}
