package app.liber.server.uebernahme

import app.liber.server.Dienstsperre
import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.konten.KontenDb
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Protokoll eines echten Laufs (`lauf-<stempel>.json` neben `vorher-<stempel>.db`): [zeit] in ms UTC, sha256 der
 * ABS-Kopie, aus der übernommen wurde, die Umschlüsselungen (alte Liber-ID → ABS-ID), die `--zurueck` für den
 * Fortschritt braucht (F21), und die IDs der ABS-Konten, die nach dem Lauf in Liber stehen: `--zurueck` löscht
 * sie ohne ihre Zeilen aus dem Hybrid (gleiche ABS-ID), Konten aus dem Rückfallfenster dagegen ganz (F22).
 * Enthält keine Hashes, Tokens oder Pfade.
 *
 * [fertig] ist false, solange der Lauf schreibt (Fix-Welle I1): Das Protokoll entsteht vor dem ersten Schritt mit
 * den geplanten Werten aus dem Probelauf (alle Konten der Kopie, alle geplanten Umschlüsselungen) und wird am Ende
 * mit den tatsächlichen überschrieben. Bricht der Prozess hart ab, bleibt das unfertige Protokoll liegen: `--zurueck`
 * nimmt den Lauf zurück, `--echt` verweigert bis dahin ([LAUF_UNFERTIG]). Fehlt das Feld (ältere Protokolle), gilt
 * der Lauf als fertig.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Lauf(
    val zeit: Long,
    val kopieSha256: String,
    val umgeschluesselt: Map<String, String>,
    val konten: List<String> = emptyList(),
    @EncodeDefault val fertig: Boolean = true,
)

/** Meldung, wenn der echte Lauf mittendrin scheitert und die Rückkehr gelungen ist (ohne Pfade, ohne Werte). */
internal const val ABGEBROCHEN_TEXT =
    "Übernahme abgebrochen nach Schritt «%s» (%s): liber.db und Cover sind wieder auf dem Stand vor dem Lauf"

/**
 * Meldung, wenn auch die Rückkehr scheitert: Schritt, Fehlerart des Laufs und der Rückkehr (ohne deren Meldungen,
 * Review Focus 5) und der feste eigene Ort des Vorher-Stands (F17).
 */
internal const val RUECKKEHR_GESCHEITERT =
    "Übernahme abgebrochen nach Schritt «%s» (%s), Rückkehr gescheitert (%s): Vorher-Stand liegt unter %s – " +
        "liber.db und %s von Hand zurückkopieren"

/** Meldung, wenn ein früherer echter Lauf hart abbrach (unfertiges `lauf-*.json`, Fix-Welle I1); %s ist dessen Name. */
internal const val LAUF_UNFERTIG =
    "Übernahme verweigert: Der frühere echte Lauf %s brach ab, ohne fertig zu werden – zuerst «--zurueck», dann nochmals «--echt»"

/**
 * Meldung, wenn erst der echte Lauf eine blockierende Abweichung findet, die der Probelauf nicht hatte (Fix-Welle M1):
 * Der Lauf kehrt zurück wie bei einem Fehler.
 */
internal const val BLOCKIERT_IM_LAUF =
    "Übernahme abgebrochen: blockierende Abweichungen erst im echten Lauf (siehe «--probe»): " +
        "liber.db und Cover sind wieder auf dem Stand vor dem Lauf"

/** Meldung, wenn es den Vorher-Stand dieser Sekunde schon gibt (zwei Läufe in derselben Sekunde). */
internal const val VORHER_DA = "Vorher-Stand %s gibt es schon – in einer Sekunde nochmals starten"

/** Zeitstempel in den Dateinamen: `yyyyMMdd'T'HHmmss'Z'` (UTC). */
internal val STEMPEL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

internal val LAUF_JSON = Json { prettyPrint = true }

/**
 * Echter Lauf (`--echt`, Entscheid 13). Nimmt die [Dienstsperre] (sonst [Ausgang.SERVER_LAEUFT]) und hält sie bis
 * zum Ende, dann:
 * 0. Liegt ein unfertiges Protokoll eines offenen Laufs (harter Abbruch, Fix-Welle I1), verweigert er mit
 *    [LAUF_UNFERTIG], bevor etwas gelesen oder geschrieben ist.
 * 1. Die Kopie einmal lesen (Fix-Welle M1: Probelauf und Lauf arbeiten mit denselben Daten, das sha256 im
 *    Protokoll gehört zu ihnen), dann [probe]: Ist der Bericht blockiert, endet der Lauf ohne Vorher-Stand und ohne
 *    Schreiben; zurück kommt der Bericht des Probelaufs (`echt = false`), der Befehl meldet [BLOCKIERT_TEXT].
 * 2. Vorher-Stand im Übernahme-Ordner: `vorher-<stempel>.db` (`VACUUM INTO`) und `vorher-<stempel>-cover/` (Kopie
 *    der Cover-Originale, F7). Die Dateien sind gleich schutzwürdig wie `liber.db` (Tokens aus dem Hybrid, F28):
 *    Sie liegen im 0700-Ordner, nie in Syncthing; `--zurueck` braucht sie, Task 12 löscht sie. Danach das
 *    Protokoll `lauf-<stempel>.json` als unfertig ([Lauf.fertig]).
 * 3. [anwenden] auf `liber.db` und die echte Cover-Ablage; nur hier läuft [nachSchritt] (Testhaken, F19).
 * 4. [vergleichen], Bericht; ist er jetzt blockiert, ist das ein Fehler ([BLOCKIERT_IM_LAUF]). Zuletzt das
 *    Protokoll als fertig überschreiben.
 *
 * Wirft ein Schritt nach dem Anlegen des Vorher-Stands, kehrt der Lauf zurück: Verbindung zu, `liber.db` und
 * `cover/` aus Kopien des Vorher-Stands ersetzen, danach den eigenen Vorher-Stand samt Protokoll löschen (F20: ein
 * gescheiterter Lauf ist für `--zurueck` kein Lauf). Wiederholbar: Ein zweiter Lauf mit derselben Kopie ändert
 * nichts (F14).
 */
