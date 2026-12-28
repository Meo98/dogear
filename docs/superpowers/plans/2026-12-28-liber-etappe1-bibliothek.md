# Liber ohne ABS, Etappe 1 – Schnittstelle und eigene Bibliothek – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Der Liber-Server spricht ABS nur noch über eine eigene Schnittstelle an (Verhalten wie 0.8.0, alle Tests grün) und hat daneben eine eigene, native Bibliothek: Scanner mit Watcher, Metadaten und Cover aus den Dateien, FTS-Suche und eigene Lese- und Hörwege. Im Schattenbetrieb läuft der native Scanner neben ABS mit, bedient keine Anfrage und liefert einen Vergleichsbericht gegen ABS.

**Architecture:** Neue Schnittstelle `Backend` (Teile `Konten`, `Bibliothek`, `Fortschritte`) mit eigenen Domänenobjekten (`Buch`, `Reihe`, `Lesestand`, `Ich`). `AbsBackend` übersetzt an seiner Grenze aus `AbsItem`/`AbsFortschritt`; Routen, `Leseprofil`, `Regeln`, `Vorschlaege` und `Abgleich` sehen nur noch Domänenobjekte. Die native Bibliothek lebt in neuen Tabellen in `liber.db` (Schema 7, gleiche Verbindung wie `AnfrageDb`), gefüllt von `Scanner` + `Watcher` aus den Wurzeln unter `MEDIEN_DIR`. `LIBER_BACKEND=abs|nativ` wählt, `LIBER_SCHATTEN=1` lässt den Scanner unter `abs` mitlaufen.

**Tech Stack:** Wie 0.8.0 (Kotlin 2.1, Ktor 3.0.3, sqlite-jdbc 3.55.0.0 mit FTS5, jsoup, TwelveMonkeys). Neu: Apache PDFBox 3.0.x, TwelveMonkeys `imageio-jpeg` 3.12.0, `ffprobe`/`ffmpeg` aus `ffmpeg-headless` als Kindprozess (wie `unrar`).

**Spec:** `docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md` (verbindlich, auch «Entscheide nach der Builder-Prüfung»), Abschnitte «Eine Schnittstelle, zwei Umsetzungen», «Bibliothek», «Metadaten», «Cover», «Suche», «Dateien und Streaming», «Datenmodell», «Parallelphase», «Etappen» Punkt 1. Recherche: `.superpowers/sdd/abloesung-recherche-abs.md`, `.superpowers/sdd/abloesung-recherche-scanner.md` (nicht im Repo).

## Rulings (Claudes Entscheide für Etappe 1, vom Betreiber prüfbar)

1. **Nur Server.** App, Web und `shared` bleiben unverändert; `VertragTest` und alle Client-DTOs auch. Konten, Fortschritt nativ, Verwaltung nativ, Anbieter, `faehigkeiten` (Etappe 2) sowie Übernahme, Backup und `liber.nix` (Etappe 3) gehören nicht hierher. Die Schnittstelle ist so geschnitten, dass Etappe 2 nur neue Umsetzungen von `Konten` und `Fortschritte` braucht.
2. **Beweis «wie 0.8.0»:** Bestehende Tests dürfen nur im Aufbau angepasst werden (Konstruktoren, Hilfsfunktionen, `token` → `Aufrufer`), nie in ihren Erwartungen. Gate nach jedem Umbau-Task (1–4): `git diff main -- server/src/test | grep -E '^[-+]\s*assert'` gibt nichts aus. Damit die meisten Tests gar nicht angefasst werden, bleibt `Application.liber(abs: AbsClient, …)` als `internal`-Überladung, die `AbsBackend` baut. Die ABS-Aufrufe (Pfade, Reihenfolge, Anzahl) bleiben gleich; Tests mit MockEngine-Zählern prüfen das schon.
3. **Verwaltung bleibt in Etappe 1 ABS.** `AbsVerwaltung`, `RechteCache`, Metadaten-PATCH, Cover-Upload und Treffer bleiben wie sie sind. Nur die Listen (Übersicht fehlend/doppelt/Dateinamen) und der Scan laufen über `Bibliothek`. Unter `nativ` antwortet `/api/verwaltung/…` wie heute ohne Verwaltung mit 503.
4. **`nativ` in Etappe 1 ist ein Probebetrieb** (für die lokale Prüfinstanz, nie auf meo live): `Konten` bleibt `AbsKonten` (Anmelden über ABS), `Bibliothek` ist nativ, `Fortschritte` ist `KeineFortschritte` (leer; `PUT …/fortschritt` → 503 «Fortschritt im Probebetrieb nicht verfügbar»). Löschen, «Falsches Buch» und Scan-Knopf antworten unter `nativ` 503 «Im Probebetrieb nicht verfügbar». Main loggt beim Start eine Warnung. Etappe 2 ersetzt `AbsKonten`/`KeineFortschritte`.
5. **Schatten-IDs sind eigene UUIDs.** Der Schattenscanner vergibt neue IDs; der Vergleich mit ABS geht über den absoluten Pfad (ABS `path` = Wurzel + `relpfad`). Etappe 3 schreibt die IDs auf die ABS-IDs um; dafür tragen alle Kindtabellen `ON UPDATE CASCADE`, ein `UPDATE buch SET id=…` reicht.
6. **Eine Verbindung.** Die Bibliothekstabellen kommen als Schema-Version 7 in `AnfrageDb` (Migration nur vorwärts). `BibliothekDb` nutzt `AnfrageDb.verbindung` unter `synchronized(db)`, wie `VorschlagSpeicher` und `CoverDb`. Extraktion läuft ausserhalb der Sperre, geschrieben wird je Buch in einer kurzen Transaktion. `PRAGMA foreign_keys = ON` setzt `AnfrageDb` beim Öffnen.
7. **Item-Grenzen (wie ABS):**
   - Medien: E-Book `epub pdf cbz cbr mobi azw3 fb2`; Audio `mp3 m4a m4b mp4 aac flac ogg oga opus wav webm mka wma aiff`; Bild `jpg jpeg png webp`; Beigabe `*.opf *.nfo metadata.json`.
   - Eine E-Book-Datei direkt in der Wurzel ist ein Einzeldatei-Item (`ist_datei=1`). Audio direkt in der Wurzel: je Datei ein Item.
   - Sonst ist ein Ordner, der direkt Mediendateien enthält, ein Item. Unterordner nach `^(cd|disc|disk|teil|part)\s*\d+$` (ohne Gross/Klein) gehören zum Elternordner. Liegt ein Item-Ordner unter einem anderen Item-Ordner, gehört er zum oberen.
   - Ordner mit Audio: Hörbuch (Format `HOERBUCH`), ausser es liegt auch ein E-Book darin. Dann gilt wie bei ABS das E-Book-Format, die Spuren bleiben gespeichert.
   - Mehrere E-Books ohne Audio in einem Ordner: ein Item; primäre Datei nach Rang `epub > pdf > cbz > cbr > mobi > azw3 > fb2`, bei Gleichstand die erste in natürlicher Sortierung (`seitenSortieren`-Vergleicher). Die übrigen bekommen `datei.art = 'ebook_neben'`.
   - Ignoriert werden Punkt-Namen, `@eaDir`, `__MACOSX`, `*.part`, `*.tmp`, `*.!qB`, `*.crdownload`, `*.partial~` und `_UNPACK_*` (Dateien und Ordner) sowie Ordner mit einer Datei `.ignore`.
8. **Spur-Reihenfolge** nach Disc-Tag, dann Track-Tag (`3/20` → 3), sonst natürliche Sortierung des relativen Dateipfads, nie mtime. Gespeicherte `spur.idx` werden nur neu vergeben, wenn sich die Menge der Audiodateien (relpfad + Grösse) geändert hat. So bleibt eine spätere ABS-Reihenfolge (Etappe 3) stehen.
9. **Kapitel:** Bei einer Datei gelten ihre eingebetteten Kapitel. Haben mehrere Dateien alle eigene Kapitel, werden sie mit Offset aneinandergehängt. Sonst wird nichts gespeichert, und `hoerbuch()` bildet wie heute eine Spur je Kapitel, Titel = Dateiname ohne Endung.
10. **Metadaten-Rangfolge** (Spec): eingebettet > Beigabe im Ordner (`*.opf` > `metadata.json` > `*.nfo`) > Ordnername. Je Feld gewinnt der erste nicht leere Wert. Felder in `buch.von_hand` überschreibt kein Scan (Spaltennamen als JSON-Liste, z. B. `["titel","autoren","cover"]`). Etappe 1 setzt `von_hand` nie selbst, respektiert es aber.
11. **Identität:**
    1. Exakter Pfad (Wurzel + relpfad).
    2. `(dev, ino)` des Item-Pfads unter den fehlenden Büchern.
    3. Fingerprint unter den fehlenden Büchern, nur bei genau einem Treffer: `"<Summe der Dateigrössen>:<sha256-hex über die ersten und letzten 64 KiB der grössten Datei>"`.

    «Fehlend» heisst `fehlt_seit` gesetzt oder der gespeicherte Pfad existiert nicht mehr. Ohne Treffer gibt es ein neues Buch mit `UUID.randomUUID()`. Fehlende werden nur markiert, nie gelöscht.
12. **Ignorierliste:** Ein Kandidat, dessen Pfad oder `(dev, ino)` in `ignoriert` steht, wird übersprungen. Etappe 1 liest die Liste nur; Pflege kommt mit Etappe 2.
13. **Wurzel offline:** Ist eine Wurzel kein lesbarer Ordner, oder liefert sie 0 Kandidaten bei mindestens einem gespeicherten Buch, markiert der Scan dort nichts als fehlend. Er loggt eine Warnung und macht mit der nächsten Wurzel weiter.
14. **Kaputte Dateien:** Je Datei gilt ein Zeitlimit (PDFBox 30 s, ffprobe 30 s, ffmpeg-Cover 15 s, unrar wie heute). Ein Fehler oder Zeitablauf setzt `ungueltig = 1` (Titel aus dem Ordnernamen), der Scan läuft weiter. Ein Hörbuch ohne eine einzige lesbare Spur ist ungültig.
15. **Suche (nativ):** FTS5 `unicode61 remove_diacritics 2`, `prefix='2 3'`, Ranking `bm25(buch_fts, 10.0, 5.0, 3.0, 1.0)` (Titel, Personen, Reihe, Beschreibung). Normalisierung vor Indexieren und Abfragen:
    - NFC, Kleinschrift, `ß→ss`, Satzzeichen und `_` zu Leerzeichen.
    - Ein Wort mit `ä/ö/ü` wird im Index zusätzlich als `ae/oe/ue` geschrieben. In der Abfrage wird es zu `(marchen* OR maerchen*)`, ein Wort mit `ae/oe/ue` ebenso zu beiden Formen.
    - Jedes Wort wird Präfix (`"wort"*`), alle Wörter mit UND. Das liegt näher am Teilwort-Treffer von 0.8.0 als «nur das letzte Wort».
    - Unter `abs` bleibt die Suche wörtlich die von 0.8.0 (`normalisiert` + `contains` über die ABS-Liste).
16. **Cover nativ:**
    - Das Original liegt in `STATE_DIR/cover/<buchId>/<quelle>.<ext>`; `quelle` ist in Etappe 1 nur `extrahiert`.
    - Quelle in dieser Reihenfolge: Bild im Item-Ordner (`cover.*`, `folder.*`, natürliche Sortierung), dann das eingebettete Bild (EPUB-Cover, ComicInfo-FrontCover bzw. erste Seite, PDF Seite 1, Audio `attached_pic`). Nur JPEG, PNG oder WebP (`bildEndung` aus `verwaltung/Regeln.kt`), höchstens 10 MiB.
    - Die Vorschau ist ein JPEG mit q 0.85 und höchstens 400 px Breite, nie hochskaliert. Sie liegt in `CACHE_DIR/cover/<buchId>/<sha256(original) 16 Zeichen>-400.jpg` und wird lazy erzeugt.
    - Die Route bleibt `/api/buch/{id}/cover` mit `max-age=86400` wie heute, dazu kommt ein `ETag` aus dem Hash. Ohne Cover gibt es 404.
