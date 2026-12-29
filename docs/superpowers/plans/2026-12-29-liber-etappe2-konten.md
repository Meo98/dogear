# Liber ohne ABS, Etappe 2 – Konten, Fortschritt, Verwaltung, Anbieter – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Mit `LIBER_BACKEND=nativ` + `LIBER_KONTEN=eigen` ist Liber im Test voll nutzbar ohne einen ABS-Aufruf: eigene Konten und Tokens, Fortschritt, Verwaltung (Metadaten, Cover, Ignorierliste, Löschen mit Dateien, Scan) und Metadaten-Anbieter. `abs` und `nativ`+`abs` (Hybrid wie 0.9.0) bleiben unverändert.

**Architecture:** Neue Umsetzungen der Schnittstelle `Backend`: `EigeneKonten` (`benutzer`, `token`), `EigeneFortschritte` (`fortschritt`) und ein `Zugang` je Konto für die `NativeBibliothek`. Unter `eigen` gibt es einen eigenen Verwaltungs-Routen-Satz mit denselben Pfaden und DTOs wie unter ABS (`eigeneVerwaltungRouten`), damit die ABS-Routen unangetastet bleiben. Neue Clientfunktionen meldet `/api/verwaltung/rechte` über `faehigkeiten`; App und Web blenden aus, was das Backend nicht kann.

**Tech Stack:** Wie 0.9.0 (Kotlin 2.1, Ktor 3.0.3, sqlite-jdbc 3.55.0.0, jsoup, TwelveMonkeys, PDFBox, Svelte 5, Compose). Neu ist `com.password4j:password4j` 1.8.4 (bcrypt prüfen, Argon2id hashen).

**Spec:** `docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md` (Etappen Punkt 2 und die Abschnitte Konten, Rechte, Fortschritt, Metadaten-Abgleich, Löschen, Datenmodell, Entscheide nach der Builder-Prüfung). Vorrang haben die Controller-Entscheide `.superpowers/sdd/2026-12-29-liber-etappe2-konten/controller-rulings.md` (E22–E26) und `.superpowers/sdd/2026-12-28-liber-etappe1-bibliothek/controller-rulings.md` (E1–E21, offene Punkte in `progress.md` daneben). E26-Quelle: `/nix/store/4fjpx898qw64yhk1pp09r73zmlamsgwk-audiobookshelf-2.38.0/lib/node_modules/audiobookshelf/dist-server/server/utils/parsers/parseNameString.js` (+ `parseFullName.js`).

## Entscheide (Claude, vom Betreiber prüfbar)

1. **Betriebsarten** (E22), neu `einst.konten: KontenArt` (`ABS`, `EIGEN`): `abs` ignoriert `LIBER_KONTEN` (WARN bei `eigen`); `nativ`+`abs` ist der unveränderte Hybrid aus Etappe 1; `nativ`+`eigen` baut alles nativ ohne `AbsClient`, `AbsIdQuelle`, Hybrid und `AbsVerwaltung`, der Scanner ist frei (E23). Details Task 15b.
2. **Tokens:** 32 Byte `SecureRandom`, base64url ohne Padding (43 Zeichen); in der DB nur `sha256`-Hex. Ein Bearer ausserhalb `[A-Za-z0-9_-]{43}` ist ohne DB-Zugriff unbekannt.
3. **Die Web-Sitzung verweist auf einen Token** (Gerät `Web – <User-Agent>`): `web_sitzung.token_hash` statt `abs_token`. Der Verweis ist ein eigenes Feld im `Aufrufer` (`verweis`), das nur der Sitzungsweg in `aufrufer()` setzt; ein Bearer kann ihn nie erzeugen (zusätzlich weist `bearerToken()` das Präfix `verweis:` ab). Caches schlüsseln über `Aufrufer.schluessel`. Alte ABS-Sitzungen sind unter `eigen` ungültig (einmal neu anmelden). Abgelaufene oder ersetzte Sitzungen nehmen ihre Tokens mit. Details Task 5a/6.
4. **Gerätename** ist der `User-Agent`, gekürzt auf 100 Zeichen und ohne Steuerzeichen; ohne Header «Unbekanntes Gerät»; kein neues Feld in `AnmeldeAnfrage`.
5. **Passwörter** (Password4j): neue Hashes Argon2id `m = 19456 KiB, t = 2, p = 1`, 32 Byte (OWASP-Minimum). `brauchtNeuHash` ist true für bcrypt und für Argon2 mit kleineren Parametern (spätere Messung hebt ohne Migration an). Neue Passwörter 8–256 Zeichen; leer ist nie gültig, auch beim Prüfen. Gleiche Laufzeit in jedem Fall: unbekannter Name prüft gegen einen Dummy-Hash, ein inaktives Konto prüft sein Passwort trotzdem und wird erst danach abgelehnt. Höchstens 2 Argon2-Rechnungen gleichzeitig (`Semaphore(2)`, Wartende warten).
6. **Rechte** `Rechte(admin, aendern, loeschen, hochladen)`: Admin hat alle, inaktiv keine. Ein inaktives Konto kann sich nicht anmelden (Meldung wie falsches Passwort); Sperren widerruft alle seine Tokens.
7. **Rate-Limit** (`Anmeldebremse`), getrennte Zähler, je mit eigener Obergrenze (10 000 Schlüssel, voll = älteste raus):
   - Anmeldung je Name: 5 Fehlversuche in 15 min → 429 bis Fensterende; Erfolg löscht den Zähler. Bewusst in Kauf genommen: Wer den Namen eines Admins kennt, kann dessen Anmeldung 15 min sperren (bestehende Tokens laufen weiter); das steht im README.
   - Anmeldung je IP: 20 Fehlversuche in 15 min → 429 für `/api/anmelden` und `/api/web/anmelden`.
   - Unbekannte Tokens je IP: gezählt werden nur **verschiedene** unbekannte Token-Hashes (20 in 15 min). Danach antworten nur weitere unbekannte Tokens 429; ein gültiger Token bekommt nie 429, und die Anmeldung zählt diesen Zähler nicht. So sperrt sich eine App mit altem Token (parallele Cover-Abrufe, SyncWorker) nicht selbst aus.
   - Ein Versuch wird **vor** dem Hashen atomar reserviert (`versuchen()`), damit parallele Anfragen das Limit nicht überholen.
   - IP: `request.local.remoteAddress` (kein DNS); ist sie Loopback (`127.0.0.0/8`, `::1`, `::ffff:127.0.0.1`), gilt der letzte Eintrag von `X-Forwarded-For` (Tailscale Serve).
8. **Widerruf wirkt sofort** (E24): `EigeneKonten` hält den einzigen Konto-Cache (Token-Hash → Konto, 60 s); `widerrufen(hashes)` leert ihn und ruft die Hörer (`PubProxy`-Zuordnung). Sperren, Löschen und Passwort setzen widerrufen; Rechte ändern leert den Cache des Kontos.
9. **Konto löschen** entfernt alle Zeilen des Kontos: `token`, `fortschritt`, `fortschritt_lokal`, `anfrage`, `gesperrt`, `lieblingsgenre`, `vorschlag_cache`, über den Token auch die Web-Sitzungen.
10. **Fortschritt:** `fortschrittNeu` = Regeln von `lokalNeu` (Etappe 1) plus Auto-Fertig für Hörbücher (Rest < 10 s, nie automatisch wieder unfertig). `aktualisiert` ist Serveruhr und wächst je Zeile streng (`max(jetzt, alt + 1)`). `fortschritt_lokal` (Hybrid, ABS-Benutzer-ID) wird beim Start unter `eigen` nach `fortschritt` **kopiert** (bleibt bis Etappe 3 stehen, damit ein Rückfall auf den Hybrid nichts verliert), nur für IDs in `benutzer` und nur, wenn die lokale Zeile neuer ist; `begonnen` = `aktualisiert` der lokalen Zeile. Passt ohne Abbildung, weil die Übernahme (Etappe 3) die ABS-UUID behält.
11. **Uhrabweichung:** Sync-Regel bleibt in der App (Spec-Entscheid 2); sie rechnet den Versatz `Date`-Header minus Geräteuhr der letzten Serverantwort in «ausdrückliche Aktion jünger als Serverstand» ein (ohne Versatz 0, wie heute).
12. **Verwaltung unter `eigen`:** eigener Routen-Satz unter `/api/verwaltung` (Pfade, Codes, Texte wie unter ABS, plus Konten und Ignorierliste); unter `nativ`+`abs` bleibt 503. `VerwaltungsRechte` behält `coverImBuchordner` (false) und `absWebUrl` (null) bis Etappe 3, weil `abs` sie braucht.
13. **`von_hand`:** Metadaten bearbeiten sperrt die geänderten Felder (`titel`, `autoren`, `reihen`, `beschreibung`), Cover hochladen/übernehmen sperrt `cover`. `stand` = `buch.geaendert`, jede Änderung setzt `max(jetzt, alt + 1)`.
14. **Ignorierliste und Pfad-Wiederverwendung** (E24), beides nur unter `EIGEN` (Scanner-Schalter `eigeneRegeln`; unter `nativ`+`abs` gilt die Etappe-1-Regel «Pfad oder `(dev, ino)`» unverändert):
    - Die Liste speichert Wurzel, relpfad, dev/ino, Grösse, Fingerprint, Titel. Ignoriert ist ein Kandidat mit gleicher Wurzel und relpfad, wenn die gespeicherte Grösse fehlt oder Grösse oder Fingerprint gleich sind; ebenso bei gleichem `(dev, ino)` und gleicher Grösse. Ein anderes Buch am ignorierten Pfad (Grösse und Fingerprint verschieden) wird nicht ignoriert, der Eintrag wird gelöscht (INFO).
    - Ein Pfadtreffer auf eine `fehlt_seit`-Zeile mit anderem Fingerprint und anderer Grösse bekommt eine neue ID (WARN im Log); die alte Zeile bleibt fehlend samt Fortschritt und erscheint in der Übersicht unter «fehlend». Eine ohne Unterbruch ersetzte Datei behält ihre ID.
    - Damit beide Zeilen nebeneinander stehen können, ist `UNIQUE (wurzel, relpfad)` in `buch` ab Schema 12 ein Teilindex `… WHERE fehlt_seit IS NULL` (Task 1). Unter einem Pfad steht also höchstens ein vorhandenes Buch, fehlende dürfen sich häufen; Pfadsuchen bevorzugen die vorhandene Zeile.
15. **Eintrag entfernen** (`fehlt`/`doppelt`): Prüfungen wie unter ABS, dann Ignorierliste, Zeile samt Fortschritt weg, Datei bleibt. Zurücknehmen löscht den Eintrag und stösst einen Scan an.
16. **Löschen mit Dateien:** Pfad real auflösen, muss unter der realen Wurzel liegen, nie die Wurzel. Zuerst `Files.move(…, ATOMIC_MOVE)` nach `<wurzel>/.liber-papierkorb/<buchId>-<zeit>` (scheitert das → 503 `SCHREIBGESCHUETZT`, nichts verändert, Zeile bleibt); danach Zeile löschen und den Papierkorb-Eintrag mit `SecureDirectoryStream` bzw. `NOFOLLOW_LINKS` leeren (ein Symlink fällt als Link). Reste im Papierkorb räumt der Start auf. Scanner und Watcher übergehen `.liber-papierkorb` (Punkt-Namen sind schon ausgeschlossen; Test). Hinweis für Etappe 3: `liber.nix` braucht `ReadWritePaths` (nixos-config hier nicht ändern).
17. **Anbieter** direkt aus dem Server (Open Library, Google Books mit optionalem Key, Audible.de-Katalog ohne Audnexus, iTunes nur als Vorschau; Abfragen in Task 14a). `METADATEN_ANBIETER` bleibt (`abs` reicht die Werte an ABS weiter). Cache 30 Tage; Backoff je Anbieter bei 429/403: `Retry-After`, sonst 15 min, verdoppelt bis 6 h, im Speicher. User-Agent `Liber/<version> (+https://github.com/Meo98/liber)`.
18. **`faehigkeiten`** (`shared`, `object Faehigkeit`): `konto` (Passwort, Geräte, überall abmelden), `konten` (Benutzerverwaltung, nur Admins sehen sie), `ignorierliste`, `eigene_anbieter` (iTunes-Cover nicht übernehmbar). Unter `abs` und `nativ`+`abs` leer.
19. **Namen wie ABS** (E26): `namenZerlegen` portiert `parseNameString.parse` samt `parseFullName` (Listen 1:1). Ersetzt `namenTeilen` (Ordnername) und `namen` (Audio-Tags); Genres bleiben.
20. **Scanner gegen Handänderungen** (K3): Der Scanner schreibt nur über `Speicherung.neuBerechnen`, das in der Schreib-Transaktion die dann gespeicherte Zeile liest und gesperrte Felder (`von_hand`) samt `cover` nie überschreibt. `geaendert` setzt er nur bei inhaltlicher Änderung, und dann auf `max(jetzt, aktuell.geaendert + 1)`. `vonHandAendern` (Task 12) liest und schreibt unter derselben Sperre in einer Transaktion. Ein Test mit Haken zwischen Lesen und Schreiben belegt das.

## Global Constraints

