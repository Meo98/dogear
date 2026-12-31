package app.liber.server.uebernahme

import app.liber.server.Dienstsperre
import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.Types
import java.time.Instant
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.math.roundToInt

/** Letzte Zeile des Berichts von `--zurueck`: die Schritte für den Rückfall (Entscheid 14). */
const val RUECKFALL_SCHRITTE =
    "Rückfall: `eigen = false` in liber.nix, ABS starten, `fr`, in App und Web neu anmelden; diese Stände von Hand in ABS nachtragen. " +
        "Stände zu Büchern, die ABS nicht kennt, landen im Hybrid in fortschritt_lokal: über App oder Web nachtragen, nicht in ABS"

/** Satz in `--hilfe` (F25, Betreiber 31.12.): `--zurueck` schreibt nie nach ABS. */
internal const val ZURUECK_NUR_LISTE =
    "ABS wird nie beschrieben: Stände aus der Zeit seit dem Lauf stehen nur als Liste im Bericht und sind von Hand in ABS nachzutragen."

/** Satz in `--hilfe` und im Bericht von `--aufraeumen` (F28). */
internal const val AUFRAEUMEN_BLEIBT =
    "vorher-*, vor-zurueck-* und lauf-* bleiben (für --zurueck); sie sind gleich schutzwürdig wie liber.db " +
        "(Ordner 0700, nie in Syncthing) und gehen erst beim Abschalten von ABS weg."

internal const val ZURUECK_KEINE_LIBER_DB = "Keine liber.db unter %s – nichts zurückzunehmen"

internal const val ZURUECK_DA = "Sicherung %s gibt es schon – in einer Sekunde nochmals starten"

internal const val ZURUECK_GESCHEITERT = "Zurücknehmen gescheitert (%s): liber.db ist unverändert"

/** Meldung, wenn nach dem `COMMIT` etwas scheitert (Umbenennen, `DETACH`, Schliessen): Der Stand ist geschrieben. */
internal const val ZURUECK_ABSCHLUSS_GESCHEITERT =
    "Zurücknehmen geschrieben, aber der Abschluss scheiterte (%s): liber.db ist zurückgenommen, Sicherung %s bleibt"

/**
 * Ein Lesestand, der seit dem Lauf in Liber entstanden ist oder sich geändert hat: [benutzer] ist der Name, [wo]
 * «Wurzelname/relpfad» (sonst die Buch-ID), [anteil] 0–1. Für das Nachtragen von Hand in ABS.
 */
@Serializable
data class FortschrittSeither(
    val benutzer: String,
    val wo: String,
    val titel: String,
    val anteil: Double,
    val sekunden: Double?,
    val fertig: Boolean,
)

/**
 * Bericht von `--zurueck`: [lauf] ist die Zeit des zurückgenommenen (ersten) Laufs in ms UTC, [fortschrittSeither]
 * die Stände seither (gehen in Liber verloren, ABS kennt sie nicht), [neueBuecher] Bücher, die seither dazukamen
 * (bleiben in Liber), [kontenSeither] die Namen der seither angelegten Konten (gelöscht). [fortschrittOhneBuch] sind
 * Stände aus dem Vorher-Stand, deren Buch es nicht mehr gibt (nicht zurückgeschrieben, F21).
 */
@Serializable
data class ZurueckBericht(
    val lauf: Long,
    val fortschrittSeither: List<FortschrittSeither>,
    val neueBuecher: List<String>,
    val kontenSeither: List<String>,
    val fortschrittOhneBuch: List<FortschrittSeither> = emptyList(),
)