17. **Eigene Range-Auslieferung** statt Ktor-`PartialContent` (das Plugin würde auch die durchgereichten ABS-Antworten anfassen):
    - Nur ein Bereich: `bytes=a-b`, `bytes=a-` oder `bytes=-n`. Dafür 206 mit `Content-Range`, sonst 200. Ein ungültiger oder unerfüllbarer Bereich gibt 416 mit `Content-Range: bytes */<grösse>`.
    - Immer `Accept-Ranges: bytes` und `DATEI_CSP`. Für Bücher kommt `attachment` dazu, ausser bei PDF. MIME nach Endung.
    - Vor der Auslieferung wird der Pfad real aufgelöst und muss unter der realen Wurzel liegen (sonst `PfadVerboten` → 403).
18. **Watcher:**
    - JDK-`WatchService` mit eigener Rekursion; neue Ordner werden nachregistriert und einmal gelistet.
    - Der Schmutz-Schlüssel ist der oberste Eintrag unter der Wurzel (z. B. `Autor` oder `Datei.epub`). Ein Teilscan läuft immer über diesen ganzen Teilbaum, damit Item-Grenzen (CD-Ordner, Verschachtelung) stimmen.
    - Debounce 10 s je Schlüssel, Reset bei jedem Ereignis. Danach eine Stabilitätsprüfung: Grösse und mtime aller Dateien im Teilbaum zweimal im Abstand von 2 s gleich, sonst neu warten.
    - Je Debounce-Stapel laufen zuerst die verschwundenen Schlüssel (fehlend markieren), dann die vorhandenen (Umbenennen behält so die ID über `ino`).
    - Ereignisse auf temporären Namen zählen nicht. `OVERFLOW` löst einen Vollscan aus.
19. **Zeitplan:** Täglicher Vollscan um `LIBER_SCAN_ZEIT` (Vorgabe `03:30`, Systemzeitzone), dazu ein Scan 30 s nach dem Start. Beide sind inkrementell: Sie laufen alles ab, aber extrahieren nur, wo sich bei einer Datei Grösse, mtime oder ino geändert hat. Es läuft höchstens ein Scan gleichzeitig (Mutex), Teilscans des Watchers warten darauf.
20. **Schattenbericht:** `GET /api/verwaltung/schatten` (nur `admin`, gelesen mit dem Token des Aufrufers, auch im Prüfmodus erlaubt) vergleicht je Pfad ABS gegen nativ. Verglichen werden:
    - Anzeigetitel, Autor-Text, Reihen-Text, Format.
    - Dauer und je Spur die Dauer, jeweils ±0,5 s.
    - Spuranzahl und Spur-Reihenfolge: die ino-Folge aus ABS `contentUrl` gegen die ino-Folge von `spur`→`datei`.
    - Kapitelanzahl und Kapitelstarts ±0,5 s, Cover vorhanden ja/nein, fehlt/ungültig.

    Dazu kommen die Listen «nur in ABS» und «nur nativ». Fortschritt wird nicht verglichen (Etappe 3). Der Bericht nennt nur `relPath`, nie absolute Pfade. Er wird nie ins Repo geschrieben.
21. **Kein Live-Risiko:** Tests schreiben nur in eigene Temp-Ordner mit synthetischen Dateien. `/srv/medien` wird nur in Task 21 gelesen (und im bestehenden `echteCbrOeffnen`), nie beschrieben. Die Prüfinstanz läuft mit `VERWALTUNG_NUR_LESEN=1` und eigenem `STATE_DIR`/`CACHE_DIR` unter `mktemp -d`; beide werden danach gelöscht, weil die Web-Sitzung dort ein ABS-Token speichert.

## Global Constraints

- Alles aus Teil 1–7 gilt weiter:
  - Das Repo ist öffentlich: keine Tailnet-Namen, keine Tokens, keine echten Buchtitel oder Pfade aus der privaten Bibliothek, nur `<host>`.
  - Oberfläche, Kommentare und Log-Texte sind deutsch.
  - Buch-IDs werden mit `BuchIdPruefen` geprüft.
- Testmedien sind synthetisch und werden im Test erzeugt: EPUB per `ZipOutputStream` wie `TestEpub`, PDF per PDFBox, CBZ per ZIP, CBR als ZIP-Inhalt mit Endung `.cbr`, Audio per `ffmpeg -f lavfi -i anullsrc`. Kein urheberrechtlich geschützter Inhalt, keine Binärdateien über 50 KB im Repo.
- Tests, die `ffmpeg`/`ffprobe` brauchen, werden ohne die Programme übersprungen (`assumeTrue`). Mit `LIBER_TESTS_STRENG=1` (Nix-Check und CI) schlagen sie stattdessen fehl. Programmpfade kommen aus `FFPROBE`/`FFMPEG`, Vorgabe `ffprobe`/`ffmpeg`.
- Kindprozesse laufen ohne Shell, mit `--` vor Pfaden, `LC_ALL=C.UTF-8`, mit Zeitlimit und `destroyForcibly()` bei Ablauf, Stdout ganz gelesen (wie `RarArchiv`).
- Neue Umgebungsvariablen (alle mit Vorgabe, keine Pflicht):
  - `LIBER_BACKEND` = `abs` | `nativ` (Vorgabe `abs`; Unbekanntes → `abs` mit Warnung).
  - `LIBER_SCHATTEN` = `1` schaltet den Schattenscanner unter `abs` ein.
  - `BUECHER_DIR` (Vorgabe `$MEDIEN_DIR/buecher`) und `HOERBUECHER_DIR` (Vorgabe `$MEDIEN_DIR/hoerbuecher`).
  - `LIBER_SCAN_ZEIT` (Vorgabe `03:30`), `FFPROBE`, `FFMPEG`.
- Feste Fehlertexte (als `Fehler(meldung)`):
  - `"Im Probebetrieb nicht verfügbar"` (503)
  - `"Fortschritt im Probebetrieb nicht verfügbar"` (503)
  - `"Schattenbetrieb aus"` (503)
  - bestehend: `"Nicht gefunden"` (404), `"Zugriff verweigert"` (403), `"Anmeldung abgelaufen"` (401)
- Datenmodell: Schema 7 wie in Task 6. Namen aus der Spec, geschärft wie dort angegeben.
- Version am Schluss überall `0.9.0`, App `versionCode = 10`. Der App-Inhalt ist unverändert, die Version gilt für das ganze Projekt wie bisher.
- Gerätetests gibt es in Etappe 1 keine (nur Server). Nicht pushen ohne Entscheid des Betreibers.

## Review Focus

1. **ABS-Abbildung verliert etwas.** Betroffen sind Autoren- oder Reihennamen mit «, » oder «#», leere oder nur aus Leerzeichen bestehende Felder und Reihen ohne Nummer. Liste, Detail, Suche und Verlauf müssen unter `abs` byte-gleich wie 0.8.0 bleiben.
   - Test: Task 1 `kurzWieVorherFuerAlleFixtures`, `autorUndReiheVerlustfrei`.
2. **Shelfmark kopiert noch** (wachsende Datei, `.part` wird umbenannt, Ordner zuerst leer angelegt). Es entsteht kein halbes Buch: keins mit 0 Spuren als ungültig und keins mit falscher Dauer. Gescannt wird erst nach stabiler Grösse.
   - Test: Task 17 `wachsendeDateiWartetBisStabil`, `partDateiWirdIgnoriertBisUmbenannt`.
3. **Kaputte oder hängende Datei** (abgeschnittenes ZIP, PDF ohne Seiten, Audio mit Müll, ffprobe hängt). Das Buch ist ungültig mit Titel aus dem Ordnernamen. Alle anderen Bücher werden fertig gescannt.
   - Test: Task 9 `kaputtesPdfUngueltig`, Task 11 `ffprobeZeitlimitWirdUngueltig`, Task 16 `einKaputtesBuchStopptScanNicht`.
4. **Medienordner nicht eingehängt oder leer** (Mount weg, Platte schläft). Kein Buch wird als fehlend markiert. Kommt der Ordner zurück, sind alle IDs gleich.
   - Test: Task 16 `wurzelWegMarkiertNichts`, `wurzelLeerMarkiertNichts`.
5. **Pfad- und Range-Ausbruch.** Ein Symlink im Medienordner zeigt nach `/etc`, oder ein `relpfad` enthält `..`. Dazu kommen Range-Angriffe: `bytes=-0`, `bytes=5-2`, mehrere Bereiche, Ende hinter der Datei. Es gibt 403 bzw. 416 oder ein sauber gekapptes 206, nie Inhalte ausserhalb der Wurzel.
   - Test: Task 7 `symlinkNachAussenWirdIgnoriert`, Task 18 `symlinkAusbruch403`, `rangeFaelle`.

---

### Task 1: Domäne und verlustfreie ABS-Abbildung

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/Buch.kt`, `server/src/main/kotlin/app/liber/server/abs/AbsAbbildung.kt`
- Modify: `server/src/main/kotlin/app/liber/server/abs/AbsDto.kt`:
  - `AbsItem` bekommt `path: String = ""` (nur intern, nie nach aussen).
  - `AbsMedia` bekommt `coverPath: String? = null`.
  - `AbsBibliothek` bekommt `folders: List<AbsOrdner> = emptyList()`, mit `@Serializable data class AbsOrdner(val fullPath: String = "")`.
- Test: `server/src/test/kotlin/app/liber/server/abs/AbsAbbildungTest.kt`

**Interfaces:**
- Produces (`app.liber.server.bibliothek`):
  - `data class Reihe(val name: String, val folge: String?)`
  - `data class Buch(val id: String, val titel: String, val untertitel: String?, val autoren: List<String>, val sprecher: List<String>, val reihen: List<Reihe>, val format: BuchFormat, val hinzugefuegt: Long, val geaendert: Long, val dauer: Double?, val groesse: Long?, val beschreibung: String?, val isbn: String?, val genres: List<String>, val gruppe: String, val relPfad: String, val fehlt: Boolean, val ungueltig: Boolean)`. `titel` ist roh (mit Unterstrichen), `beschreibung` ist Text, `gruppe` ist ABS-`libraryId` bzw. die native Wurzel-ID als Text.
  - `fun Buch.autorText(): String?` = `autoren.joinToString(", ")`, null wenn blank.
  - `fun Buch.reiheText(): String?` = je Reihe `"name #folge"` bzw. `"name"`, mit `", "` verbunden, null wenn blank.
  - `fun Buch.zuKurz(anteil: Double?): BuchKurz` mit derselben Regel wie heute `AbsItem.zuKurz`: `anzeigeTitel(titel)`, `dauerSekunden` nur bei `HOERBUCH` und > 0.
  - `data class Lesestand(val buchId: String, val anteil: Double, val locator: String?, val fertig: Boolean, val fertigAm: Long?, val sekunden: Double?, val aktualisiert: Long)`, `fun Lesestand.gelesen(): Boolean` = `anteil > 0 || fertig`.
  - `data class Ich(val id: String, val name: String)`
  - `class Aufrufer(val token: String, private val laden: suspend (String) -> Ich)` mit `suspend fun ich(): Ich` (einmal je Aufrufer geladen, dann gemerkt).
  - `anzeigeTitel` zieht von `abs/AbsClient.kt` nach `Buch.kt` (gleiche Funktion, `internal`); `AbsClient` importiert sie.
- Produces (`AbsAbbildung.kt`, `internal`):
  - `fun AbsItem.zuBuch(): Buch`:
    - `autoren = authorName?.split(", ")`, wenn nicht blank, sonst leer.
    - `reihen = seriesName?.split(", ")` mit `Regex("^(.+) #(\\S+)$")` je Teil.
    - `format` wie bisher `zuKurz`, `gruppe = libraryId`, `geaendert = updatedAt`.
    - `groesse = media.ebookFile?.metadata?.size ?: media.size ?: size`, `beschreibung = descriptionPlain ?: description`.
  - `fun AbsFortschritt.zuLesestand(): Lesestand?`: null ohne `libraryItemId`; `anteil = anteil()`, `fertigAm = finishedAt`, `sekunden = currentTime`, `aktualisiert = lastUpdate`.
  - `AbsItem.zuKurz(…)` bleibt vorerst und wird in Task 4 entfernt.

- [ ] **Step 1: Tests schreiben** (`AbsAbbildungTest`):
  - `kurzWieVorherFuerAlleFixtures`: Für jedes Item aus `items.json`, `items-verwaltung.json`, `in-progress.json`, `item-*.json` gilt `item.zuBuch().zuKurz(0.3) == item.zuKurz(0.3)`.
  - `autorUndReiheVerlustfrei`: Fälle `authorName` `"A, B"`, `"  "`, `""`, `null`; `seriesName` `"Reihe #1.5, Andere"`, `"Foo #bar"`, `"X #"`. Es gilt `zuBuch().autorText() == authorName?.takeIf { it.isNotBlank() }`, ebenso für die Reihe.
  - `lesestandOhneItemIdNull`, `lesestandAnteilEbookVorProgress`.
  - `aufruferLaedtIchNurEinmal`: zählender `laden`-Lambda, zweimal `ich()` ergibt 1 Aufruf.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AbsAbbildungTest*'` → FAIL (Typen fehlen).
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS (alle).
- [ ] **Step 5: Commit**: `git commit -m "Server: Domänenobjekte Buch/Lesestand und verlustfreie ABS-Abbildung"`

