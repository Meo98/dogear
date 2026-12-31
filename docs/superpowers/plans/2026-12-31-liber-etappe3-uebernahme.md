# Liber ohne ABS, Etappe 3 – Übernahme und Abschalten – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ein Werkzeug `liber-uebernahme` übernimmt Konten, Fortschritt, Metadaten, Cover und Spurfolge aus einer Kopie der ABS-Datenbank in `liber.db` (Probelauf, echter Lauf, `--zurueck`, `--aufraeumen`, `--neu-lesen`). Dazu kommen eine tägliche Sicherung und eine Prüfliste, nach der der Betreiber umschaltet. Erst nach dem Rückfallfenster und der Freigabe des Betreibers verschwinden ABS-Code, ABS-Knopf und ABS-Dienst.

**Architecture:** Das Werkzeug ist ein Unterbefehl des Server-Programms (`liber-server uebernahme …`, Paket `app.liber.server.uebernahme`). Es liest die ABS-Kopie nur über `immutable=1` und schreibt über die vorhandenen DB-Klassen (`KontenDb`, `FortschrittDb`, `BibliothekDb`, `CoverAblage`). Der Probelauf ist derselbe Ablauf auf einer Wegwerfkopie von `liber.db`; der echte Lauf legt vorher einen Stand an und kehrt bei einem Fehler zu ihm zurück. Die Sicherung ist ein kleines Shell-Paket im Flake mit eigenem Nix-Check. `liber.nix` bekommt einen einzigen Schalter `eigen`.

**Tech Stack:** Wie 0.10.0 (Kotlin 2.1, Ktor 3.0.3, sqlite-jdbc 3.55.0.0, Password4j 1.8.4, Svelte 5, Compose). Neu ist nur `writeShellApplication` mit `sqlite` für die Sicherung, keine neue JVM-Abhängigkeit.

**Spec:** `docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md`: Etappen Punkt 3, «Übernahme aus ABS», «Parallelphase, Umschalten, Rückfall», «Prüfliste», «Betrieb», «Risiken», «Entscheide nach der Builder-Prüfung». Dazu `docs/superpowers/notizen/2026-12-29-etappe2-abschluss.md` (Voraussetzungen) und `docs/superpowers/notizen/2026-12-28-etappe1-schatten.md`. ABS-Schema: Quelle 2.38.0, `server/models/*.js` (lokal unter `/nix/store/*-audiobookshelf-2.38.0/lib/node_modules/audiobookshelf/dist-server/server/models/`).

## Entscheide (Claude, vom Betreiber prüfbar)

1. **Ort des Werkzeugs:** Es ist ein Unterbefehl `uebernahme` im Server-Programm, kein eigenes Gradle-`main` und keine eigene Nix-App. Gründe: Es nutzt dasselbe JDK, dieselben Wrapper (`FFPROBE` und `UNRAR` für `--neu-lesen`), dasselbe `Einstellungen.ausUmgebung` und dieselben DB-Klassen; Gradle und Nix brauchen keine zweite Startdatei. `liber.nix` stellt den Befehl als `liber-uebernahme` bereit (Task 8). Im Abschalten-Block fällt er mit einem `when`-Zweig und einem Paket weg.
2. **Kopie nur am festen Ort:** Das Werkzeug liest die Kopie nur aus `<STATE_DIR>/uebernahme/absdatabase.sqlite`, nimmt keinen Pfad als Argument und öffnet sie mit `immutable=1`. So kann es nie die Live-DB von ABS oder einen Syncthing-Ordner lesen. Der Ordner muss 0700 sein und dem aufrufenden Benutzer gehören. Er darf kein Symlink sein, nicht unter `/home` oder `/var/lib/audiobookshelf` liegen, und kein Vorfahr darf `.stfolder` enthalten. Die Kopie zieht ein Root-Skript `liber-uebernahme-kopie` aus `liber.nix` (`sqlite3 -readonly … ".backup …"` und die Cover aus `metadata/items/<id>/`). Ein ABS-HTTP-Aufruf findet nie statt.
3. **Server muss stehen:** Server und Werkzeug nehmen eine Dateisperre `<STATE_DIR>/liber.sperre` (`FileChannel.tryLock`). `--echt`, `--zurueck` und `--neu-lesen` brechen ab, wenn der Server läuft (Exit 3). `--probe` und `--aufraeumen` laufen auch neben dem Server: `--probe` liest `liber.db` nur über `VACUUM INTO` in eine Wegwerfkopie.
4. **Probelauf = echter Lauf auf einer Wegwerfkopie.** Der Probelauf schreibt `VACUUM INTO <uebernahme>/.probe-<zeit>.db` und nutzt eine Cover-Ablage in `<uebernahme>/.probe-<zeit>-state/`. Er wendet denselben Ablauf `anwenden` an, vergleicht danach und löscht beides im `finally`. In `liber.db`, in die Cover-Ablage und in die ABS-Kopie schreibt er nichts. Den Bericht gibt er nur aus: Text auf stdout, mit `--json` als JSON.
5. **Benutzer:** Benutzer werden über die ABS-ID zugeordnet. Die Liber-ID ist die ABS-UUID, der Name ist der ABS-`username` wie gespeichert (nach NFC und Trim, wie `KontenDb.anlegen`). Ein anderer Liber-Benutzer mit gleichem `name_klein` blockiert. Typen: `root`/`admin` → ADMIN, `user` → NORMAL mit `permissions.update/delete/upload`, `guest` → NORMAL ohne Rechte. `isActive` wird übernommen, ebenso `pash` als `pw_hash` (bcrypt, das Neu-Hashen geschieht beim ersten Login, Etappe 2). Ein leeres oder ungültiges `pash` blockiert («in ABS zuerst ein Passwort setzen»). Bei einem zweiten Lauf bleibt ein Liber-Hash `$argon2id$` stehen, weil er jünger ist. Danach muss mindestens ein aktiver Admin bestehen, sonst blockiert es.
6. **Tokens werden nicht übernommen** (wie in der Spec). Die Spalte `users.token` wird nie gelesen (Test: Die Fixture ohne diese Spalte läuft). Begründung: Es gibt genau ein Konto. Einmal neu anmelden ist billiger als ein unbefristetes JWT, das in einer Kopie gelegen hat. Die App führt bei 401 zur Anmeldung und behält Downloads und offene Stände; Task 6 weist das nach.
7. **Bücher:** Zuerst wird `libraryItems.id == buch.id` zugeordnet (Etappe 1 hat die ABS-IDs übernommen). Danach eindeutig über den Pfad (ABS `path` gegen Wurzel + `relpfad`, `pfadSchluessel`), dann über `ino`, beides nur unter noch nicht zugeordneten Zeilen. Trägt der Treffer eine andere ID, schlüsselt der Lauf auf die ABS-ID um (`BibliothekDb.umschluesseln` + `CoverAblage.umbenennen`, wie der Scanner in I1). Hat die alte ID lokalen Fortschritt, blockiert es. Ein ABS-Buch ohne Treffer in Liber blockiert. Ein Liber-Buch ohne ABS-Gegenstück ist nur ein Hinweis. Podcasts und `mediaItemType != 'book'` werden übergangen.
8. **Metadaten:** Nicht leere ABS-Felder überschreiben Liber und kommen in `von_hand`. Das gilt für Titel, Untertitel, Autoren (`bookAuthors` nach `createdAt`), Sprecher (`narrators`), Reihen (`bookSeries` nach `createdAt`, `sequence`), Beschreibung (HTML → `beschreibungHtml`, Text über `beschreibungText`), ISBN, ASIN, Sprache, Verlag, Jahr (`publishedYear`), Genres und Tags. Die Namen kommen nur aus den `Feld`-Konstanten des Scanners. Leere ABS-Felder bleiben beim Scanner und werden nicht gesperrt, damit nichts gelöscht wird, das niemand von Hand gesetzt hat.
9. **Cover:** Hat ABS ein `coverPath` und liegt die Datei in der Kopie unter `<uebernahme>/cover/<itemId>/<dateiname>` (oder lesbar unter einer Medienwurzel), wird sie mit `CoverAblage.speichern(id, bytes, quelle = "abs")` abgelegt und `Feld.COVER` gesperrt. Andere Originale bleiben liegen. Fehlt die Datei, gibt es einen Hinweis.
10. **Spurfolge:** Die App hat unter ABS `media.tracks.mapIndexed` gespeichert. Der App-Index ist also die Position in `books.audioFiles` ohne `exclude`, in Array-Reihenfolge. ABS hält das Array nach `index` sortiert; weicht die Array-Folge davon ab, gibt der Bericht einen Hinweis. Liber-Spuren werden über `ino` (sonst `metadata.relPath`) zugeordnet. Weicht die Folge ab, schreibt der Lauf die Spuren in ABS-Folge (`idx` = ABS-Position, `start` neu aufsummiert) und übernimmt die ABS-Kapitel (`books.chapters`). Ruling 8 des Scanners behält diese Spuren, solange die Audiodateien gleich bleiben. Eine andere Spuranzahl blockiert.
11. **Fortschritt:** `mediaProgresses` wird über `extraData.libraryItemId` zugeordnet, sonst über `libraryItems.mediaId = mediaItemId`. Felder: `sekunden = currentTime`, `dauer = duration`, `anteil = ebookProgress` wenn > 0, sonst `extraData.progress`, `locator = ebookLocation`, `fertig = isFinished`, `fertig_am = finishedAt`, `begonnen = createdAt`, `aktualisiert = updatedAt`. Zeiten im Sequelize-Text werden zu ms UTC. Bei einem Konflikt gewinnt der neuere Stand (`updatedAt` gegen `aktualisiert`), bei Gleichstand ABS. Bleibt Liber stehen, sagt das der Bericht (`BEHALTEN`). `hideFromContinueListening` wird nicht übernommen, ein ausgeblendetes, unfertiges Buch ist ein Hinweis.
12. **Bericht:** Für jede Abweichung gibt es eine von vier Arten.
    - `BLOCKIERT`: `--echt` verweigert, Exit 1.
    - `UEBERNOMMEN`: ABS-Wert geschrieben.
    - `BEHALTEN`: Liber-Wert bleibt.
    - `HINWEIS`: Dauer, Spurdauer > 0,5 s, Kapitel, Format, fehlendes Cover, nur in Liber, ausgeblendet oder ein Unterschied in «Weiter».

    Verglichen wird wie im Spec-Punkt «Bericht». «Weiter» vergleicht die ABS-Liste aus der Kopie (`!isFinished && !hideFromContinueListening && (currentTime > 0 || ebookProgress > 0)`, nach `updatedAt` absteigend) mit Libers Regel. Im Bericht stehen nur «Wurzelname/relpfad», Titel, Benutzernamen und Werte, nie Hashes, Tokens oder absolute Pfade.