/** Der Bericht als Text, ohne Pfade; endet mit [RUECKFALL_SCHRITTE]. */
fun ZurueckBericht.alsText(): String = buildString {
    appendLine("Konten und Fortschritt in liber.db zurückgenommen auf den Stand vor dem Lauf vom ${Instant.ofEpochMilli(lauf)}")
    appendLine("ABS wurde nicht beschrieben.")
    appendLine("Konten seither (gelöscht): ${kontenSeither.ifEmpty { listOf("keine") }.joinToString(", ")}")
    appendLine("Bücher seither (bleiben in Liber, ABS kennt sie nicht): ${neueBuecher.size}")
    for (b in neueBuecher) appendLine("  $b")
    appendLine("Fortschritt seither (in Liber zurückgenommen): ${fortschrittSeither.size}")
    for (f in fortschrittSeither) appendLine("  ${f.text()}")
    if (fortschrittOhneBuch.isNotEmpty()) {
        appendLine("Fortschritt aus dem Vorher-Stand ohne Buch in Liber (nicht zurückgeschrieben): ${fortschrittOhneBuch.size}")
        for (f in fortschrittOhneBuch) appendLine("  ${f.text()}")
    }
    append(RUECKFALL_SCHRITTE)
}

private fun FortschrittSeither.text(): String {
    val zeit = sekunden?.let { s ->
        val t = s.roundToInt()
        ", %d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60)
    }.orEmpty()
    return "$benutzer – «$titel» ($wo): ${(anteil * 100).roundToInt()} %$zeit${if (fertig) ", fertig" else ""}"
}

private val STEMPEL_TEIL = Regex("""\d{8}T\d{6}Z""")
private val VORHER_DB = Regex("""vorher-(${STEMPEL_TEIL.pattern})\.db""")
private val LAUF_DATEI = Regex("""lauf-(${STEMPEL_TEIL.pattern})\.json""")
private val VOR_ZURUECK_DB = Regex("""vor-zurueck-(${STEMPEL_TEIL.pattern})\.db""")

/**
 * Die Läufe, die `--zurueck` zurücknimmt (F20): alle mit `vorher-<stempel>.db` und `lauf-<stempel>.json`, deren
 * Stempel jünger ist als die letzte Sicherung `vor-zurueck-*.db`, ältester zuerst. Der erste liefert den Vorher-Stand.
 * Unfertige Läufe ([Lauf.fertig] false, harter Abbruch) zählen mit (Fix-Welle I1); [echt] verweigert, solange einer
 * offen ist.
 *
 * Die Stempel haben Sekunden: Ein Lauf in derselben Sekunde wie eine Sicherung `vor-zurueck-*` gilt als
 * zurückgenommen (nicht «jünger»). Beide nehmen die Dienstsperre, darum liegt das in der Praxis höchstens bei einem
 * Lauf direkt nach einem `--zurueck` in derselben Sekunde vor; dann eine Sekunde warten und den Lauf wiederholen.
 */
internal fun offeneLaeufe(ort: UebernahmeOrt): List<Pair<String, Lauf>> {
    if (!Files.isDirectory(ort.ordner, LinkOption.NOFOLLOW_LINKS)) return emptyList()
    val namen = ort.ordner.listDirectoryEntries().map { it.name }.toSet()
    val letztesZurueck = namen.mapNotNull { VOR_ZURUECK_DB.matchEntire(it)?.groupValues?.get(1) }.maxOrNull()
    return namen.mapNotNull { LAUF_DATEI.matchEntire(it)?.groupValues?.get(1) }
        .filter { "vorher-$it.db" in namen && (letztesZurueck == null || it > letztesZurueck) }
        .sorted()
        .map { s -> s to LAUF_JSON.decodeFromString(Lauf.serializer(), Files.readString(ort.ordner.resolve("lauf-$s.json"))) }
}

/**
 * `--zurueck` (Entscheid 14): stellt Konten, Tokens und Fortschritt in `liber.db` auf den Stand vor dem ersten noch
 * nicht zurückgenommenen Lauf (F20) und berichtet, was seither entstand. Nimmt die [Dienstsperre] (sonst
 * [Ausgang.SERVER_LAEUFT]); ohne Lauf [KEIN_LAUF]. ABS und die ABS-Kopie fasst es nicht an.
 *
 * 1. Sicherung `vor-zurueck-<stempel>.db` (`VACUUM INTO`); sie markiert zugleich, dass die Läufe davor zurückgenommen
 *    sind, und heisst darum erst nach dem `COMMIT` so (siehe [zurueckMit]). Scheitert das Zurücknehmen davor, geht
 *    die Zwischenkopie weg (die Transaktion hat nichts geändert); scheitert danach etwas, bleibt sie.
 * 2. In einer Transaktion mit dem Vorher-Stand per `ATTACH`: Konten aus dem Rückfallfenster (weder im Vorher-Stand
 *    noch aus einem Lauf) samt ihren Zeilen ohne Fremdschlüssel löschen wie `KontenDb.loeschen` (F22);
 *    `DELETE FROM benutzer` kaskadiert `token`, `web_sitzung` (über `token_hash`) und `fortschritt`; dann
 *    `benutzer`, `token`, die Web-Sitzungen mit Token und `fortschritt` aus dem Vorher-Stand neu einfügen, Buch-IDs
 *    über `lauf.umgeschluesselt` abgebildet (F21). Bücher, Metadaten, Spuren und Cover bleiben wie nach dem Lauf.
 */