### Task 2: Schnittstelle `Backend` und ABS-Umsetzung

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/backend/Backend.kt`, `server/src/main/kotlin/app/liber/server/abs/AbsBackend.kt`
- Create: `server/src/main/kotlin/app/liber/server/DateiAntwort.kt`: `DATEI_CSP`, `Durchreiche`, `durchreichen` ziehen unverändert aus `Routen.kt` hierher und werden `internal`.
- Modify: `server/src/main/kotlin/app/liber/server/Routen.kt` (nur das Verschieben)
- Test: `server/src/test/kotlin/app/liber/server/abs/AbsBackendTest.kt`

**Interfaces:**
- Produces (`app.liber.server.backend`):
  - `enum class BackendArt { ABS, NATIV }`
  - `class AnmeldungAbgelehnt : Exception()` (falsche Zugangsdaten), `class NichtVerfuegbar(meldung: String) : Exception(meldung)` (503), `class NichtGefunden(meldung: String = "Nicht gefunden") : Exception(meldung)` (404).
  - `interface Konten`:
    - `suspend fun anmelden(benutzer: String, passwort: String): AnmeldeAntwort` (wirft `AnmeldungAbgelehnt`)
    - `suspend fun ich(token: String): Ich`
  - `interface Bibliothek`:
    - `suspend fun buecher(a: Aufrufer): List<Buch>`
    - `suspend fun buch(a: Aufrufer, id: String): Buch`
    - `suspend fun suchen(a: Aufrufer, q: String): List<Buch>`
    - `suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt`
    - `suspend fun dateipfad(a: Aufrufer, id: String): Path` (real, geprüft)
    - `suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall)`
    - `suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall)`
    - `suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall)`
    - `suspend fun loeschen(a: Aufrufer, id: String): Boolean` (false = keine Berechtigung)
    - `suspend fun scanAnstossen(a: Aufrufer)`
  - `interface Fortschritte`:
    - `suspend fun alle(a: Aufrufer): List<Lesestand>`
    - `suspend fun weiter(a: Aufrufer): List<Buch>` («Weiterlesen», schon sortiert)
    - `suspend fun von(a: Aufrufer, id: String): Fortschritt?`
    - `suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double?`: Nur Anmeldefehler gehen weiter, sonst null; heute `fortschrittOderNull`.
    - `suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen)`
  - `class Backend(val art: BackendArt, val konten: Konten, val bibliothek: Bibliothek, val fortschritte: Fortschritte)` mit `companion fun abs(abs: AbsClient, einst: Einstellungen): Backend`.
- Produces (`AbsBackend.kt`): `AbsKonten(abs)` (mit dem `IchCache` aus `Routen.kt`, 5 min; `AbsFehler(401)` beim Login → `AnmeldungAbgelehnt`), `AbsBibliothek(abs, einst)` und `AbsFortschritte(abs)`. Jede Methode macht genau die ABS-Aufrufe der bisherigen Route bzw. `AbsClient`-Methode:
  - `buecher` = `itemsRoh` → `zuBuch`.
  - `buch` = `GET /api/items/{id}?expanded=1` → `zuBuch`.
  - `suchen` = `buecher` + die bisherige Wort-UND-Filterung über `normalisiert(titel anzeige, autorText, reiheText)`.
  - `dateipfad` = bisheriges `buchPfad`; der Inhalt von `lesen/BuchPfad.kt` zieht hierher, die Datei entfällt.
  - `alle` = `meFortschritt` → `zuLesestand`.
  - `weiter` = `/api/me/items-in-progress?limit=1000` → `zuBuch`.
  - `loeschen` = bisheriges `inAbsGeloescht`.
  - Die `…Ausliefern`-Methoden nutzen `abs.cover/ebook/spur` + `durchreichen` mit dem `Range` aus `call`.

- [ ] **Step 1: Tests schreiben** (`AbsBackendTest`, MockEngine mit den bestehenden Fixtures, zählt Pfade):
  - `buecherGleicheAufrufeWieItemsRoh`: genau `/api/libraries` + je Buch-Bibliothek `/items`.
  - `weiterSortierungAusAbs`, `alleOhneItemIdFehlen`.
  - `anmeldenFalsch401WirdAnmeldungAbgelehnt`, `anmeldenAbs502BleibtAbsFehler`.
  - `ichGecacht`: zwei `ich("T")` ergeben einen `/api/me`.
  - `anteilFuerDetail401GehtWeiter502Null`.
  - `suchenWortUndWieVorher`: «kafka process» findet «Der Process» von Kafka.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AbsBackendTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Schnittstelle Backend mit ABS-Umsetzung"`

### Task 3: Routen und Web-Anmeldung über `Backend`

**Files:**
- Modify: `server/src/main/kotlin/app/liber/server/Routen.kt`, `…/web/WebRouten.kt`, `…/Main.kt`
- Test: `server/src/test/kotlin/app/liber/server/BackendRoutenTest.kt` (neu); bestehende Tests bleiben unverändert dank Überladung.

**Interfaces:**
- Consumes: Task 2.
- Produces:
  - `fun Application.liber(backend: Backend, einst: Einstellungen, shelfmark: ShelfmarkClient, anfragenDb: AnfrageDb?, abgleich: Abgleich?, vorschlaege: VorschlagDienst? = null, webSitzungen: WebSitzungen? = null, pubProxy: PubProxy? = null, verwaltung: AbsVerwaltung? = null, rechte: RechteCache? = null, coverVorschau: CoverVorschau? = null, coverUploads: CoverUploads = CoverUploads(), abs: AbsClient? = null)`. `abs` braucht nur die Verwaltung; sie wird nur eingehängt, wenn `abs`, `verwaltung` und `rechte` gesetzt sind.
  - `internal fun Application.liber(abs: AbsClient, einst: Einstellungen, …gleiche Parameter wie 0.8.0…)` ruft die neue mit `Backend.abs(abs, einst)` und `abs = abs`.
  - `internal suspend fun ApplicationCall.aufrufer(konten: Konten): Aufrufer?` = `token()?.let { Aufrufer(it, konten::ich) }`.
  - `fun Route.webRouten(konten: Konten, sitzungen: WebSitzungen?)`
  - StatusPages zusätzlich:
    - `NichtGefunden` → 404 `Fehler(meldung)`.
    - `NichtVerfuegbar` → 503 `Fehler(meldung)`.
    - `AnmeldungAbgelehnt` → 401 «Benutzername oder Passwort falsch».
  - Alle Routen ab `/bibliothek` bis `/fortschritt` nutzen nur noch `backend.…`. Detail = `BuchDetail(kurz = buch.zuKurz(anteilFuerDetail), beschreibung, seiten = null, dauerSekunden = dauer?.takeIf { it > 0 }, dateiGroesse = groesse, ausAnfrage = …)`.
  - `ichCache.von(token)` wird überall `a.ich()`.

- [ ] **Step 1: Tests schreiben** (`BackendRoutenTest`, mit einem Fake-`Backend` aus Lambdas, ohne ABS):
  - `nichtGefunden404`, `nichtVerfuegbar503MitMeldung`, `anmeldungAbgelehnt401`.
  - `bibliothekFiltertTypUeberBackend`.
  - `sucheNutztBackendSuchen`: Leere Suche → 400 ohne Backend-Aufruf.
  - `detailSetztDauerAuchFuerEbook` (wie heute: `dauerSekunden` in `BuchDetail` für alle Formate > 0).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*BackendRoutenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.** `Main.kt` baut `Backend.abs(abs, einst)` und ruft die neue `liber(…)`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, und das Gate aus Ruling 2 ist leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: Routen und Web-Anmeldung sprechen nur noch mit Backend"`

### Task 4: Profil, Vorschläge, Abgleich und Verwaltungslisten auf Domänenobjekten

**Files:**
- Modify: `…/vorschlag/Leseprofil.kt`, `…/vorschlag/Vorschlaege.kt`, `…/anfrage/Abgleich.kt`, `…/verwaltung/Regeln.kt` (nur die Listenregeln bis `zuEintrag`), `…/verwaltung/VerwaltungRouten.kt`, `…/Routen.kt`, `…/Main.kt`, `…/abs/AbsClient.kt` (`AbsItem.zuKurz` entfällt; `buecher`/`inArbeit` bleiben für `AbsClientTest` und rechnen über `zuBuch().zuKurz(…)`)
- Modify (nur Aufbau, Ruling 2): `LeseprofilTest`, `VorschlaegeTest`, `AbgleichTest` (anfrage und verwaltung), `RegelnTest`, `UebersichtTest`, `EntfernenTest`, `ScanTest`

**Interfaces:**
- Consumes: Task 1–3.
- Produces:
  - `fun leseprofil(buecher: List<Buch>, staende: List<Lesestand>): Leseprofil`
  - `fun verlauf(buecher: List<Buch>, staende: List<Lesestand>): List<VerlaufEintrag>`
  - Gleiche Regeln: Autoren aus `autoren`, die Reihe aus `reihen.firstOrNull()` mit `folge?.toDoubleOrNull()` als Nummer, `gelesen()`, Gewicht fertig 2 / sonst 1, höchstens 100, `fertigAm` nur wenn fertig.
  - `class VorschlagDienst(shelfmark, quellen, aufloeser, bibliothek: Bibliothek, fortschritte: Fortschritte, speicher, anfragenDb, sprache, uhr, scope, warteMs)`. `fuer`, `anstossen`, `genreWahl` und `genresSetzen` nehmen `a: Aufrufer` statt `token: String`.
  - `class Abgleich(db, shelfmark, bibliothek: Bibliothek, hintergrund: Aufrufer?, takt, uhr)`: `hintergrund` ersetzt `adminToken`; `zuordnenFuer(benutzer: String, a: Aufrufer)`; der Scan nach «fertig» läuft über `bibliothek.scanAnstossen(hintergrund)`.
  - `Regeln.kt`:
    - `fehlend(buecher: List<Buch>)`, `bibliothekWirktOffline(buecher: List<Buch>, gruppe: String)`, `doppelteGruppen(buecher: List<Buch>)` (Autor über `autorText()`), `dateinamenTitel(buecher: List<Buch>)`, `Buch.zuEintrag()`.
    - Metadaten-Regeln (`zuMetadatenStand`, `mediaPatch`, Treffer) bleiben auf `AbsItem`.
  - `verwaltungRouten(abs: AbsClient, bibliothek: Bibliothek, konten: Konten, verwaltung, rechte, …)`: Übersicht, Offline-Prüfung und «doppelt» über `bibliothek.buecher`, Scan über `bibliothek.scanAnstossen`. `FEHLT` prüft weiter frisch über `verwaltung.item`.

