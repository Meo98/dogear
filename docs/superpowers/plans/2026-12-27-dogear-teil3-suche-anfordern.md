# Dogear Teil 3 – Suchen und Anfordern – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Schritt 4 der Spec-Reihenfolge: In Dogear nach Büchern und Hörbüchern suchen – zuerst Treffer aus der eigenen Bibliothek, darunter Treffer aus den Quellen (Shelfmark) mit «Anfordern» – und den Stand jeder Anfrage verfolgen (wartet → lädt → fertig → in der Bibliothek), ohne Shelfmark zu öffnen.

**Architecture:** Der Dogear-Server spricht mit Shelfmark (127.0.0.1:8084, auf meo ohne Shelfmark-Anmeldung) über dessen HTTP-API: Metadaten-Suche, Angebote je Buch, Download auslösen, Aktivität abfragen. Anfragen liegen in einer kleinen SQLite-DB im StateDirectory (Spec-Entscheid «eigener Speicher»), je ABS-Benutzer getrennt. Ein Hintergrund-Abgleich alle 15 s aktualisiert den Stand und ordnet fertige Downloads einem ABS-Eintrag zu. Die App bekommt eine echte Such-Seite und eine Liste «Meine Anfragen».

**Tech Stack:** wie bisher, dazu `org.xerial:sqlite-jdbc` (Apache-2.0) im Server.

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md` (Ziele «Suche», Aufbau «Suche/Anfordern/Stand», Entscheide «Eigener Speicher», «Mehrere Konten»).

## Global Constraints

- Alles aus Teil 1/2 gilt weiter (Ports, ABS Quelle der Wahrheit, öffentliches Repo ohne persönliche Daten, deutsche Oberfläche, Marke Dogear, Handy-Regeln, Release-App nie anfassen, Debug-Build `.debug`).
- Shelfmark-Adresse aus `SHELFMARK_URL` (Vorgabe `http://127.0.0.1:8084`); Datenbank unter `STATE_DIR` (Vorgabe `/var/lib/dogear`), Datei `dogear.db`.
- Indexer/Quellen wählt nur der Betreiber in Shelfmark; Dogear wählt keine Quellen aus und ändert keine Shelfmark-Einstellungen.
- Jedes ABS-Konto sieht nur seine eigenen Anfragen (Schlüssel: ABS-Benutzer-ID aus `GET /api/me`, pro Token kurz gecacht).
- Formatwahl beim Anfordern: Buch → EPUB bevorzugt, sonst PDF, sonst CBZ/CBR, sonst erstes Angebot; Hörbuch → das von Shelfmark als Hörbuch markierte Angebot. Die App kann alternativ ein konkretes Angebot wählen.
- Bibliotheks-Scan nach fertigem Download nur, wenn `ABS_ADMIN_TOKEN_FILE` gesetzt ist; sonst verlässt sich Dogear auf den ABS-Ordner-Watcher.
- Shelfmark-Cover über Dogear nur für Pfade mit Präfix `/api/covers/` (kein offener Proxy).
- Während der Entwicklung nie einen echten Download in Shelfmark auslösen (legt Dateien in die Bibliothek des Betreibers); Tests nur mit MockEngine.

## Review Focus

1. Shelfmark nicht erreichbar → Suche liefert trotzdem Bibliothekstreffer plus «Quellen gerade nicht erreichbar». Test: Task 1 `sucheOhneShelfmarkLiefertBibliothek`.
2. Zwei Konten fordern dasselbe Buch an → je eigene Anfrage, keiner sieht die andere. Test: Task 1 `anfragenProBenutzerGetrennt`.
3. Download scheitert in Shelfmark → Stand «fehlgeschlagen» mit Meldung, «Nochmals» löst Retry aus. Test: Task 1 `fehlschlagWirdUebernommen`.
4. Cover-Durchreichung nicht als offener Proxy missbrauchbar (fremde URL → 400). Test: Task 1 `coverNurShelfmarkPfade`.
5. Server-Neustart während laufender Downloads → Abgleich nimmt offene Anfragen aus der DB wieder auf. Test: Task 1 `abgleichNachNeustart`.

---