fun zurueck(ort: UebernahmeOrt, einst: Einstellungen, uhr: () -> Long): ZurueckBericht = zurueckMit(ort, einst, uhr)

/**
 * [zurueck] mit Testhaken: [kopieren] legt die Sicherung an (sonst [wegwerfkopie]), [nachCommit] läuft nach dem
 * Festschreiben und dem Umbenennen der Sicherung, noch vor `DETACH` und dem Schliessen.
 *
 * Die Sicherung entsteht unter einem Zwischennamen (`.vor-zurueck-<stempel>.db.tmp`, zählt nie als Marke) und
 * bekommt ihren Namen `vor-zurueck-<stempel>.db` erst nach dem `COMMIT`. So markiert nur ein geschriebenes
 * Zurücknehmen die Läufe als erledigt; eine halbe oder gescheiterte Sicherung nie. Bricht der Prozess zwischen
 * `COMMIT` und Umbenennen ab, gelten die Läufe weiter als offen; ein zweites `--zurueck` schreibt denselben Stand nochmals.
 */
internal fun zurueckMit(
    ort: UebernahmeOrt,
    einst: Einstellungen,
    uhr: () -> Long,
    kopieren: (Path, Path) -> Unit = ::wegwerfkopie,
    nachCommit: () -> Unit = {},
): ZurueckBericht {
    val sperre = Dienstsperre.nehmen(einst.stateDir) ?: throw UebernahmeFehler(SERVER_LAEUFT_TEXT, Ausgang.SERVER_LAEUFT)
    sperre.use {
        val liberDb = einst.stateDir.resolve("liber.db")
        if (!Files.isRegularFile(liberDb)) throw UebernahmeFehler(ZURUECK_KEINE_LIBER_DB.format(einst.stateDir))
        // Durch einen verlinkten Ordner läge die Sicherung woanders und der Vorher-Stand käme von dort.
        if (Files.isSymbolicLink(ort.ordner)) throw UebernahmeFehler(KOPIE_UNSICHER.format("${ort.ordner} ist ein Symlink"))
        val laeufe = offeneLaeufe(ort)
        if (laeufe.isEmpty()) throw UebernahmeFehler(KEIN_LAUF)
        val vorherDb = ort.ordner.resolve("vorher-${laeufe.first().first}.db")

        val stempel = STEMPEL.format(Instant.ofEpochMilli(uhr()))
        val sicherung = ort.ordner.resolve("vor-zurueck-$stempel.db")
        val zwischen = ort.ordner.resolve(".vor-zurueck-$stempel.db.tmp")
        if (Files.exists(sicherung, LinkOption.NOFOLLOW_LINKS)) throw UebernahmeFehler(ZURUECK_DA.format(sicherung.fileName))
        var geschrieben = false
        try {
            zwischenWeg(zwischen)
            kopieren(liberDb, zwischen)
            return AnfrageDb(liberDb).use { db ->
                zuruecknehmen(db, vorherDb, laeufe.map { it.second }) {
                    // Ab hier ist liber.db zurückgenommen: Die Sicherung bleibt, was auch folgt.
                    geschrieben = true
                    Files.move(zwischen, sicherung, StandardCopyOption.ATOMIC_MOVE)
                    nachCommit()
                }
            }
        } catch (e: Throwable) {
            if (!geschrieben) {
                // Nichts geschrieben (Rollback): keine Marke, keine Reste; die Läufe bleiben offen.
                zwischenWeg(zwischen)
                if (e !is Exception || e is UebernahmeFehler) throw e
                // Nur die Fehlerart, nie die Meldung (Review Focus 5).
                throw UebernahmeFehler(ZURUECK_GESCHEITERT.format(e.javaClass.simpleName), cause = e)
            }
            // Geschrieben, aber der Abschluss scheiterte: Sicherung und Marke behalten, ehrlich melden.
            if (!Files.exists(sicherung, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.move(zwischen, sicherung, StandardCopyOption.ATOMIC_MOVE)
                } catch (z: Exception) {
                    e.addSuppressed(z)
                }
            }
            if (e !is Exception) throw e
            val name = if (Files.exists(sicherung, LinkOption.NOFOLLOW_LINKS)) sicherung.fileName else zwischen.fileName
            throw UebernahmeFehler(ZURUECK_ABSCHLUSS_GESCHEITERT.format(e.javaClass.simpleName, name), cause = e)
        }
    }
}