- [ ] **Step 1: Tests anpassen** (nur Aufbau): Die Hilfen `item(…)`/`fort(…)` liefern `….zuBuch()`/`….zuLesestand()!!`, Dienste werden mit `Backend.abs(…)`-Teilen gebaut. Dazu ein neuer Test `LeseprofilTest.reiheOhneNummerZaehltOhneNummer`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test` → FAIL (Kompilierfehler der neuen Signaturen in `main`).
- [ ] **Step 3: Umsetzen.** Main baut `Abgleich(anfragen, shelfmark, backend.bibliothek, adminToken?.let { Aufrufer(it, backend.konten::ich) })`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS. Das Gate aus Ruling 2 ist leer, und `grep -rn "AbsItem\|AbsFortschritt" server/src/main/kotlin/app/liber/server/{vorschlag,anfrage,Routen.kt}` findet nichts.
- [ ] **Step 5: Commit**: `git commit -m "Server: Profil, Vorschläge, Abgleich und Verwaltungslisten ohne ABS-Formen"`

### Task 5: Abhängigkeiten und Nix (PDFBox, imageio-jpeg, ffmpeg)

**Files:**
- Modify: `gradle/libs.versions.toml`, `server/build.gradle.kts`, `nix/deps.json`, `nix/server-jvm.nix`, `.github/workflows/ci.yml`, `THIRD_PARTY_NOTICES.md`
- Test: `server/src/test/kotlin/app/liber/server/bibliothek/WerkzeugeTest.kt`

**Interfaces:**
- Produces:
  - `libs.pdfbox` (`org.apache.pdfbox:pdfbox`; die aktuelle 3.0.x-Version vorher auf Maven Central prüfen, Recherche nennt 3.0.7) und `libs.twelvemonkeys.jpeg` (`com.twelvemonkeys.imageio:imageio-jpeg`, `version.ref = "twelvemonkeys"`). Beide als `implementation`.
  - `object Werkzeuge` in `server/src/main/kotlin/app/liber/server/bibliothek/Werkzeuge.kt`: `val ffprobe: String = System.getenv("FFPROBE") ?: "ffprobe"`, `val ffmpeg` ebenso, `fun vorhanden(programm: String): Boolean` (startet `programm -version` mit 5 s Zeitlimit).
  - Testhilfe `server/src/test/kotlin/app/liber/server/bibliothek/Voraussetzung.kt`: `fun braucht(programm: String)`. Sie ruft `assumeTrue(Werkzeuge.vorhanden(programm))` auf; mit `LIBER_TESTS_STRENG=1` gibt es stattdessen `fail("… fehlt")`.
  - `server-jvm.nix`:
    - `ffmpeg-headless` als Argument und in `nativeCheckInputs`.
    - Im `env` des Checks `FFPROBE`/`FFMPEG` mit `lib.getExe' ffmpeg-headless "ffprobe"` bzw. `"ffmpeg"` und `LIBER_TESTS_STRENG = "1"`.
    - Im Wrapper `--set-default FFPROBE …` und `--set-default FFMPEG …`.
    - `meta.description` neu: «Liber: Lese-Server mit eigener Bibliothek (Comics, EPUB, PDF, Hörbücher)».
  - CI: Schritt `sudo apt-get update && sudo apt-get install -y --no-install-recommends ffmpeg` vor den Tests, Env `LIBER_TESTS_STRENG: '1'`.
  - THIRD_PARTY_NOTICES: PDFBox (+ `pdfbox-io`, `fontbox`, `commons-logging`, je Lizenz laut `deps.json`, Apache-NOTICE-Text in «Apache-2.0 NOTICE files») und imageio-jpeg unter «Shipped in the server». FFmpeg unter «Programs used at runtime, not shipped».

- [ ] **Step 1: Test schreiben**: `WerkzeugeTest.ffprobeUndFfmpegLaufen` (`braucht("ffprobe")`, `braucht("ffmpeg")`) und `WerkzeugeTest.pdfboxLaedt` (`Loader.loadPDF` eines leeren, im Test gebauten `PDDocument` mit einer Seite).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*WerkzeugeTest*'` → FAIL (PDFBox fehlt).
- [ ] **Step 3: Umsetzen**, dann `deps.json` neu: `nix build .#server.mitmCache.updateScript && ./result`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS (mit `nix shell nixpkgs#ffmpeg-headless` laufen die ffmpeg-Tests). Danach `nix build .#server` → PASS (Check mit `LIBER_TESTS_STRENG=1`). Und `./result/bin/liber-server` setzt `FFPROBE`: `grep FFPROBE result/bin/.liber-server-wrapped` o. ä. zeigt den Store-Pfad.
- [ ] **Step 5: Commit**: `git commit -m "Server: PDFBox, imageio-jpeg und ffmpeg-headless; Nix, CI, Lizenzen"`

### Task 6: Schema 7 und `BibliothekDb`

**Files:**
- Modify: `server/src/main/kotlin/app/liber/server/anfrage/AnfrageDb.kt` (`migrierenAuf7`, `PRAGMA foreign_keys = ON`)
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/BibliothekDb.kt`
- Test: `server/src/test/kotlin/app/liber/server/bibliothek/BibliothekDbTest.kt`, `server/src/test/kotlin/app/liber/server/DatenbankUmzugTest.kt` (neuer Fall)

**Interfaces:**
- Produces, Schema 7 (eine Transaktion, `PRAGMA user_version = 7`):
  - `wurzel(id INTEGER PRIMARY KEY, pfad TEXT NOT NULL UNIQUE, art TEXT NOT NULL)`
  - `buch`:

    ```
    id TEXT PRIMARY KEY, wurzel INTEGER NOT NULL REFERENCES wurzel(id),
    relpfad TEXT NOT NULL, ist_datei INTEGER NOT NULL,
    dev INTEGER, ino INTEGER, fingerprint TEXT, groesse INTEGER, format TEXT NOT NULL,
    titel TEXT NOT NULL, untertitel TEXT, beschreibung_html TEXT, beschreibung TEXT,
    isbn TEXT, asin TEXT, sprache TEXT, verlag TEXT, jahr TEXT,
    genres TEXT NOT NULL DEFAULT '[]', tags TEXT NOT NULL DEFAULT '[]',
    dauer REAL, cover TEXT, cover_hash TEXT,
    hinzugefuegt INTEGER NOT NULL, geaendert INTEGER NOT NULL, gescannt INTEGER NOT NULL,
    fehlt_seit INTEGER, ungueltig INTEGER NOT NULL DEFAULT 0, von_hand TEXT NOT NULL DEFAULT '[]',
    UNIQUE (wurzel, relpfad)
    ```

    Index auf `(dev, ino)` und auf `fingerprint`.
  - `buch_person(buch TEXT REFERENCES buch(id) ON DELETE CASCADE ON UPDATE CASCADE, name TEXT NOT NULL, rolle TEXT NOT NULL, pos INTEGER NOT NULL)`; `buch_reihe(buch …gleich…, name TEXT NOT NULL, folge TEXT, pos INTEGER NOT NULL)`.
  - `datei(buch …, relpfad TEXT NOT NULL, dev INTEGER, ino INTEGER, groesse INTEGER NOT NULL, mtime INTEGER NOT NULL, art TEXT NOT NULL, PRIMARY KEY (buch, relpfad))`; `art` ist `ebook` | `ebook_neben` | `audio` | `bild` | `beigabe` | `sonst`.
  - `spur(buch …, idx INTEGER NOT NULL, datei TEXT NOT NULL, start REAL NOT NULL, dauer REAL NOT NULL, mime TEXT NOT NULL, PRIMARY KEY (buch, idx))`; `datei` = relpfad.
  - `kapitel(buch …, idx INTEGER NOT NULL, start REAL NOT NULL, ende REAL NOT NULL, titel TEXT NOT NULL, PRIMARY KEY (buch, idx))`
  - `ignoriert(pfad TEXT NOT NULL, dev INTEGER, ino INTEGER, grund TEXT NOT NULL, seit INTEGER NOT NULL)`
  - `CREATE VIRTUAL TABLE buch_fts USING fts5(buch UNINDEXED, titel, personen, reihe, beschreibung, tokenize='unicode61 remove_diacritics 2', prefix='2 3')`
  - `benutzer`, `token`, `fortschritt` und `anbieter_cache` kommen in Etappe 2 (Schema 8).
- Produces (`BibliothekDb(db: AnfrageDb)`; alle Zugriffe `synchronized(db)` über `db.verbindung`):
  - `enum class WurzelArt { BUECHER, HOERBUECHER }`, `data class Wurzel(val id: Long, val pfad: Path, val art: WurzelArt)`
  - `data class BuchZeile(val buch: Buch, val wurzelId: Long, val istDatei: Boolean, val dev: Long?, val ino: Long?, val fingerprint: String?, val beschreibungHtml: String?, val asin: String?, val sprache: String?, val verlag: String?, val jahr: String?, val tags: List<String>, val cover: String?, val coverHash: String?, val gescannt: Long, val fehltSeit: Long?, val vonHand: Set<String>)`. `buch.fehlt == (fehltSeit != null)`.
  - `data class DateiZeile(val relPfad: String, val dev: Long?, val ino: Long?, val groesse: Long, val mtime: Long, val art: String)`, `data class SpurZeile(val idx: Int, val datei: String, val start: Double, val dauer: Double, val mime: String)`, `data class KapitelZeile(val idx: Int, val start: Double, val ende: Double, val titel: String)`
  - `fun wurzel(pfad: Path, art: WurzelArt): Wurzel` (legt an, falls neu)
  - `fun zeilen(wurzelId: Long? = null): List<BuchZeile>`, `fun zeile(id: String): BuchZeile?`
  - `fun alle(): List<Buch>` (nach `hinzugefuegt` absteigend, mit Personen und Reihen in `pos`-Reihenfolge, auch fehlende, wie ABS)
  - `fun dateien(id): List<DateiZeile>`, `fun spuren(id): List<SpurZeile>`, `fun kapitel(id): List<KapitelZeile>`
  - `fun speichern(z: BuchZeile, dateien: List<DateiZeile>, spuren: List<SpurZeile>?, kapitel: List<KapitelZeile>?, fts: FtsText)` in einer Transaktion. Personen und Reihen werden aus `z.buch` ersetzt; `spuren`/`kapitel` null heisst unverändert lassen.
  - `fun fehltSetzen(ids: Collection<String>, seit: Long)` (nur wo `fehlt_seit IS NULL`)
  - `fun ignoriert(): List<IgnoriertEintrag>` mit `data class IgnoriertEintrag(val pfad: String, val dev: Long?, val ino: Long?)`, und `fun ignorieren(pfad, dev, ino, grund, seit)` (Etappe 2 und Tests)
  - `data class FtsText(val titel: String, val personen: String, val reihe: String, val beschreibung: String)`, `fun suchen(ausdruck: String, max: Int = 200): List<String>` (Buch-IDs nach `bm25` wie Ruling 15)

- [ ] **Step 1: Tests schreiben**:
  - `DatenbankUmzugTest.version6Auf7BehaeltAnfragen`: Eine v6-DB mit Anfrage und Web-Sitzung wird geöffnet → `user_version = 7`, Anfrage und Sitzung da, `buch_fts` existiert.
  - `BibliothekDbTest`:
    - `speichernUndLesenRundweg`
    - `kindzeilenFolgenIdUmschreibung`: `UPDATE buch SET id='neu'` → `spuren("neu")` voll.
    - `spurenNullBleibenStehen`
    - `fehltSetzenNurEinmal`: `fehlt_seit` bleibt der erste Wert.
    - `alleSortiertNachHinzugefuegt`
    - `ftsFindetUndRankt`: Titeltreffer vor Beschreibungstreffer.
    - `zweitesOeffnenIdempotent`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*BibliothekDbTest*' --tests '*DatenbankUmzugTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Schema 7 mit Bibliothekstabellen und BibliothekDb"`

### Task 7: Ordnerlauf – Item-Grenzen

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/scan/Ordnerlauf.kt`
- Test: `server/src/test/kotlin/app/liber/server/bibliothek/scan/OrdnerlaufTest.kt`

**Interfaces:**
- Consumes: `Wurzel` (Task 6), `seitenSortieren`-Vergleicher (in `comic/Seitenreihenfolge.kt` wird `NATUERLICH` dafür `internal val NATUERLICHE_REIHENFOLGE`).
- Produces (`app.liber.server.bibliothek.scan`):
  - `enum class DateiArt { EBOOK, AUDIO, BILD, BEIGABE, SONST }`, `fun dateiArt(name: String): DateiArt` (Ruling 7)
  - `fun istTemporaer(name: String): Boolean` (Ruling 7, auch für den Watcher)
  - `data class GefundeneDatei(val relPfad: String, val pfad: Path, val art: DateiArt, val groesse: Long, val mtime: Long, val dev: Long?, val ino: Long?)`. `relPfad` ist relativ zum Item-Ordner (bei Einzeldatei der Dateiname).
  - `data class Kandidat(val wurzel: Wurzel, val relPfad: String, val istDatei: Boolean, val pfad: Path, val dev: Long?, val ino: Long?, val dateien: List<GefundeneDatei>)`
  - `fun ordnerLaufen(wurzel: Wurzel, teilbaum: String? = null): List<Kandidat>`: `teilbaum` = oberster Eintrag unter der Wurzel (Ruling 18), null = alles. `dev`/`ino` kommen aus `Files.readAttributes(p, "unix:dev,ino")`. Symlinks werden nicht verfolgt (`NOFOLLOW_LINKS`); ein Symlink wird übersprungen.

- [ ] **Step 1: Tests schreiben** (Temp-Ordner, leere bzw. kleine Dateien):
  - `einzelneEpubInWurzelIstDateiItem`
  - `ordnerMitMp3IstEinItem`
  - `cdOrdnerGehoerenZumEltern`: `Titel/CD1/a.mp3`, `Titel/CD2/b.mp3` → 1 Item `Titel` mit 2 Dateien.
  - `verschachtelterItemOrdnerGehoertZumOberen`
  - `autorReiheTitelDreiEbenen`
  - `temporaereNamenIgnoriert`: `.x`, `a.part`, `_UNPACK_x/`, `a.crdownload`, `@eaDir/`.
  - `ignoreDateiBlendetOrdnerAus`
  - `symlinkNachAussenWirdIgnoriert`: Ein Symlink im Ordner nach einem Temp-Ordner ausserhalb ergibt keinen Kandidaten und keine Datei.
  - `teilbaumNurDieserZweig`
  - `ordnerOhneMedienKeinItem`
  - `beigabenUndBilderGehoerenZumItem`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*OrdnerlaufTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** mit `Files.walkFileTree` (ohne `FOLLOW_LINKS`). Danach werden die Item-Ordner bestimmt: Ordner mit direkten Mediendateien, CD-Ordner auf den Eltern umgehängt, Unter-Items in das oberste gefaltet.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Ordnerlauf mit Item-Grenzen wie ABS"`