fun echt(ort: UebernahmeOrt, einst: Einstellungen, uhr: () -> Long, nachSchritt: (String) -> Unit = {}): UebernahmeBericht {
    val sperre = Dienstsperre.nehmen(einst.stateDir) ?: throw UebernahmeFehler(SERVER_LAEUFT_TEXT, Ausgang.SERVER_LAEUFT)
    sperre.use {
        // Ein hart abgebrochener Lauf: Ein neuer Vorher-Stand hielte nur den halben Zustand fest (Fix-Welle I1).
        offeneLaeufe(ort).firstOrNull { !it.second.fertig }?.let { throw UebernahmeFehler(LAUF_UNFERTIG.format("lauf-${it.first}.json")) }

        val kopie = ort.pruefen()
        val kopieSha = sha256(kopie)
        val daten = AbsKopie(kopie).use { it.lesen() }
        // Der Probelauf bekommt den Haken nicht: Sonst würfe er schon dort, und der Rückkehr-Test bestünde leer (F19).
        val vorab = probe(ort, einst, uhr, daten)
        if (vorab.blockiert) return vorab

        val liberDb = einst.stateDir.resolve("liber.db")
        val zeit = uhr()
        val vorher = VorherStand(ort, einst.stateDir, STEMPEL.format(Instant.ofEpochMilli(zeit)))
        vorher.anlegen(liberDb)

        var letzter = "vor dem ersten Schritt"
        try {
            // Vor dem ersten Schreiben: Bricht der Prozess hart ab, findet --zurueck den Lauf (Fix-Welle I1).
            vorher.laufSchreiben(Lauf(zeit, kopieSha, umgeschluesselt(vorab), daten.benutzer.map { it.id }, fertig = false))
            val (bericht, konten) = AnfrageDb(liberDb).use { db ->
                val wurzeln = BibliothekDb(db).wurzeln()
                val cover = CoverAblage(einst.stateDir, einst.cacheDir)
                val abweichungen = anwenden(daten, db, wurzeln, cover, ort.coverKopie, uhr) { schritt ->
                    letzter = schritt
                    nachSchritt(schritt)
                } + vergleichen(daten, db, wurzeln)
                val kdb = KontenDb(db)
                berichtBauen(daten, db, echt = true, erstellt = zeit, abweichungen = abweichungen) to
                    daten.benutzer.map { it.id }.filter { kdb.nachId(it) != null }
            }
            if (bericht.blockiert) throw BlockiertImLauf()
            letzter = "protokoll"
            vorher.laufSchreiben(Lauf(zeit, kopieSha, umgeschluesselt(bericht), konten))
            return bericht
        } catch (e: Throwable) {
            // Jeder Fehler, auch ein Error (OOM, StackOverflow, NotImplementedError), führt zurück.
            try {
                vorher.zurueck(liberDb)
            } catch (z: Throwable) {
                e.addSuppressed(z)
                throw UebernahmeFehler(
                    RUECKKEHR_GESCHEITERT.format(letzter, e.javaClass.simpleName, z.javaClass.simpleName, vorher.db, vorher.cover.fileName),
                    cause = e,
                )
            }
            // Erst nach gelungener Rückkehr: Der Vorher-Stand eines gescheiterten Laufs bleibt nicht liegen (F20).
            vorher.loeschen()
            // Ein Error geht nach der Rückkehr unverändert weiter; der Prozess soll ihn sehen.
            if (e !is Exception) throw e
            if (e is BlockiertImLauf) throw UebernahmeFehler(BLOCKIERT_IM_LAUF)
            // Nur Schritt und Fehlerart, nie die Meldung selbst: Sie könnte Pfade oder Werte enthalten (Review Focus 5).
            throw UebernahmeFehler(ABGEBROCHEN_TEXT.format(letzter, e.javaClass.simpleName), cause = e)
        }
    }
}

/** Der echte Lauf fand eine blockierende Abweichung, die der Probelauf nicht hatte (Fix-Welle M1). */
private class BlockiertImLauf : Exception()