- Alles aus Etappe 1 und Teil 1–7 gilt weiter: Oberfläche, Kommentare und Logs deutsch, Schweizer Schreibung (ss); Buch-IDs mit `BuchIdPruefen`.
- **Öffentliches Repo:** keine Hostnamen, Tailnet-Namen, IPs (nur `127.0.0.1` und Dokubereiche wie `192.0.2.x`), E-Mail-Adressen, echten Vornamen oder privaten Buchtitel. Testkonten `leser1`, `leser2`, `admin1`; Testpasswörter erkennbar unecht (`geheim-leser1`).
- **Geheimnisse nur zur Laufzeit:** Google-Key, erster Admin und Lese-Schlüssel aus Dateien; Inhalt nie in Log, Fehlermeldung oder Repo.
- **Tests** schreiben nur in eigene Temp-Ordner, nie nach `/srv/medien`, und rufen nie das echte ABS, Shelfmark oder einen Anbieter auf (Ktor `MockEngine`, kleine JSON-Fixtures mit erfundenen Büchern). Medien synthetisch (`TestMedien`).
- **TDD mit Rot-Nachweis:** Jeder Task zeigt den roten Lauf (fehlende Typen zählen nur beim ersten Test). Löschen- und Symlink-Regeln brauchen einen Test, der ohne die Prüfung rot wird.
- **Gate «abs unverändert»** (E2/E2a): `git diff main --diff-filter=MD -- server/src/test | grep -E "^[-+]\s*assert"` bleibt leer, ausser `user_version`-Asserts und den in Task 10 begründeten Namens-Erwartungen (E26). Bestehende Tests ändern sich nur im Aufbau (Konstruktor, Typ `Ignoriert`, generisches `TrefferRegister`).
- **Commits:** neue Dateien zuerst `git add <datei>`, dann `git commit -m "<Text>" -- <pfade des Tasks>`; jede Nachricht endet mit `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Kein Push.
- **Neue Env-Variablen:** `LIBER_KONTEN` = `abs` | `eigen` (leer = `abs`, Unbekanntes bricht den Start ab); `LIBER_ERSTER_ADMIN_DATEI` (`name:passwort`, nur Prüfinstanz/Neuinstallation); `GOOGLE_BOOKS_KEY_FILE` (optional).
- **Feste Fehlertexte** (als `Fehler(meldung)`):
  - `ZU_VIELE_VERSUCHE = "Zu viele Versuche – bitte später noch einmal"` (429 + `Retry-After` in s)
  - `LETZTER_ADMIN = "Das letzte aktive Admin-Konto muss bleiben"` (409)
  - `NAME_VERGEBEN = "Name schon vergeben"` (409)
  - `UNGUELTIGER_NAME = "Ungültiger Name"` (422)
  - `PASSWORT_ZU_KURZ = "Passwort zu kurz (mindestens 8 Zeichen)"` (422)
  - `PASSWORT_ZU_LANG = "Passwort zu lang"` (422)
  - `ALTES_PASSWORT_FALSCH = "Altes Passwort falsch"` (403)
  - `NUR_EIGENE_KONTEN = "Nur mit eigenen Konten verfügbar"` (503)
  - `SCHREIBGESCHUETZT = "Medienordner schreibgeschützt – Löschen nicht möglich"` (503)
  - `ANBIETER_WEG = "Anbieter gerade nicht erreichbar"` (502)
  - `ANBIETER_BREMST = "Anbieter bremst – bitte später noch einmal"` (503)
  - Bestehende Texte bleiben: «Benutzername oder Passwort falsch» (401, auch für inaktive Konten), «Anmeldung abgelaufen», `KEINE_BERECHTIGUNG`, `NUR_LESEN`, `INZWISCHEN_GEAENDERT`, `TREFFER_ABGELAUFEN`, `EINTRAG_GEAENDERT`, `COVER_NICHT_GELADEN`.
- **Pfadkürzel** in «Files»: `S/` = `server/src/main/kotlin/app/liber/server/`, `T/` = `server/src/test/kotlin/app/liber/server/`.
- **Schema 12** wie in Task 1: Migrationen nur vorwärts und in einer Transaktion.
- **Version am Schluss:** `0.10.0`, App `versionCode = 11`.

## Review Focus

1. **Token-Verweis oder DB-Hash als Bearer** (`verweis:<hash>`, Hash aus gelesener DB) → 401, nie angemeldet. Test: Task 5a `hashAlsTokenAbgelehnt`, Task 6 `verweisAlsBearerAbgelehnt`.
2. **Widerrufenes Gerät oder gesperrtes Konto liest weiter** (60-s-Cache, EPUB im Web über die PubProxy-Zuordnung) → nächste Anfrage 401. Test: Task 7 `geraetAbmeldenWirktSofortAuchImPubProxy`, Task 8 `sperrenWirktSofort`.
3. **Alle Anfragen kommen über Tailscale Serve von 127.0.0.1, die App hat noch einen alten Token** → das IP-Limit trifft nur die Gegenstelle aus `X-Forwarded-For`; ein direkter Client kann keine fremde IP vortäuschen; derselbe alte Token, 30-mal parallel geschickt, sperrt weder die Anmeldung noch andere Geräte. Test: Task 4 `ipAusForwardedNurVonLoopback`, `eineIpSperrtNichtDieAndere`, Task 5b `alterTokenSperrtAnmeldungNicht`.
4. **Zwei Admins stufen sich gleichzeitig gegenseitig herab** (oder sperren bzw. löschen sich) → einer gelingt, der andere 409, immer bleibt ein aktiver Admin. Test: Task 3 `letzterAdminAuchBeiGleichzeitigemAendern`.
5. **Medienordner schreibgeschützt** (heute `ReadOnlyPaths`) → «Löschen» und «Falsches Buch» geben 503 `SCHREIBGESCHUETZT`; Buch, Anfrage, Fortschritt und Dateien bleiben, nichts halb gelöscht. Test: Task 13 `schreibgeschuetztMeldet503UndBehaeltZeile`.

---

### Task 1: Einstellung `LIBER_KONTEN` und Schema 12

**Files:**
- Modify: `S/Einstellungen.kt`, `S/backend/Backend.kt`, `S/anfrage/AnfrageDb.kt`
- Test: `T/EinstellungenBackendTest.kt`, `T/DatenbankUmzugTest.kt`, Create `T/anfrage/Schema12Test.kt`

**Interfaces:**
- Produces:
  - `enum class KontenArt { ABS, EIGEN }` in `backend/Backend.kt`.
  - Neue Felder in `Einstellungen`: `konten: KontenArt = KontenArt.ABS`, `ersterAdminDatei: Path? = null`, `googleBooksKeyDatei: Path? = null`.
  - Im Companion `internal fun kontenArt(wert: String?): KontenArt`: `null`, `""` und `abs` ergeben ABS; `eigen` ergibt EIGEN (Gross/Klein egal). Alles andere: `IllegalArgumentException("LIBER_KONTEN «$wert» unbekannt: erlaubt sind abs oder eigen")`.
  - `migrierenAuf12` (eine Transaktion, `user_version = 12`):
    - `benutzer(id TEXT PRIMARY KEY, name TEXT NOT NULL, name_klein TEXT NOT NULL UNIQUE, pw_hash TEXT NOT NULL, typ TEXT NOT NULL CHECK (typ IN ('admin','normal')), darf_aendern INTEGER NOT NULL DEFAULT 0, darf_loeschen INTEGER NOT NULL DEFAULT 0, darf_hochladen INTEGER NOT NULL DEFAULT 0, aktiv INTEGER NOT NULL DEFAULT 1, erstellt INTEGER NOT NULL, zuletzt_gesehen INTEGER)`
    - `token(hash TEXT PRIMARY KEY, benutzer TEXT NOT NULL REFERENCES benutzer(id) ON DELETE CASCADE, geraet TEXT NOT NULL, erstellt INTEGER NOT NULL, zuletzt_genutzt INTEGER)` mit Index auf `benutzer`
    - `fortschritt(benutzer TEXT NOT NULL REFERENCES benutzer(id) ON DELETE CASCADE, buch TEXT NOT NULL REFERENCES buch(id) ON DELETE CASCADE ON UPDATE CASCADE, sekunden REAL, dauer REAL, anteil REAL NOT NULL, locator TEXT, fertig INTEGER NOT NULL DEFAULT 0, fertig_am INTEGER, begonnen INTEGER NOT NULL, aktualisiert INTEGER NOT NULL, PRIMARY KEY (benutzer, buch))` mit Index auf `buch`
    - `anbieter_cache(anbieter TEXT NOT NULL, schluessel TEXT NOT NULL, json TEXT NOT NULL, geholt_am INTEGER NOT NULL, PRIMARY KEY (anbieter, schluessel))`
    - `ignoriert` neu: `(id INTEGER PRIMARY KEY, wurzel INTEGER NOT NULL REFERENCES wurzel(id), relpfad TEXT NOT NULL, dev INTEGER, ino INTEGER, groesse INTEGER, fingerprint TEXT, titel TEXT, grund TEXT NOT NULL, seit INTEGER NOT NULL, UNIQUE (wurzel, relpfad))`.
      Alte Zeilen: Ein absoluter Pfad wird über das Präfix der Wurzel zugeordnet. Ein relativer Pfad gilt für jede Wurzel. Zeilen ohne Zuordnung fallen weg (WARN mit Anzahl). Etappe 1 schrieb nie hinein.
    - `ALTER TABLE web_sitzung ADD COLUMN token_hash TEXT REFERENCES token(hash) ON DELETE CASCADE`
    - `buch` neu aufbauen (SQLite-Ablauf «12 Schritte»): `PRAGMA foreign_keys = OFF` vor der Transaktion; `buch_neu` mit denselben Spalten (`nr` bleibt, wegen `buch_fts`/`buch_tri`) ohne Tabellen-`UNIQUE (wurzel, relpfad)`; Zeilen kopieren, `DROP TABLE buch`, umbenennen; Indizes und Trigger (`buch_suche_loeschen`) neu; `CREATE UNIQUE INDEX buch_pfad ON buch(wurzel, relpfad) WHERE fehlt_seit IS NULL`; `PRAGMA foreign_key_check` muss leer sein, dann Commit und `foreign_keys = ON` (Entscheid 14).

- [ ] **Step 1: Tests schreiben**:
  - `EinstellungenBackendTest`:
    - `kontenVorgabeAbs`: `ausUmgebung(emptyMap()).konten == ABS`.
    - `kontenEigen`: `"Eigen"` → EIGEN.
    - `kontenUnbekanntBrichtAb`: `assertFailsWith<IllegalArgumentException>` für `"eigenn"`.
    - `dateienAusUmgebung`: beide Pfade gesetzt; ein leerer Wert ergibt null.
  - `Schema12Test`:
    - `neueTabellenDa`: `user_version == 12`, und alle vier neuen Tabellen stehen in `sqlite_master`.
    - `tokenFolgtBenutzer`: Benutzer löschen entfernt Token und die verweisende `web_sitzung`.
    - `fortschrittFolgtBuch`: Nach `UPDATE buch SET id = 'neu'` steht `fortschritt.buch` auf `'neu'`.
    - `ignoriertAltWirdAbgebildet`: Eine v11-DB mit `"/w/b/Autor/Buch"` und `"Datei.epub"` ergibt die Zeile `(id von /w/b, "Autor/Buch")` und je Wurzel eine Zeile `"Datei.epub"`.
    - `nameKleinEindeutig`: Ein zweites `name_klein = "leser1"` wirft `SQLException`.
    - `pfadNurFuerVorhandeneEindeutig`: Zwei vorhandene Bücher am selben Pfad → `SQLException`; ein fehlendes plus ein vorhandenes → geht.
    - `umbauBehaeltAlles`: v11-DB mit Buch, Personen, Spuren, `fortschritt_lokal`, FTS → nach dem Öffnen gleiche Zeilenzahlen, `nr` gleich, Suche findet das Buch, Löschen kaskadiert noch.
  - `DatenbankUmzugTest`: Nur die `user_version`-Erwartung wird 12 (E2a).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EinstellungenBackendTest*' --tests '*Schema12Test*'` → FAIL.
- [ ] **Step 3: Umsetzen**: `ausUmgebung` liest `LIBER_KONTEN`, `LIBER_ERSTER_ADMIN_DATEI` und `GOOGLE_BOOKS_KEY_FILE`; ein leerer Wert ergibt null.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate E2 leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: LIBER_KONTEN und Schema 12 (Konten, Tokens, Fortschritt, Anbieter-Cache, Ignorierliste mit Wurzel)" -- <pfade>`

### Task 2: Passwörter – bcrypt prüfen, Argon2id hashen

**Files:**
- Modify: `gradle/libs.versions.toml` (`password4j = "1.8.4"`, Bibliothek `com.password4j:password4j`), `server/build.gradle.kts`, `nix/deps.json`, `THIRD_PARTY_NOTICES.md` (Apache-2.0)
- Create: `S/konten/Passwoerter.kt`
- Test: `T/konten/PasswoerterTest.kt`

**Interfaces:**
- Produces (`app.liber.server.konten`), `object Passwoerter`:
  - `fun hashen(passwort: String): String` gibt PHC zurück: `$argon2id$v=19$m=19456,t=2,p=1$…`.
  - `fun pruefen(passwort: String, hash: String): Boolean`:
    - `$2a$`/`$2b$`/`$2y$` prüft bcrypt, `$argon2id$` prüft Argon2id.
    - Ein leeres Passwort, ein leerer oder unbekannter Hash und jeder Fehler ergeben false.
  - `fun brauchtNeuHash(hash: String): Boolean` (Entscheid 5).
  - `fun dummyPruefen(passwort: String)` prüft gegen einen beim Start erzeugten Hash.
  - Konstanten: `ARGON_SPEICHER_KIB = 19456`, `ARGON_DURCHGAENGE = 2`, `ARGON_PARALLEL = 1`, `ARGON_LAENGE = 32`, `MIN_PASSWORT = 8`, `MAX_PASSWORT = 256`.
  - `fun passwortFehler(neu: String): String?` gibt `PASSWORT_ZU_KURZ` zurück (auch für leer oder nur Leerzeichen), `PASSWORT_ZU_LANG` oder null. Beide Texte stehen als `const val` hier.