### Task 8: Testmedien und EPUB/OPF-Leser

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/lesen/Metadaten.kt`, `…/bibliothek/lesen/EpubLeser.kt`
- Create (Test): `server/src/test/kotlin/app/liber/server/bibliothek/TestMedien.kt`, `…/bibliothek/lesen/EpubLeserTest.kt`

**Interfaces:**
- Produces:
  - `data class Metadaten(val titel: String? = null, val untertitel: String? = null, val autoren: List<String> = emptyList(), val sprecher: List<String> = emptyList(), val reihen: List<Reihe> = emptyList(), val beschreibungHtml: String? = null, val isbn: String? = null, val asin: String? = null, val sprache: String? = null, val verlag: String? = null, val jahr: String? = null, val genres: List<String> = emptyList(), val tags: List<String> = emptyList())`
  - `data class Gelesen(val meta: Metadaten, val cover: ByteArray?)`
  - `object EpubLeser`:
    - `fun lesen(pfad: Path): Gelesen`. Ablauf: `META-INF/container.xml` → `rootfile@full-path` → OPF mit `Parser.xmlParser()`. Das Cover kommt aus EPUB3 `properties~="cover-image"`, sonst EPUB2 `meta name=cover` → Manifest, sonst `guide reference type=cover` (Bild oder erstes `img` darin), sonst das erste Bild im Manifest.
    - `fun opfLesen(xml: String): Metadaten`, auch für Beigabe-OPF:
      - `dc:title`, `dc:creator` (Rolle `aut` oder ohne Rolle → Autor, `nrt` → Sprecher), `dc:language`, `dc:publisher`, `dc:date` (Jahr = erste vier Ziffern).
      - `dc:identifier` mit `opf:scheme` ISBN/ASIN oder `urn:isbn:`; ISBN nur Ziffern/X, Länge 10 oder 13.
      - `dc:description` als HTML; Calibre-Escapes werden einmal entschlüsselt.
      - `dc:subject` → Genres.
      - Reihe zuerst aus EPUB3 `belongs-to-collection` (+ `refines` `collection-type=series`, `group-position`), sonst aus `calibre:series`/`calibre:series_index`. Die Folge ohne `.0` («2.0» → «2»).
    - Ungültiges ZIP oder fehlendes OPF → `UngueltigeDatei(meldung)` (neue Klasse in `Metadaten.kt`).
  - `object TestMedien` (Test), mit eigenem Text und Bildern aus `BufferedImage`:
    - `fun epub(ziel: Path, titel: String = "Das Leuchtfeuer", autor: String? = "Ada Beispiel", reihe: Pair<String, String>? = null, epub3Reihe: Boolean = true, coverArt: CoverArt = CoverArt.EPUB3, isbn: String? = null, beschreibung: String? = "<p>Ein <b>kurzer</b> Text.</p>"): Path`
    - `enum class CoverArt { EPUB3, EPUB2_META, GUIDE, ERSTES_BILD, KEINS }`
    - `fun pngBytes(breite: Int, hoehe: Int, farbe: Int = 0x3366CC): ByteArray`

- [ ] **Step 1: Tests schreiben** (`EpubLeserTest`):
  - `epub3MetadatenUndReihe`
  - `calibreReiheWennKeinEpub3`
  - `epub3ReiheGewinntVorCalibre`
  - `coverAlleVierWege`: je `CoverArt` → `cover` sind PNG-Bytes; `KEINS` → null.
  - `isbnAusUrn`, `sprecherAusNrt`
  - `kaputtesZipWirftUngueltigeDatei`
  - `opfOhneTitelGibtNullTitel`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EpubLeserTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: EPUB- und OPF-Metadaten mit Reihe und Cover"`

### Task 9: PDF-Leser mit Zeitlimit

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/lesen/PdfLeser.kt`
- Modify (Test): `…/bibliothek/TestMedien.kt` (`fun pdf(ziel: Path, titel: String? = "Ein Bericht", autor: String? = "Bea Muster", xmpTitel: String? = null, seiten: Int = 2): Path` per PDFBox, Text in Helvetica)
- Test: `…/bibliothek/lesen/PdfLeserTest.kt`

**Interfaces:**
- Produces:
  - `class PdfLeser(private val zeitlimitMs: Long = 30_000)`
  - `fun lesen(pfad: Path): Gelesen`:
    - Laden über `Loader.loadPDF(file, IOUtils.createTempFileOnlyStreamCache())`.
    - Titel und Autor zuerst aus XMP (`dc:title`, `dc:creator`, mit jsoup-XML gelesen), sonst aus `/Info`. Ein `/Info`-Titel gleich dem Dateinamen gilt als leer. `Subject` und `Keywords` zählen nicht.
    - Cover = Seite 1 mit 100 dpi als JPEG-Bytes.
    - Läuft in einem eigenen Thread mit `Future.get(zeitlimitMs)`. Bei Ablauf oder Fehler kommt `UngueltigeDatei` (das Dokument wird geschlossen).

- [ ] **Step 1: Tests schreiben**:
  - `infoTitelUndAutor`
  - `xmpGewinntVorInfo`
  - `dateinameAlsTitelZaehltNicht`
  - `coverIstSeiteEins`: JPEG-Bytes, Breite > 0.
  - `kaputtesPdfUngueltig`: Erst nur `%PDF-1.7` + Müll, dann ein abgeschnittenes echtes PDF → `UngueltigeDatei`.
  - `zeitlimitGreift`: `PdfLeser(zeitlimitMs = 1)` auf einem 200-Seiten-PDF → `UngueltigeDatei` in unter 5 s.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*PdfLeserTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: PDF-Metadaten und Seite-1-Cover mit Zeitlimit"`

### Task 10: Comic-Leser (CBZ, CBR, ComicInfo)

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/lesen/ComicLeser.kt`
- Modify (Test): `…/bibliothek/TestMedien.kt` (`fun cbz(ziel: Path, seiten: Int = 3, comicInfo: String? = null, namen: List<String>? = null): Path`; CBR = dieselbe Funktion mit Endung `.cbr`)
- Test: `…/bibliothek/lesen/ComicLeserTest.kt`

**Interfaces:**
- Consumes: `oeffneArchiv`, `seitenSortieren` (comic).
- Produces:
  - `object ComicLeser`
  - `fun lesen(pfad: Path): Gelesen`:
    - `ComicInfo.xml` (ohne Gross/Klein, auch in Unterordnern) wird so abgebildet: `Title` → titel; `Series` + `Number` (sonst `Volume`) → Reihe; `Writer` (durch `,` getrennt) → Autoren; `Summary` → Beschreibung; `Year` → jahr; `LanguageISO` → sprache; `Genre` (durch `,` getrennt) → Genres.
    - Cover ist die Seite mit `Pages/Page[@Type="FrontCover"]@Image` (Index in `seitenSortieren`), sonst die erste Seite.
    - Ein Archiv ohne Bilder führt zu `UngueltigeDatei`.

- [ ] **Step 1: Tests schreiben**:
  - `comicInfoFelder`
  - `frontCoverSeiteGewinnt`
  - `ohneComicInfoErsteSeiteNatuerlich`: Namen `p10.png`, `p2.png` → Cover = `p2`.
  - `cbrMitZipInhalt`
  - `archivOhneBilderUngueltig`
  - `macosxOrdnerZaehltNicht`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ComicLeserTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS. Das echte RAR deckt weiterhin `ComicTest.echteCbrOeffnen` ab (lokal mit `/srv/medien`).
- [ ] **Step 5: Commit**: `git commit -m "Server: Comic-Metadaten aus ComicInfo und Cover"`

### Task 11: Audio-Leser (ffprobe), Spuren und Kapitel

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/lesen/AudioLeser.kt`, `…/bibliothek/lesen/Hoerbuchaufbau.kt`
- Modify (Test): `…/bibliothek/TestMedien.kt`. Neu ist `fun audio(ziel: Path, sekunden: Double = 2.0, tags: Map<String, String> = emptyMap(), kapitel: List<Pair<Double, String>> = emptyList(), mitBild: Boolean = false): Path`. Es läuft `ffmpeg -f lavfi -i anullsrc=r=8000:cl=mono -t <s>` plus `-metadata k=v` und eine `FFMETADATA1`-Kapiteldatei; mit Bild kommt ein PNG als `attached_pic` dazu. Das Format folgt der Endung (`.mp3`, `.m4b`).
- Create (Test): `server/src/test/resources/ffprobe/m4b-kapitel.json`, `mp3-track.json`, `ohne-tags.json` (von Hand geschrieben, nur ausgedachte Werte)
- Test: `…/bibliothek/lesen/AudioLeserTest.kt`, `…/bibliothek/lesen/HoerbuchaufbauTest.kt`

**Interfaces:**
- Produces:
  - `data class ProbeKapitel(val start: Double, val ende: Double, val titel: String)`
  - `data class AudioProbe(val dauer: Double, val tags: Map<String, String>, val kapitel: List<ProbeKapitel>, val hatBild: Boolean, val track: Int?, val disc: Int?)`. Tag-Schlüssel klein; `track`/`disc` aus `"3/20"` → 3.
  - `class AudioLeser(ffprobe: String = Werkzeuge.ffprobe, ffmpeg: String = Werkzeuge.ffmpeg, zeitlimitMs: Long = 30_000, bildZeitlimitMs: Long = 15_000)`:
    - `fun proben(pfad: Path): AudioProbe`, Aufruf `ffprobe -v quiet -print_format json -show_format -show_chapters -show_streams -- <pfad>`. Fehler, Zeitablauf oder Dauer ≤ 0 → `UngueltigeDatei`.
    - `fun bild(pfad: Path): ByteArray?`, Aufruf `ffmpeg -v quiet -i <pfad> -an -map 0:v:0 -frames:v 1 -c copy -f image2pipe -`.
  - `internal fun probeAusJson(json: String): AudioProbe`
  - `fun audioMime(endung: String): String`: mp3 `audio/mpeg`; m4a/m4b/mp4 `audio/mp4`; aac `audio/aac`; flac `audio/flac`; ogg/oga/opus `audio/ogg`; wav `audio/wav`; webm `audio/webm`; mka `audio/x-matroska`; wma `audio/x-ms-wma`; aiff `audio/aiff`.
  - `data class Hoerbuchaufbau(val spuren: List<SpurZeile>, val kapitel: List<KapitelZeile>, val dauer: Double, val meta: Metadaten)`
  - `fun hoerbuchBauen(dateien: List<Pair<GefundeneDatei, AudioProbe>>): Hoerbuchaufbau`:
    - Reihenfolge nach Ruling 8, Kapitel nach Ruling 9, `start` = Summe der vorigen Dauern.
    - Metadaten wie ABS aus den Tags der ersten Spur: titel = `album` vor `title`; autoren = `album_artist` vor `artist` (getrennt an `;`, `/`, ` & `); sprecher = `narrator` vor `composer`; Reihe = `series` + `series-part`, sonst `mvnm` + `mvin`, sonst `grouping`.
    - Ausserdem: beschreibung = `description` vor `comment`, jahr aus `date`/`year`, sprache = `language`, genres = `genre`.