### Task 1: Server – Shelfmark-Client, Anfragen-DB, Routen, Abgleich

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/quelle/ShelfmarkClient.kt`, `…/quelle/ShelfmarkDto.kt`, `…/anfrage/AnfrageDb.kt`, `…/anfrage/Abgleich.kt`
- Modify: `…/server/Einstellungen.kt` (`SHELFMARK_URL`, `STATE_DIR`, `ABS_ADMIN_TOKEN_FILE`), `…/server/Routen.kt`, `…/server/Main.kt` (Abgleich starten), `…/abs/AbsClient.kt` (`ich(token)` aus `/api/me`; optional `scan(adminToken, libraryId)`), `gradle/libs.versions.toml`, `server/build.gradle.kts`, `shared/…/Modelle.kt`
- Test: `server/src/test/kotlin/app/dogear/server/quelle/ShelfmarkClientTest.kt`, `…/anfrage/AnfrageDbTest.kt`, `…/anfrage/AbgleichTest.kt`, `…/RoutenTest.kt`; Fixtures `server/src/test/resources/shelfmark/*.json` aus dem Shelfmark-1.7.2-Quellcode (`/nix/store/vxvm2rmxr1gpc0av9258q667jxv19vsq-shelfmark-1.7.2/libexec/shelfmark/`) bzw. aus Antworten der laufenden Instanz (nur Lese-Endpunkte, keine persönlichen Daten).

**Interfaces:**
- Produces (shared, `@Serializable`):
  - `enum class Art { BUCH, HOERBUCH }`
  - `data class Fund(val quelleId: String, val titel: String, val autoren: List<String>, val coverUrl: String?, val jahr: Int?, val beschreibung: String?)` (`quelleId` = `<provider>:<book_id>`)
  - `data class Angebot(val angebotId: String, val format: String?, val groesse: Long?, val quelle: String, val art: Art, val titel: String)`
  - `enum class AnfrageStand { WARTET, LAEDT, FERTIG, IN_BIBLIOTHEK, FEHLGESCHLAGEN }`
  - `data class Anfrage(val id: Long, val quelleId: String, val titel: String, val autoren: List<String>, val art: Art, val stand: AnfrageStand, val fortschritt: Double?, val meldung: String?, val buchId: String?, val erstellt: Long)`
  - `data class Suchergebnis(val bibliothek: List<BuchKurz>, val quellen: List<Fund>, val quellenHinweis: String?)`
  - `data class AnfordernAnfrage(val quelleId: String, val art: Art, val angebotId: String? = null)`
- Produces (server):
  - `ShelfmarkClient(basis, http)`: `suche(text): List<Fund>` (`GET /api/metadata/search`), `angebote(quelleId, art): List<Angebot>` (`GET /api/releases`), `herunterladen(angebot)` (`POST /api/releases/download`), `aktivitaet(): List<ShelfmarkAufgabe>` (`GET /api/activity/snapshot` bzw. `/api/status`), `nochmals(aufgabeId)` (`POST /api/download/<id>/retry`), `cover(pfad, block)`; genaue Parameter/Felder aus dem Shelfmark-Quellcode.
  - `fun bestesAngebot(angebote: List<Angebot>, art: Art): Angebot?` nach der Formatregel.
  - `AnfrageDb(pfad)`: Tabelle `anfrage(id, benutzer, quelle_id, titel, autoren_json, art, stand, fortschritt, meldung, shelfmark_id, buch_id, erstellt, aktualisiert)`; `anlegen`, `fuerBenutzer(benutzer)`, `offene()`, `aktualisieren(...)`; `CREATE TABLE IF NOT EXISTS`, `PRAGMA user_version = 1`.
  - `Abgleich(db, shelfmark, abs, adminToken?)`: alle 15 s offene Anfragen mit der Shelfmark-Aktivität abgleichen; bei «fertig» in der ABS-Bibliothek nach Titel (normalisiert: klein, ohne Satzzeichen/Unterstriche) + Autor suchen → `IN_BIBLIOTHEK` mit `buchId`; ohne Treffer `FERTIG` lassen und weiter suchen bis 24 h. Eigener Coroutine-Scope; Fehler werden geloggt, nie geworfen.
  - Routen (alle mit Token): `GET /api/suche?q=` → `Suchergebnis`; `GET /api/quelle/angebote?quelleId=&art=` → `List<Angebot>`; `POST /api/anfragen` (`AnfordernAnfrage`) → `Anfrage`; `GET /api/anfragen` → nur eigene; `POST /api/anfragen/{id}/nochmals` → `Anfrage` (nur eigene, sonst 404); `GET /api/quelle/cover?pfad=/api/covers/…` → Bild.

- [ ] **Step 1: Tests schreiben** – `ShelfmarkClientTest.sucheAusFixture`, `angeboteAusFixture`; `bestesAngebotBevorzugtEpub`, `hoerbuchAngebotGewaehlt`; `AnfrageDbTest.anlegenUndLesen`, `anfragenProBenutzerGetrennt`, `schemaVersionGesetzt`; `AbgleichTest.ladenWirdLaedt`, `fertigWirdInBibliothekMitBuchId`, `fehlschlagWirdUebernommen`, `abgleichNachNeustart`; `RoutenTest.sucheOhneShelfmarkLiefertBibliothek`, `sucheOhneToken401`, `coverNurShelfmarkPfade`, `nochmalsFremdeAnfrage404`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :shared:test :server:test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `nix build .#server` grün (deps.json erneuern wegen neuer Abhängigkeit). Live-Probe nur lesend: Shelfmark-Client gegen 127.0.0.1:8084, `suche("Kafka")` liefert Treffer.
- [ ] **Step 5: Commit** – `git commit -m "Server: Suchen und Anfordern über Shelfmark"`

### Task 2: NixOS-Modul nachziehen

**Files:**
- Modify (nixos-config, nicht committen): `modules/meo/dogear.nix` (`SHELFMARK_URL=http://127.0.0.1:8084`, `STATE_DIR=/var/lib/dogear`, `after`/`wants` `shelfmark.service`)

- [ ] **Step 1:** Änderung schreiben; `nh os build --hostname meo` und `--hostname meo-work` grün.
- [ ] **Step 2:** Ledger: wirkt erst nach `nix flake update dogear` + `fr` durch den Betreiber.

### Task 3: App – Suche, Angebote, Meine Anfragen

**Files:**
- Create: `…/app/suche/SucheScreen.kt`, `…/app/suche/SucheViewModel.kt`, `…/app/suche/AngeboteBlatt.kt`, `…/app/anfragen/AnfragenScreen.kt`, `…/app/anfragen/AnfragenViewModel.kt`
- Modify: `…/app/daten/ServerApi.kt` (`suche`, `angebote`, `anfordern`, `anfragen`, `nochmals`, `quelleCoverUrl`), `…/app/ui/Navigation.kt` (Ziel «Suchen» echt; «Meine Anfragen» als Abschnitt oben in «Verlauf»), `…/app/start/StartScreen.kt` (Suchfeld führt zur Suche)
- Test: `app/src/test/kotlin/app/dogear/app/suche/SucheViewModelTest.kt`, `…/anfragen/AnfragenViewModelTest.kt`

**Interfaces:**
- Consumes: Routen und Modelle aus Task 1.
- Produces:
  - Suche: Eingabe mit 400 ms Entprellung; Abschnitt «In deiner Bibliothek» (Kacheln, Tipp → Detail); Abschnitt «Aus deinen Quellen» (Cover, Titel, Autor, Jahr; Knöpfe «Buch anfordern» / «Hörbuch anfordern»; «Andere Version» → Angebote-Blatt); Hinweistext bei `quellenHinweis`.
  - Nach dem Anfordern: Snackbar «Angefordert – du findest es unter Meine Anfragen».
  - Meine Anfragen: Liste mit Stand-Chip (Wartet / Lädt 42 % / Fertig / In der Bibliothek / Fehlgeschlagen), «Nochmals» bei Fehlschlag, Tipp auf «In der Bibliothek» → Detail; Aktualisierung alle 10 s, solange sichtbar.

- [ ] **Step 1: Tests schreiben** – `SucheViewModelTest.entprellt400ms`, `quellenHinweisWirdAngezeigt`, `anfordernZeigtBestaetigung`; `AnfragenViewModelTest.aktualisiertAlle10s`, `nochmalsRuftServer`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `installDebug` (nur Debug-App). Gerätetest mit Anmeldung macht der Controller mit dem Betreiber.
- [ ] **Step 5: Commit** – `git commit -m "App: Suchen und Anfordern"`

### Task 4: Abschluss Teil 3

- [ ] **Step 1:** Alle Tests grün; `nix build .#server` grün.
- [ ] **Step 2:** `versionCode 4`, `versionName "0.3.0"`; README/README.de Status «Teil 3: Suchen und Anfordern»; THIRD_PARTY_NOTICES um sqlite-jdbc ergänzen.
- [ ] **Step 3:** `git commit -m "Teil 3 fertig: Suchen und Anfordern"`. Release-APK erst nach dem gemeinsamen Gerätetest.