- [ ] **Step 1: Version prüfen**: `curl -s https://repo1.maven.org/maven2/com/password4j/password4j/maven-metadata.xml | grep '<release>'` → `1.8.4` (sonst neueste 1.8.x, im Bericht nennen); einzige Abhängigkeit `slf4j-api` ist schon da.
- [ ] **Step 2: Tests schreiben** (`PasswoerterTest`):
  - `bcryptAusAbsPasst`: `pruefen("geheim-leser1", "\$2a\$08\$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e")` ist true. Der Hash stammt aus Python `bcrypt`, cost 8, `2a` (wie ABS).
  - `bcryptFalschesPasswortRot`: mit `"geheim-leser2"` false (Rot-Nachweis der Spec, Übernahme 5).
  - `argonRundweg`:
    - Präfix `"\$argon2id\$v=19\$m=19456,t=2,p=1\$"`.
    - Richtiges Passwort true, falsches false.
    - Zwei Hashes desselben Passworts sind verschieden.
  - `leerNieGueltig`: `pruefen("", hashen("x"))`, `pruefen("geheim-leser1", "")` und `pruefen("a", "kaputt")` sind false.
  - `neuHashNurFuerBcryptUndSchwachesArgon`:
    - true für den bcrypt-Hash und für einen Argon2id-Hash mit `m=4096,t=1,p=1`.
    - false für `hashen(…)`.
  - `passwortRegeln`:
    - `"1234567"` und `"        "` → `PASSWORT_ZU_KURZ`.
    - 257 Zeichen → `PASSWORT_ZU_LANG`.
    - `"geheim-leser1"` → null.
- [ ] **Step 3: Rot prüfen**: `./gradlew :server:test --tests '*PasswoerterTest*'` → FAIL.
- [ ] **Step 4: Umsetzen**:
  - `Argon2Function.getInstance(19456, 2, 1, 32, Argon2.ID, 19)` und `BcryptFunction.getInstanceFromHash(hash)`, ohne `psw4j.properties`.
  - Danach `nix build .#server.mitmCache.updateScript && ./result`.
- [ ] **Step 5: Grün prüfen**: `./gradlew :server:test` → PASS; `nix build .#server` → baut.
- [ ] **Step 6: Messung (nur Bericht):** Dauer von 20× `pruefen` mit Argon2id. Über 500 ms je Prüfung melden; die Parameter ändert nur der Controller.
- [ ] **Step 7: Commit**: `git commit -m "Server: Passwörter – bcrypt aus ABS prüfen, Argon2id hashen (Password4j)" -- <pfade>`

### Task 3: Konten-Datenbank mit Schutz des letzten Admins

**Files:**
- Create: `S/konten/Konto.kt`, `S/konten/KontenDb.kt`
- Test: `T/konten/KontenDbTest.kt`

**Interfaces:**
- Produces (`app.liber.server.konten`):
  - `enum class KontoTyp { ADMIN, NORMAL }`
  - `data class Rechte(val admin: Boolean, val aendern: Boolean, val loeschen: Boolean, val hochladen: Boolean)` mit `companion val KEINE`
  - `data class Konto(val id: String, val name: String, val typ: KontoTyp, val darfAendern: Boolean, val darfLoeschen: Boolean, val darfHochladen: Boolean, val aktiv: Boolean, val erstellt: Long, val zuletztGesehen: Long?)`
  - `fun Konto.rechte(): Rechte` (Entscheid 6)
  - `fun nameKlein(name: String): String`: NFC, `trim`, `lowercase(Locale.ROOT)`
  - `fun nameFehler(name: String): String?` gibt `UNGUELTIGER_NAME` zurück, ausser der Name passt getrimmt auf `^[\p{L}\p{N}._-]{1,64}$`. Gilt nur für neue Konten.
  - `class NameVergeben : Exception(NAME_VERGEBEN)`, `class LetzterAdmin : Exception(LETZTER_ADMIN)`; die Texte stehen hier als `const val`.
  - `data class TokenZeile(val hash: String, val geraet: String, val erstellt: Long, val zuletztGenutzt: Long?)`
  - `class KontenDb(private val db: AnfrageDb, private val uhr: () -> Long = System::currentTimeMillis)`, blockierend unter `synchronized(db)`: `anzahl(): Int`; `anlegen(name, pwHash, typ, rechte: Rechte, id = UUID.randomUUID().toString()): Konto` (`NameVergeben`); `nachName(name): Pair<Konto, String>?` (mit `pw_hash`); `nachId(id): Konto?`; `alle(): List<Konto>`; `pwHashSetzen(id, hash)`; `aendern(id, typ, rechte, aktiv): Konto` (`LetzterAdmin`, `NichtGefunden`); `loeschen(id): Set<String>` (Token-Hashes, räumt nach Entscheid 9 auf, `LetzterAdmin`); `gesehen(id, jetzt)` und `tokenGenutzt(hash, jetzt)` (je höchstens 1× je Stunde); `tokenAnlegen(benutzer, hash, geraet)`; `tokenKonto(hash): Konto?`; `tokens(benutzer): List<TokenZeile>` (neueste zuerst); `tokenLoeschen(benutzer, hash): Boolean`; `tokensLoeschen(benutzer, ausser: String? = null): Set<String>`.