- [ ] **Step 1: Tests schreiben**:
  - `HoerbuchaufbauTest` (reine Logik, mit `probeAusJson` aus den Fixtures):
    - `trackTagVorDateiname`
    - `natuerlicheSortierungOhneTags`: `2.mp3` vor `10.mp3`.
    - `discVorTrack`
    - `kapitelEinerDatei`
    - `kapitelMehrererDateienMitOffset`
    - `ohneKapitelKeineKapitelZeilen`
    - `albumVorTitel`
    - `reiheAusMvnm`
    - `startIstSummeDerDauern`
  - `AudioLeserTest` (`braucht("ffmpeg")`, `braucht("ffprobe")`):
    - `m4bMitKapitelnEchtGeprobt`
    - `mp3TagsEchtGeprobt`
    - `eingebettetesBildKommt`
    - `muellIstUngueltig`
    - `ffprobeZeitlimitWirdUngueltig`: Als `ffprobe` dient ein Testskript, das 60 s schläft; mit `zeitlimitMs = 500` kommt `UngueltigeDatei` in unter 5 s, und der Prozess ist danach beendet.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AudioLeserTest*' --tests '*HoerbuchaufbauTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** mit einer gemeinsamen Hilfe für Kindprozesse: `internal fun ausfuehren(befehl: List<String>, zeitlimitMs: Long): ByteArray` in `…/bibliothek/lesen/Prozess.kt` (Global Constraints).
- [ ] **Step 4: Grün prüfen**: `nix shell nixpkgs#ffmpeg-headless -c ./gradlew :server:test` → PASS ohne übersprungene Audio-Tests.
- [ ] **Step 5: Commit**: `git commit -m "Server: Hörbuch-Metadaten, Spuren und Kapitel über ffprobe"`

### Task 12: Ordnername, Beigaben, Zusammenführen und Extraktion je Kandidat

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/lesen/Ordnername.kt`, `…/bibliothek/lesen/Beigaben.kt`, `…/bibliothek/lesen/Extraktion.kt`
- Test: `…/bibliothek/lesen/OrdnernameTest.kt`, `…/bibliothek/lesen/BeigabenTest.kt`, `…/bibliothek/lesen/ExtraktionTest.kt`

**Interfaces:**
- Consumes: Tasks 7–11.
- Produces:
  - `fun ausOrdnername(relPfad: String, istDatei: Boolean): Metadaten`. Ausgangspunkt ist der Pfad relativ zur Wurzel; bei einer Datei ohne Endung.
    - Ebenen wie ABS `getBookDataFromDir`: die letzte Ebene ist der Titel, davor bei 3+ Ebenen die Reihe, davor der Autor.
    - Aus dem Titel werden herausgelöst: `[ASIN]` (`B0…` mit 10 Zeichen), `{Sprecher}`, ein Jahr `(2019)` bzw. `2019 - ` am Anfang, und mit Reihenordner `Vol. 3 - `, `Band 3 - `, `Book 3 - `, `3. ` und `3 - `.
    - Liber-Muster ohne Reihenordner: `^(.+?) (\d+(?:[.,]\d+)?) - (.+)$` → Reihe, Folge (ohne führende Nullen, `,` → `.`) und Titel.
    - Autor: `Nachname, Vorname` (genau ein Komma, je Teil ein Wort) → `Vorname Nachname`; getrennt an ` & ` und `; `.
    - Unterstriche bleiben roh (Anzeige über `anzeigeTitel`).
  - `fun nfoLesen(text: String): Metadaten` (Zeilen `Title:`, `Author:`, `Narrator:`, `Series Name:`, `Position in Series:`, `Genre:`, `Release Date:`, `Language:`, Rest nach `Book Description` als Beschreibung)
  - `fun absMetadatenLesen(json: String): Metadaten` (ABS-`metadata.json`: `title`, `subtitle`, `authors[]`, `narrators[]`, `series[]` als `"Name #n"`, `genres[]`, `tags[]`, `description`, `isbn`, `asin`, `language`, `publisher`, `publishedYear`)
  - `fun zusammenfuehren(nachRang: List<Metadaten>): Metadaten`: je Feld der erste nicht leere Wert (Listen: erste nicht leere Liste).
  - `data class Extrakt(val meta: Metadaten, val format: BuchFormat, val dauer: Double?, val hoerbuch: Hoerbuchaufbau?, val cover: ByteArray?, val ungueltig: Boolean, val primaer: String?)`. `primaer` ist der `relPfad` der primären E-Book-Datei.
  - `class Extraktion(val epub: (Path) -> Gelesen = EpubLeser::lesen, val pdf: (Path) -> Gelesen = PdfLeser()::lesen, val comic: (Path) -> Gelesen = ComicLeser::lesen, val audio: AudioLeser? = AudioLeser())` (Funktionen statt Objekte, damit Tests zählen können)
  - `fun extrahieren(k: Kandidat): Extrakt`:
    - Format und primäre Datei nach Ruling 7.
    - Metadaten nach Ruling 10: eingebettet (E-Book-Leser bzw. `hoerbuchBauen`), dann Beigaben (`*.opf` > `metadata.json` > `*.nfo`), dann `ausOrdnername`.
    - Cover nach Ruling 16: Ordnerbild vor eingebettetem Bild; Audio-Bild über `audio.bild` der ersten Spur mit `hatBild`.
    - `UngueltigeDatei` oder Zeitablauf heisst `ungueltig = true`, Metadaten nur aus Ordnername und Beigaben. `audio == null` (kein ffprobe) macht ein Hörbuch ungültig.
    - Ist am Ende kein Titel da, ist der Titel der letzte Pfadteil.

- [ ] **Step 1: Tests schreiben**:
  - `OrdnernameTest`:
    - `autorReiheTitel`
    - `autorTitel`
    - `nurTitel`
    - `reiheNummerTitelMuster`: «Die Stadt der Träumenden Bücher 01 - Buchhaim» → Reihe, Folge «1», Titel «Buchhaim».
    - `asinUndSprecherHeraus`
    - `jahrVorne`
    - `nachnameVorname`
    - `zweiAutorenMitUnd`
    - `unterstricheBleiben`
  - `BeigabenTest`: `nfoFelder`, `absMetadatenJson`, `zusammenfuehrenErsterNichtLeerer`.
  - `ExtraktionTest` (mit `TestMedien`):
    - `eingebettetVorBeigabeVorOrdner`: EPUB-Titel gewinnt vor OPF-Beigabe, vor dem Ordnernamen.
    - `ohneEingebettetGiltOpfBeigabe`
    - `ordnerbildVorEpubCover`
    - `kaputtesEpubUngueltigMitOrdnertitel`
    - `hoerbuchOhneFfprobeUngueltig`
    - `epubNebenMp3IstEbookFormatMitSpuren` (`braucht("ffmpeg")`)
    - `mehrereEbooksPrimaerNachRang`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*OrdnernameTest*' --tests '*BeigabenTest*' --tests '*ExtraktionTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Metadaten aus Ordnername und Beigaben, Extraktion je Buch"`

### Task 13: Identität – Pfad, ino, Fingerprint

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/scan/Identitaet.kt`
- Test: `…/bibliothek/scan/IdentitaetTest.kt`

**Interfaces:**
- Consumes: `Kandidat`, `BuchZeile`, `IgnoriertEintrag`.
- Produces:
  - `fun fingerprint(dateien: List<GefundeneDatei>): String` (Ruling 11; Dateien unter 128 KiB werden ganz gehasht; leere Liste → `"0:"`)
  - `sealed interface Zuordnung { data class Bekannt(val id: String, val wie: Treffer) : Zuordnung; data object Neu : Zuordnung; data object Ignoriert : Zuordnung }`, `enum class Treffer { PFAD, INODE, FINGERPRINT }`
  - `class Bestand(zeilen: List<BuchZeile>, ignoriert: List<IgnoriertEintrag>, gesehen: Set<String>, existiert: (BuchZeile) -> Boolean)`. `gesehen` sind die schon in diesem Lauf zugeordneten IDs; `existiert` prüft den gespeicherten Pfad.
  - `fun zuordnen(k: Kandidat, b: Bestand, fp: () -> String): Zuordnung`:
    - Ignoriert (Pfad oder `(dev, ino)`) → `Ignoriert`.
    - Pfadtreffer → `Bekannt(PFAD)`.
    - Unter den fehlenden und noch nicht gesehenen: `(dev, ino)` eindeutig → `INODE`, sonst Fingerprint eindeutig → `FINGERPRINT`, sonst `Neu`.
    - `fp` wird nur aufgerufen, wenn es nötig ist.

- [ ] **Step 1: Tests schreiben**:
  - `pfadGewinnt`
  - `verschobenUeberInode`
  - `inodeNurUnterFehlenden`: Ein vorhandenes Buch mit gleicher ino wird nicht gestohlen.
  - `kopiertUeberFingerprint`
  - `zweiFehlendeGleicherFingerprintNeu`
  - `schonGesehenWirdNichtDoppeltVergeben`
  - `ignoriertUeberPfadUndInode`
  - `fingerprintNurBeiBedarfBerechnet`
  - `fingerprintErsteUndLetzte64KiB`: Eine Änderung in der Dateimitte einer 1-MiB-Datei ändert den Fingerprint nicht, eine Änderung im letzten KiB schon.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*IdentitaetTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Wiedererkennung über Pfad, Inode und Fingerprint"`

### Task 14: Cover-Ablage und Vorschauen

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bild/Verkleinern.kt`, `server/src/main/kotlin/app/liber/server/bibliothek/CoverAblage.kt`
- Modify: `server/src/main/kotlin/app/liber/server/comic/ComicDienst.kt` (`verkleinern` wird `jpegVerkleinert(bytes, maxLaenge = maximal)`)
- Test: `…/bibliothek/CoverAblageTest.kt`; `ComicTest` bleibt unverändert grün.

**Interfaces:**
- Produces:
  - `internal fun jpegVerkleinert(bytes: ByteArray, maxBreite: Int = Int.MAX_VALUE, maxLaenge: Int = Int.MAX_VALUE, qualitaet: Float = 0.85f): ByteArray`: der heutige `ComicDienst.verkleinern` mit beiden Grenzen, nie hochskaliert, Alpha auf Weiss. Nicht lesbar → `UngueltigesBild` (neue Klasse in derselben Datei); `ComicDienst` macht daraus weiterhin `UngueltigesArchiv`.
  - `class CoverAblage(stateDir: Path, cacheDir: Path)`:
    - `fun speichern(buchId: String, bytes: ByteArray, quelle: String = "extrahiert"): CoverInfo?`: Typ über `bildEndung`, höchstens 10 MiB; sonst null. Atomar schreiben (Temp + `ATOMIC_MOVE`). Ältere Dateien derselben `quelle` mit anderer Endung werden entfernt. PDF-Seite und ffmpeg-JPEG zählen als JPEG.
    - `data class CoverInfo(val datei: String, val hash: String)` (hash = sha256-Hex)
    - `fun vorschau(buchId: String, info: CoverInfo, breite: Int = 400): Path`: aus dem Cache oder neu erzeugt (Ruling 16), atomar geschrieben.
    - `fun entfernen(buchId: String)`
  - Die Buch-ID wird vor jedem Pfadbau gegen `[A-Za-z0-9_-]+` geprüft (sonst `IllegalArgumentException`).

- [ ] **Step 1: Tests schreiben**:
  - `speichertOriginalUndVorschau400`
  - `kleinesBildWirdNichtHochskaliert`
  - `vorschauAusCacheOhneNeuesSchreiben`: mtime bleibt gleich.
  - `neuesOriginalNeuerHash`
  - `svgUndUnbekanntAbgelehnt`
  - `zuGrossAbgelehnt`
  - `cmykJpegLesbar`: Ein CMYK-JPEG wird im Test über TwelveMonkeys mit `ImageIO` geschrieben.
  - `pfadAngriffMitIdAbgelehnt`: `"../x"`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*CoverAblageTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS (`ComicTest` unverändert grün).
- [ ] **Step 5: Commit**: `git commit -m "Server: Cover-Ablage mit 400-px-Vorschauen"`

### Task 15: Suche – deutsche Normalisierung und FTS-Ausdruck

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/Suche.kt`
- Test: `…/bibliothek/SucheTest.kt`

