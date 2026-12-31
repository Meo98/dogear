package app.liber.server.uebernahme

import app.liber.server.Dienstsperre
import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.NativeDienst
import app.liber.server.bibliothek.scan.ScanBericht
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.io.PrintStream
import java.nio.file.Files

/** Exit-Codes des Unterbefehls `uebernahme`. */
object Ausgang {
    const val OK = 0

    /** Blockierende Abweichung, unsichere oder fehlende Kopie, Fehler im Lauf. */
    const val ABWEICHUNG = 1

    /** Falscher Aufruf (Hilfetext). */
    const val AUFRUF = 2

    /** Der Server hält `liber.sperre`. */
    const val SERVER_LAEUFT = 3
}

const val SERVER_LAEUFT_TEXT = "Liber-Server läuft – zuerst «systemctl stop liber»"
const val KOPIE_FEHLT = "Keine ABS-Kopie unter %s – zuerst «sudo liber-uebernahme-kopie»"
const val KOPIE_UNSICHER = "ABS-Kopie liegt nicht sicher: %s"
const val BLOCKIERT_TEXT = "Übernahme verweigert: blockierende Abweichungen (siehe Bericht)"
const val KEIN_LAUF = "Kein früherer Lauf – nichts zurückzunehmen"

/** Meldung für jeden anderen Fehler (Fix-Welle M2): nur die Fehlerart, nie Meldung, Pfad oder Stacktrace. */
internal const val UNERWARTET_TEXT = "Übernahme-Werkzeug abgebrochen (%s)"

/** Ausgabe von `--sperre-pruefen`, wenn die Dienstsperre frei ist (Fix-Welle I2). */
internal const val SPERRE_FREI = "Liber-Server läuft nicht: Sperre frei (nichts gelesen, nichts geschrieben)"

/** Satz, den `--hilfe` und das README wörtlich tragen (Global Constraints). */
internal const val KOPIE_WARNUNG =
    "Die Kopie enthält Passwort-Hashes und Tokens: nie ins Repo, nie in Syncthing, " +
        "nach dem Umschalten mit --aufraeumen löschen."

/**
 * Erwarteter Abbruch des Werkzeugs: [uebernahmeBefehl] schreibt die Meldung auf stderr und endet mit [ausgang].
 * Die Meldung nennt nie Hashes, Tokens oder fremde Pfade (höchstens den festen eigenen Ort, F17).
 */
class UebernahmeFehler(meldung: String, val ausgang: Int = Ausgang.ABWEICHUNG, cause: Throwable? = null) : Exception(meldung, cause)

/**
 * Unterbefehl `liber-server uebernahme …` (Entscheid 1): Übernahme von Konten, Metadaten und Fortschritt aus einer
 * Kopie der ABS-Datenbank. Der Bericht geht auf [aus], Fehlermeldungen auf [fehler]. Gibt den Exit-Code zurück.
 */
fun uebernahmeBefehl(
    args: List<String>,
    einst: Einstellungen,
    aus: PrintStream,
    uhr: () -> Long = System::currentTimeMillis,
    fehler: PrintStream = System.err,
): Int {
    val ort = UebernahmeOrt(einst.stateDir)
    return try {
        when (args) {
            listOf("--hilfe") -> {
                hilfe(aus, ort)
                Ausgang.OK
            }
            listOf("--neu-lesen") -> neuLesen(einst, aus)
            listOf("--sperre-pruefen") -> {
                // Rauchtest des Exit-Codes (Fix-Welle I2): nur die Sperre, sonst nichts; harmlos auch bei gestopptem Server.
                Dienstsperre.nehmen(einst.stateDir)?.close() ?: throw UebernahmeFehler(SERVER_LAEUFT_TEXT, Ausgang.SERVER_LAEUFT)
                aus.println(SPERRE_FREI)
                Ausgang.OK
            }
            listOf("--probe"), listOf("--probe", "--json"), listOf("--json", "--probe") -> {
                val bericht = probe(ort, einst, uhr)
                aus.println(if ("--json" in args) bericht.alsJson() else bericht.alsText())
                if (bericht.blockiert) Ausgang.ABWEICHUNG else Ausgang.OK
            }
            listOf("--echt") -> {
                val bericht = echt(ort, einst, uhr)
                aus.println(bericht.alsText())
                if (bericht.blockiert) {
                    // Nur der Probelauf kann blockiert zurückkommen (nichts geschrieben, kein Vorher-Stand); blockiert
                    // erst der Lauf, wirft echt nach der Rückkehr (BLOCKIERT_IM_LAUF, Fix-Welle M1).
                    fehler.println(BLOCKIERT_TEXT)
                    Ausgang.ABWEICHUNG
                } else {
                    Ausgang.OK
                }
            }
            listOf("--zurueck") -> {
                aus.println(zurueck(ort, einst, uhr).alsText())
                Ausgang.OK
            }
            listOf("--aufraeumen") -> {
                // Auch das Aufräumen nur bei gestopptem Server: kein Werkzeug-Schritt läuft neben dem Dienst.
                val sperre = Dienstsperre.nehmen(einst.stateDir) ?: throw UebernahmeFehler(SERVER_LAEUFT_TEXT, Ausgang.SERVER_LAEUFT)
                val weg = sperre.use { aufraeumen(ort) }
                // Nur Namen im Übernahme-Ordner, keine absoluten Pfade (Review Focus 5).
                if (weg.isEmpty()) aus.println("Nichts zu löschen: keine ABS-Kopie mehr da")
                for (p in weg) aus.println("Gelöscht: ${ort.ordner.fileName}/${ort.ordner.relativize(p)}")
                aus.println(AUFRAEUMEN_BLEIBT)
                Ausgang.OK
            }
            else -> {
                if (args.isNotEmpty()) fehler.println("Unbekannter Aufruf: ${args.joinToString(" ")}")
                hilfe(aus, ort)
                Ausgang.AUFRUF
            }
        }
    } catch (e: UebernahmeFehler) {
        fehler.println(e.message)
        e.ausgang
    } catch (e: Exception) {
        // Jeder andere Fehler: nur die Fehlerart, nie Meldung oder Stacktrace (sie können absolute Pfade oder Werte
        // enthalten, Review Focus 5).
        fehler.println(UNERWARTET_TEXT.format(e.javaClass.simpleName))
        Ausgang.ABWEICHUNG
    }
}