/** Entfernt die Zwischenkopie samt `-wal`/`-shm`/`-journal`, falls da. */
private fun zwischenWeg(zwischen: Path) {
    for (endung in listOf("", "-wal", "-shm", "-journal")) Files.deleteIfExists(zwischen.resolveSibling(zwischen.fileName.toString() + endung))
}

/** Tabellen mit Benutzerzeilen ohne Fremdschlüssel auf `benutzer`, wie in `KontenDb.loeschen` (F22). */
private val OHNE_FREMDSCHLUESSEL = listOf("fortschritt_lokal", "anfrage", "gesperrt", "lieblingsgenre", "vorschlag_cache")

/** Schreibt das Zurücknehmen in einer Transaktion; [nachCommit] läuft direkt nach dem `COMMIT`. */
private fun zuruecknehmen(db: AnfrageDb, vorherDb: Path, laeufe: List<Lauf>, nachCommit: () -> Unit): ZurueckBericht {
    val c = db.verbindung
    val bib = BibliothekDb(db)
    val orte = Orte(bib.wurzeln())
    val seit = laeufe.first().zeit
    fun abbilden(id: String): String = laeufe.fold(id) { aktuell, l -> l.umgeschluesselt[aktuell] ?: aktuell }
    fun buchWo(id: String): Pair<String, String> {
        val z = bib.zeile(id) ?: return id to id
        return orte.liberWo(z) to z.buch.titel
    }

    synchronized(db) {
        // ATTACH geht nur ausserhalb einer Transaktion.
        c.prepareStatement("ATTACH DATABASE ? AS vorher").use { ps ->
            ps.setString(1, vorherDb.toAbsolutePath().toString())
            ps.execute()
        }
        try {
            c.autoCommit = false
            try {
                val bericht = imFenster(c, seit, ::buchWo, laeufe.flatMapTo(HashSet()) { it.konten })
                c.createStatement().use { st ->
                    for (id in bericht.second) {
                        st.ausfuehren("DELETE FROM main.web_sitzung WHERE benutzer = ?", id)
                        for (t in OHNE_FREMDSCHLUESSEL) st.ausfuehren("DELETE FROM main.$t WHERE benutzer = ?", id)
                    }
                    // Kaskadiert token, web_sitzung (token_hash) und fortschritt; fortschritt wird danach voll neu eingefügt.
                    st.execute("DELETE FROM main.benutzer")
                    for (t in listOf("benutzer", "token")) {
                        val sp = spalten(c, t)
                        st.execute("INSERT INTO main.$t ($sp) SELECT $sp FROM vorher.$t")
                    }
                    val sp = spalten(c, "web_sitzung")
                    st.execute("INSERT OR IGNORE INTO main.web_sitzung ($sp) SELECT $sp FROM vorher.web_sitzung WHERE token_hash IS NOT NULL")
                }
                val ohneBuch = fortschrittEinfuegen(c, ::abbilden, ::buchWo)
                c.commit()
                c.autoCommit = true
                nachCommit()
                return bericht.first.copy(fortschrittOhneBuch = ohneBuch)
            } catch (e: Throwable) {
                // Nach dem COMMIT (autoCommit wieder an) gibt es nichts zurückzurollen.
                if (!c.autoCommit) c.rollback()
                throw e
            } finally {
                c.autoCommit = true
            }
        } finally {
            c.createStatement().use { it.execute("DETACH DATABASE vorher") }
        }
    }
}