**Interfaces:**
- Consumes: `BibliothekDb.suchen`, `FtsText` (Task 6).
- Produces:
  - `internal fun suchNormal(text: String): String` (Ruling 15, ohne Umlaut-Zusatz; Unicode NFC, also findet auch ein Dateiname in NFD)
  - `internal fun indexText(text: String): String`: `suchNormal` plus je Wort mit Umlaut die `ae/oe/ue`-Form angehängt.
  - `fun ftsText(b: Buch): FtsText`: `titel` aus Titel und Untertitel, `personen` aus Autoren und Sprechern, `reihe` aus Reihen und Folge, `beschreibung` aus dem Text auf 2000 Zeichen gekürzt; alles durch `indexText`.
  - `internal fun ftsAusdruck(q: String): String?`: null, wenn keine Wörter bleiben. Jedes Wort ist in `"` gesetzt (innere `"` verdoppelt) und mit `*` am Ende; Umlaut- bzw. `ae/oe/ue`-Wörter als `("a"* OR "b"*)`; Wörter mit `AND` verbunden. Operatoren der Eingabe (`AND`, `OR`, `NOT`, `NEAR`, `:`, `^`, `(`) wirken nie.

- [ ] **Step 1: Tests schreiben** (Logik und echte FTS-Tabelle über `BibliothekDb` mit `AnfrageDb` im Temp-Ordner):
  - `strasseFindetStrasseMitEszett`
  - `maerchenUndMarchenFindenMaerchen`
  - `muellerFindetMueller`: Index «Mueller», Abfrage «Müller», und umgekehrt.
  - `praefixJedesWorts`: «leucht feu» findet «Das Leuchtfeuer» nicht, «leucht das» schon.
  - `wortUnd`
  - `operatorenNeutral`: `NOT`, `"`, `*`, `(`, `title:x` werfen nie `fts5: syntax error`.
  - `nfdDateinameFindbar`
  - `leerNachNormalisierungNull`
  - `titelVorBeschreibung`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*SucheTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: FTS-Suche mit deutscher Normalisierung"`

### Task 16: Scanner

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/scan/Scanner.kt`
- Test: `…/bibliothek/scan/ScannerTest.kt`

**Interfaces:**
- Consumes: Tasks 6, 7, 12–15.
- Produces:
  - `data class ScanBericht(val neu: Int = 0, val geaendert: Int = 0, val verschoben: Int = 0, val unveraendert: Int = 0, val fehlt: Int = 0, val ungueltig: Int = 0, val uebersprungen: List<String> = emptyList())`. `uebersprungen` nennt Wurzeln, die nach Ruling 13 ausgelassen wurden.
  - `class Scanner(db: BibliothekDb, wurzeln: List<Wurzel>, extraktion: Extraktion, cover: CoverAblage, uhr: () -> Long = System::currentTimeMillis, parallel: Int = 4)`:
    - `suspend fun vollscan(): ScanBericht`
    - `suspend fun teilscan(wurzel: Wurzel, schluessel: String, weg: Boolean): ScanBericht`. `weg = true` markiert nur die Bücher dieses Teilbaums als fehlend.
    - `fun anstossen(scope: CoroutineScope): Job` (Vollscan im Hintergrund)
    - `val laeuft: StateFlow<Boolean>`
    - Alle Läufe hinter einer `Mutex`.
  - Ablauf je Wurzel:
    1. `ordnerLaufen`, dann `Bestand`.
    2. Je Kandidat `zuordnen`.
    3. Ist eine Datei neu oder hat sich bei einer Datei Grösse, mtime oder ino geändert: `extrahieren` (auf `Dispatchers.IO`, höchstens `parallel` gleichzeitig) und Felder ausserhalb von `von_hand` übernehmen. Bei neuen Büchern kommt `hinzugefuegt` = jetzt dazu; `geaendert` = jetzt, wenn sich ein Feld ändert.
    4. Sonst nur Pfad, dev und ino nachführen und `fehlt_seit` löschen.
    5. Spuren nach Ruling 8, Cover über `CoverAblage.speichern` (nicht bei `"cover"` in `von_hand`), FTS neu.
    6. Am Ende sind nicht gesehene Bücher der Wurzel fehlend, ausser Ruling 13 greift.
  - `ungueltig` setzt `Extrakt.ungueltig`; ein späterer erfolgreicher Scan löscht es.

- [ ] **Step 1: Tests schreiben** (Temp-Wurzeln mit `TestMedien`, echte `BibliothekDb`):
  - `erstscanLegtAlleAn`
  - `zweiterScanUnveraendertOhneExtraktion`: Ein zählendes `Extraktion(epub = { n++; EpubLeser.lesen(it) })` wird beim zweiten Scan nicht aufgerufen.
  - `geaenderteDateiNeuExtrahiert`
  - `vonHandFeldBleibt`: `von_hand = ["titel"]` mit gesetztem Titel, dann Rescan mit anderem EPUB-Titel → Titel bleibt, Autor wird neu.
  - `ordnerUmbenanntBehaeltId` (ino)
  - `kopiertUndAltGeloeschtBehaeltId` (Fingerprint)
  - `geloeschtWirdFehltNieEntfernt`
  - `zurueckGekommenFehltWeg`
  - `ignoriertWirdNichtAngelegt`
  - `wurzelWegMarkiertNichts`
  - `wurzelLeerMarkiertNichts`
  - `einKaputtesBuchStopptScanNicht`: Unter 3 EPUBs ist eines kaputt → 1 ungültig, 2 gültig.
  - `spurIndexBleibtOhneDateiaenderung`: `spur.idx` von Hand umgedreht, Rescan → bleibt umgedreht. Eine neue Audiodatei → neu nummeriert (`braucht("ffmpeg")`).
  - `coverGespeichertUndVonHandCoverBleibt`
  - `ftsNachScanFindbar`
  - `teilscanNurTeilbaum`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ScannerTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Scanner mit Wiedererkennung, Fehlt-Markierung und Ignorierliste"`

### Task 17: Watcher und Zeitplan

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/scan/Watcher.kt`, `…/bibliothek/scan/Zeitplan.kt`
- Test: `…/bibliothek/scan/WatcherTest.kt`, `…/bibliothek/scan/ZeitplanTest.kt`

**Interfaces:**
- Consumes: `Scanner.teilscan/vollscan`, `istTemporaer`.
- Produces:
  - `class Watcher(wurzeln: List<Wurzel>, scanner: Scanner, scope: CoroutineScope, debounceMs: Long = 10_000, stabilMs: Long = 2_000)` mit `fun starten()`, `fun stoppen()` und `internal val stapel: SharedFlow<List<String>>` (für Tests: verarbeitete Schlüssel). Verhalten nach Ruling 18.
  - `fun naechsterLauf(jetzt: ZonedDateTime, uhrzeit: LocalTime): ZonedDateTime` (heute, wenn noch nicht vorbei, sonst morgen; Zeitumstellung über `ZonedDateTime.with`)
  - `class Zeitplan(scanner: Scanner, uhrzeit: LocalTime, zone: ZoneId, scope: CoroutineScope, startVerzugMs: Long = 30_000)` mit `fun starten()`

- [ ] **Step 1: Tests schreiben**:
  - `WatcherTest` (echter `WatchService` auf Temp-Ordnern, `debounceMs = 300`, `stabilMs = 200`, Warten mit Zeitlimit 10 s):
    - `neueEpubErscheint`
    - `wachsendeDateiWartetBisStabil`: Ein Hintergrund-Thread schreibt 1,5 s lang alle 100 ms an die Datei → kein Stapel, bevor er fertig ist.
    - `partDateiWirdIgnoriertBisUmbenannt`
    - `neuerUnterordnerWirdNachregistriert`: `mkdir a/b/c`, dann Datei in `c`.
    - `umbenennenBehaeltId`
    - `loeschenMarkiertFehlt`
    - `vieleEreignisseEinStapel`: 20 Dateien in einem Ordner → ein `teilscan`.
    - `overflowLoestVollscanAus`: Über eine Test-Naht `internal fun ereignis(e: WatchEvent<*>)` wird ein `OVERFLOW` eingespeist.
  - `ZeitplanTest`: `vorDerUhrzeitHeute`, `nachDerUhrzeitMorgen`, `zeitumstellungMaerz` (Europe/Zurich, 02:30 gibt es am Umstellungstag nicht).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*WatcherTest*' --tests '*ZeitplanTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS. Zusätzlich `./gradlew :server:test --tests '*WatcherTest*' --rerun-tasks` dreimal hintereinander → PASS (Wackeltest).
- [ ] **Step 5: Commit**: `git commit -m "Server: Ordner-Watcher mit Debounce und nächtlicher Vollscan"`

### Task 18: Native Bibliothek – Lese- und Hörwege

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/NativeBibliothek.kt`, `…/bibliothek/KeineFortschritte.kt`
- Modify: `server/src/main/kotlin/app/liber/server/DateiAntwort.kt` (`lokalAusliefern`)
- Test: `…/bibliothek/NativeBibliothekTest.kt`, `server/src/test/kotlin/app/liber/server/DateiAntwortTest.kt`

**Interfaces:**
- Consumes: Tasks 2, 6, 14, 15, 16.
- Produces:
  - `internal suspend fun ApplicationCall.lokalAusliefern(pfad: Path, typ: ContentType, art: Durchreiche)` (Ruling 17)
  - `class NativeBibliothek(db: BibliothekDb, wurzeln: List<Wurzel>, cover: CoverAblage, scanner: Scanner?) : Bibliothek`:
    - `buecher` = `db.alle()`.
    - `buch` = `db.zeile(id)?.buch`, sonst `NichtGefunden`.
    - `suchen` = `ftsAusdruck` → `db.suchen` → Bücher in Rangfolge.
    - `hoerbuch` = `HoerbuchInhalt` aus `spur`/`kapitel`: Kapitel-Rückfall wie `AbsClient.hoerbuch`, `dauer = buch.dauer ?: Summe`. Ohne Spuren → `NichtGefunden`.
    - `dateipfad` = Wurzel + `relpfad` + primäre `ebook`-Datei, real aufgelöst unter der realen Wurzel, sonst `PfadVerboten`. Ohne E-Book → `NichtGefunden`.
    - `coverAusliefern` = Vorschau mit `ETag` (`"<hash16>-400"`); `If-None-Match` → 304; ohne Cover 404.
    - `dateiAusliefern` = `lokalAusliefern(dateipfad, MIME nach Endung, BUCH)`; MIME: epub `application/epub+zip`, pdf `application/pdf`, cbz `application/vnd.comicbook+zip`, cbr `application/vnd.comicbook-rar`, sonst `application/octet-stream`.
    - `spurAusliefern` = Datei der Spur `index` mit `spur.mime`, `AUDIO`; ein unbekannter Index → 404.
    - `loeschen` → `NichtVerfuegbar("Im Probebetrieb nicht verfügbar")`.
    - `scanAnstossen` = `scanner?.anstossen(…)`, ohne Scanner `NichtVerfuegbar`.
  - `object KeineFortschritte : Fortschritte`: `alle` = leer, `weiter` = leer, `von` = null, `anteilFuerDetail` = null, `setzen` → `NichtVerfuegbar("Fortschritt im Probebetrieb nicht verfügbar")`.

- [ ] **Step 1: Tests schreiben**:
  - `DateiAntwortTest` (Ktor-Testhost, Datei mit 1000 Bytes), `rangeFaelle`:
    - kein Range → 200 mit ganzer Länge.
    - `bytes=0-99` → 206 und `Content-Range: bytes 0-99/1000`.
    - `bytes=900-` → 100 Bytes.
    - `bytes=-50` → die letzten 50.
    - `bytes=990-5000` → gekappt auf 990-999.
    - `bytes=5-2`, `bytes=-0`, `bytes=1000-` und `bytes=0-1,5-6` → 416 mit `bytes */1000`.
    - Dazu: CSP gesetzt, `attachment` ausser PDF.
  - `NativeBibliothekTest` (Testhost mit `liber(Backend(NATIV, FakeKonten, NativeBibliothek(…), KeineFortschritte), …)` über einer gescannten Temp-Wurzel):
    - `bibliothekListeUndFilter`
    - `detailMitBeschreibungUndGroesse`
    - `sucheUeberFts`
    - `coverMitEtagUnd304`
    - `ohneCover404`
    - `epubDateiMitRange`
    - `pdfInline`
    - `comicSeitenUeberEigenenPfad` (`/comic` und `/comic/seite/0`)
    - `pubPfadNurEpub`: `PubProxy` mit einer Fake-Basis (wie in `PubProxyTest`) bekommt den Pfad aus `dateipfad`.
    - `hoerbuchUndSpurMitRange` (`braucht("ffmpeg")`)
    - `spurIndexFalsch404`
    - `symlinkAusbruch403`: Der `relpfad` in der DB zeigt über einen Symlink aus der Wurzel → 403.
    - `fortschrittPut503MitMeldung`
    - `loeschen503`
    - `unbekannteId404`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*NativeBibliothekTest*' --tests '*DateiAntwortTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: native Lese- und Hörwege mit eigener Range-Auslieferung"`