- [ ] **Step 1: Tests schreiben** (`KontenDbTest`, Temp-DB):
  - `nameCaseInsensitiv`: Nach `"Leser1"` wirft `"leser1"` `NameVergeben`, und `nachName("LESER1")!!.first.name == "Leser1"`.
  - `letzterAdminBleibt`: Mit einem einzigen aktiven Admin werfen Herabstufen, Sperren und Löschen je `LetzterAdmin`. Mit zwei Admins geht es.
  - `letzterAdminAuchBeiGleichzeitigemAendern` (Review Focus 4): Zwei Admins, zwei Threads mit gemeinsamem `CountDownLatch`-Start; jeder stuft den anderen herab. Genau einer wirft, danach gibt es genau einen aktiven Admin. Rot-Nachweis im Bericht: Liegen Prüfung und Änderung nicht in derselben Transaktion, wird der Test rot.
  - `kontoLoeschenRaeumtAuf`: Ein Konto mit Token, `fortschritt`, `anfrage`, `lieblingsgenre`, `vorschlag_cache`, `gesperrt`, `fortschritt_lokal` und Web-Sitzung. Danach hat jede dieser Tabellen 0 Zeilen des Kontos; die Rückgabe enthält den Hash.
  - `tokensLoeschenAusser`: Von 3 Tokens fallen 2 weg; ihre Hashes kommen zurück.
  - `rechteRegel`: Admin aktiv → alle Rechte. Normal mit `darfAendern` → nur `aendern`. Admin inaktiv → `KEINE`.
  - `zuletztGenutztGedrosselt`: Zwei Aufrufe innert einer Stunde ergeben einen Schreibvorgang (`total_changes()`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*KontenDbTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: Prüfung und Änderung in einer Transaktion. Die Prüfung zählt `count(*) FROM benutzer WHERE typ='admin' AND aktiv=1 AND id <> ?`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Konten-Datenbank, Tokens, Schutz des letzten Admins" -- <pfade>`

### Task 4: Anmeldebremse (Rate-Limit je Name und IP)

**Files:**
- Create: `S/konten/Anmeldebremse.kt`
- Test: `T/konten/AnmeldebremseTest.kt`

**Interfaces:**
- Produces (Entscheid 7):
  - `class Anmeldebremse(uhr = System::currentTimeMillis, maxJeName = 5, maxJeIp = 20, maxTokensJeIp = 20, fensterMs = 15 * 60_000L, maxSchluessel = 10_000)` mit drei getrennten Maps (Name, IP-Anmeldung, IP-Tokens), jede auf `maxSchluessel` begrenzt:
    - `fun versuchen(name: String, ip: String): Versuch` reserviert atomar einen Anmeldeversuch oder wirft `ZuVieleVersuche`; `Versuch.erfolg()` löscht den Namenszähler und gibt die Reservierung frei, `Versuch.fehlschlag()` zählt sie für Name und IP. Der Name läuft durch `nameKlein`.
    - `fun tokenGesperrtBis(ip: String): Long?` und `fun tokenUnbekannt(ip: String, hash: String)` (zählt nur verschiedene Hashes).
  - `fun ApplicationCall.clientIp(): String` aus `request.local.remoteAddress`; bei Loopback (`127.0.0.0/8`, `::1`, `::ffff:127.0.0.1`) der letzte Eintrag von `X-Forwarded-For`, falls vorhanden.
  - In `backend/Backend.kt`: `class ZuVieleVersuche(val bisMs: Long) : Exception(ZU_VIELE_VERSUCHE)`.

- [ ] **Step 1: Tests schreiben** (`AnmeldebremseTest`, feste Uhr):
  - `nameNachFuenfGesperrt`: 5 Fehlschläge für `leser1` von `192.0.2.1` sperren `"Leser1"` auch von `192.0.2.9`; nach 15 min frei.
  - `erfolgLoeschtName`: 4 Fehlschläge, Erfolg, 4 Fehlschläge → frei.
  - `ipNachZwanzigGesperrt` und `eineIpSperrtNichtDieAndere`.
  - `parallelNichtUeberLimit`: 50 Coroutinen rufen gleichzeitig `versuchen("leser1", ip)` und melden `fehlschlag()` → höchstens 5 bekommen einen `Versuch`.
  - `tokenZaehltNurVerschiedene`: 30× derselbe unbekannte Hash → nicht gesperrt; 20 verschiedene → `tokenGesperrtBis` gesetzt, `versuchen` für eine Anmeldung von derselben IP geht weiter.
  - `speicherBegrenzt`: je Map mit `maxSchluessel = 3` und 5 Schlüsseln bleiben 3; der älteste ist weg.
  - `ipAusForwardedNurVonLoopback` (Review Focus 3), Testhost-Route mit `clientIp()`: `X-Forwarded-For: 198.51.100.7, 192.0.2.5` von `127.0.0.1` → `"192.0.2.5"`; ebenso von `::1` und `::ffff:127.0.0.1`; derselbe Header von `192.0.2.8` (eigener `RequestConnectionPoint`) → `"192.0.2.8"`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AnmeldebremseTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: Zeitstempel je Schlüssel in `LinkedHashMap` mit `accessOrder`, alles unter einer Sperre; Token-Zähler als Menge der Hashes mit Zeitstempel.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Anmeldebremse je Name und IP (hinter Tailscale Serve)" -- <pfade>`

### Task 5a: `EigeneKonten` – Anmelden, Token prüfen, Widerruf

**Files:**
- Create: `S/konten/EigeneKonten.kt`
- Modify: `S/backend/Backend.kt`, `S/bibliothek/Buch.kt`
- Test: `T/konten/EigeneKontenTest.kt`

**Interfaces:**
- Consumes: `KontenDb`, `Passwoerter`, `Anmeldebremse`.
- Produces `Backend.kt`: `data class Herkunft(val ip: String, val geraet: String)` mit `Herkunft.UNBEKANNT = Herkunft("", "Unbekanntes Gerät")`; `Konten.anmelden(benutzer, passwort, herkunft: Herkunft = Herkunft.UNBEKANNT)` (`AbsKonten` ignoriert sie); in `Konten` mit Vorgaben: `val eigeneTokens: Boolean = false`, `suspend fun abmelden(a: Aufrufer) {}`, `suspend fun ichAusVerweis(hash: String): Ich = throw NichtAngemeldet()`; `class NichtAngemeldet : Exception("Anmeldung abgelaufen")`.
- Produces `Buch.kt` (`Aufrufer`): öffentlicher Konstruktor bleibt `Aufrufer(token, laden)`; der Hauptkonstruktor mit `intern: Boolean` und `verweis: String?` ist privat. Fabriken `Aufrufer.system()` (Token `""`, `Ich("system", "system")`, `intern = true`, für den Abgleich im Hintergrund) und `Aufrufer.webVerweis(hash: String, laden: suspend (String) -> Ich)` (`verweis = hash`, `ich()` lädt über den Hash). `val schluessel: String` = `"v:" + verweis` bzw. `token` (für PubProxy und Caches).
- Produces `EigeneKonten.kt`: `const val TOKEN_VERWEIS = "verweis:"`; `fun Aufrufer.tokenHash(): String` (`verweis` oder sha256-Hex von `token`) und `fun schluesselHash(schluessel: String): String` dazu; `internal fun neuesToken(zufall: SecureRandom): String`; `class EigeneKonten(db: KontenDb, bremse: Anmeldebremse, uhr = System::currentTimeMillis, zufall = SecureRandom(), cacheMs = 60_000L) : Konten`:
  - `anmelden`: `bremse.versuchen(name, herkunft.ip)` (wirft `ZuVieleVersuche`), dann Prüfung unter `Semaphore(2)`: unbekannter Name → `dummyPruefen`; sonst immer `pruefen` (auch inaktiv). Falsch oder inaktiv → `fehlschlag()` + `AnmeldungAbgelehnt`; Erfolg → Token anlegen, bei `brauchtNeuHash` neu hashen, `erfolg()`, `AnmeldeAntwort(token, konto.name)`.
  - `ich(token)`: unbekannt, inaktiv oder falsches Format → `NichtAngemeldet`. `ichAusVerweis(hash)`: über `tokenKonto(hash)`, sonst `NichtAngemeldet`.
  - `suspend fun konto(a: Aufrufer): Konto` (`a.intern` → Systemkonto mit Admin-Rechten, nie in der DB); `eigeneTokens = true`; `abmelden(a)` widerruft genau `a.tokenHash()`; `widerrufen(hashes: Set<String>)`, `kontoVergessen(benutzerId: String)`, `beimWiderruf(hoerer: (Set<String>) -> Unit)`.

- [ ] **Step 1: Tests schreiben** (`EigeneKontenTest`, Temp-DB, feste Uhr):
  - `anmeldenUndIch`: `anmelden("Leser1", "geheim-leser1")` → `benutzer == "leser1"`, Token 43 Zeichen, `ich(token).name == "leser1"`; der rohe Token steht nie in `token`.
  - `falschesPasswortUndInaktiv`: beides `AnmeldungAbgelehnt`; ein inaktives Konto ruft `pruefen` trotzdem auf (zählender Passwort-Prüfer als Testhilfe); nach Sperren + `kontoVergessen` wirft `ich(alterToken)` `NichtAngemeldet`.
  - `bcryptWirdArgon`: mit dem bcrypt-Hash aus Task 2 angemeldet → `pw_hash` beginnt mit `$argon2id$`, zweite Anmeldung gelingt.
  - `hashAlsTokenAbgelehnt` (Review Focus 1): `ich(sha256(token))` und `ich("verweis:" + hash)` → `NichtAngemeldet`; nur `Aufrufer.webVerweis(hash, konten::ichAusVerweis).ich()` gelingt. Müll falscher Länge → `NichtAngemeldet` ohne DB-Abfrage (Zähler als Testhilfe).
  - `systemNurUeberFabrik`: `Aufrufer.system().intern` ist true; `Aufrufer("x", …)` ist nie `intern` (der Konstruktor mit `intern` ist nicht aufrufbar, Kompilierung).
  - `widerrufLeertCacheSofort`: `ich(t)` füllt den Cache, `tokenLoeschen` + `widerrufen(setOf(h))` → `ich(t)` wirft ohne Uhrvorlauf; der Hörer bekam `setOf(h)`.
  - `bremseBeimAnmelden`: nach 5 Fehlversuchen wirft auch das richtige Passwort `ZuVieleVersuche`.
  - `hoechstensZweiArgon`: 6 gleichzeitige Anmeldungen → nie mehr als 2 Prüfungen zugleich (Zähler im Test-Prüfer).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EigeneKontenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: Hashen läuft auf `Dispatchers.Default`, nie unter `synchronized(db)`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate E2 leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: eigene Konten – Anmeldung, Tokens (SHA-256), Widerruf" -- <pfade>`

### Task 5b: Erster Admin, Geheimdateien, Bremse in den Routen

**Files:**
- Create: `S/konten/ErsterAdmin.kt`
- Modify: `S/Main.kt` (`geheimDateiLesen`), `S/Routen.kt` (StatusPages, `/api/anmelden`, `aufrufer`), `S/web/WebRouten.kt` (`bearerToken`)
- Test: `T/konten/ErsterAdminTest.kt`, `T/konten/BremseRoutenTest.kt`

**Interfaces:**
- Consumes: `EigeneKonten`, `Anmeldebremse` (Tasks 4, 5a).
- Produces `ErsterAdmin.kt`: `fun ersterAdminAnlegen(db: KontenDb, datei: Path?, log: Logger)`. Mit Konten: nichts (INFO, falls die Datei noch gesetzt ist). Sonst `name:passwort` (erster `:`) über `geheimDateiLesen`, `nameFehler`/`passwortFehler`, Admin anlegen. Ohne Konto und gültige Datei: `IllegalStateException("LIBER_KONTEN=eigen, aber kein Konto in liber.db: Übernahme (Etappe 3) oder LIBER_ERSTER_ADMIN_DATEI")`.
- Produces `Main.kt`: `internal fun geheimDateiLesen(datei: Path, name: String): String?` (Kern von `adminTokenLesen`); keine Rechte-Warnung unter `$CREDENTIALS_DIRECTORY` bzw. `/run/credentials/` (E24).
- Produces `Routen.kt` – alles Folgende nur, wenn das Application-Attribut `ANMELDEBREMSE` gesetzt ist (unter `abs` und im Hybrid nie, dort bleibt alles wie 0.9.0):
  - `aufrufer()`: Kommt ein Bearer, dessen Hash nicht bekannt ist, prüft es zuerst `tokenGesperrtBis(ip)` → `ZuVieleVersuche`. Ein gültiger Token wird nie gebremst.
  - StatusPages: `NichtAngemeldet` → 401 «Anmeldung abgelaufen» plus `tokenUnbekannt(ip, hash)`; `ZuVieleVersuche` → 429 mit `Retry-After` (Sekunden).
  - `/api/anmelden` übergibt `Herkunft(clientIp(), geraetName(UA))` mit `internal fun geraetName(ua: String?): String` (Entscheid 4).
- Produces `WebRouten.kt`: `bearerToken()` liefert null für das Präfix `TOKEN_VERWEIS`.

- [ ] **Step 1: Tests schreiben**:
  - `ErsterAdminTest`: leere DB + `admin1:geheim-admin1` → ein Admin, zweiter Start bleibt bei einem; ohne Datei bzw. mit `admin1:kurz` → `IllegalStateException`; Datei 0644 unter `CREDENTIALS_DIRECTORY` → keine Warnung (Logback-`ListAppender`), ausserhalb → Warnung.
  - `BremseRoutenTest` (Testhost mit `EigeneKonten` und `ANMELDEBREMSE`):
    - `sechsFalscheAnmeldungen429`: die sechste → 429 mit `Retry-After`.
    - `alterTokenSperrtAnmeldungNicht` (Review Focus 3): 30 parallele Anfragen mit demselben alten Bearer → je 401, nie 429; danach `/api/anmelden` mit richtigem Passwort → 200.
    - `vieleFremdeTokens429NurFuerUnbekannte`: 20 verschiedene unbekannte Bearer → der 21. bekommt 429; ein gültiger Bearer von derselben IP bekommt 200.
    - `verweisAlsBearer401`: `Bearer verweis:<hash>` → 401.
    - `ohneBremseWie090`: ohne Attribut gibt der sechste Fehlversuch 401 (neuer Test, ABS-Aufbau unverändert).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ErsterAdminTest*' --tests '*BremseRoutenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate E2 leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: erster Admin, Geheimdateien, Anmeldebremse in den Routen" -- <pfade>`

### Task 6: Web-Sitzung mit Token-Verweis, Abmelden widerruft

**Files:**
- Modify: `S/web/WebSitzungen.kt`, `S/web/WebRouten.kt`, `S/Routen.kt`
- Test: `T/web/WebSitzungTokenTest.kt`

**Interfaces:**
- Consumes: `EigeneKonten`, `Aufrufer.webVerweis`, `Aufrufer.tokenHash()` (Task 5a).
- Produces:
  - `WebSitzung(absToken, benutzer, tokenHash: String? = null)`; `WebSitzungen.anlegen(absToken, benutzer, tokenHash: String? = null)`, mit `tokenHash` ist `abs_token` leer.
  - `WebSitzungen.beenden(id)` und `aufraeumen()` löschen den Token der Sitzung mit (abgelaufen, abgemeldet oder durch eine neue Anmeldung im selben Browser ersetzt).
  - `ApplicationCall.aufrufer(konten)`: Bearer → `Aufrufer(token, konten::ich)`; sonst Sitzung mit `tokenHash` → `Aufrufer.webVerweis(hash, konten::ichAusVerweis)`, mit `absToken` → wie bisher. `token()`/`webToken()` liefern für Verweis-Sitzungen null (nur ABS-Pfade nutzen sie).
  - `/web/anmelden` unter `konten.eigeneTokens`: Die Sitzung bekommt `sha256(antwort.token)`, der rohe Token wird verworfen. Gerät `"Web – " + geraetName(UA)`.
  - `/web/abmelden` ruft zuerst `konten.abmelden(aufrufer)` auf.
  - `POST /api/abmelden` (Bearer oder Sitzung) → `konten.abmelden(aufrufer)`, 204. Ohne Anmeldung ebenfalls 204.

- [ ] **Step 1: Tests schreiben** (`WebSitzungTokenTest`, Testhost mit `EigeneKonten`):
  - `webAnmeldungSpeichertNurHash`: `abs_token == ""`, `token_hash` hat 64 Hex-Zeichen, und `/api/bibliothek` mit Cookie gibt 200.
  - `verweisAlsBearerAbgelehnt` (Review Focus 1): `Bearer verweis:<token_hash aus der DB>` und `Bearer <token_hash>` → 401.
  - `abmeldenWiderruftToken`: Nach `/api/web/abmelden` ist die `token`-Zeile weg. Nach `POST /api/abmelden` gibt derselbe Bearer 401.
  - `neueAnmeldungWiderruftAlteSitzung`: zweite Web-Anmeldung im selben Browser → der Token der ersten Sitzung ist weg.
  - `alteAbsSitzungUnterEigenUngueltig`: `abs_token = "jwt…"` ohne `token_hash` → 401.
  - `aufraeumenNimmtTokenMit`: Uhr + 31 Tage → der Token ist weg.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*WebSitzungTokenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS (bestehende Web-Tests unter ABS unverändert).
- [ ] **Step 5: Commit**: `git commit -m "Server: Web-Sitzung verweist auf Token, Abmelden widerruft" -- <pfade>`

### Task 7: Konto-Routen – Passwort ändern, Geräte, überall abmelden

**Files:**
- Create: `shared/src/main/kotlin/app/liber/shared/Konto.kt`, `S/konten/KontoRouten.kt`
- Modify: `S/Routen.kt` (Parameter `eigeneKonten: EigeneKonten? = null`), `S/lesen/PubProxy.kt`, `T/web/VertragTest.kt`, `web/test/vertrag/*.json`
- Test: `T/konten/KontoRoutenTest.kt`

**Interfaces:**
- Produces (shared, `@Serializable`):
  - `PasswortAendern(alt: String, neu: String)`
  - `Geraet(id: String, name: String, erstellt: Long, zuletztGenutzt: Long?, diesesGeraet: Boolean)`; `id` = die ersten 16 Hex-Zeichen des Hashes
  - `KontoInfo(id: String, name: String, admin: Boolean, aendern: Boolean, loeschen: Boolean, hochladen: Boolean, aktiv: Boolean, erstellt: Long, zuletztGesehen: Long?)`
  - `KontoAnlegen(name: String, passwort: String, admin: Boolean, aendern: Boolean, loeschen: Boolean, hochladen: Boolean)`
  - `KontoAendern(admin: Boolean, aendern: Boolean, loeschen: Boolean, hochladen: Boolean, aktiv: Boolean)`
  - `PasswortSetzen(neu: String)`
  - `IgnoriertInfo(id: Long, pfad: String, art: String, titel: String?, grund: String, seit: Long)`
  - `object Faehigkeit { const val KONTO = "konto"; KONTEN = "konten"; IGNORIERLISTE = "ignorierliste"; EIGENE_ANBIETER = "eigene_anbieter" }`
- Produces (Server, in `EigeneKonten`):
  - `geraete(a): List<Geraet>`.
  - `geraetAbmelden(a, id)` (wirft `NichtGefunden`).
  - `ueberallAbmelden(a)`: alle Tokens des Kontos, auch der eigene.
  - `passwortAendern(a, alt, neu)`: Fehler: `KeinZugriff(ALTES_PASSWORT_FALSCH)` oder `UngueltigeEingabe(passwortFehler)`. Sonst setzt es den Hash und widerruft alle übrigen Tokens.
- Produces (Routen): `fun Route.kontoRouten(konten: EigeneKonten?)` unter `/konto`:
  - `GET /geraete`, `DELETE /geraete/{id}` (204), `POST /ueberall-abmelden` (204), `PUT /passwort` (204, Body ≤ 4 KB).
  - Mit `null` antwortet jeder Pfad 503 `NUR_EIGENE_KONTEN`.
- Produces (PubProxy): `PubProxy.vergessen(passt: (token: String) -> Boolean)`. Der PubProxy schlüsselt künftig mit `Aufrufer.schluessel`; Main hängt den Widerruf mit `konten.beimWiderruf { hs -> pubProxy.vergessen { schluesselHash(it) in hs } }` an.

- [ ] **Step 1: Tests schreiben** (`KontoRoutenTest`):
  - `geraeteListe`: Zwei Anmeldungen mit verschiedenem User-Agent ergeben zwei Geräte. Das eigene hat `diesesGeraet`; jede `id` hat 16 Zeichen.
  - `geraetAbmeldenWirktSofortAuchImPubProxy` (Review Focus 2): Gerät B hat eine `pubPfad`-Zuordnung (Fake-Basis wie in `PubProxyTest`). A meldet B ab. B bekommt sofort 401 auf `/api/bibliothek`, und die Zuordnung für B ist leer.
  - `ueberallAbmelden`: Alle Tokens des Kontos geben 401; ein anderes Konto bleibt angemeldet.
  - `passwortAendern`: Ein falsches `alt` → 403 `ALTES_PASSWORT_FALSCH`; `neu = "kurz"` → 422. Erfolg → 204. Das alte Passwort gibt danach 401, das neue 200. Der ändernde Token bleibt gültig, ein zweiter Token ist 401.
  - `unterAbs503`: Ohne `eigeneKonten` antwortet `GET /api/konto/geraete` 503.
  - `VertragTest`: Beispiele für alle neuen DTOs. Erst `./gradlew :server:test -Pvertrag.schreiben --tests '*VertragTest*'`, dann ohne `-P` grün.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*KontoRoutenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: Die Routen liegen in `route("/api")` vor dem Catch-all.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Konto-Routen – Passwort ändern, Geräte abmelden, überall abmelden" -- <pfade>`

### Task 8: Eigene Verwaltung – Rechte mit `faehigkeiten`, Übersicht, Scan, Benutzerverwaltung

**Files:**
- Create: `S/verwaltung/eigen/EigeneVerwaltungRouten.kt`
- Modify: `shared/src/main/kotlin/app/liber/shared/Verwaltung.kt` (`VerwaltungsRechte` + `val faehigkeiten: List<String> = emptyList()`), `S/verwaltung/VerwaltungRouten.kt` (`jsonLesen`, `hoechstens`, `VerwaltungKontext` → `internal`), `S/Routen.kt` (Parameter `eigeneVerwaltung: EigeneVerwaltung? = null`), `S/konten/EigeneKonten.kt`, Vertrag `VerwaltungsRechte.json`
- Test: `T/verwaltung/eigen/EigeneVerwaltungTest.kt`

**Interfaces:**
- Consumes: `EigeneKonten`, `Konto.rechte()`, `Bibliothek`, `fehlend`, `doppelteGruppen`, `dateinamenTitel`, `zuEintrag`.
- Produces:
  - `class EigeneVerwaltung(val konten: EigeneKonten, val bibliothek: Bibliothek)`. Tasks 11–14 hängen weitere Felder mit Vorgabe an.
  - `fun Route.eigeneVerwaltungRouten(e: EigeneVerwaltung, einst: Einstellungen, anfragenDb: AnfrageDb?, vorschlaege: VorschlagDienst?)` unter `/verwaltung`: Prüfmodus über ein eigenes Plugin `EigenerVerwaltungKontext` (nur `nurLesen`, ohne `RechteCache`/`AbsRechte`): jede nicht lesende Methode gibt 503 `NUR_LESEN`, bevor etwas gelesen wird. `GET /rechte` (für jedes Konto): `VerwaltungsRechte(r.admin, r.aendern, r.loeschen, r.hochladen, false, null, faehigkeiten = listOf(KONTO, KONTEN, IGNORIERLISTE, EIGENE_ANBIETER))`.
    - `GET /uebersicht` braucht `admin || aendern || loeschen`.
    - `POST /scan` ist nur für Admins und gibt 202.
    - Nur Admin: `GET /konten` → `List<KontoInfo>`, `POST /konten` → 201 `KontoInfo`. `PUT /konten/{id}` (`KontoAendern`) → `KontoInfo`, `PUT /konten/{id}/passwort` → 204, `DELETE /konten/{id}` → 204.
    - Fehler: `LetzterAdmin` und `NameVergeben` → 409, Regelverstösse → 422.
  - `EigeneKonten` bekommt `konten(a)`, `kontoAnlegen(a, k)`, `kontoAendern(a, id, k)`, `kontoPasswortSetzen(a, id, neu)` und `kontoLoeschen(a, id)`: Ohne Admin-Recht: `KeinZugriff(KEINE_BERECHTIGUNG)`. Sperren, Passwort setzen und Löschen widerrufen alle Tokens; Rechte ändern ruft `kontoVergessen`.
  - Unter ABS bleibt `faehigkeiten` die Vorgabe `[]`.

- [ ] **Step 1: Tests schreiben** (`EigeneVerwaltungTest`, `EigeneKonten` + `NativeBibliothek` mit `TestMedien`):
  - `rechteMitFaehigkeiten`: `admin1` hat alle Rechte und alle vier Fähigkeiten. `leser1` hat keine Rechte, aber alle vier Fähigkeiten. Ohne Token → 401.
  - `rechteUnterAbsOhneFaehigkeiten` (neuer Test, ABS-Aufbau): `faehigkeiten == emptyList<String>()`.
  - `kontoAnlegenUndAnmelden`: `leser2`/`geheim-leser2` → 201, die Anmeldung gibt 200. Derselbe Name in anderer Schreibung → 409; `"kurz"` als Passwort → 422.
  - `nurAdminVerwaltetKonten`: `leser1` auf `GET /konten` → 403.
  - `sperrenWirktSofort` (Review Focus 2): `admin1` sperrt `leser1` → dessen nächste Anfrage gibt 401, ohne Uhrvorlauf.
  - `letzterAdmin409`: Sich selbst herabstufen oder löschen → 409 `LETZTER_ADMIN`.
  - `passwortSetzenWiderruft`: Der alte Token von `leser1` gibt 401.
  - `pruefmodus`: `POST /konten` → 503, `GET /konten` → 200.
  - `scanNurAdmin`: `leser1` → 403; `admin1` → 202, und der Scanner lief.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EigeneVerwaltungTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: Ist `eigeneVerwaltung` gesetzt, hängt `liber()` `eigeneVerwaltungRouten` statt der ABS-Routen bzw. des 503-Stummels an.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test` → PASS (Vertrag neu erzeugt, Gate E2 leer).
- [ ] **Step 5: Commit**: `git commit -m "Server: eigene Verwaltung – Rechte mit Fähigkeiten, Übersicht, Scan, Benutzerverwaltung" -- <pfade>`

### Task 9: Eigener Fortschritt

**Files:**
- Create: `S/fortschritt/FortschrittDb.kt`, `S/fortschritt/EigeneFortschritte.kt`
- Test: `T/fortschritt/EigeneFortschritteTest.kt`

**Interfaces:**
- Consumes: `lokalNeu`, `MAX_LOCATOR_BYTES` und `MAX_SEKUNDEN` (`backend/NativFortschritte.kt`, unverändert).
- Produces (`app.liber.server.fortschritt`):
  - `const val HOERBUCH_SCHLUSS_S = 10.0`
  - `internal fun fortschrittNeu(alt: Lesestand?, id: String, f: FortschrittSetzen, jetzt: Long): Lesestand`: Grundlage ist `lokalNeu`. Ausser bei `vonVorn`: Ist `f.sekunden != null`, `f.dauer > 0` und `f.dauer - f.sekunden < 10`, dann gelten `fertig = true`, `anteil = 1` und `fertigAm = alt?.fertigAm ?: jetzt`. `aktualisiert = max(jetzt, (alt?.aktualisiert ?: 0) + 1)`.
  - `class FortschrittDb(db: AnfrageDb)`: `von(benutzer, buch): Lesestand?` und `alle(benutzer): List<Lesestand>` (neueste zuerst). `aendern(benutzer, buch, dauer: Double?, neu: (Lesestand?) -> Lesestand): Lesestand` in einer Transaktion; `begonnen` wird einmal gesetzt. `lokaleNachtragen(): Int` kopiert nach Entscheid 10 (Quelle bleibt stehen, idempotent).
  - `class EigeneFortschritte(db: FortschrittDb, bib: BibliothekDb, uhr = System::currentTimeMillis) : Fortschritte`: Jede Methode ruft zuerst `a.ich()` auf. `weiter`: nicht fertig und (Sekunden > 0 oder Anteil > 0), nach `aktualisiert` absteigend, nur Bücher, die in `buch` stehen. `setzen` schreibt direkt durch, auch rückwärts; ein unbekanntes Buch gibt `NichtGefunden`.

- [ ] **Step 1: Tests schreiben** (`EigeneFortschritteTest`, 2 Bücher über `BibliothekDb.speichern`, Konten `leser1`/`leser2`):
  - `fertigNurAusdruecklich`: `fertig = true`, danach `anteil 0.4` mit `fertig = null` → bleibt fertig, `fertigAm` unverändert. `vonVorn` → Anteil 0, nicht fertig.
  - `hoerbuchAutoFertigAmEnde`: 995/1000 → fertig. Danach 10/1000 → bleibt fertig. Ein frisches Buch mit 989/1000 → nicht fertig.
  - `onlineRueckwaertsGehtDurch`: 0.8, dann 0.3 → 0.3.
  - `serveruhrUndMonoton`: Gleiche Uhrzeit zweimal → das zweite `aktualisiert` ist um 1 grösser.
  - `uhrabweichungEinsStunde` (Spec-Entscheid 2, Serverseite): Zwei Geräte schreiben; die Gerätezeit (±1 h) steckt nur im Testablauf, nicht im Protokoll. `aktualisiert` folgt allein der Serveruhr. Die App-Seite prüft Task 17a.
  - `weiterUndVerlauf`: «Weiter» enthält nur das angefangene, nicht fertige Buch, das neueste zuerst. Die bestehende Funktion `verlauf(…)` zeigt das fertige Buch mit `fertigAm`.
  - `andererBenutzerSiehtNichts`.
  - `lokaleNachtragen`: Eine Zeile für `leser1` steht danach in `fortschritt` (`begonnen == aktualisiert`) **und** weiter in `fortschritt_lokal`; eine für `fremd-uuid` wird nicht kopiert. Ist `fortschritt` neuer, bleibt er; Rückgabe 1. Ein zweiter Aufruf kopiert nichts (Rückgabe 0).
  - `locatorZuLang422`: Ein Locator über 4096 Bytes wirft `UngueltigeEingabe`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EigeneFortschritteTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS (Hybrid-Tests unverändert).
- [ ] **Step 5: Commit**: `git commit -m "Server: eigener Fortschritt nach Libers Regeln, Serveruhr, Nachtrag aus fortschritt_lokal" -- <pfade>`

### Task 10: Namen zerlegen wie ABS (E26)

**Files:**
- Create: `S/bibliothek/lesen/Namen.kt`
- Modify (`S/bibliothek/lesen/`):
  - `Ordnername.kt`: `namenTeilen` wird `namenZerlegen`.
  - `Hoerbuchaufbau.kt`: `namen` wird für `artist`/`albumartist`/`narrator`/`composer` durch `namenZerlegen` ersetzt.
  - `Beigaben.kt`: `reader.txt`.
- Test: `T/bibliothek/lesen/NamenTest.kt`

**Interfaces:**
- Produces:
  - `fun namenZerlegen(roh: String?): List<String>`, gleich wie ABS `parseNameString.parse(roh)?.names ?: []`.
  - `internal fun vollerName(teil: String): String?`: `parseName` und `parseFullName` portiert, Listen 1:1.

- [ ] **Step 1: Tests schreiben** (`NamenTest`). Die erwarteten Werte stammen aus dem echten ABS 2.38.0 (mit Node gegen die Quelle aus «Spec»):

  - `wieAbs` (je Zeile ein Assert):

| Eingabe | Ergebnis |
|---|---|
| `"Jon Smith, Jane Smith"` | `["Jon Smith","Jane Smith"]` |
| `"Smith, Jon, Smith, Jane"` | `["Jon Smith","Jane Smith"]` |
| `"Friedman, Milton & Friedman, Rose"` | `["Milton Friedman","Rose Friedman"]` |
| `"Anna Muster and Bert Beispiel"` | `["Anna Muster","Bert Beispiel"]` |
| `"Muster; Bert Beispiel"` | `["Muster","Bert Beispiel"]` |
| `"Dr. Jon Smith Jr."` | `["Jon Smith"]` |
| `"von Mises"` | `["von Mises"]` |
| `"Ludwig von Mises"` | `["Ludwig von Mises"]` |
| `"Muster, Anna"` | `["Anna Muster"]` |
| `"Smith, Jon, Extra"` | `["Jon Smith"]` |
| `"村上春樹, 柴田元幸"` | `["村上春樹","柴田元幸"]` |
| `"Jon Smith, Jon Smith"` | `["Jon Smith"]` |
| `""`, `null` | `[]` |
| `"A. B. Muster"` | `["A. B. Muster"]` |

  - `orakelVergleich`: Mit `ABS_PARSE_NAME` (Pfad zur JS-Datei) und `node` im PATH vergleicht er 200 Namen aus einem festen Wortvorrat (fester Seed) mit `node -e`. Ohne beides wird er übersprungen (`assumeTrue`), auch unter `LIBER_TESTS_STRENG`; er ist nur lokal.
  - Bestehende Namens-Erwartungen, die ABS anders sieht, ändern sich. Jede geänderte Zeile steht mit ABS-Ergebnis im Bericht (Gate-Ausnahme E26). Der Bericht vermerkt auch, dass der nächste Rescan im Live-Hybrid Autoren und Sprecher bestehender Bücher ändern kann (nur ohne `von_hand`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*NamenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: `parseFullName` Schritt für Schritt (Spitzname, Suffix, Titel, Präfix, Komma-Form). Gebraucht werden nur `first`, `middle` und `last`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS; zusätzlich `ABS_PARSE_NAME=<pfad> nix shell nixpkgs#nodejs -c ./gradlew :server:test --tests '*NamenTest*'` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Autoren und Sprecher zerlegen wie ABS parseNameString (E26)" -- <pfade>`

### Task 11: Ignorierliste, Pfad-Wiederverwendung, Eintrag entfernen

**Files:**
- Modify: `S/bibliothek/BibliothekDb.kt`, `S/bibliothek/scan/Identitaet.kt`, `S/bibliothek/scan/Scanner.kt`, `S/verwaltung/eigen/EigeneVerwaltungRouten.kt`
- Create: `S/verwaltung/eigen/NativeVerwaltung.kt`
- Test: `T/bibliothek/scan/IgnorierlisteTest.kt`, `T/verwaltung/eigen/EintragEntfernenTest.kt`; der Aufbau von `BibliothekDbTest` und `IdentitaetTest` wird angepasst.

**Interfaces:**
- Produces in `BibliothekDb`:
  - `data class Ignoriert(val id: Long, val wurzelId: Long, val relPfad: String, val dev: Long?, val ino: Long?, val groesse: Long?, val fingerprint: String?, val titel: String?, val grund: String, val seit: Long)`, ersetzt `IgnoriertEintrag`.
  - `ignoriert(): List<Ignoriert>`.
  - `ignorieren(z: BuchZeile, grund: String, seit: Long): Long`, ersetzt die alte Signatur.
  - `ignoriertEntfernen(id: Long): Ignoriert?` und `buchLoeschen(id: String)`.
- Produces im Scan:
  - `Scanner(…, eigeneRegeln: Boolean = false)`; `NativeDienst` setzt es bei `einst.konten == EIGEN`. Ohne Schalter: Ignorieren nach Pfad oder `(dev, ino)` und keine Pfad-Wiederverwendung (Etappe 1).
  - `Bestand(zeilen, ignoriert: List<Ignoriert>, eigeneRegeln, …)` nach Entscheid 14; `nachPfad` bevorzugt die Zeile ohne `fehlt_seit`. Veraltete Einträge kommen über `Bestand.veralteteIgnorierte: Set<Long>` heraus, und der Scanner löscht sie.
  - Identität: Ein Pfadtreffer auf eine `fehltSeit`-Zeile, bei der Fingerprint und Grösse verschieden sind, zählt nicht als Treffer (neue ID, WARN mit relpfad).
- Produces in `NativeVerwaltung`:
  - `class NativeVerwaltung(db: BibliothekDb, cover: CoverAblage, scanner: Scanner?, uhr = System::currentTimeMillis)`.
  - `suspend fun eintragEntfernen(id, grund: EntfernGrund, alle: List<Buch>)` (shared `EntfernGrund`):
    - Wirft `Konflikt(EINTRAG_GEAENDERT | NUR_BUCH_BIBLIOTHEKEN | BIBLIOTHEK_NICHT_ERREICHBAR)`.
    - Sonst: `ignorieren`, `buchLoeschen`, `cover.entfernen`.
  - `ignoriertListe(): List<IgnoriertInfo>` (`art` = `buecher`/`hoerbuecher`).
  - `suspend fun ignoriertZuruecknehmen(id: Long)` stösst danach `scanner.anstossen` an.
- Produces in `Backend.kt`: `class Konflikt(meldung: String) : Exception(meldung)` → 409.
- Produces als Routen:
  - `DELETE /eintrag/{id}?grund=fehlt|doppelt`: Recht `loeschen`, 204. Danach `buchGeloescht` und `veraltet` wie unter ABS.
  - `GET /ignoriert` (Recht `loeschen` oder Admin).
  - `DELETE /ignoriert/{id}` (Recht `loeschen` oder Admin) → 204, ein unbekannter Eintrag 404.
- Produces in `EigeneVerwaltung`: neues Feld `val verwaltung: NativeVerwaltung? = null`.

- [ ] **Step 1: Tests schreiben**:
  - `IgnorierlisteTest` (Scanner, Temp-Wurzel mit `TestMedien`):
    - `entferntBleibtNachRescanWeg` (Prüfliste der Spec): `ignorieren` + `buchLoeschen`, dann Vollscan → das Buch fehlt in `alle()`.
    - `anderesBuchAmIgnoriertenPfad`: Andere Grösse und anderer Inhalt → das Buch ist da (neue ID), der Eintrag ist weg. `inodeNurMitGleicherGroesse`.
    - `wiederverwendeterPfadNachFehlen`: Buch A mit Fortschritt. Datei löschen, scannen → A fehlt. Buch B am selben Pfad, scannen → B hat eine neue ID, der Stapel schreibt ohne Fehler, A ist weiter fehlend mit Fortschritt und steht in `fehlend(…)`; das Log hat eine WARN.
    - `hybridUnveraendert` (neuer Test, `eigeneRegeln = false`): dieselben Abläufe ergeben das Etappe-1-Verhalten (B übernimmt A per Pfad; Ignorieren nur nach Pfad/ino).
    - `ersetzteDateiBehaeltId`: Datei ersetzen ohne Scan dazwischen → gleiche ID.
  - `EintragEntfernenTest` (Testhost):
    - `fehltNurWennFehlt`: Ein vorhandenes Buch → 409. Ein fehlendes → 204, danach steht es in `GET /ignoriert`.
    - `doppeltNurInGruppe`: Ohne Doppel → 409. Mit Doppel → 204, die Datei existiert weiter.
    - `zuruecknehmen`: 204; nach dem angestossenen Scan ist das Buch wieder da.
    - `rechte`: Ohne `loeschen` → 403 für `DELETE /eintrag` und `DELETE /ignoriert/{id}`; Admin ohne `loeschen`-Haken darf (Admin hat alle Rechte).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*IgnorierlisteTest*' --tests '*EintragEntfernenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces; bestehende Tests ändern sich nur im Aufbau.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate E2 leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: Ignorierliste mit Wurzel und Grösse, Pfad-Wiederverwendung, Eintrag entfernen nativ" -- <pfade>`

### Task 12: Metadaten bearbeiten und Cover hochladen nativ (`von_hand`)

**Files:**
- Modify: `S/bibliothek/BibliothekDb.kt`, `S/verwaltung/eigen/NativeVerwaltung.kt`, `S/verwaltung/eigen/EigeneVerwaltungRouten.kt`
- Test: `T/verwaltung/eigen/MetadatenNativTest.kt`

**Interfaces:**
- Consumes: `metadatenPruefen`, `beschreibungAlsHtml`, `coverEndung`, `CoverUploads`, `MAX_COVER_BYTES`, `ftsText`.
- Produces:
  - `BibliothekDb.vonHandAendern(id, stand: Long, jetzt: Long, aendern: (BuchZeile) -> BuchZeile): BuchZeile?` in einer Transaktion: `geaendert != stand` → null; eine unbekannte ID → `NichtGefunden`. Es schreibt das Buch samt Personen, Reihen, FTS und Trigramm und setzt `geaendert = max(jetzt, alt + 1)`.
  - `NativeVerwaltung.metadaten(id): MetadatenStand`: Felder wie `AbsItem.zuMetadatenStand`, `stand = geaendert`.
  - `NativeVerwaltung.metadatenSetzen(id, neu): MetadatenStand`: Bei falschem Stand: `Konflikt(INZWISCHEN_GEAENDERT)`. Nur geänderte Felder kommen in `von_hand`. Die erste Reihe wird ersetzt, die übrigen bleiben. `beschreibungHtml = beschreibungAlsHtml(text)`.
  - `NativeVerwaltung.coverSetzen(id, bytes, quelle)` mit `quelle` = `hochgeladen` oder `abgleich`: Es speichert das Bild über `CoverAblage.speichern`. Danach setzt es `von_hand += "cover"`, `cover` und `cover_hash` und erhöht `geaendert`.
  - Routen wie unter ABS: `GET`/`PUT /buch/{id}/metadaten` (Recht `aendern`, 400 `"Ungültig: <feld>"`). `PUT /buch/{id}/cover` (Recht `aendern && hochladen`; 411/413/415/429/408 wie unter ABS).
  - `EigeneVerwaltung`: neues Feld `coverUploads: CoverUploads = CoverUploads()`.
  - Scanner (Entscheid 20): prüfen, dass jeder Schreibweg über `neuBerechnen` geht und `geaendert` nur bei Inhaltsänderung wächst; Testhaken `Scanner.vorSchreiben: (() -> Unit)?` (nur Tests) zwischen Extraktion und Stapel-Schreiben.

- [ ] **Step 1: Tests schreiben** (`MetadatenNativTest`, gescanntes EPUB):
  - `bearbeitenUeberstehtRescan` (Anti-Ziel der Spec): Titel per `PUT` → 200 mit neuem `stand`. Ein Rescan ohne Änderung und einer mit neuem OPF-Titel behalten den Titel von Hand. `von_hand` enthält `"titel"`, aber nicht `"autoren"`; der Autor folgt der Datei.
  - `standKonflikt`: Ein alter `stand` → 409.
  - `keinVerlorenesUpdate` (K3): `vorSchreiben` setzt während eines Rescans per `PUT` einen neuen Titel und ein Cover → nach dem Scan stehen beide, `von_hand` hat `titel` und `cover`. Rot-Nachweis: ohne `neuBerechnen` (alte Zeile geschrieben) wird der Test rot.
  - `sucheFolgt`: Das neue Wort findet das Buch, das alte nicht mehr.
  - `coverUploadUeberstehtRescan`: PNG → 204, die Cover-Route liefert den neuen Hash, und ein Rescan ändert nichts.
  - `coverNurBilder`: SVG → 415, ohne Länge → 411, über 10 MB → 413.
  - `rechte`: `leser1` ohne `aendern` → 403.
  - `pruefmodus503`: nichts geändert.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*MetadatenNativTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Metadaten und Cover nativ bearbeiten, von Hand gesetzte Felder übersteht der Scan" -- <pfade>`

### Task 13: Zugang je Konto und Löschen mit Dateien

**Files:**
- Create: `S/backend/Zugang.kt`, `S/bibliothek/Loeschen.kt`
- Modify: `S/bibliothek/NativeBibliothek.kt`, `S/bibliothek/NativeDienst.kt`
- Test: `T/bibliothek/LoeschenTest.kt`, `T/backend/ZugangTest.kt`

**Interfaces:**
- Consumes: `EigeneKonten.konto`, `Konto.rechte()`, `BibliothekDb.buchLoeschen`, `CoverAblage.entfernen`.
- Produces:
  - `interface Zugang { suspend fun lesen(a: Aufrufer); suspend fun rechte(a: Aufrufer): Rechte }`: `AdminZugang(istAdmin)`: wie `nurAdmin` (E18); ein Admin hat alle Rechte, sonst gilt `KEINE`. `KontoZugang(konten: EigeneKonten)`: `lesen` = `konto(a)`, `rechte` = `konto.rechte()`.
  - `NativeBibliothek(db, wurzeln, cover, scanner, zugang: Zugang)` wird der Hauptkonstruktor. Die alte Signatur mit `istAdmin` bleibt als zweiter Konstruktor, damit bestehende Tests unverändert bauen.
  - `loeschen(a, id)`: Ohne Recht `loeschen` → false. Mit `AdminZugang` weiter 503 «Im Probebetrieb nicht verfügbar» (Hybrid). Mit `KontoZugang`: Ablauf wie unten (Papierkorb), dann true.
  - `scanAnstossen` braucht `admin`.
  - `internal fun inPapierkorb(wurzel: Path, buchPfad: Path, buchId: String): Path` (Entscheid 16): prüft real, verschiebt mit `ATOMIC_MOVE` nach `<wurzel>/.liber-papierkorb/<buchId>-<zeit>`; wirft `PfadVerboten`, `NichtGefunden` oder `NichtVerfuegbar(SCHREIBGESCHUETZT)` (dann ist nichts verändert).
  - `internal fun papierkorbLeeren(eintrag: Path)` löscht mit `SecureDirectoryStream` (sonst `walkFileTree` ohne `FOLLOW_LINKS`), Symlinks als Link; `fun papierkorbAufraeumen(wurzeln)` beim Start von `NativeDienst`.
  - Ablauf in `loeschen`: `inPapierkorb` → `buchLoeschen` + `cover.entfernen` → `papierkorbLeeren` (Fehler dort nur WARN).
  - `NativeDienst(…, zugang: Zugang? = null)`; null heisst `AdminZugang(istAdmin)`.

- [ ] **Step 1: Tests schreiben**:
  - `LoeschenTest` (Temp-Wurzel):
    - `einzeldateiUndOrdner`: Ein EPUB und ein Hörbuch-Ordner mit `CD 1` sind weg, die Wurzel steht, `.liber-papierkorb` ist leer.
    - `papierkorbWirdNichtGescannt`: ein Rest in `.liber-papierkorb/…` (Start ohne Aufräumen) erscheint nach einem Vollscan und im Watcher nicht als Buch; `papierkorbAufraeumen` leert ihn.
    - `symlinkImOrdnerFolgtNicht`: Ein Link nach `<tmp>/aussen/wichtig.txt` → die Datei existiert weiter, der Link ist weg. Rot-Nachweis mit `FOLLOW_LINKS` im Bericht. `buchpfadIstSymlinkNachAussen`, `relpfadMitPunktPunkt`, `wurzelSelbst` → je `PfadVerboten`, und das Ziel bleibt.
    - `schreibgeschuetztMeldet503UndBehaeltZeile` (Review Focus 5): Wurzel auf `chmod 555` (Verschieben scheitert); als root mit `assumeFalse` überspringen. `DELETE /api/buch/{id}` → 503. Zeile, Fortschritt, Anfrage und Dateien bleiben.
  - `ZugangTest` (Testhost, `KontoZugang`):
    - `normaleKontenLesen`: `leser1` ohne Rechte bekommt 200 (kein 403 aus E18).
    - `loeschenNurMitRecht`: Ohne Recht 403 «Keine Berechtigung zum Löschen». Mit Recht 204, die Dateien sind weg, und `GET` gibt 404.
    - `falschesBuchLoeschtDateien`: Mit einer eigenen Anfrage gibt `POST /falsch` 200, die Dateien sind weg, und das Release ist gesperrt.
    - `hybridUnveraendert` (neuer Test): Mit `AdminZugang` bleibt es beim 503.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*LoeschenTest*' --tests '*ZugangTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces; `toRealPath` beider Pfade vor dem Verschieben.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Zugang je Konto, Löschen mit Dateien (Pfadprüfung, keine Symlinks, schreibgeschützt = 503)" -- <pfade>`

### Task 14a: Anbieter – Open Library, Google Books, Audible, iTunes; Cache und Backoff

**Files:**
- Create (`S/verwaltung/anbieter/`): `Anbieter.kt`, `AnbieterCache.kt`, `AnbieterDienst.kt`, `OpenLibraryAnbieter.kt`, `GoogleBooksAnbieter.kt`, `AudibleAnbieter.kt`, `ItunesAnbieter.kt`
- Test: `T/verwaltung/anbieter/AnbieterTest.kt`, Fixtures `server/src/test/resources/anbieter/{openlibrary,google,audible,itunes}.json` (je ≤ 5 KB, erfundene Bücher)

**Interfaces:**
- Produces (`app.liber.server.verwaltung.anbieter`):
  - `@Serializable data class AnbieterTreffer(titel: String, untertitel: String? = null, autoren: List<String> = emptyList(), sprecher: List<String> = emptyList(), jahr: String? = null, beschreibung: String? = null, isbn: String? = null, asin: String? = null, reihe: String? = null, reihenNummer: String? = null, coverUrl: String? = null, coverSpeicherbar: Boolean = true)` mit `fun gekappt(): AnbieterTreffer` (Grenzen E8). `beschreibung` ist Text (`htmlZuText`).
  - `interface Anbieter { val name: String; suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer> }`; `name` ist ein Wert aus `METADATEN_ANBIETER`.
  - `class AnbieterFehler(val status: Int?) : Exception()`
  - Die vier Anbieter, je mit Konstruktor `(http, …, basis)`:

| Anbieter | Abfrage unter `basis` | Felder |
|---|---|---|
| `OpenLibraryAnbieter(http, basis = "https://openlibrary.org")` | `/search.json?title=…&author=…&limit=20&fields=key,title,subtitle,author_name,first_publish_year,isbn,cover_i` | Cover `https://covers.openlibrary.org/b/id/<cover_i>-L.jpg` |
| `GoogleBooksAnbieter(http, key: String?, basis = "https://www.googleapis.com")` | `/books/v1/volumes?q=intitle:<t>+inauthor:<a>&maxResults=20[&key=…]` | Cover `imageLinks.thumbnail` auf https; der Key erscheint nie im Log |
| `AudibleAnbieter(http, basis = "https://api.audible.de")` | `/1.0/catalog/products?num_results=10&products_sort_by=Relevance&title=…&author=…&response_groups=contributors,product_desc,product_attrs,media,series&image_sizes=500` | `authors[].name`, `narrators[].name`, `publisher_summary`, Jahr aus `release_date`, `series[0]`, Cover `product_images."500"` |
| `ItunesAnbieter(http, basis = "https://itunes.apple.com")` | `/search?term=…&entity=audiobook&media=audiobook&country=de&limit=20` | Cover `artworkUrl100`, `coverSpeicherbar = false` |

  - `class AnbieterCache(db: AnfrageDb, uhr)`: `holen(anbieter, schluessel)` (nur jünger als 30 Tage), `ablegen`, `aufraeumen`; Schlüssel `normalisiert(titel) + "\u0000" + normalisiert(autor)`.
  - `class AnbieterDienst(anbieter: List<Anbieter>, cache: AnbieterCache, uhr)`, `suspend fun suchen(name, titel, autor)`: Cache, sonst Anbieter (10 s, ≤ 2 MB); 429/403 → Backoff (Entscheid 17) + `NichtVerfuegbar(ANBIETER_BREMST)`; Netz, 5xx, kaputtes JSON → `AnbieterFehler`.
  - `fun anbieterHttp(): HttpClient` ohne Weiterleitungen, mit dem User-Agent aus Entscheid 17.

- [ ] **Step 1: Tests schreiben** (`AnbieterTest`, MockEngine, Fixtures):
  - `openLibraryFelder`.
  - `googleOhneUndMitKey` (Key im Query, in keiner Fehlermeldung und keinem Log).
  - `audibleFelder` (Sprecher, Reihe mit Nummer, HTML → Text).
  - `itunesCoverNichtSpeicherbar`.
  - `cacheDreissigTage` (zweiter Aufruf ohne HTTP, nach 31 Tagen wieder).
  - `backoffBei429` (`Retry-After: 120` → `ANBIETER_BREMST`, nach 60 s ohne HTTP, nach 121 s wieder; ohne Header 15 min, dann 30 min).
  - `kaputteAntwortWirdFehler` (HTML, 3 MB, 500 → `AnbieterFehler`; 200-KB-Beschreibung mit Steuerzeichen gekürzt und bereinigt).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AnbieterTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: eigene Metadaten-Anbieter mit Cache und Backoff" -- <pfade>`

### Task 14b: Treffer suchen und übernehmen nativ

**Files:**
- Modify (`S/verwaltung/`): `TrefferRegister.kt` (generisch), `VerwaltungRouten.kt` (Aufbau: `TrefferRegister<AbsTreffer>`), `eigen/EigeneVerwaltungRouten.kt`, `eigen/NativeVerwaltung.kt`
- Test: `T/verwaltung/eigen/AbgleichNativTest.kt`

**Interfaces:**
- Consumes: `AnbieterDienst`, `AnbieterTreffer` (Task 14a), `CoverVorschau`, `NativeVerwaltung.coverSetzen`, `metadatenPruefen`.
- Produces:
  - `TrefferRegister<T>(kappen: (T) -> T, …)`: `ablegen(benutzerId, buchId, t: T): String`, `holen(…): T?`. ABS nutzt `TrefferRegister<AbsTreffer>(kappen = <bisherige Kappung>)`.
  - `NativeVerwaltung.trefferUebernehmen(id, t, felder: Set<TrefferFeld>, stand: Long, coverBytes: ByteArray?): MetadatenStand`; bei `!t.coverSpeicherbar` wird `COVER` still übergangen.
  - Routen (alle Recht `aendern`): `GET /buch/{id}/treffer` (≤ 20; `AnbieterFehler` → 502 `ANBIETER_WEG`); `GET /treffer/{trefferId}/cover` über `CoverVorschau` (Recht `aendern` wie unter ABS, nur eigene Treffer); `POST /buch/{id}/abgleich` (Cover nur zusätzlich mit `hochladen`, geholt über `CoverVorschau` ≤ `MAX_COVER_BYTES`, misslingt es → 502 `COVER_NICHT_GELADEN` ohne Änderung; 422, wenn das Ergebnis `metadatenPruefen` nicht besteht).
  - `EigeneVerwaltung`: neu `anbieter: AnbieterDienst? = null` (null → 503 `ANBIETER_WEG`), `coverVorschau: CoverVorschau? = null`, `treffer: TrefferRegister<AnbieterTreffer> = TrefferRegister(kappen = AnbieterTreffer::gekappt)`.

- [ ] **Step 1: Tests schreiben** (`AbgleichNativTest`, Testhost):
  - `trefferUndUebernehmen` (`von_hand` hat Titel und Autoren).
  - `coverUebernehmen` (Vorschau-MockEngine `covers.openlibrary.org`, Bild gespeichert).
  - `itunesNurText` (`[TITEL, COVER]` → nur Titel, Cover-Hash gleich, kein Download).
  - `coverVorschauNurMitRecht` (`leser1` ohne `aendern` → 403).
  - `keineUrlVomClient`; `abgelaufenerTreffer404`; `anbieterWeg502`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AbgleichNativTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate E2 leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: Treffer der eigenen Anbieter suchen und übernehmen (iTunes nur Text)" -- <pfade>`

### Task 15a: `ServerTeile` – Main ohne Verhaltensänderung zerlegen

**Files:**
- Modify: `S/Main.kt`
- Test: `T/ServerTeileTest.kt`

**Interfaces:**
- Produces in `Main.kt`: `data class ServerHttp(val abs: HttpClient, val shelfmark: HttpClient, val anbieter: HttpClient, val coverVorschau: HttpClient, val openLibrary: HttpClient)` (Vorgaben = heutige Fabriken); `class ServerTeile(…)` mit allem, was `liber` braucht, plus `nativ: NativeDienst?`; `internal fun serverTeileBauen(einst: Einstellungen, http: ServerHttp): ServerTeile`; `fun Application.liber(teile: ServerTeile)`; `main()` ruft nur noch diese beiden. Nur Umbau: `abs` und `nativ`+`abs` bauen genau dasselbe wie heute.

- [ ] **Step 1: Tests schreiben** (`ServerTeileTest`):
  - `absWie090`: `LIBER_BACKEND=abs` → `backend.art == ABS`, Verwaltung vorhanden, kein `NativeDienst`; `/api/status` 200, `/api/bibliothek` geht an die ABS-MockEngine.
  - `hybridWie090`: `nativ` ohne `LIBER_KONTEN` → `konten` ist `AbsKonten`, Bibliothek ist `HybridBibliothek`, `/api/verwaltung/rechte` → 503.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ServerTeileTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: Code aus `main()` unverändert verschieben.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS, Gate E2 leer.
- [ ] **Step 5: Commit**: `git commit -m "Server: Main in ServerTeile zerlegt (ohne Verhaltensänderung)" -- <pfade>`

### Task 15b: Verdrahtung `nativ`+`eigen`, E24-Altlasten, Nachweis «kein ABS-Aufruf»

**Files:**
- Modify: `S/Main.kt`, `S/anfrage/Abgleich.kt`, `S/bibliothek/NativeDienst.kt`, dazu alle Texte, die `rg -n "Admin-Token|Admin-Schlüssel" server/src/main` findet
- Test: `T/EigenerBetriebTest.kt`

**Interfaces:**
- Consumes: alle vorigen Tasks, `serverTeileBauen` (15a).
- Unter `nativ`+`eigen` baut es:
  - `EigeneKonten`, `ersterAdminAnlegen`, `lokaleNachtragen` (INFO mit Anzahl).
  - `NativeDienst(…, absIds = null, scanGesperrt = null, zugang = KontoZugang(konten))` (setzt `eigeneRegeln` im Scanner und räumt den Papierkorb auf) und `EigeneFortschritte`.
  - `EigeneVerwaltung` mit `NativeVerwaltung`, `AnbieterDienst` (Google-Key über `geheimDateiLesen`) und `CoverVorschau`.
  - Den Abgleich mit `Aufrufer.system()` und `idTauglich = { true }`.
  - Den PubProxy-Widerruf und `ANMELDEBREMSE`.
  - `http.abs` bleibt unbenutzt.
- `abs` + `eigen` → WARN «LIBER_KONTEN=eigen wirkt nur mit LIBER_BACKEND=nativ», danach gilt `abs`.
- E24:
  - «Lese-Schlüssel» statt «Admin-Token» in Logs und Kommentaren; der Env-Name bleibt.
  - Ein 403 beim ABS-Scan im Abgleich loggt einmal INFO, danach DEBUG.

- [ ] **Step 1: Tests schreiben** (`EigenerBetriebTest`):
  - `keinAbsAufruf`:
    - Aufbau: `nativ`+`eigen`, Temp-Wurzeln (EPUB, Hörbuch), erster Admin aus einer Temp-Datei.
    - `http.abs` ist eine zählende MockEngine, die 500 antwortet. Shelfmark und die Anbieter liefern leer.
    - Ablauf im Testhost nach dem ersten Scan: App- und Web-Anmeldung. Lesen: `/bibliothek`, `/buch/{id}`, `/datei`, `/hoerbuch`, `/spur/0`, `PUT` und `GET /fortschritt`, `/weiter`, `/verlauf`, `/suche`. Verwaltung: `/verwaltung/rechte`, Konto anlegen, `PUT /metadaten`, `/treffer`, `/scan`. Danach `/konto/geraete`, `DELETE /api/buch/{id}`, `/api/abmelden`.
    - Erwartet: jede Antwort 2xx, `absAufrufe == 0`.
  - `ohneKontoStartAbbruch`: Es kommt die `IllegalStateException` aus Task 5b.
  - `absMitEigenWarnt`.
  - `fortschrittLokalBeimStart`: Ein lokaler Stand mit der ID des ersten Admins steht danach in `fortschritt`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EigenerBetriebTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces. `rg -n "Admin-Token" server/src/main` findet danach nichts mehr.
- [ ] **Step 4: Grün prüfen**: `nix shell nixpkgs#ffmpeg-headless -c env LIBER_TESTS_STRENG=1 ./gradlew :server:test` → PASS; `nix build .#server` → baut.
- [ ] **Step 5: Prüfinstanz (Controller, nur lesend):**
  - Port 8099, `STATE_DIR`/`CACHE_DIR` und Wurzeln unter `mktemp -d` (keine Kopie von `/srv/medien`), `LIBER_BACKEND=nativ LIBER_KONTEN=eigen LIBER_ERSTER_ADMIN_DATEI=<tmp>`; anmelden, lesen, Fortschritt prüfen, Temp-Ordner löschen.
- [ ] **Step 6: Commit**: `git commit -m "Server: nativ+eigen verdrahtet, kein ABS-Aufruf mehr; Lese-Schlüssel-Wording, leiserer 403" -- <pfade>`

### Task 16: Web – Konto, Benutzerverwaltung, Ignorierliste, Fähigkeiten

**Files:**
- Modify (`web/src/`): `lib/api/modelle.ts`, `lib/api/api.ts`, `lib/api/fehler.ts`, `seiten/Anmelden.svelte`, `lib/router.ts`, `App.svelte`, `lib/ui/KontoMenue.svelte`, `verwaltung/rechte.svelte.ts`, `seiten/Verwaltung.svelte`, `verwaltung/AbgleichBlatt.svelte`, `lib/sitzung.svelte.ts`
- Create: `web/src/seiten/Konto.svelte`, `web/src/verwaltung/Konten.svelte`, `web/src/verwaltung/Ignoriert.svelte`
- Test: neu je `*.test.ts` neben den drei neuen Dateien; erweitert `lib/api/vertrag.test.ts`, `verwaltung/rechte.test.ts`, `verwaltung/AbgleichBlatt.test.ts`, `lib/router.test.ts`

**Interfaces:**
- Consumes: die DTOs und Routen aus Tasks 7, 8 und 11 (Vertrag `web/test/vertrag/*.json`).
- Produces:
  - `modelle.ts`: Typen der neuen DTOs; `VerwaltungsRechte.faehigkeiten: string[]`. `FAEHIGKEIT = { KONTO: 'konto', KONTEN: 'konten', IGNORIERLISTE: 'ignorierliste', EIGENE_ANBIETER: 'eigene_anbieter' } as const`.
  - `api.ts`: `geraete`, `geraetAbmelden`, `ueberallAbmelden`, `passwortAendern`, `konten`, `kontoAnlegen`, `kontoAendern`, `kontoPasswortSetzen`, `kontoLoeschen`, `ignoriert`, `ignoriertZuruecknehmen`.
  - `rechte.svelte.ts`: `KEINE.faehigkeiten = []` und `kann(f: string): boolean`. Fehlt das Feld (alter Server), gilt `[]`.
  - Router: `/konto` → `{ seite: 'konto' }`.
  - `Konto.svelte` (bei `kann(KONTO)`, sonst «Nicht verfügbar»): Passwort ändern: alt, neu, Wiederholung; die Fehlermeldung des Servers wird angezeigt. Geräteliste mit «Abmelden» je Gerät; das eigene ist markiert. «Überall abmelden» mit Bestätigung, danach zur Anmeldung.
  - `KontoMenue`: Eintrag «Konto» bei `kann(KONTO)`. Abmelden ruft wie heute `/api/web/abmelden` (der Server widerruft).
  - `Verwaltung.svelte`: «Konten» (`Konten.svelte`) bei `admin && kann(KONTEN)`: Liste, anlegen, Rechte und aktiv umschalten, Passwort setzen, löschen mit Bestätigung. Ein 409 wird als Meldung gezeigt. «Ignoriert» (`Ignoriert.svelte`) bei `kann(IGNORIERLISTE) && (admin || loeschen)`, mit «Zurücknehmen».
  - `AbgleichBlatt.svelte`: Bei `kann(EIGENE_ANBIETER)` und iTunes fehlt das Häkchen «Cover»; dafür steht «iTunes-Cover nur als Vorschau».
  - `seiten/Anmelden.svelte`: Bei 429 zeigt die Seite «Zu viele Versuche – bitte in N min noch einmal» (N aus `Retry-After`, aufgerundet; ohne Header die Servermeldung); `ApiFehler` trägt dafür `retryAfter?: number`.

- [ ] **Step 1: Tests schreiben** (vitest und Testing Library wie die bestehenden Seiten-Tests):
  - `vertrag.test.ts`: die neuen JSON-Dateien.
  - `rechte.test.ts`: `kannOhneFaehigkeitenFalse`, `kannKonto`.
  - `Konto.test.ts`: `passwortAendernSchicktAltUndNeu`, `wiederholungMussPassen` (kein Aufruf), `geraetAbmelden`, `ueberallAbmeldenFuehrtZurAnmeldung`, `ohneFaehigkeitNichtVerfuegbar`.
  - `Konten.test.ts`: `nurFuerAdminMitFaehigkeit`, `anlegenZeigtNeuesKonto`, `letzterAdminMeldung`, `loeschenFragtNach`.
  - `Ignoriert.test.ts`: `listeUndZuruecknehmen`.
  - `AbgleichBlatt.test.ts`: `itunesOhneCoverHaekchen`, `openLibraryMitCoverHaekchen` (beide neu).
  - `router.test.ts`: `/konto`.
  - `Anmelden.test.ts`: `zuVieleVersucheZeigtWartezeit` (429 mit `Retry-After: 600` → «in 10 min»).
- [ ] **Step 2: Rot prüfen**: `cd web && npm test` → FAIL.
- [ ] **Step 3: Umsetzen** mit den Bausteinen aus `lib/ui` (Dialog, Blatt, Meldung).
- [ ] **Step 4: Grün prüfen**: `cd web && npm test && npm run check` → PASS, 0 Fehler.
- [ ] **Step 5: Commit**: `git commit -m "Web: Konto, Benutzerverwaltung, Ignorierliste, Fähigkeiten" -- web/`

### Task 17a: App – Uhrversatz im Abgleich

**Files:**
- Modify (`app/src/main/kotlin/app/liber/app/`): `daten/ServerApi.kt` (Versatz aus jeder Antwort merken), `daten/sync/SyncRegel.kt`, der Aufrufer von `syncEntscheid` (`daten/sync/SyncWorker.kt` o. ä.)
- Create: `app/src/main/kotlin/app/liber/app/daten/Uhrversatz.kt`
- Test: `app/src/test/kotlin/app/liber/app/daten/sync/UhrversatzTest.kt`

**Interfaces:**
- Produces:
  - `class Uhrversatz { fun merken(serverUrl: String, dateHeader: String?, geraetJetzt: Long); fun ms(serverUrl: String): Long }`, eine Instanz je App, je Server-URL getrennt, nur im Speicher. Gemerkt wird aus jeder erfolgreichen Antwort (RFC 1123); Werte über 24 h werden verworfen; unbekannt = 0.
  - `syncEntscheid(lokal, server, versatzMs: Long = 0)`: Die ausdrückliche Aktion gewinnt, wenn `seit + versatzMs > server.aktualisiert`. Der Aufrufer gibt `uhrversatz.ms(<serverUrl des Kontos>)` mit.

- [ ] **Step 1: Tests schreiben** (`UhrversatzTest`):
  - `handyEineStundeNach`: Die Serveruhr ist 1 h vor. «Von vorn» offline, 5 min nach dem Serverstand → gewinnt mit Versatz, verliert ohne (Rot-Nachweis).
  - `handyEineStundeVor`: Eine Aktion 5 min vor dem Serverstand verliert mit Versatz.
  - `weitererStandUhrfrei`: Gleiches Ergebnis bei −1 h, 0 und +1 h.
  - `dateHeaderMerken`: `"Tue, 29 Dec 2026 10:00:00 GMT"` bei einer Geräteuhr von 09:00 UTC → 3 600 000 ms; ein kaputter Header lässt den alten Wert stehen.
  - `jeServerGetrennt`: Versatz von Server A gilt nicht für Server B.
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "App: Uhrversatz je Server im Offline-Abgleich" -- app/`

### Task 17b: App – Konto, Benutzerverwaltung, Ignorierliste

**Files:**
- Modify (`app/src/main/kotlin/app/liber/app/`): `daten/ServerApi.kt`, `verwaltung/VerwaltungRechte.kt`, `verwaltung/RechteViewModel.kt`, `verwaltung/VerwaltungScreen.kt`, `verwaltung/AbgleichBlatt.kt`, `ui/Navigation.kt`, `anmelden/AnmeldenViewModel.kt`, das Abmelden (`daten/Sitzung.kt` bzw. sein Aufrufer)
- Create (`app/src/main/kotlin/app/liber/app/`): `konto/KontoScreen.kt`, `konto/KontoViewModel.kt`, `verwaltung/KontenViewModel.kt`, `verwaltung/IgnoriertViewModel.kt`
- Test (`app/src/test/kotlin/app/liber/app/`): je `…Test.kt` zu den drei neuen ViewModels, Erweiterung `RechteViewModelTest`, `AnmeldenViewModelTest`

**Interfaces:**
- Consumes: die shared DTOs und `Faehigkeit`.
- Produces:
  - `ServerApi`: die Aufrufe wie im Web (Task 16), dazu `abmelden()` (best effort, Fehler verschluckt); `ApiFehler.Server` trägt `retryAfterS: Long?`.
  - `VerwaltungRechte` und `RechteViewModel`: `faehigkeiten`, `kann(f)`.
  - `KontoScreen` (Passwort, Geräte, überall abmelden): erreichbar über das Kontomenü in `Navigation`, nur bei `kann(KONTO)`.
  - `VerwaltungScreen` bekommt die Abschnitte «Konten» (Admin + `KONTEN`) und «Ignoriert» (`IGNORIERLISTE`). Die Texte sind die des Webs.
  - `AbgleichBlatt`: Bei iTunes ist «Cover» nicht wählbar.
  - `AnmeldenViewModel`: 429 → «Zu viele Versuche – bitte in N min noch einmal» (wie im Web).
  - Abmelden: erst `api.abmelden()`, dann lokal wie heute. Offline-Downloads, `stand` und der Konto-Schlüssel `"<serverUrl>|<benutzer>"` bleiben.
  - Sonst ändert sich in der App nichts (E25).

- [ ] **Step 1: Tests schreiben** (JVM-Unit-Tests mit der Fake-API aus `TestHilfe.kt`):
  - `KontoViewModelTest`: `passwortAendernErfolg`, `altesPasswortFalschZeigtMeldung`, `geraetAbmeldenLaedtNeu`, `ueberallAbmeldenMeldetAb`.
  - `KontenViewModelTest`: `anlegen`, `letzterAdminMeldung`, `nurMitFaehigkeit`.
  - `IgnoriertViewModelTest`: `laedtUndNimmtZurueck`.
  - `RechteViewModelTest`: neuer Test `ohneFaehigkeitenNichts`.
  - `AnmeldenViewModelTest`: neuer Test `zuVieleVersucheZeigtWartezeit`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest :app:assembleDebug` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "App: Konto, Benutzerverwaltung, Ignorierliste" -- app/`

### Task 18: Abschluss Etappe 2 – Version 0.10.0, README

**Files:**
- Modify: `build.gradle.kts` (`version = "0.10.0"`), `app/build.gradle.kts` (`versionCode = 11`, `versionName = "0.10.0"`), `nix/server-jvm.nix`, `web/package.json` (+ Lock), `README.md`, `README.de.md`

- [ ] **Step 1: Alles grün**:
  - `nix shell nixpkgs#ffmpeg-headless -c env LIBER_TESTS_STRENG=1 ./gradlew :shared:test :server:test :app:testDebugUnitTest`
  - `cd web && npm test && npm run check`
  - `nix build .#server .#web`
  - Gate E2 leer; Ausnahmen gibt es nur aus Task 10, aufgelistet im Bericht.
- [ ] **Step 2: Versionen** auf 0.10.0: `grep -rn "0\.9\.0" --include=*.kts --include=*.nix --include=package.json .` findet nichts mehr.
- [ ] **Step 3: README und README.de** inhaltsgleich:
  - Stand-Zeile: «Etappe 2 der Ablösung von Audiobookshelf: eigene Konten, Fortschritt, Verwaltung und Anbieter (gebaut; Version 0.10.0)» mit Link auf Spec und Plan.
  - Neuer Teil «Eigene Konten (Vorschau)»: `LIBER_KONTEN=eigen` (nur mit `nativ`), `LIBER_ERSTER_ADMIN_DATEI`, `GOOGLE_BOOKS_KEY_FILE`; nur Hashes in `liber.db`, bcrypt wird beim Anmelden Argon2id; Geräte, Benutzerverwaltung, Ignorierliste, Anbieter; Löschen braucht Schreibrecht (`ReadWritePaths`) und nutzt `.liber-papierkorb` je Wurzel; die Namenssperre kann eine Admin-Anmeldung 15 min aufhalten (Tokens laufen weiter); live bis Etappe 3 `nativ`+`abs`; nach dem Umschalten einmal neu anmelden, Downloads bleiben.
- [ ] **Step 4: Commit**: `git commit -m "Etappe 2 fertig: eigene Konten, Fortschritt, Verwaltung und Anbieter, Version 0.10.0" -- <pfade>`
- [ ] **Step 5 (Controller):**
  - Nicht pushen ohne Entscheid des Betreibers; `~/nixos-config` bleibt unberührt.
  - Notiz für Etappe 3: `liber.nix` braucht `ReadWritePaths` auf beide Medienordner und `GOOGLE_BOOKS_KEY_FILE` über `LoadCredential`, aber keinen ersten Admin. Die Übernahme füllt nach dem Umschreiben der IDs `buch_fts`/`buch_tri` neu (E6). `fortschritt_lokal` bleibt bis zum ersten Start unter `eigen` stehen (Entscheid 10).