/** Die Umschlüsselungen eines Berichts (alte Liber-ID → ABS-ID), wie [Lauf.umgeschluesselt] sie führt. */
private fun umgeschluesselt(bericht: UebernahmeBericht): Map<String, String> =
    bericht.abweichungen
        .filter { it.art == Art.UEBERNOMMEN && it.feld == "id" && it.liber != null && it.abs != null }
        .associate { it.liber!! to it.abs!! }

/**
 * Vorher-Stand eines echten Laufs im Übernahme-Ordner: `vorher-<stempel>.db`, `vorher-<stempel>-cover/` und
 * `lauf-<stempel>.json` (erst unfertig, nach Erfolg fertig). Die Rückkehr arbeitet mit Zwischenkopien im State-Ordner (selber Dateisystem,
 * atomares Umbenennen), der Vorher-Stand selbst bleibt dabei unberührt.
 */
private class VorherStand(ort: UebernahmeOrt, private val stateDir: Path, private val stempel: String) {
    val db: Path = ort.ordner.resolve("vorher-$stempel.db")
    val cover: Path = ort.ordner.resolve("vorher-$stempel-cover")
    private val lauf: Path = ort.ordner.resolve("lauf-$stempel.json")
    private val liveCover: Path = stateDir.resolve("cover")

    /** Legt DB- und Cover-Kopie an; gibt es den Stempel schon, bricht er ab, bevor etwas geschrieben ist. */
    fun anlegen(liberDb: Path) {
        if (Files.exists(db, LinkOption.NOFOLLOW_LINKS) || Files.exists(cover, LinkOption.NOFOLLOW_LINKS) ||
            Files.exists(lauf, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw UebernahmeFehler(VORHER_DA.format(stempel))
        }
        try {
            wegwerfkopie(liberDb, db)
            baumKopieren(liveCover, cover)
        } catch (e: Exception) {
            loeschen()
            throw e
        }
    }

    /** Schreibt das Protokoll über eine Zwischendatei, damit nie ein halbes `lauf-*.json` liegt. */
    fun laufSchreiben(l: Lauf) {
        val tmp = lauf.resolveSibling(".${lauf.fileName}.tmp")
        Files.writeString(tmp, LAUF_JSON.encodeToString(Lauf.serializer(), l))
        Files.move(tmp, lauf, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /**
     * Stellt `liber.db` und `cover/` wieder her. Alle Verbindungen sind zu. Zuerst `-wal`/`-shm`/`-journal` weg
     * (ein liegengebliebenes WAL gehörte zur alten Datei und würde sonst auf die Kopie angewendet), dann die
     * Zwischenkopie atomar über `liber.db`. Die Cover-Ablage tauscht den ganzen Ordner.
     */
    fun zurueck(liberDb: Path) {
        val dbZwischen = stateDir.resolve(".zurueck-$stempel.db")
        Files.copy(db, dbZwischen, StandardCopyOption.REPLACE_EXISTING)
        for (endung in listOf("-wal", "-shm", "-journal")) Files.deleteIfExists(liberDb.resolveSibling(liberDb.fileName.toString() + endung))
        Files.move(dbZwischen, liberDb, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

        val coverZwischen = stateDir.resolve(".zurueck-$stempel-cover")
        val coverWeg = stateDir.resolve(".weg-$stempel-cover")
        coverZwischen.toFile().deleteRecursively()
        baumKopieren(cover, coverZwischen)
        if (Files.exists(liveCover, LinkOption.NOFOLLOW_LINKS)) Files.move(liveCover, coverWeg, StandardCopyOption.ATOMIC_MOVE)
        Files.move(coverZwischen, liveCover, StandardCopyOption.ATOMIC_MOVE)
        coverWeg.toFile().deleteRecursively()
        Files.deleteIfExists(lauf)
    }

    fun loeschen() {
        for (endung in listOf("", "-wal", "-shm", "-journal")) Files.deleteIfExists(db.resolveSibling(db.fileName.toString() + endung))
        cover.toFile().deleteRecursively()
        Files.deleteIfExists(lauf)
    }
}

/**
 * Kopiert den Ordner [quelle] samt Inhalt nach [ziel] (das es noch nicht gibt), ohne Links zu folgen; Symlinks
 * kommen nicht mit (die Cover-Ablage hat keine). Fehlt [quelle], entsteht ein leerer Ordner.
 */
private fun baumKopieren(quelle: Path, ziel: Path) {
    Files.createDirectory(ziel)
    if (!Files.isDirectory(quelle, LinkOption.NOFOLLOW_LINKS)) return
    Files.walk(quelle).use { s ->
        for (p in s) {
            if (p == quelle) continue
            val z = ziel.resolve(quelle.relativize(p).toString())
            when {
                Files.isSymbolicLink(p) -> Unit
                Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) -> Files.createDirectory(z)
                Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) ->
                    Files.copy(p, z, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
            }
        }
    }
}

private fun sha256(datei: Path): String {
    val md = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(datei).use { ein ->
        val puffer = ByteArray(64 * 1024)
        while (true) {
            val n = ein.read(puffer)
            if (n < 0) break
            md.update(puffer, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