### Task 19: Umschalter `LIBER_BACKEND`, `LIBER_SCHATTEN` und Gleichheitstest

**Files:**
- Modify: `server/src/main/kotlin/app/liber/server/Einstellungen.kt`, `…/Main.kt`
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/NativeDienst.kt`
- Test: `server/src/test/kotlin/app/liber/server/EinstellungenTest.kt` (erweitert), `…/bibliothek/NativeDienstTest.kt`, `…/bibliothek/GleichheitTest.kt`
- Create (Test): `server/src/test/resources/abs/gleichheit-items.json` (von Hand, beschreibt genau die synthetische Testbibliothek)

**Interfaces:**
- Produces:
  - `Einstellungen` bekommt:
    - `backend: BackendArt = BackendArt.ABS` und `schatten: Boolean = false`
    - `buecherDir: Path` und `hoerbuecherDir: Path`
    - `scanZeit: LocalTime = LocalTime.of(3, 30)`; ungültig → Vorgabe mit Warnung.
  - `class NativeDienst(db: BibliothekDb, einst: Einstellungen, scope: CoroutineScope)`:
    - `val wurzeln: List<Wurzel>`: nur Ordner, die existieren; fehlende werden geloggt.
    - `val cover: CoverAblage`, `val scanner: Scanner`, `val bibliothek: NativeBibliothek`
    - `fun starten()` startet Watcher und Zeitplan, `fun stoppen()`.
    - `Extraktion(audio = AudioLeser().takeIf { Werkzeuge.vorhanden(Werkzeuge.ffprobe) })` mit Warnung, wenn ffprobe fehlt.
  - `internal fun backendBauen(einst: Einstellungen, abs: AbsClient, nativ: NativeDienst?): Backend`:
    - `ABS` → `Backend.abs`.
    - `NATIV` mit Dienst → `Backend(NATIV, AbsKonten(abs), nativ.bibliothek, KeineFortschritte)`.
    - `NATIV` ohne Dienst (DB nicht da) → `IllegalStateException("LIBER_BACKEND=nativ braucht liber.db")`.
  - Main:
    - `NativeDienst` nur bei `backend == NATIV || schatten` und vorhandener `AnfrageDb`.
    - Unter `NATIV` keine `AbsVerwaltung`/`RechteCache` an `liber(…)`, dazu eine Warnung im Log: «LIBER_BACKEND=nativ: Probebetrieb (Anmeldung über ABS, kein Fortschritt, keine Verwaltung) – nicht für den Live-Betrieb».
    - Shutdown-Hook stoppt den Dienst.

- [ ] **Step 1: Tests schreiben**:
  - `EinstellungenTest`:
    - `backendVorgabeAbs`
    - `backendNativ`
    - `backendUnbekanntWirdAbs`
    - `schattenNurBeiEins`
    - `wurzelnAusMedienDir`
    - `wurzelnEigeneWerte`
    - `scanZeitUngueltigVorgabe`
  - `NativeDienstTest`: `fehlendeWurzelWirdAusgelassen`, `ohneFfprobeHoerbuchUngueltigAberEbooksDa`.
  - `GleichheitTest`: Eine Testbibliothek mit EPUB, PDF, CBZ und CBR und, falls ffmpeg da ist, Einzel-M4B und Mehrdatei-MP3. Unter `abs` (MockEngine mit `gleichheit-items.json`) und unter `nativ` (gescannt) liefert `/api/bibliothek` dieselben `BuchKurz`, sortiert nach Titel, ohne `id`/`hinzugefuegt`, Dauer ±0,5 s. Ebenso `/api/suche?q=<wort>` mit denselben Titeln.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EinstellungenTest*' --tests '*NativeDienstTest*' --tests '*GleichheitTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS; `nix build .#server` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: LIBER_BACKEND und LIBER_SCHATTEN, native Bibliothek im Probebetrieb"`

### Task 20: Schattenbericht gegen ABS

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/bibliothek/Schattenbericht.kt`
- Modify: `…/verwaltung/VerwaltungRouten.kt` (Route), `…/Routen.kt` und `…/Main.kt` (Parameter `schatten: SchattenVergleich?` durchreichen)
- Test: `…/bibliothek/SchattenberichtTest.kt`

**Interfaces:**
- Consumes: `AbsClient.itemsRoh`, `GET /api/libraries` (`folders`), `GET /api/items/{id}?expanded=1` für Bücher mit Audio, `BibliothekDb`.
- Produces:
  - `@Serializable data class SchattenAbweichung(val relPfad: String, val feld: String, val abs: String?, val nativ: String?)`
  - `@Serializable data class SchattenBericht(val erstellt: Long, val buecherAbs: Int, val buecherNativ: Int, val gleich: Int, val abweichungen: List<SchattenAbweichung>, val nurAbs: List<String>, val nurNativ: List<String>, val scanLaeuft: Boolean)`. Nur Server, nicht in `shared`.
  - `class SchattenVergleich(abs: AbsClient, db: BibliothekDb, wurzeln: List<Wurzel>, scanner: Scanner?)` mit `suspend fun bericht(token: String): SchattenBericht`:
    - Felder nach Ruling 20; die Feldnamen sind `titel`, `autor`, `reihe`, `format`, `dauer`, `spuren`, `spurfolge`, `spurdauer[i]`, `kapitel`, `kapitelstart[i]`, `cover`, `fehlt`, `ungueltig`.
    - ABS-Pfad = `AbsItem.path`; ino aus `contentUrl` = letzter Pfadteil.
    - Höchstens 4 Item-Abrufe gleichzeitig.
  - Route `GET /api/verwaltung/schatten`: `mitRecht { it.admin }`; ohne `schatten` → 503 «Schattenbetrieb aus». Die Antwort hat `Cache-Control: no-store`.

- [ ] **Step 1: Tests schreiben**:
  - `gleicheBibliothekKeineAbweichung` (synthetische Wurzel + passende ABS-Fixture aus Task 19)
  - `verfaelschteSpurdauerWirdRot`: In der Fixture ist eine Spurdauer +3 s → genau eine Abweichung `spurdauer[1]`.
  - `vertauschteSpurfolgeWirdRot`
  - `fehlenderTitelUnterschied`
  - `nurAbsUndNurNativ`
  - `ohneAdmin403OhneItemAbruf`
  - `ohneSchatten503`
  - `berichtOhneAbsolutePfade`: Kein String im JSON beginnt mit der Temp-Wurzel.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*SchattenberichtTest*'` → FAIL.
- [ ] **Step 3: Umsetzen.**
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Schattenbericht native Bibliothek gegen ABS"`

### Task 21: Abnahme an der Prüfinstanz – `/srv/medien` nur lesend

Kein neuer Code ausser Fehlerbehebungen, jede mit eigenem rotem Test und eigenem Commit.

- [ ] **Step 1: Schattenlauf**:
  - `nix build .#server`
  - `P=$(mktemp -d); LIBER_PORT=8099 ABS_URL=http://127.0.0.1:13378 SHELFMARK_URL=http://127.0.0.1:9 VORSCHLAG_QUELLEN= MEDIEN_DIR=/srv/medien VERWALTUNG_NUR_LESEN=1 LIBER_SCHATTEN=1 STATE_DIR=$P/state CACHE_DIR=$P/cache ./result/bin/liber-server`
  - Der Betreiber meldet sich im Web auf `http://localhost:8099` selbst an.
  - Vorher `find /srv/medien -newer $P -print | wc -l` merken: Der Server schreibt nie dorthin; nach der Abnahme muss die Zahl gleich sein, ausser der Betreiber hat parallel geladen.
- [ ] **Step 2 (Controller mit chrome-devtools-MCP):**
  - Warten, bis der Scan fertig ist (Log «Scan fertig»), dann `http://localhost:8099/api/verwaltung/schatten` öffnen.
  - Jede Abweichung einordnen: ein Fehler im Scanner bekommt einen Test und einen Fix, eine bewusste Abweichung eine Notiz.
  - Ziel: keine ungeklärte Abweichung bei Titel, Format, Spuranzahl, Spurfolge und Spurdauern.
- [ ] **Step 3: Probebetrieb nativ**: Server mit gleichem `STATE_DIR`, aber `LIBER_BACKEND=nativ` statt `LIBER_SCHATTEN=1` neu starten. Im Web prüfen:
  - Bibliothek mit Covern, Suche «ae/ß»-Fall und Detail.
  - Je ein EPUB (Readium), PDF und Comic öffnen.
  - Ein Hörbuch abspielen und springen; im Netzwerk-Tab 206 sehen.
  - «Weiterlesen» ist leer (erwartet). Fortschritt speichern → Meldung «Fortschritt im Probebetrieb nicht verfügbar» (erwartet, nur Web).
  - Eine neue Datei per Shelfmark ist nicht nötig: Watcher und Debounce deckt Task 17 ab.
- [ ] **Step 4: Aufräumen**: Server stoppen, `rm -rf "$P"` (die Web-Sitzung enthält ein ABS-Token).
- [ ] **Step 5: Befund** in `docs/superpowers/notizen/2026-12-28-etappe1-schatten.md`: nur Zahlen (Bücher ABS/nativ, Abweichungen je Feld, Scandauer, Grösse von `liber.db` und Cover-Cache), keine Titel, keine Pfade. `git commit -m "Etappe 1: Schattenabgleich gegen ABS notiert"`

### Task 22: Abschluss Etappe 1 – Version 0.9.0, README

**Files:**
- Modify: `build.gradle.kts` (`version = "0.9.0"`), `app/build.gradle.kts` (`versionCode = 10`, `versionName = "0.9.0"`), `nix/server-jvm.nix`, `web/package.json` (+ Lock), `README.md`, `README.de.md`

- [ ] **Step 1: Alles grün**:
  - `nix shell nixpkgs#ffmpeg-headless -c env LIBER_TESTS_STRENG=1 ./gradlew :shared:test :server:test :app:testDebugUnitTest`
  - `cd web && npm test && npm run check`
  - `nix build .#server .#web`
- [ ] **Step 2: Versionen** auf 0.9.0. `grep -rn "0\.8\.0" --include=*.kts --include=*.nix --include=package.json .` findet nichts mehr.
- [ ] **Step 3: README/README.de** (beide gleich, Englisch und Deutsch):
  - Stand-Zeile: «Etappe 1 der Ablösung von Audiobookshelf: eigene Bibliothek (gebaut; Version 0.9.0)», mit Link auf Spec und diesen Plan.
  - Neuer Abschnitt «Eigene Bibliothek (Vorschau)» / «Own library (preview)»:
    - Liber kann die Medienordner selbst scannen: Watcher, nächtlicher Scan, Metadaten aus EPUB/PDF/Comics/Audio, Cover und Suche.
    - Vorgabe bleibt Audiobookshelf.
    - `LIBER_SCHATTEN=1` scannt mit, ohne etwas auszuliefern; Bericht unter `/api/verwaltung/schatten` (Admin).
    - `LIBER_BACKEND=nativ` ist bis zur nächsten Etappe nur ein Probebetrieb ohne eigenen Fortschritt.
    - Neue Variablen `BUECHER_DIR`, `HOERBUECHER_DIR`, `LIBER_SCAN_ZEIT`, `FFPROBE`, `FFMPEG`; `ffmpeg` gehört zu den Voraussetzungen ohne Nix.
    - Dateien werden nie verändert; Cover und Index liegen in `STATE_DIR` bzw. `CACHE_DIR`.
  - «Tests»: `LIBER_TESTS_STRENG=1` und ffmpeg.
- [ ] **Step 4: Commit**: `git commit -m "Etappe 1 fertig: Schnittstelle und eigene Bibliothek, Version 0.9.0"`
- [ ] **Step 5 (Controller):**
  - Nicht pushen ohne Entscheid des Betreibers.
  - Vorschlag an den Betreiber: Nach dem Ausrollen (`nix flake update liber`, `fr`) `LIBER_SCHATTEN=1` in `~/nixos-config/modules/meo/liber.nix` setzen. Dann läuft der Schattenscanner auf meo bis zur Übernahme mit (Spec «Parallelphase»).
  - Das macht der Betreiber bzw. Claude erst auf seinen Entscheid; keine Übung (Liber ist subagent-getrieben).
  - Beide Hosts dry-builden vor dem Push der nixos-config.