/**
 * Was seit [seit] entstand: Stände (`aktualisiert` danach), Bücher (`hinzugefuegt` danach) und Konten, die weder im
 * Vorher-Stand stehen noch aus einem Lauf kommen ([ausLaeufen]). Gibt den Bericht und die IDs dieser Konten zurück.
 */
private fun imFenster(
    c: Connection,
    seit: Long,
    buchWo: (String) -> Pair<String, String>,
    ausLaeufen: Set<String>,
): Pair<ZurueckBericht, List<String>> {
    val staende = c.prepareStatement(
        "SELECT COALESCE(b.name, f.benutzer), f.buch, f.anteil, f.sekunden, f.fertig FROM main.fortschritt f " +
            "LEFT JOIN main.benutzer b ON b.id = f.benutzer WHERE f.aktualisiert > ? ORDER BY 1, f.buch",
    ).use { ps ->
        ps.setLong(1, seit)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val (wo, titel) = buchWo(rs.getString(2))
                    add(FortschrittSeither(rs.getString(1), wo, titel, rs.getDouble(3), rs.getDouble(4).takeUnless { rs.wasNull() }, rs.getInt(5) != 0))
                }
            }
        }
    }
    val buecher = c.prepareStatement("SELECT id FROM main.buch WHERE hinzugefuegt > ? ORDER BY hinzugefuegt, id").use { ps ->
        ps.setLong(1, seit)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val (wo, titel) = buchWo(rs.getString(1))
                    add("«$titel» ($wo)")
                }
            }
        }
    }
    val konten = c.prepareStatement(
        "SELECT id, name FROM main.benutzer WHERE id NOT IN (SELECT id FROM vorher.benutzer) ORDER BY name_klein",
    ).use { ps ->
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) if (rs.getString(1) !in ausLaeufen) add(rs.getString(1) to rs.getString(2)) }
        }
    }
    return ZurueckBericht(seit, staende, buecher, konten.map { it.second }) to konten.map { it.first }
}

/** Fügt `fortschritt` aus dem Vorher-Stand ein, Buch-IDs abgebildet (F21); Stände ohne Buch kommen zurück. */
private fun fortschrittEinfuegen(
    c: Connection,
    abbilden: (String) -> String,
    buchWo: (String) -> Pair<String, String>,
): List<FortschrittSeither> {
    val spalten = spaltenListe(c, "fortschritt")
    val buchIdx = spalten.indexOf("buch")
    val ohneBuch = mutableListOf<FortschrittSeither>()
    val gibtEs = c.prepareStatement("SELECT 1 FROM main.buch WHERE id = ?")
    val einfuegen = c.prepareStatement(
        "INSERT INTO main.fortschritt (${spalten.joinToString(", ")}) VALUES (${spalten.joinToString(", ") { "?" }})",
    )
    gibtEs.use {
        einfuegen.use {
            c.createStatement().use { st ->
                st.executeQuery(
                    "SELECT ${spalten.joinToString(", ") { "f.$it" }}, COALESCE(b.name, f.benutzer), f.anteil, f.sekunden, f.fertig " +
                        "FROM vorher.fortschritt f LEFT JOIN vorher.benutzer b ON b.id = f.benutzer",
                ).use { rs ->
                    fun gibt(id: String): Boolean {
                        gibtEs.setString(1, id)
                        return gibtEs.executeQuery().use { it.next() }
                    }
                    while (rs.next()) {
                        val alt = rs.getString(buchIdx + 1)
                        val abgebildet = abbilden(alt)
                        // Ein hart abgebrochener Lauf (I1) hat womöglich nicht alle geplanten Umschlüsselungen
                        // geschrieben: Gibt es die neue ID nicht, die alte aber noch, bleibt der Stand an der alten.
                        val buch = if (abgebildet != alt && !gibt(abgebildet) && gibt(alt)) alt else abgebildet
                        if (!gibt(buch)) {
                            val n = spalten.size
                            ohneBuch += FortschrittSeither(
                                rs.getString(n + 1), buch, buchWo(buch).second, rs.getDouble(n + 2),
                                rs.getDouble(n + 3).takeUnless { rs.wasNull() }, rs.getInt(n + 4) != 0,
                            )
                            continue
                        }
                        for (i in spalten.indices) {
                            if (i == buchIdx) {
                                einfuegen.setString(i + 1, buch)
                            } else {
                                val wert = rs.getObject(i + 1)
                                if (wert == null) einfuegen.setNull(i + 1, Types.NULL) else einfuegen.setObject(i + 1, wert)
                            }
                        }
                        einfuegen.executeUpdate()
                    }
                }
            }
        }
    }
    return ohneBuch
}