13. **Echter Lauf:**
    - Zuerst `VACUUM INTO <uebernahme>/vorher-<zeit>.db`.
    - Dann `anwenden` auf die echte DB und ein Protokoll `lauf-<zeit>.json` (Zeit, sha256 der Kopie, Umschlüsselungen).
    - Wirft ein Schritt, ersetzt das Werkzeug `liber.db` durch den Vorher-Stand (Verbindung zu, `-wal`/`-shm` weg) und endet mit 1.
    - Der Lauf ist wiederholbar. Ein zweiter Lauf mit derselben Kopie ändert nichts, auch `geaendert` nicht.
14. **`--zurueck`** fasst ABS nie an, es gibt im Paket keinen HTTP-Client. Ablauf:
    - Es nimmt den jüngsten `vorher-*.db` und schreibt zuerst `vor-zurueck-<zeit>.db`.
    - Dann gibt es einen Bericht aus, was im Fenster in Liber entstanden ist: Fortschritt mit `aktualisiert` > Laufzeit (Titel, Anteil, Sekunden, fertig), zum Übertragen von Hand in ABS; neue Bücher (Anfragen und Downloads dazu «neu verknüpfen/neu laden»); neue oder geänderte Konten.
    - In einer Transaktion setzt es `benutzer`, `token` und `fortschritt` auf den Vorher-Stand zurück (ATTACH; `web_sitzung` folgt über die Kaskade).
    - Buch-Metadaten, Spurfolge, Cover und Umschlüsselungen bleiben, weil sie ABS-Daten sind und in jeder Betriebsart stimmen; der Bericht sagt das.

    **Abweichung von der Spec:** Die Spec schreibt den Fortschritt per ABS-API zurück. Der Auftrag verbietet schreibende ABS-Aufrufe, darum gibt es nur die Liste. Bei einem Benutzer und wenigen Einträgen reicht das. Der Betreiber kann das ändern (siehe offene Punkte).
15. **`--aufraeumen`** löscht `absdatabase.sqlite` samt `-wal`/`-shm`/`-journal` und `cover/`. Berichte, `lauf-*`, `vorher-*` und `vor-zurueck-*` bleiben bis zum Abschalten, weil sie keine ABS-Hashes enthalten. Ein zweiter Lauf tut nichts und endet mit 0.
16. **`--neu-lesen`** erfüllt die Voraussetzung «einmal alles neu lesen». `Scanner.allesNeuLesen()` extrahiert jedes vorhandene Buch neu und respektiert `von_hand`. Das Werkzeug gibt ihm eine `AbsIdQuelle`, die immer wirft; der Scanner legt dann keine neuen Bücher an, das bleibt dem Server.
17. **Sicherung:** Das Shell-Paket `liber-sicherung <state> <ziel> [behalten]` (Vorgabe 14) gehört ins Flake und hat einen Nix-Check. Der systemd-Timer steht in `liber.nix`: täglich 04:15, nach dem Vollscan um 03:30, `Persistent`. Ablauf: `VACUUM INTO`, `PRAGMA integrity_check` muss `ok` sein, `cover/` (nur Originale) kopieren, atomar von `.<stempel>.teil` auf `<stempel>` umbenennen, ältere als die 14 jüngsten löschen. Das Ziel ist `/var/backup/liber` (0700, liber), nie in Syncthing. Gründe: Die Sicherung hängt nicht von der Liber-Version ab und läuft auch neben dem Server. Die Wiederherstellung steht als Ablauf in der Prüfliste und wird einmal an der Prüfinstanz geprobt.
18. **`liber.nix`:** `let eigen = false;` ist der einzige Umschalter. Bei `true` gilt `LIBER_KONTEN = "eigen"`, statt `ReadOnlyPaths` gibt es `ReadWritePaths` für die beiden Medienwurzeln, und `audiobookshelf.wantedBy = mkForce []` (ABS bleibt installiert, startet nicht). Immer gesetzt sind `AUDIBLE_REGION = "de"`, die Sicherung, `liber-uebernahme` (über `systemd-run --uid=liber --pipe --wait --collect` mit derselben Umgebung und `ProtectSystem=strict`, `ReadOnlyPaths=/srv/medien`) und `liber-uebernahme-kopie`. Agents ändern nixos-config nur in einem Wegwerf-Worktree und liefern einen Patch. Anwenden, `fr` und den Commit macht der Betreiber.
19. **X-Forwarded-For** (Voraussetzung und aufgeschobene Kleinigkeit Task 4): Der letzte Eintrag zählt nur als IP-Literal. Einmal je Start loggt der Server INFO «IP aus X-Forwarded-For» oder WARN «Loopback ohne X-Forwarded-For: alle Anfragen teilen einen IP-Zähler». Die Prüfliste prüft das nach dem Umschalten im Log.
20. **Abschalten** (Tasks 10–12) bekommt eine eigene Version 0.12.0. Sind dann noch `LIBER_BACKEND`/`LIBER_KONTEN` gesetzt, gilt: `nativ`/`eigen` gibt eine WARN «überflüssig», `abs` bricht den Start ab («Rückfall auf ABS gibt es ab 0.12.0 nicht mehr»). `ABS_*`-Variablen geben eine WARN und wirken nicht.

## Global Constraints