/**
 * `--neu-lesen` (Task 2): liest jedes Buch in `liber.db` einmal neu, damit die Namensaufteilung aus Etappe 2 vor dem
 * Vergleich überall gilt. Nimmt die [Dienstsperre] (sonst [Ausgang.SERVER_LAEUFT]), startet weder Watcher noch Zeitplan
 * und legt keine neuen Bücher an: Die [AbsIdQuelle] wirft, neue Kandidaten warten (`wartet_auf_abs`, F18) und der
 * Server nimmt sie später auf. Gibt den Bericht ohne Pfade aus; [Ausgang.ABWEICHUNG], wenn Bücher ungültig sind.
 */
private fun neuLesen(einst: Einstellungen, aus: PrintStream): Int {
    val sperre = Dienstsperre.nehmen(einst.stateDir) ?: throw UebernahmeFehler(SERVER_LAEUFT_TEXT, Ausgang.SERVER_LAEUFT)
    return sperre.use {
        val dbPfad = einst.stateDir.resolve("liber.db")
        // Nie eine leere liber.db anlegen: ohne Datenbank gibt es nichts neu zu lesen.
        if (!Files.isRegularFile(dbPfad)) throw UebernahmeFehler("Keine liber.db unter ${einst.stateDir} – nichts neu zu lesen")
        AnfrageDb(dbPfad).use { anfragen ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val dienst = NativeDienst(
                BibliothekDb(anfragen), einst, scope,
                istAdmin = { false },
                absIds = AbsIdQuelle { throw IllegalStateException("Übernahme-Werkzeug legt keine neuen Bücher an") },
            )
            try {
                val bericht = runBlocking { dienst.scanner.allesNeuLesen() }
                aus.println(berichtText(bericht))
                if (bericht.ungueltig > 0) Ausgang.ABWEICHUNG else Ausgang.OK
            } finally {
                // Bricht auch geplante Nach-Teilscans im scope ab, bevor die Datenbank zugeht (F18).
                dienst.stoppen()
            }
        }
    }
}

/** Ein Bericht ohne Pfade (Review Focus 5): ausgelassene Wurzeln nur als Zahl. */
private fun berichtText(b: ScanBericht): String =
    "Neu gelesen: geändert ${b.geaendert}, verschoben ${b.verschoben}, unverändert ${b.unveraendert}, " +
        "ungültig ${b.ungueltig}, fehlt ${b.fehlt}, neu ${b.neu}, zurückgestellt ${b.zurueckgestellt}, " +
        "Wurzeln ausgelassen ${b.uebersprungen.size}"

private fun hilfe(aus: PrintStream, ort: UebernahmeOrt) {
    aus.println(
        """
        |Aufruf: liber-server uebernahme <option>
        |
        |Übernimmt Konten, Metadaten und Fortschritt aus einer Kopie der ABS-Datenbank in liber.db.
        |Die Kopie liegt nur am festen Ort ${ort.kopie}
        |(Ordner 0700, kein Symlink, nicht in einem Syncthing-Ordner); «sudo liber-uebernahme-kopie» legt sie an.
        |$KOPIE_WARNUNG
        |ABS wird nie beschrieben.
        |
        |  --probe [--json]  Probelauf auf einer Wegwerfkopie, schreibt nichts, gibt den Bericht aus
        |  --echt            Übernahme in liber.db (nur bei gestopptem Server)
        |  --zurueck         Konten und Fortschritt in liber.db auf den Stand vor der Übernahme
        |                    (nur bei gestopptem Server; legt zuerst vor-zurueck-<zeit>.db an)
        |                    $ZURUECK_NUR_LISTE
        |  --aufraeumen      ABS-Kopie und Cover-Kopie löschen (nur bei gestopptem Server)
        |                    $AUFRAEUMEN_BLEIBT
        |  --neu-lesen       alle Bücher einmal neu lesen (nur bei gestopptem Server)
        |  --sperre-pruefen  nur prüfen, ob der Server läuft (Exit ${Ausgang.SERVER_LAEUFT}) oder nicht (Exit ${Ausgang.OK}); ändert nichts
        |  --hilfe           diese Hilfe
        |
        |Exit: ${Ausgang.OK} ok, ${Ausgang.ABWEICHUNG} Abweichung/Fehler, ${Ausgang.AUFRUF} falscher Aufruf, ${Ausgang.SERVER_LAEUFT} Server läuft
        """.trimMargin(),
    )
}