private fun spaltenListe(c: Connection, tabelle: String): List<String> =
    c.createStatement().use { st ->
        st.executeQuery("PRAGMA main.table_info($tabelle)").use { rs -> buildList { while (rs.next()) add(rs.getString("name")) } }
    }

private fun spalten(c: Connection, tabelle: String): String = spaltenListe(c, tabelle).joinToString(", ")

private fun java.sql.Statement.ausfuehren(sql: String, wert: String) {
    connection.prepareStatement(sql).use { ps ->
        ps.setString(1, wert)
        ps.executeUpdate()
    }
}

/**
 * Reste abgebrochener Läufe im Übernahme-Ordner (Fix-Welle M6): Wegwerfkopien des Probelaufs (`.probe-<zeit>.db*`,
 * `.probe-<zeit>-state/`, `.probe-<zeit>-cache/`), halbe Protokolle (`.lauf-<stempel>.json.tmp`) und halbe
 * Sicherungen (`.vor-zurueck-<stempel>.db.tmp*`). Sie enthalten Hashes und Tokens wie `liber.db`.
 */
private val REST = Regex(
    """\.probe-\d+(\.db(-wal|-shm|-journal)?|-state|-cache)|""" +
        """\.lauf-${STEMPEL_TEIL.pattern}\.json\.tmp|\.vor-zurueck-${STEMPEL_TEIL.pattern}\.db\.tmp(-wal|-shm|-journal)?""",
)

/**
 * `--aufraeumen` (Entscheid 15): löscht die ABS-Kopie (`absdatabase.sqlite` mit `-wal`/`-shm`/`-journal`), die
 * Cover-Kopie (`cover/`) und die Reste abgebrochener Läufe ([REST], nach Namen sortiert) im Übernahme-Ordner, ohne
 * Links zu folgen. `vorher-*`, `vor-zurueck-*` und `lauf-*` bleiben ([AUFRAEUMEN_BLEIBT]). Ein Probelauf, der
 * gerade daneben läuft (er nimmt keine Dienstsperre), verliert dabei seine Wegwerfkopie und bricht ab; geschrieben
 * hat er nichts. Gibt die gelöschten Pfade zurück; ein zweiter Lauf gibt eine leere Liste.
 */
fun aufraeumen(ort: UebernahmeOrt): List<Path> {
    if (!Files.exists(ort.ordner, LinkOption.NOFOLLOW_LINKS)) return emptyList()
    // Durch einen verlinkten Ordner würde das Löschen das Ziel treffen (z. B. die Live-Daten von ABS).
    if (Files.isSymbolicLink(ort.ordner)) throw UebernahmeFehler(KOPIE_UNSICHER.format("${ort.ordner} ist ein Symlink"))
    // Path ist selbst Iterable<Path>: «Liste + Pfad» hängte seine Namensteile an, darum listOf.
    val ziele = listOf("", "-wal", "-shm", "-journal").map { ort.kopie.resolveSibling(ort.kopie.fileName.toString() + it) } +
        listOf(ort.coverKopie) +
        ort.ordner.listDirectoryEntries().filter { REST.matches(it.name) }.sortedBy { it.name }
    return ziele.filter { p ->
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return@filter false
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            // Files.walk folgt keinen Links; Kinder zuerst.
            Files.walk(p).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        } else {
            Files.delete(p)
        }
        true
    }
}
