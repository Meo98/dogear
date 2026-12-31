package app.liber.server.uebernahme

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.konten.KontenDb
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

internal const val KEINE_LIBER_DB = "Keine liber.db unter %s – nichts zu vergleichen"

/**
 * Probelauf (Entscheid 4): derselbe Ablauf [anwenden] wie im echten Lauf, aber auf einer Wegwerfkopie von
 * `liber.db` (`VACUUM INTO <uebernahme>/.probe-<zeit>.db`, siehe [wegwerfkopie]: eine gewöhnliche Verbindung, die
 * nur diese Anweisung ausführt; eine nur lesende liesse bei gestopptem Server `-wal`/`-shm` liegen) mit einer eigenen
 * Cover-Ablage und einem eigenen Vorschau-Cache (`.probe-<zeit>-state/`, `.probe-<zeit>-cache/`, F6), danach
 * [vergleichen]. Alles Wegwerf wird im `finally` gelöscht. In `liber.db`, die echte Cover-Ablage, den Cache und die
 * ABS-Kopie schreibt er nichts; er läuft auch neben dem Server (keine Dienstsperre). Gibt den Bericht zurück.
 * [gelesen] sind die schon gelesenen Daten der Kopie ([echt] liest sie nur einmal, Fix-Welle M1); ohne sie liest
 * er die Kopie selbst.
 */
fun probe(ort: UebernahmeOrt, einst: Einstellungen, uhr: () -> Long, gelesen: AbsKopieDaten? = null): UebernahmeBericht {
    val kopie = ort.pruefen()
    val liberDb = einst.stateDir.resolve("liber.db")
    if (!Files.isRegularFile(liberDb)) throw UebernahmeFehler(KEINE_LIBER_DB.format(einst.stateDir))
    val daten = gelesen ?: AbsKopie(kopie).use { it.lesen() }
    val zeit = uhr()
    val wegDb = ort.ordner.resolve(".probe-$zeit.db")
    val wegState = ort.ordner.resolve(".probe-$zeit-state")
    val wegCache = ort.ordner.resolve(".probe-$zeit-cache")
    try {
        wegwerfkopie(liberDb, wegDb)
        return AnfrageDb(wegDb).use { db ->
            val wurzeln = BibliothekDb(db).wurzeln()
            val abweichungen = anwenden(daten, db, wurzeln, CoverAblage(wegState, wegCache), ort.coverKopie, uhr) +
                vergleichen(daten, db, wurzeln)
            berichtBauen(daten, db, echt = false, erstellt = zeit, abweichungen = abweichungen)
        }
    } finally {
        for (endung in listOf("", "-wal", "-shm", "-journal")) Files.deleteIfExists(wegDb.resolveSibling(wegDb.fileName.toString() + endung))
        wegState.toFile().deleteRecursively()
        wegCache.toFile().deleteRecursively()
    }
}

/**
 * Konsistente Kopie von [quelle] nach [ziel] (`VACUUM INTO`, eine Lesetransaktion): Der laufende Server darf daneben
 * schreiben, [quelle] bleibt unverändert. Die Verbindung führt nur diese eine Anweisung aus. Sie ist absichtlich
 * nicht `SQLITE_OPEN_READONLY`: Eine nur lesende Verbindung legt bei gestopptem Server `-wal`/`-shm` an und lässt sie
 * liegen, weil sie sie nicht aufräumen darf; diese hier räumt sie als letzte Verbindung wieder weg (bei leerem WAL ohne
 * Schreiben in `liber.db`). `query_only` geht nicht, es verbietet auch `VACUUM INTO`.
 */
internal fun wegwerfkopie(quelle: Path, ziel: Path) {
    DriverManager.getConnection("jdbc:sqlite:${quelle.toAbsolutePath()}").use { c ->
        c.prepareStatement("VACUUM INTO ?").use { ps ->
            ps.setString(1, ziel.toAbsolutePath().toString())
            ps.execute()
        }
    }
}

/**
 * Bericht zum Stand von [db] nach [anwenden] (für Probelauf und echten Lauf): Zahlen aus der Datenbank,
 * `umgeschluesselt` aus den Zeilen `id`, `weiterGleich`, wenn [vergleichen] keine Zeile `weiter` fand.
 */
internal fun berichtBauen(
    daten: AbsKopieDaten,
    db: AnfrageDb,
    echt: Boolean,
    erstellt: Long,
    abweichungen: List<Abweichung>,
): UebernahmeBericht {
    val bib = BibliothekDb(db)
    val konten = KontenDb(db)
    val fdb = FortschrittDb(db)
    val ids = bib.zeilen().mapTo(HashSet()) { it.buch.id }
    return UebernahmeBericht(
        erstellt = erstellt,
        echt = echt,
        buecherAbs = daten.buecher.size,
        buecherLiber = ids.size,
        zugeordnet = daten.buecher.count { it.id in ids },
        umgeschluesselt = abweichungen.count { it.art == Art.UEBERNOMMEN && it.feld == "id" },
        benutzer = daten.benutzer.count { konten.nachId(it.id) != null },
        fortschritte = daten.fortschritte.count { it.buch in ids && fdb.von(it.benutzer, it.buch) != null },
        weiterGleich = abweichungen.none { it.feld == "weiter" },
        abweichungen = abweichungen,
    )
}