- Alles aus Etappe 1, Etappe 2 und Teil 1–7 gilt weiter: Oberfläche, Kommentare, Logs und Berichte deutsch, Schweizer Schreibung (ss). Buch-IDs werden mit `BuchIdPruefen` geprüft.
- **Öffentliches Repo:** keine persönlichen Daten. Verboten sind Geräte-Seriennummern, private IPs (nur `127.0.0.1` und Dokubereiche `192.0.2.x`, `2001:db8::/32`), Hostnamen, Tailnet-Namen, E-Mail-Adressen, echte Vornamen in Testdaten und private Buchtitel. Testkonten heissen `leser1`, `Leser1`, `admin1`, Testpasswörter `geheim-leser1`. Die Doku nutzt Platzhalter `<host>`.
- **Geheimnisse nur zur Laufzeit.** Die ABS-Kopie enthält Passwort-Hashes und Tokens. Sie kommt nie ins Repo und nie in einen Syncthing-Ordner (`~/Dokumente`!) und wird nach dem Umschalten gelöscht (`--aufraeumen`). README und `--hilfe` sagen das wörtlich. Tests nutzen nur synthetische Fixture-DBs (`AbsFixture`).
- **Tests** schreiben nur in eigene Temp-Ordner, nie nach `/srv/medien`. Sie rufen weder das echte ABS noch Shelfmark noch einen Anbieter auf (nur `MockEngine` und Fixtures) und senden nie eine ändernde Anfrage an ein ABS.
- **Gate «kein ABS-Zugriff»:** `rg -n "io.ktor.client|AbsClient|13378|audiobookshelf/config" server/src/main/kotlin/app/liber/server/uebernahme` bleibt leer.
- **`--zurueck`** stellt Konten und Fortschritt in `liber.db` auf den Stand vor dem Lauf zurück, ohne ABS anzufassen (Entscheid 14).
- **Der Probelauf** (`--probe`) schreibt nichts in `liber.db`, in die Cover-Ablage oder in die Kopie und gibt den Bericht aus (Entscheid 4). Ein Test vergleicht dazu sha256 und Dateilisten.
- **Abschalten-Block:** Tasks 10–12 laufen erst nach ausdrücklicher Freigabe des Betreibers (Rückfallfenster 14 Tage vorbei, Prüfliste nach dem Umschalten grün). Der Ausführende **hält vor Task 10 an** und meldet sich.
- **Ausgehender User-Agent** ist generisch `Liber/<version>`, ohne Kennungen. Das Werkzeug selbst macht keine Netzaufrufe.
- **nixos-config:** Agents committen, pushen und aktivieren nie (`fr`, `nh os switch`). Sie bauen nur (`nixos-rebuild build`) in einem Wegwerf-Worktree, und zwar beide Hosts (`meo`, `meo-work`).
- **TDD mit Rot-Nachweis:** Jeder Task zeigt den roten Lauf. Vergleich und bcrypt-Prüfung brauchen den Rot-Nachweis der Spec (Übernahme 5).
- **Gate «abs unverändert»** (wie Etappe 2) bis Task 9: `git diff main --diff-filter=MD -- server/src/test | grep -E "^[-+]\s*assert"` bleibt leer.
- **Commits:** neue Dateien zuerst mit `git add <datei>`, dann `git commit -m "<Text>" -- <pfade des Tasks>`. Jede Nachricht endet mit `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Kein Push.
- **Exit-Codes** (`object Ausgang`): `OK = 0`, `ABWEICHUNG = 1`, `AUFRUF = 2`, `SERVER_LAEUFT = 3`.
- **Feste Texte** (`const val` in `uebernahme/Befehl.kt`):
  - `SERVER_LAEUFT_TEXT = "Liber-Server läuft – zuerst «systemctl stop liber»"`
  - `KOPIE_FEHLT = "Keine ABS-Kopie unter %s – zuerst «sudo liber-uebernahme-kopie»"`
  - `KOPIE_UNSICHER = "ABS-Kopie liegt nicht sicher: %s"`
  - `BLOCKIERT_TEXT = "Übernahme verweigert: blockierende Abweichungen (siehe Bericht)"`
  - `KEIN_LAUF = "Kein früherer Lauf – nichts zurückzunehmen"`
- **Pfadkürzel** in «Files»:
  - `S/` = `server/src/main/kotlin/app/liber/server/`, `T/` = `server/src/test/kotlin/app/liber/server/`
  - `A/` = `app/src/main/kotlin/app/liber/app/`, `AT/` = `app/src/test/kotlin/app/liber/app/`
- **Version:** am Ende von Task 9 `0.11.0` (App `versionCode = 12`), im Abschalten-Block `0.12.0` (`versionCode = 13`).

## Review Focus

1. **Spurfolge weicht ab** (ABS-Array `[2.mp3, 10.mp3]` gegen Libers natürliche Sortierung, oder ABS hat eine Datei per `exclude` ausgeschlossen). Erwartet: Nach dem Lauf liefert `/api/buch/{id}/spur/{i}` dieselbe Datei wie ABS an Position i, auch nach einem Rescan. Eine andere Anzahl blockiert. Test: Task 4 `spurFolgeNachAbsUeberstehtRescan`, Task 3 `ausgeschlosseneDateiZaehltNicht`.
2. **Gross-/Kleinschreibung des Namens** (ABS `Leser1`, Anmeldung mit `leser1`). Erwartet: Die Anmeldung gibt `benutzer = "Leser1"` zurück, der App-Konto-Schlüssel `<url>|Leser1` bleibt, und Downloads bleiben sichtbar. Test: Task 4 `anmeldenNachUebernahmeMitNamenWieAbs`.
3. **Werkzeug neben laufendem Server oder doppelt gestartet.** Erwartet: `--echt`/`--zurueck`/`--neu-lesen` brechen mit Exit 3 ab, und nichts ist geändert. Ein zweiter echter Lauf ändert nichts. Test: Task 4 `echtVerweigertBeiLaufendemServer`, `zweiterLaufAendertNichts`.
4. **Kopie am falschen Ort oder mit falschen Rechten** (Symlink auf die Live-DB von ABS, Ordner in einem Syncthing-Baum, 0755). Erwartet: Abbruch mit `KOPIE_UNSICHER`, nichts gelesen. Test: Task 1 `kopieAlsSymlinkAbgelehnt`, `kopieImSyncOrdnerAbgelehnt`, `ordnerNicht0700Abgelehnt`.
5. **Hashes oder Tokens im Bericht, Log oder Fehlertext** (Marker in `users.token`, bcrypt in `pash`). Erwartet: Weder stdout, `--json` noch Log enthalten `$2a$`, den Marker oder absolute Pfade. Test: Task 1 `tokenSpalteWirdNieGelesen`, Task 3 `berichtOhneHashUndToken`.

---

### Task 1: ABS-Kopie sicher lesen (Unterbefehl, Sperre, Ort, Leser)

**Files:**
- Modify: `S/Main.kt` (`fun main(args: Array<String>)`: `args.firstOrNull() == "uebernahme"` → `exitProcess(uebernahmeBefehl(args.drop(1), Einstellungen.ausUmgebung(System.getenv()), System.out))`; sonst Server wie bisher, zuerst `Dienstsperre.nehmen(einst.stateDir)` und bei null Abbruch mit «Liber läuft schon (liber.sperre)»; `serverTeileBauen` nimmt keine Sperre, Tests bauen mehrfach)
- Create: `S/Dienstsperre.kt`, `S/uebernahme/Befehl.kt`, `S/uebernahme/UebernahmeOrt.kt`, `S/uebernahme/AbsKopie.kt`
- Test: `T/DienstsperreTest.kt`, `T/uebernahme/UebernahmeOrtTest.kt`, `T/uebernahme/AbsKopieTest.kt`, Create `T/uebernahme/AbsFixture.kt`

**Interfaces:**
- Produces:
  - `class Dienstsperre : AutoCloseable` mit `companion object { const val DATEI = "liber.sperre"; fun nehmen(stateDir: Path): Dienstsperre? }`. Ist die Sperre besetzt (auch `OverlappingFileLockException` im selben Prozess), gibt es null.
  - `object Ausgang`, die festen Texte (Global Constraints) und `class UebernahmeFehler(meldung: String, val ausgang: Int = Ausgang.ABWEICHUNG) : Exception(meldung)`.
  - `fun uebernahmeBefehl(args: List<String>, einst: Einstellungen, aus: PrintStream, uhr: () -> Long = System::currentTimeMillis): Int`. Kennt `--probe [--json]`, `--echt`, `--zurueck`, `--aufraeumen`, `--neu-lesen`, `--hilfe`; die späteren Tasks hängen ihre Zweige an. Ohne Argument oder bei einem unbekannten gibt es den Hilfetext und `AUFRUF`. Der Hilfetext nennt den festen Ort und den Satz «Die Kopie enthält Passwort-Hashes und Tokens: nie ins Repo, nie in Syncthing, nach dem Umschalten mit --aufraeumen löschen.» `UebernahmeFehler` wird zu Meldung auf stderr und `ausgang`.
  - `class UebernahmeOrt(stateDir: Path)` mit `val ordner = stateDir/uebernahme`, `val kopie = ordner/absdatabase.sqlite`, `val coverKopie = ordner/cover` und `fun pruefen(verboten: List<Path> = listOf(Path("/home"), Path("/var/lib/audiobookshelf"))): Path`. `pruefen` prüft Entscheid 2 ohne Links zu folgen und wirft `UebernahmeFehler(KOPIE_FEHLT/KOPIE_UNSICHER)`.
  - `class AbsKopie(datei: Path) : AutoCloseable` (JDBC `jdbc:sqlite:file:<pfad>?immutable=1`, `SQLiteConfig.setReadOnly(true)`) mit `fun lesen(): AbsKopieDaten`.
  - Datenklassen in `AbsKopie.kt`:
    - `AbsKopieDaten(benutzer: List<AbsKopieBenutzer>, buecher: List<AbsKopieBuch>, fortschritte: List<AbsKopieFortschritt>)`
    - `AbsKopieBenutzer(id, name, pash: String?, typ: String, aktiv: Boolean, aendern: Boolean, loeschen: Boolean, hochladen: Boolean)`
    - `AbsKopieSpur(pos: Int, index: Int, relPfad: String, ino: Long?, dauer: Double)`
    - `AbsKopieBuch(id, pfad: String, ino: Long?, istDatei: Boolean, fehlt: Boolean, titel: String?, untertitel: String?, autoren: List<String>, sprecher: List<String>, reihen: List<Reihe>, beschreibungHtml: String?, isbn: String?, asin: String?, sprache: String?, verlag: String?, jahr: String?, genres: List<String>, tags: List<String>, dauer: Double?, spuren: List<AbsKopieSpur>, kapitel: List<KapitelZeile>, coverDatei: String?, erstellt: Long)`
    - `AbsKopieFortschritt(benutzer, buch, sekunden: Double?, dauer: Double?, anteil: Double, locator: String?, fertig: Boolean, fertigAm: Long?, begonnen: Long, aktualisiert: Long, ausgeblendet: Boolean)`
  - `internal fun sequelizeZeit(wert: Any?): Long?` nimmt Text `YYYY-MM-DD HH:MM:SS[.SSS] ±HH:MM` oder eine Zahl in ms.
  - Alle `SELECT`s nennen ihre Spalten ausdrücklich (nie `*`), `users.token` kommt nie vor.
  - `AbsFixture(datei: Path)` legt die Teilmenge der 2.38.0-Tabellen an: `users`, `libraries`, `libraryFolders`, `libraryItems`, `books`, `authors`, `bookAuthors`, `series`, `bookSeries`, `mediaProgresses`. Spaltennamen gegen `server/models/*.js` prüfen, samt `userId`, `libraryId`, `libraryFolderId`, `bookId`, `authorId`, `seriesId`, `createdAt`, `updatedAt` als Sequelize-Text. Methoden `benutzer(…)`, `buch(…)`, `fortschritt(…)` mit Vorgaben, Schalter `mitTokenSpalte: Boolean = true`. Der Testhash `$2a$08$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e` (= `geheim-leser1`, aus `PasswoerterTest`) ist eine Konstante.

- [ ] **Step 1: Tests schreiben**:
  - `DienstsperreTest`:
    - `zweiteSperreScheitert`: Ein zweites `nehmen` auf denselben Ordner gibt null.
    - `nachSchliessenFrei`: Nach `close()` gelingt `nehmen` wieder.
  - `UebernahmeOrtTest` (Temp-Ordner, `verboten` auf einen Temp-Pfad gesetzt):
    - `fehlendeKopieMeldet`: Meldung enthält «liber-uebernahme-kopie».
    - `ordnerNicht0700Abgelehnt`: 0750 wird abgelehnt.
    - `kopieAlsSymlinkAbgelehnt`: Eine Kopie, die auf eine Datei ausserhalb zeigt, wird abgelehnt.
    - `kopieImSyncOrdnerAbgelehnt`: Liegt `.stfolder` in einem Vorfahren, wird abgelehnt.
    - `unterVerbotenemPfadAbgelehnt`: Ein Pfad unter `verboten` wird abgelehnt.
    - `richtigerOrtGeht`: Der richtige Ort gibt den Pfad zur Kopie.
  - `AbsKopieTest`:
    - `benutzerUndRechte`: `root` mit `permissions` `{"update":true,"delete":true,"upload":true}` und `user` mit `{"update":true}` werden gelesen, `isActive` wird übernommen.
    - `buchMitAutorenReihenSpuren`: Zwei Autoren mit umgekehrtem `createdAt` kommen in `createdAt`-Folge. `audioFiles` `[{index:1,…b.mp3},{index:2,exclude:true,…},{index:3,…a.mp3}]` ergeben `spuren.map { it.pos to it.relPfad } == listOf(0 to "b.mp3", 1 to "a.mp3")`.
    - `fortschrittUeberExtraDataSonstMediaId`: Ohne `extraData.libraryItemId` wird über `libraryItems.mediaId` zugeordnet.
    - `anteilEbookVorProgress`: `ebookProgress = 0.4` ergibt 0.4. `ebookProgress = 0` mit `extraData.progress = 0.7` ergibt 0.7.
    - `podcastUebergangen`: `mediaItemType = 'podcastEpisode'` wird übergangen.
    - `zeitFormate`: `"2026-12-01 10:00:00.123 +00:00"` ergibt `Instant.parse("2026-12-01T10:00:00.123Z").toEpochMilli()`. `"… +01:00"` ergibt eine Stunde weniger. Die Form ohne ms und eine Zahl werden ebenfalls gelesen.
    - `tokenSpalteWirdNieGelesen`: `users.token = "TOKEN-MARKER-1"`. `lesen().toString()` enthält den Marker nicht, und die Fixture mit `mitTokenSpalte = false` liest gleich.
    - `kopieBleibtUnveraendert`: sha256 der Datei und Dateiliste des Ordners sind vor und nach `lesen()` gleich (kein `-wal`/`-shm`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*Dienstsperre*' --tests '*uebernahme*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie in den Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gates «kein ABS-Zugriff» und «abs unverändert» leer.
- [ ] **Step 5: Commit**: `git commit -m "Übernahme: Unterbefehl, Dienstsperre, fester Ort und Leser der ABS-Kopie" -- <pfade>`

### Task 2: `--neu-lesen` (alles neu lesen vor dem Vergleich)

**Files:**
- Modify: `S/bibliothek/scan/Scanner.kt`, `S/uebernahme/Befehl.kt`
- Test: Create `T/bibliothek/scan/AllesNeuLesenTest.kt`, `T/uebernahme/BefehlTest.kt`

**Interfaces:**
- Consumes: `Dienstsperre`, `uebernahmeBefehl` (Task 1), `NativeDienst`, `TestMedien`.
- Produces:
  - `suspend fun Scanner.allesNeuLesen(): ScanBericht`. Läuft wie `vollscan` unter derselben Sperre, behandelt aber jedes vorhandene Buch als geändert (Extraktion, `Speicherung.neuBerechnen`, `von_hand` und Ruling 8 der Spuren gelten weiter).
  - Zweig `--neu-lesen`: Er nimmt die Sperre (sonst `SERVER_LAEUFT`), baut `NativeDienst(db, einst, scope, istAdmin = { false }, absIds = AbsIdQuelle { throw IllegalStateException("Übernahme-Werkzeug legt keine neuen Bücher an") })` ohne `starten()`, ruft `allesNeuLesen()` auf und gibt den `ScanBericht` aus. Exit 0, oder 1 bei `ungueltig > 0`.

- [ ] **Step 1: Tests schreiben**:
  - `AllesNeuLesenTest`:
    - `liestAlleNeuMitVonHand`: EPUB mit veraltetem `autoren` in der Zeile (nicht gesperrt) und gesperrtem `titel`. Danach `autoren` aus der Datei, `titel` unverändert.
    - `keineNeuenBuecherOhneAbsIds`: Ein zusätzlicher Kandidat wird nicht angelegt, `neu == 0`.
    - `spurenBleiben`: Eine gespeicherte Spurfolge `[b, a]` bleibt bei gleichen Audiodateien stehen.
  - `BefehlTest`:
    - `ohneArgumentHilfe`: Exit 2, Hilfetext enthält «nie in Syncthing».
    - `neuLesenVerweigertBeiLaufendemServer`: Sperre gehalten ergibt Exit 3 mit `SERVER_LAEUFT_TEXT`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AllesNeuLesen*' --tests '*BefehlTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Übernahme: --neu-lesen liest alle Bücher neu (von Hand gesetzte Felder bleiben)" -- <pfade>`

### Task 3: Abbilden und Probelauf mit Bericht

**Files:**
- Create: `S/uebernahme/Anwenden.kt`, `S/uebernahme/Bericht.kt`, `S/uebernahme/Probe.kt`
- Modify: `S/konten/KontenDb.kt`, `S/fortschritt/FortschrittDb.kt`, `S/bibliothek/BibliothekDb.kt`, `S/bibliothek/lesen/Beigaben.kt` (`beschreibungText` → `internal`), `S/uebernahme/Befehl.kt`
- Test: Create `T/uebernahme/ProbeTest.kt`; Modify `T/konten/PasswoerterTest.kt`, `T/konten/KontenDbTest.kt`

**Interfaces:**
- Consumes: `AbsKopie`, `UebernahmeOrt` (Task 1); `Feld` (Scanner); `BibliothekDb.vonHandAendern/umschluesseln/spuren/kapitel`; `CoverAblage.speichern/umbenennen`; `Passwoerter`.
- Produces:
  - `fun KontenDb.uebernehmen(id: String, name: String, pwHash: String, typ: KontoTyp, rechte: Rechte, aktiv: Boolean): Uebernommen` mit `enum class Uebernommen { NEU, GEAENDERT, GLEICH }`. Upsert über `id`. Ein anderes `id` mit gleichem `name_klein` wirft `NameVergeben`. Ein vorhandener `$argon2id$`-Hash bleibt (Entscheid 5).
  - `fun FortschrittDb.uebernehmen(benutzer: String, buch: String, z: Lesestand, dauer: Double?, begonnen: Long): Boolean` schreibt nur, wenn keine Zeile da ist oder `z.aktualisiert >= vorhanden.aktualisiert` (Gleichstand ABS). Es gibt true zurück, wenn sich etwas geändert hat.
  - `fun BibliothekDb.spurenSetzen(id: String, spuren: List<SpurZeile>, kapitel: List<KapitelZeile>)` ersetzt beide in einer Transaktion.
  - `internal fun anwenden(daten: AbsKopieDaten, db: AnfrageDb, wurzeln: List<Wurzel>, cover: CoverAblage, coverKopie: Path, uhr: () -> Long, nachSchritt: (String) -> Unit = {}): List<Abweichung>`. Es gilt Entscheide 5 und 7–11, Reihenfolge: Benutzer, Umschlüsseln, Metadaten, Cover, Spuren, Fortschritt. `nachSchritt` ist ein Testhaken je Schritt. Bei einem blockierenden Befund schreibt es den Schritt nicht und gibt die Abweichung zurück.
  - `internal fun vergleichen(daten: AbsKopieDaten, db: AnfrageDb, wurzeln: List<Wurzel>): List<Abweichung>` für den Stand nach dem Anwenden (Entscheid 12).
  - Typen in `Bericht.kt` (`@Serializable`):
    - `enum class Art { BLOCKIERT, UEBERNOMMEN, BEHALTEN, HINWEIS }`
    - `data class Abweichung(val art: Art, val wo: String, val feld: String, val abs: String?, val liber: String?)`
    - `data class UebernahmeBericht(val erstellt: Long, val echt: Boolean, val buecherAbs: Int, val buecherLiber: Int, val zugeordnet: Int, val umgeschluesselt: Int, val benutzer: Int, val fortschritte: Int, val weiterGleich: Boolean, val abweichungen: List<Abweichung>)` mit `val blockiert get() = abweichungen.any { it.art == Art.BLOCKIERT }`.
    - `fun UebernahmeBericht.alsText(): String`: Kopfzeilen mit den Zahlen, dann je Abweichung eine Zeile `ART feld – wo: ABS «…» / Liber «…»`.
  - `fun probe(ort: UebernahmeOrt, einst: Einstellungen, uhr: () -> Long): UebernahmeBericht` (Entscheid 4) und der Zweig `--probe [--json]`: Exit 0, bei `blockiert` 1.

- [ ] **Step 1: Tests schreiben** (`ProbeTest`). Die Liber-Seite wird wie in `BibliothekDbTest` angelegt, die ABS-Seite mit `AbsFixture`.
  - `probeSchreibtNichts`: sha256 von `liber.db` (samt `-wal`/`-shm`, wenn vorhanden), Dateiliste von `state/cover` und sha256 der Kopie sind vorher und nachher gleich. Danach liegt im Ort nur `absdatabase.sqlite` und `cover/`.
  - `gleicherBestandOhneAbweichung`: `abweichungen.isEmpty()`, `weiterGleich`, Exit 0.
  - `metadatenAbsGewinntUndSperrt`: In der Wegwerfkopie ist der Titel der von ABS, `Feld.TITEL in vonHand`, und es gibt eine Abweichung `UEBERNOMMEN titel`. Ist ABS-`isbn` null, bleibt die Liber-ISBN und `Feld.ISBN !in vonHand`.
  - `spurFolgeNachAbs`: ABS `[b.mp3, a.mp3]` gegen Liber `[a, b]` ergibt `UEBERNOMMEN spurfolge`. Danach ist `spuren[0].datei == "b.mp3"`, `spuren[1].start == dauer(b)`, und die Kapitel sind die von ABS.
  - `ausgeschlosseneDateiZaehltNicht`: Eine ABS-Datei mit `exclude` plus Liber mit 2 Spuren ergibt keine Abweichung `spuren`. Hat Liber 3 Spuren, gibt es `BLOCKIERT spuren`.
  - `verfaelschteSpurdauerRot`: Liber-Spurdauer 100 gegen ABS 130 ergibt `HINWEIS spurdauer[0]` mit «130» und «100».
  - `verfaelschterLocatorRot`: Ist die Liber-Zeile neuer mit anderem Locator, gibt es `BEHALTEN locator`. Ist ABS neuer, gibt es `UEBERNOMMEN locator`. Bei gleicher Zeit gewinnt ABS.
  - `buchOhneGegenstueckBlockiert`, `rootOhnePasswortBlockiert`, `ohneAktivenAdminBlockiert`, `nameSchonVergebenBlockiert`.
  - `zuordnungUeberPfadUndIno`: Ein Liber-Buch mit eigener ID am ABS-Pfad wird umgeschlüsselt (`umgeschluesselt == 1`), und der ABS-Fortschritt hängt an der ABS-ID. Mit Zeile in `fortschritt_lokal` gibt es `BLOCKIERT`.
  - `benutzerAbbildung`: `root` → ADMIN. `user` mit `update` → NORMAL, `aendern = true`. `guest` → `Rechte.KEINE`. `isActive = false` → inaktiv. Die ID ist die ABS-UUID, `pw_hash == pash`.
  - `weiterWieAbs`: Drei Stände ergeben die ABS-Folge, und `weiterGleich` ist true. Ein ausgeblendeter, unfertiger Stand ergibt `HINWEIS ausgeblendet` und `weiterGleich == false`.
  - `berichtOhneHashUndToken`: Weder `alsText()` noch JSON enthalten `$2a$`, «TOKEN-MARKER-1» oder einen Wurzelpfad.
  - `KontenDbTest.uebernehmenUpsertUndArgonBleibt`: NEU, dann GLEICH. Ein `$argon2id$`-Hash bleibt bei einem zweiten Lauf mit bcrypt stehen.
  - `PasswoerterTest.bcrypt2bUnd2y` (aufgeschobene Kleinigkeit Task 2): Hashes aus Password4j `BcryptFunction.getInstance(Bcrypt.B, 8)` bzw. `Bcrypt.Y` werden geprüft, ein falsches Passwort ergibt false.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ProbeTest*' --tests '*KontenDbTest*' --tests '*PasswoerterTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** nach den Entscheiden. Die Spurdauer-Toleranz ist 0,5 s, wie `TOLERANZ_S` im Schattenbericht (eigene Konstante, der Schattenbericht fällt in Task 10 weg).
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, beide Gates leer.
- [ ] **Step 5: Commit**: `git commit -m "Übernahme: Abbildung, Vergleich und Probelauf (schreibt nichts)" -- <pfade>`

### Task 4: Echter Lauf

**Files:**
- Create: `S/uebernahme/Echt.kt`
- Modify: `S/uebernahme/Befehl.kt`
- Test: Create `T/uebernahme/EchtTest.kt`

**Interfaces:**
- Consumes: `anwenden`, `vergleichen`, `probe` (Task 3), `Dienstsperre`.
- Produces:
  - `fun echt(ort: UebernahmeOrt, einst: Einstellungen, uhr: () -> Long, nachSchritt: (String) -> Unit = {}): UebernahmeBericht` (Entscheid 13). Ablauf: Sperre, `probe`, bei `blockiert` Abbruch ohne Vorher-Stand (`BLOCKIERT_TEXT`, Exit 1), sonst Vorher-Stand anlegen, `anwenden`, Protokoll schreiben, `vergleichen`.
  - Dateien im Ort: `vorher-<yyyyMMdd'T'HHmmss'Z'>.db` und `lauf-<gleicher Stempel>.json` (`@Serializable data class Lauf(val zeit: Long, val kopieSha256: String, val umgeschluesselt: Map<String, String>)`).

- [ ] **Step 1: Tests schreiben** (`EchtTest`):
  - `echtVerweigertBeiLaufendemServer`: Sperre gehalten ergibt Exit 3, sha256 von `liber.db` bleibt gleich.
  - `echtVerweigertBeiBlockierung`: Exit 1, sha256 bleibt gleich, kein `vorher-*`.
  - `echtSchreibtUndLegtVorherStandAn`: Konten, Fortschritt und Metadaten stehen in `liber.db`. `vorher-*.db` hat die alten Zeilen, `lauf-*.json` den sha256 der Kopie.
  - `zweiterLaufAendertNichts`: Die Zeilen von `buch` (samt `geaendert`), `fortschritt` und `benutzer` sind nach Lauf 2 gleich wie nach Lauf 1. Der Bericht von Lauf 2 hat kein `UEBERNOMMEN`.
  - `fehlerMittendrinStelltWiederHer`: `nachSchritt` wirft nach «benutzer». Exit 1, und sha256 von `liber.db` ist wie vorher.
  - `spurFolgeNachAbsUeberstehtRescan` (Review Focus 1): Hörbuch aus `TestMedien` mit `2.mp3` und `10.mp3`, ABS-Folge `[10.mp3, 2.mp3]`. Nach `echt` und `Scanner.vollscan()` liefert der Ktor-Testhost unter `nativ`+`eigen` auf `GET /api/buch/{id}/spur/0` die Bytes von `10.mp3`.
  - `anmeldenNachUebernahmeMitNamenWieAbs` (Review Focus 2): ABS-Benutzer `Leser1` mit dem Testhash. Auf `POST /api/anmelden` mit `leser1`/`geheim-leser1` kommt 200 und `benutzer == "Leser1"`. Danach beginnt `pw_hash` mit `$argon2id$`, und ein falsches Passwort ergibt 401.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EchtTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.** Zum Zurückkehren nach einem Fehler: Verbindung schliessen, `Files.move(vorher-Kopie → liber.db, REPLACE_EXISTING)` aus einer zweiten Kopie des Vorher-Stands (der Vorher-Stand selbst bleibt liegen), `-wal`/`-shm` löschen.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Übernahme: echter Lauf mit Vorher-Stand, Protokoll und Rückkehr bei Fehler" -- <pfade>`

### Task 5: `--zurueck` und `--aufraeumen`

**Files:**
- Create: `S/uebernahme/Zurueck.kt`
- Modify: `S/uebernahme/Befehl.kt`
- Test: Create `T/uebernahme/ZurueckTest.kt`

**Interfaces:**
- Consumes: `vorher-*`/`lauf-*` (Task 4), `Dienstsperre`.
- Produces:
  - `@Serializable data class ZurueckBericht(val lauf: Long, val fortschrittSeither: List<FortschrittSeither>, val neueBuecher: List<String>, val kontenSeither: List<String>)` mit `FortschrittSeither(benutzer: String, wo: String, titel: String, anteil: Double, sekunden: Double?, fertig: Boolean)` und `fun ZurueckBericht.alsText(): String`. Der Text endet mit den Schritten für den Rückfall: «`eigen = false` in liber.nix, ABS starten, `fr`, in App und Web neu anmelden; diese Stände von Hand in ABS nachtragen».
  - `fun zurueck(ort: UebernahmeOrt, einst: Einstellungen, uhr: () -> Long): ZurueckBericht` (Entscheid 14). Ohne Lauf: `UebernahmeFehler(KEIN_LAUF)`.
  - `fun aufraeumen(ort: UebernahmeOrt): List<Path>` (Entscheid 15) gibt die gelöschten Pfade zurück.

- [ ] **Step 1: Tests schreiben** (`ZurueckTest`):
  - `zurueckStelltKontenUndFortschrittHer`: Ablauf `echt`, dann `FortschrittDb.aendern` (neuer Stand), ein neues Konto `admin1`, dann `zurueck`. Danach sind `benutzer` und `fortschritt` gleich wie in `vorher-*`, und `vor-zurueck-*.db` existiert. Buch-Titel, `von_hand` und Spurfolge bleiben wie nach `echt`. Der Bericht nennt den Stand mit Titel und Anteil sowie `admin1`.
  - `neuesBuchImFensterGemeldet`: Ein Buch mit `hinzugefuegt` > Laufzeit steht in `neueBuecher`.
  - `zurueckOhneLaufMeldet`: Exit 1, `KEIN_LAUF`.
  - `zurueckVerweigertBeiLaufendemServer`: Exit 3.
  - `zurueckFasstKopieNichtAn`: sha256 der ABS-Kopie bleibt gleich.
  - `aufraeumenLoeschtKopie`: `absdatabase.sqlite*` und `cover/` sind weg, `vorher-*`/`lauf-*` bleiben. Ein zweiter Lauf gibt eine leere Liste und Exit 0.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ZurueckTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** (ATTACH auf den Vorher-Stand; `DELETE FROM benutzer` kaskadiert `token` und `web_sitzung`, dann `INSERT … SELECT` für `benutzer`, `token`, `fortschritt`, nur für Bücher, die es in `main.buch` gibt).
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate «kein ABS-Zugriff» leer.
- [ ] **Step 5: Commit**: `git commit -m "Übernahme: --zurueck stellt Konten und Fortschritt her, --aufraeumen löscht die ABS-Kopie" -- <pfade>`

### Task 6: Neu anmelden nach dem Umschalten (App bei 401, X-Forwarded-For)

**Files:**
- Create: `AT/daten/UmschaltenTest.kt`
- Modify (nur wenn ein Test rot bleibt; Spec: «sonst zuerst die App fixen»): `A/daten/sync/FortschrittSpeicher.kt`, `A/offline/DownloadWorker.kt`, `A/daten/Sitzung.kt`
- Modify: `S/konten/Anmeldebremse.kt`
- Test: `T/konten/AnmeldebremseTest.kt`

**Interfaces:**
- Consumes: `ServerApi`, `Sitzung`, `FortschrittSpeicher`, `DownloadAblage`, `DownloadWorker`-Lauf (Aufbau wie `DaosTest`, `DownloadAblageTest`, `DownloadLaufTest`, `FortschrittSpeicherTest`); `clientIp`.
- Produces:
  - `clientIp(gegenstelle, forwardedFor)` nimmt den letzten Eintrag nur, wenn er ein IP-Literal ist (IPv4 mit vier Oktetten 0–255, oder IPv6 aus Hex und `:`, optional `%zone`, ohne DNS). Sonst gilt die `gegenstelle`.
  - `internal fun ipQuelleMelden(gegenstelle: String, forwardedFor: List<String>)` loggt einmal je Prozess (Entscheid 19). `ApplicationCall.clientIp()` ruft es auf.

- [ ] **Step 1: Tests schreiben**:
  - `UmschaltenTest.altesTokenFuehrtZurAnmeldungOhneVerlust`:
    - Ausgangslage: Sitzung `<url>|Leser1` mit altem Token, ein fertiges E-Book und ein fertiges Hörbuch (`spuren/0.audio`, `spuren/1.audio`) in der Ablage, ein offener Stand (Anteil 0.42). `MockEngine` antwortet 401 auf alles.
    - Nach `fortschritt.abgleichen()` und einem Bibliotheksaufruf ist die Sitzung null.
    - Stand und Downloads bleiben: Der Stand ist noch offen, beide Downloads sind `FERTIG`, die Dateien sind da, auch nach `verwaisteWegraeumen()`.
    - Dann `sitzung.speichern(url, "neu", "Leser1")` und `MockEngine` 200/204. `abgleichen()` schickt genau ein `PUT …/fortschritt` mit `anteil == 0.42`, und kein Download-GET geht hinaus.
  - `UmschaltenTest.laufenderDownloadBei401`: Der laufende Download geht auf `FEHLER` mit «Anmeldung abgelaufen», ein anderer `FERTIG`-Download bleibt mit seinen Dateien.
  - `AnmeldebremseTest.xffNurIpLiteral`: `"unknown"`, `"a.b"` und `"<x>"` ergeben die Gegenstelle. `"192.0.2.7"` und `"2001:db8::1"` werden übernommen.
  - `AnmeldebremseTest.loopbackOhneXffWarntEinmal`: Zwei Aufrufe ergeben genau eine WARN (Logback-`ListAppender`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*UmschaltenTest*'` und `./gradlew :server:test --tests '*AnmeldebremseTest*'` → die Server-Tests sind FAIL. Die App-Tests sind entweder FAIL (dann Step 3 App) oder schon PASS. In dem Fall wird der Rot-Nachweis so erbracht: In `Sitzung.abmelden()` vorübergehend `staende` leeren, der Test wird rot, dann zurücknehmen und im Bericht nennen.
- [ ] **Step 3: Umsetzen** (Server; App nur wenn rot).
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Umschalten: App behält Stände und Downloads bei 401; X-Forwarded-For nur als IP" -- <pfade>`

### Task 7: Tägliche Sicherung (`liber-sicherung`)

**Files:**
- Create: `nix/sicherung.nix` (`writeShellApplication`, `runtimeInputs = [sqlite coreutils findutils]`), `nix/sicherung-test.nix` (`runCommand`-Check)
- Modify: `flake.nix` (`packages.${system}.liber-sicherung`, `checks.${system}.sicherung`)

**Interfaces:**
- Produces:
  - `liber-sicherung <state-dir> <ziel-dir> [behalten=14]` (Entscheid 17). Der Stempel ist `date -u +%Y%m%dT%H%M%SZ`, nur für den Check überschreibbar mit `LIBER_SICHERUNG_STEMPEL`. Ein vorhandenes Ziel mit Gruppen- oder Fremdrechten bricht ab, ein fehlendes wird mit `install -d -m 0700` angelegt. Bei jedem Fehler bleibt kein `.teil`-Ordner und kein neuer Stand zurück (`trap`).
  - Ein Stand ist `<ziel>/<stempel>/liber.db` + `<ziel>/<stempel>/cover/…`.

- [ ] **Step 1: Check schreiben** (`sicherung-test.nix`; Testdaten mit `sqlite3` und einer Datei `cover/b1/abs.jpg`):
  - (a) Ein Lauf ergibt einen Stand, `PRAGMA integrity_check` = `ok`, die Zeile ist da, das Cover ist da.
  - (b) 16 Läufe mit Stempeln `20270101T0000{00..15}Z` und `behalten = 14` lassen 14 Stände übrig; `…00Z` und `…01Z` fehlen.
  - (c) Rot-Nachweis: `liber.db` aus Zufallsbytes ergibt Exit ≠ 0, keinen neuen Stand und kein `.teil`.
  - (d) Ein Ziel mit 0755 ergibt Exit ≠ 0.
- [ ] **Step 2: Rot prüfen**: `nix build .#checks.x86_64-linux.sicherung` → FAIL (Skript fehlt).
- [ ] **Step 3: Skript schreiben.**
- [ ] **Step 4: Grün prüfen**: `nix build .#checks.x86_64-linux.sicherung .#liber-sicherung` → PASS. shellcheck läuft im Bau mit.
- [ ] **Step 5: Commit**: `git commit -m "Sicherung: liber-sicherung (VACUUM INTO, Integritätsprüfung, Cover, 14 Stände) mit Nix-Check" -- <pfade>`

### Task 8: `liber.nix` als Patch (Schalter, Sicherung, Werkzeug, Kopie)

**Files (ausserhalb des Repos, nichts committen):**
- Wegwerf-Worktree: `git -C ~/nixos-config worktree add --detach /tmp/liber-etappe3-nix`
- Modify dort: `modules/meo/liber.nix`
- Ergebnis: `.superpowers/sdd/2026-12-31-liber-etappe3/liber-nix.patch` (gitignored)

**Interfaces:**
- Consumes: `liber-server uebernahme` (Tasks 1–5), `nix/sicherung.nix` (Task 7).
- Produces (Entscheid 18), alles in `liber.nix`:
  - `let eigen = false;` (Umschalten = `true`). Ein gemeinsames `umgebung`-Attrset für den Dienst und `liber-uebernahme`.
  - `AUDIBLE_REGION = "de"`. Bei `eigen` zusätzlich `LIBER_KONTEN = "eigen"`, `ReadWritePaths = ["${medien}/buecher" "${medien}/hoerbuecher"]` statt `ReadOnlyPaths` und `systemd.services.audiobookshelf.wantedBy = lib.mkForce []`.
  - `environment.systemPackages`:
    - `liber-uebernahme`: `systemd-run --uid=liber --gid=liber --pipe --wait --collect -p ProtectSystem=strict -p ReadOnlyPaths=/srv/medien -p ReadWritePaths="/var/lib/liber /var/cache/liber" --setenv=… ${paket}/bin/liber-server uebernahme "$@"`, nur als root.
    - `liber-uebernahme-kopie` (root): `install -d -m 0700 -o liber -g liber /var/lib/liber/uebernahme`, `sqlite3 -readonly /var/lib/audiobookshelf/config/absdatabase.sqlite ".backup '<ziel>.teil'"`, dann `mv`. Die Cover `metadata/items/<id>/cover.*` gehen nach `uebernahme/cover/<id>/`, danach `chown -R liber:liber`, `chmod -R go=`. Läuft ABS noch, kommt die Warnung «Für den letzten Lauf ABS zuerst stoppen».
  - `systemd.services.liber-sicherung` (oneshot, `User=liber`, `ProtectSystem=strict`, `ReadWritePaths = ["/var/lib/liber" "/var/backup/liber"]`) + `systemd.timers.liber-sicherung` (`OnCalendar = "*-*-* 04:15:00"`, `Persistent = true`) + `systemd.tmpfiles.rules = ["d /var/backup/liber 0700 liber liber -"]`.
  - Das Sicherungspaket kommt über `pkgs.callPackage "${inputs.liber}/nix/sicherung.nix" {}`.

- [ ] **Step 1: ABS-Pfade bestätigen**: `systemctl cat audiobookshelf` und `ls -ld /var/lib/audiobookshelf/config` (nur lesen). Erwartet: `WorkingDirectory=/var/lib/audiobookshelf`, die DB liegt unter `config/`. Weicht das ab, im Patch anpassen und im Bericht nennen.
- [ ] **Step 2: Ändern** im Worktree.
- [ ] **Step 3: Bauen** mit `eigen = false`: `nixos-rebuild build --flake /tmp/liber-etappe3-nix#meo --override-input liber path:<liber-repo>`, ebenso `#meo-work` → beide bauen. Kontrolle: `nix eval …#nixosConfigurations.meo.config.systemd.services.liber.serviceConfig.ReadOnlyPaths` enthält `/srv/medien`.
- [ ] **Step 4: Gegenprobe** mit `eigen = true`, vorübergehend: Bau gelingt, `ReadWritePaths` hat beide Wurzeln, `environment.LIBER_KONTEN == "eigen"`, `audiobookshelf.wantedBy == []`. Danach wieder `false`.
- [ ] **Step 5: Patch ablegen**: `git -C /tmp/liber-etappe3-nix diff > .superpowers/sdd/2026-12-31-liber-etappe3/liber-nix.patch`, Worktree entfernen (`git -C ~/nixos-config worktree remove /tmp/liber-etappe3-nix`). **Kein Commit, kein `fr`.** Im Bericht stehen der Pfad des Patches und der Hinweis: Er gilt erst, wenn 0.11.0 auf GitHub `main` liegt und `nix flake update liber` gelaufen ist.

### Task 9: Prüfliste, Doku, Version 0.11.0, Abnahme an der Prüfinstanz

**Files:**
- Create: `docs/umschalten-von-abs.md` (deutsch, Platzhalter `<host>`), `docs/superpowers/notizen/2026-12-31-etappe3-abnahme.md`
- Modify: `README.md`, `README.de.md` (Abschnitt «Übernahme aus Audiobookshelf / Taking over from Audiobookshelf» mit der Warnung zur Kopie, Verweis auf `docs/umschalten-von-abs.md`, Upgrade auf 0.11.0), `build.gradle.kts`, `nix/server-jvm.nix`, `app/build.gradle.kts` (`0.11.0`, `versionCode = 12`), `web/package.json`, `web/package-lock.json`

**Inhalt von `docs/umschalten-von-abs.md`** (Abläufe als nummerierte Befehle, jeder Punkt mit `- [ ]`):
1. **Vor dem Ausrollen** (aus der Notiz zu Etappe 2): Live-`liber.db` samt `-wal`/`-shm` sichern. Migration v11 → v12 an einer Kopie probieren. 0.11.0 pushen, `nix flake update liber`, Patch aus Task 8 anwenden (`eigen = false`), `fr`. Ein Lauf von `liber-sicherung` geht durch.
2. **Parallelphase:**
   - `systemctl stop liber && sudo liber-uebernahme --neu-lesen && systemctl start liber`.
   - `sudo liber-uebernahme-kopie`, dann `sudo liber-uebernahme --probe`, den Bericht lesen und jede Abweichung klären.
3. **Prüfinstanz** (Spec-Entscheid 1): Port 8099, Temp-State mit einer Kopie von `liber.db`, die ABS-Kopie vom Betreiber nach `<temp>/uebernahme/` (0700), `LIBER_BACKEND=nativ`, `LIBER_KONTEN=eigen`, Medien nur lesend. Darauf:
   - `--echt` laufen lassen und die Server- und Web-Punkte der Spec-Prüfliste abhaken.
   - Rückfall nachweisen: `--zurueck`, dann startet die Instanz als Hybrid gegen das laufende ABS, und die Anmeldung über ABS geht.
   - Wiederherstellung einer Sicherung einmal proben: Stand in einen Temp-State kopieren, Instanz startet, Bücher und Stände sind da.
4. **Umschalten:**
   - ABS stoppen, `systemctl stop liber`.
   - `sudo liber-uebernahme-kopie`, `--neu-lesen`, `--probe` (0 blockierend), `--echt`.
   - `eigen = true`, beide Hosts dry-builden, `fr`.
5. **Nach dem Umschalten** (mit dem Betreiber und dem Handy):
   - App: Offline-Buch und Offline-Hörbuch öffnen nach dem Neu-Anmelden ohne neuen Download an der richtigen Stelle, ein offline gesammelter Stand kommt an.
   - Web: Ein EPUB-Absatz trifft von der App ins Web und zurück.
   - Gerätetest der Bildschirme Konto, Konten, Ignoriert und Anmelde-429.
   - Im Log steht «IP aus X-Forwarded-For» (sonst Entscheid 19 nachbessern).
   - Shelfmark-Download erscheint, Anfrage wird «fertig».
   - Ein entfernter Eintrag bleibt nach einem Rescan weg.
   - Löschen mit Dateien geht (`ReadWritePaths`).
   - Danach `sudo liber-uebernahme --aufraeumen`.
6. **Rückfall** im Fenster von 14 Tagen: `systemctl stop liber`, `sudo liber-uebernahme --zurueck` (Liste der Stände aufheben), `eigen = false`, `fr`, ABS läuft, neu anmelden, Stände von Hand in ABS nachtragen.
7. **Abschalten** erst nach dem Fenster und nach Freigabe: Tasks 10–12.

Dazu kommt die Prüfliste der Spec wörtlich, erweitert um die Punkte oben.

- [ ] **Step 1: Doku und README schreiben**. Danach muss `rg -n "\.ts\.net|192\.168\.|100\.[0-9]+\.[0-9]+\.[0-9]+|@" docs/umschalten-von-abs.md README*.md` ohne neue Treffer bleiben.
- [ ] **Step 2: Version 0.11.0** an allen fünf Stellen. `./gradlew :server:test :app:testDebugUnitTest` und `cd web && npm test` → PASS. `nix build .#server .#checks.x86_64-linux.sicherung` → PASS.
- [ ] **Step 3: Abnahme an der Prüfinstanz** (Punkt 3 oben). Was nur der Betreiber kann (ABS-Kopie ziehen, Rechte), wird als «Betreiber:» markiert und erfragt. Die Ergebnisse kommen ohne persönliche Daten in die Abnahme-Notiz, im Stil der Notiz zu Etappe 1: Tabelle mit Zahlen, Abweichungen, Medienordner vorher/nachher mit 0 geänderten Dateien, 0 ABS-Aufrufe ausser lesend.
- [ ] **Step 4: Commit**: `git commit -m "Etappe 3 (ohne Abschalten): Prüfliste, Doku und Version 0.11.0" -- <pfade>`

---

> **STOPP:** Tasks 10–12 laufen erst nach ausdrücklicher Freigabe des Betreibers. Bedingungen: Umschalten erfolgt, Prüfliste «nach dem Umschalten» grün, Rückfallfenster (14 Tage) vorbei, `--aufraeumen` gelaufen. Der Ausführende hält hier an und meldet sich.

### Task 10 (nach Freigabe): Server ohne ABS

**Files:**
- Delete: `S/abs/`, `S/backend/Hybrid.kt`, `S/backend/AbsIdQuelle.kt`, `S/backend/NativFortschritte.kt`, `S/verwaltung/AbsVerwaltung.kt`, den ABS-Routen-Satz in `S/verwaltung/VerwaltungRouten.kt` (geteilte Hilfen wie `TrefferRegister`, `Regeln`, `CoverVorschau` bleiben, wenn `eigen` sie nutzt), `S/bibliothek/Schattenbericht.kt`, `S/uebernahme/`, `S/bibliothek/KeineFortschritte.kt` (wenn unbenutzt) und die zugehörigen Tests (`T/abs/`, `T/backend/FakeAbs.kt`, `HybridTest`, `SchattenberichtTest`, `AbsIdUebernahmeTest`, `AbsWarten*Test`, `T/uebernahme/`)
- Modify: `S/Main.kt` (nur noch der eigene Aufbau; `ServerTeile.abs` fällt weg, aufgeschobene Kleinigkeit Task 15b), `S/Einstellungen.kt` (Entscheid 20), `S/backend/Backend.kt` (`BackendArt`/`KontenArt` weg), `S/bibliothek/scan/Scanner.kt` (ABS-ID-Übernahme, Warten, Nachlauf und `nachtraeglichUebernehmen` weg; DB-Spalten bleiben, kein Schema 13), `S/Routen.kt`, `S/verwaltung/…` (`faehigkeiten` immer alle vier)

- [ ] **Step 1: Tests anpassen**: `EinstellungenBackendTest`:
  - `backendAbsBrichtAb`: `LIBER_BACKEND=abs` wirft eine `IllegalArgumentException`, deren Meldung «ab 0.12.0» enthält.
  - `nativUndEigenNurWarnung`: kein Abbruch, eine WARN.
  - `absVariablenWirkungslos`: `ABS_URL` gesetzt gibt eine WARN, kein Client.

  `ServerTeileTest.immerEigen`: ohne `LIBER_*` eigene Konten und Verwaltung.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EinstellungenBackendTest*' --tests '*ServerTeileTest*'` → FAIL.
- [ ] **Step 3: Entfernen und umbauen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS. `rg -n "AbsClient|AbsItem|LIBER_BACKEND|audiobookshelf" server/src/main` findet nur die Abbruch- und Warntexte aus Entscheid 20.
- [ ] **Step 5: Commit**: `git commit -m "Server ohne Audiobookshelf: ABS-Umsetzung, Hybrid, Schattenbericht und Übernahme entfernt" -- <pfade>`

### Task 11 (nach Freigabe): App und Web ohne ABS, Version 0.12.0

**Files:**
- Delete: `A/verwaltung/AbsOeffnen.kt`, `AT/verwaltung/AbsOeffnenTest.kt`
- Modify: `A/verwaltung/VerwaltungScreen.kt`, `A/detail/DetailScreen.kt` (Knopf «In Audiobookshelf öffnen» weg), `app/src/main/AndroidManifest.xml` (`<package android:name="com.audiobookshelf.app" />` weg), `shared/src/main/kotlin/app/liber/shared/Verwaltung.kt` (`absWebUrl`, `coverImBuchordner` weg), `web/src/lib/api/modelle.ts`, `web/src/seiten/Detail.svelte`, `web/src/seiten/Verwaltung.svelte`, `web/src/verwaltung/rechte.svelte.ts` samt Tests, `web/test/vertrag/*.json` (`./gradlew :server:test -Pvertrag.schreiben`), README/README.de, `fastlane/metadata/android/*/` (Texte «vor Audiobookshelf»), `flake.nix` (`description`), Versionen auf `0.12.0` / `versionCode = 13`

- [ ] **Step 1: Prüfen, ob die App 0.11.0 die neue Rechte-Antwort liest** (Felder fehlen). Test `AT/daten/ServerApiTest.rechteOhneAbsFelder`: Das JSON ohne beide Felder wird gelesen. Ist der Test unter 0.11.0 rot, bleiben die Felder im Server als `null`/`false` stehen und werden nur in App und Web nicht mehr benutzt. Der Grund kommt in den Bericht.
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*ServerApiTest*'` und `cd web && npm test` nach dem Entfernen der Erwartungen → FAIL an den Stellen, die noch ABS nennen.
- [ ] **Step 3: Entfernen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test :app:testDebugUnitTest`, `cd web && npm test && npm run build` → PASS. `rg -in "audiobookshelf" app/src web/src shared/src` findet nichts.
- [ ] **Step 5: Commit**: `git commit -m "App und Web ohne Audiobookshelf-Knopf, Version 0.12.0" -- <pfade>`

### Task 12 (nach Freigabe): nixos-config ohne ABS (Patch) und Aufräumen beim Betreiber

**Files (Wegwerf-Worktree wie Task 8, nichts committen):** `modules/meo/liber.nix`, `modules/meo/medien-anfragen.nix`; Ergebnis `.superpowers/sdd/2026-12-31-liber-etappe3/abschalten.patch`

- [ ] **Step 1: Ändern**:
  - `liber.nix`: `ABS_URL`, `ABS_WEB_URL`, `ABS_ADMIN_TOKEN_FILE`, `LoadCredential` (`abs-token`), `"audiobookshelf.service"` in `after`, `LIBER_BACKEND`, `LIBER_KONTEN` und `liber-uebernahme(-kopie)` entfernen. Der Schalter `eigen` fällt weg, es gilt immer `ReadWritePaths`. Kommentare «vor Audiobookshelf» anpassen.
  - `medien-anfragen.nix`: `services.audiobookshelf` und `audiobookshelf-tailscale-serve` (:8922) entfernen.
- [ ] **Step 2: Bauen**: beide Hosts wie in Task 8 Step 3, mit `--override-input liber path:…` auf Stand 0.12.0 → PASS.
- [ ] **Step 3: Patch ablegen**, Worktree entfernen. Kein Commit, kein `fr`.
- [ ] **Step 4: Schritte für den Betreiber** in `docs/umschalten-von-abs.md` (Abschnitt «Abschalten», im Repo committen: `git commit -m "Doku: Abschalten von Audiobookshelf" -- docs/umschalten-von-abs.md`):
  - 0.12.0 pushen, `nix flake update liber`, Patch anwenden, beide Hosts dry-builden, `fr`.
  - `sudo tailscale serve --https=8922 off` (die Serve-Zuordnung überlebt das Entfernen der Unit).
  - `liber-sicherung` einmal von Hand laufen lassen. Danach `/var/lib/audiobookshelf/metadata` ohne `config/` (DB mit Hashes und Tokens) als Tar nach `/var/backup/audiobookshelf-archiv/` (0700 root), dann `/var/lib/audiobookshelf` löschen.
  - `/var/lib/liber/uebernahme/` löschen, `~/.liber-abs-token` löschen.
  - Stichprobe: App und Web gehen, Anmelden, ein Hörbuch spielt.

---

## Selbstprüfung (beim Schreiben erledigt)

- Spec Etappe 3:
  - `liber-uebernahme` mit Probelauf (T3), Bericht (T3), `--zurueck` (T5) und Aufräumen (T5).
  - Backup-Timer (T7, T8), `liber.nix` (T8), Umschalten nach Prüfliste (T9).
  - Abschalten von ABS-Code (T10), Knopf (T11) und Dienst (T12), gesperrt bis zur Freigabe.
- Risiken: Spur-Index (Entscheid 10, T3/T4), App-401 (T6), Rückfall (Entscheid 14, T5, Nachweis an der Prüfinstanz T9).
- Voraussetzungen aus Etappe 2: alles neu lesen (T2), X-Forwarded-For (T6, Prüfliste), `ReadWritePaths` und `AUDIBLE_REGION` (T8), 401 (T6), Gerätetest (Prüfliste T9). Der Google-Books-Key ist eine Entscheidung des Betreibers.
- Aufgeschobene Kleinigkeiten übernommen: XFF als IP prüfen (T6), Tests `$2b$`/`$2y$` (T3), `ServerTeile.abs` (T10). Alle anderen bleiben aufgeschoben.
