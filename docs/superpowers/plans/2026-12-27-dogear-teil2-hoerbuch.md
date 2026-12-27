# Dogear Teil 2 – Hörbuch-Player – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Schritt 3 der Spec-Reihenfolge: Hörbücher in der Dogear-App abspielen – im Hintergrund, mit Sperrbildschirm- und Kopfhörersteuerung, Kapiteln, ±30 s, Geschwindigkeit, Schlaftimer und Fortschritt, der mit Audiobookshelf synchron bleibt.

**Architecture:** Der Dogear-Server liefert pro Hörbuch eine Spur- und Kapitelliste (aus ABS) und streamt die einzelnen Audiodateien mit Range-Unterstützung durch. Die App spielt sie mit Media3/ExoPlayer in einem `MediaSessionService` als Playlist ab; die Oberfläche spricht über einen `MediaController` mit dem Dienst. Fortschritt in Sekunden geht über die bestehende Fortschritts-Route nach ABS (`currentTime`, `duration`, `progress`).

**Tech Stack:** wie Teil 1, dazu AndroidX Media3 (`media3-exoplayer`, `media3-session`, `media3-datasource-okhttp`).

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md` (Ziele «Hörbuch-Player», Reihenfolge Schritt 3).

## Global Constraints

- Alles aus Teil 1 gilt weiter (Server 127.0.0.1:8095 / Tailnet :8924, ABS Quelle der Wahrheit, keine persönlichen Daten im öffentlichen Repo, deutsche Oberfläche, eigene Marke Dogear).
- Debug-Build hat `applicationIdSuffix = ".debug"` und den Namen «Dogear Debug», damit er neben der installierten Release-App läuft. Geräteprüfungen immer mit dem Debug-Build; die Release-App des Betreibers nie deinstallieren.
- Handy: immer `adb -s <handy-seriennummer>` bzw. `ANDROID_SERIAL`; ein Chromecast hängt ebenfalls an adb.
- Audio-Fortschritt: ABS-Felder `currentTime` (s), `duration` (s), `progress` = currentTime/duration, `isFinished` ab ≥ 0.98 oder Ende der letzten Spur. E-Book-Felder (`ebookLocation`, `ebookProgress`) bleiben bei Hörbüchern unberührt.
- Speichern: alle 15 s während der Wiedergabe, sofort bei Pause, Stopp, Kapitelsprung und beim Beenden des Dienstes; in den ersten 5 s nach dem Start eines Hörbuchs nie speichern (Schutz wie beim PDF-Fehler aus Teil 1).
- Kein Herunterladen ganzer Hörbücher in Teil 2 (Offline ist Teil 5); Streaming mit ExoPlayer-Puffer.
- Testmaterial: die zwei vorhandenen Hörbücher in `/srv/medien/hoerbuecher` (MP3).

## Review Focus

1. Dienst wird von Android beendet oder App weggewischt → Fortschritt der letzten Sekunden ist gespeichert (Speichern in `onTaskRemoved`/`onDestroy` mit nicht abgebrochenem Scope). Test: Task 2 `beendenSpeichertSofort`.
2. Abgelaufene Anmeldung während der Wiedergabe → Meldung «Anmeldung abgelaufen», Stopp, keine Endlosschleife. Test: Task 2 `spur401StopptMitMeldung`.
3. Hörbuch aus mehreren Dateien: globale Zeit ↔ (Spur, Position) exakt an Spurgrenzen, auch am letzten Rand. Test: Task 2 `zeitUmrechnungAnSpurgrenzen`.
4. Schlaftimer «Kapitelende» bei Kapitelwechsel durch Springen → Timer folgt dem neuen Kapitel. Test: Task 3 `schlaftimerKapitelendeFolgtSprung`.
5. Netzwerk weg mitten im Hören → «Server nicht erreichbar» mit «Nochmals», Position bleibt. Test: Task 2 `netzfehlerWirdMeldung`.

---

### Task 1: Server – Hörbuch-Inhalt und Spur-Streaming

**Files:**
- Modify: `shared/src/main/kotlin/app/dogear/shared/Modelle.kt`
- Modify: `server/src/main/kotlin/app/dogear/server/abs/AbsClient.kt`, `…/abs/AbsDto.kt`, `…/server/Routen.kt`
- Test: `shared/…/ModelleTest.kt`, `server/…/abs/AbsClientTest.kt`, `server/…/RoutenTest.kt`, Fixture `server/src/test/resources/abs/item-hoerbuch-expanded.json` (aus dem ABS-2.38.0-Quellcode abgeleitet, wie in Teil 1)

**Interfaces:**
- Produces (shared, `@Serializable`):
  - `data class Kapitel(val index: Int, val titel: String, val start: Double, val ende: Double)`
  - `data class Spur(val index: Int, val start: Double, val dauer: Double, val mime: String)`
  - `data class HoerbuchInhalt(val buchId: String, val dauer: Double, val kapitel: List<Kapitel>, val spuren: List<Spur>)`
  - `Fortschritt` bekommt `val sekunden: Double? = null`; `FortschrittSetzen` bekommt `val sekunden: Double? = null, val dauer: Double? = null` (Standardwerte → Teil-1-Clients bleiben kompatibel).
- Produces (server):
  - `AbsClient.hoerbuch(token, id): HoerbuchInhalt` aus `GET /api/items/{id}?expanded=1` (Spuren mit `startOffset`/`duration`/`mimeType`, `media.chapters`; ohne Kapitel → je Spur ein Kapitel mit Dateiname ohne Endung).
  - `AbsClient.spur(token, id, index, range, block)` streamt die Audiodatei der Spur (`GET /api/items/{id}/file/{ino}`), gleiche Streaming-Form wie `ebook`.
  - `fortschritt()` liest zusätzlich `currentTime` → `sekunden`; `fortschrittSetzen()` sendet bei `sekunden != null` `currentTime`, `duration`, `progress = sekunden/dauer`, `isFinished` und lässt die E-Book-Felder weg.
  - Routen: `GET /api/buch/{id}/hoerbuch` → `HoerbuchInhalt`; `GET /api/buch/{id}/spur/{index}` → Audio-Stream (200/206, Content-Type/-Length/-Range/Accept-Ranges durchreichen); Index ausserhalb → 404; Auth wie alle Routen.

- [ ] **Step 1: Tests schreiben** – `ModelleTest.fortschrittSetzenAltKompatibel` (JSON ohne `sekunden` → `null`); `AbsClientTest.hoerbuchAusFixture`, `hoerbuchOhneKapitelErzeugtSpurKapitel`, `audioFortschrittSchicktCurrentTime` (PATCH hat `currentTime`, `duration`, `progress`, kein `ebookLocation`), `fortschrittLiestSekunden`; `RoutenTest.spurRangeWirdDurchgereicht` (206), `spurIndexAusserhalb404`, `hoerbuchOhneToken401`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :shared:test :server:test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces (Form aus ABS `server/models/Book.js` ableiten).
- [ ] **Step 4: Grün prüfen** – PASS; `nix build .#server` grün.
- [ ] **Step 5: Commit** – `git commit -m "Server: Hörbuch-Inhalt und Spur-Streaming"`

### Task 2: App – Wiedergabe-Dienst, Zeitachse, Fortschritt

**Files:**
- Modify: `app/build.gradle.kts` (Media3; Debug: `applicationIdSuffix = ".debug"`, App-Name «Dogear Debug»), `app/src/main/AndroidManifest.xml` (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS`; Dienst mit `foregroundServiceType="mediaPlayback"` und MediaSessionService-Intent-Filter)
- Modify: `…/app/daten/ServerApi.kt` (`hoerbuch(id)`, `spurUrl(id, index)`)
- Create: `…/app/hoeren/WiedergabeDienst.kt`, `…/app/hoeren/Zeitachse.kt`, `…/app/hoeren/HoerFortschritt.kt`, `…/app/hoeren/WiedergabeVerbindung.kt`, `…/app/hoeren/WiedergabeFehler.kt`
- Test: `app/src/test/kotlin/app/dogear/app/hoeren/{ZeitachseTest,HoerFortschrittTest,WiedergabeFehlerTest}.kt`

**Interfaces:**
- Consumes: `HoerbuchInhalt`, `Spur`, `Kapitel`, `FortschrittSetzen(sekunden, dauer)` (Task 1); `ServerApi.authHeader()`.
- Produces:
  - `class Zeitachse(spuren: List<Spur>, kapitel: List<Kapitel>)`: `fun zuSpur(sekunden: Double): Pair<Int, Long>` (Spurindex, Position ms), `fun zuGesamt(spur: Int, positionMs: Long): Double`, `fun kapitelBei(sekunden: Double): Kapitel`.
  - `class HoerFortschritt(speichern: suspend (FortschrittSetzen) -> Unit, uhr: () -> Long, scope: CoroutineScope)`: `fun position(sekunden: Double, dauer: Double, laeuft: Boolean)`, `fun pause()`, `fun sprung()`, `fun beenden()`; Regeln aus Global Constraints.
  - `WiedergabeDienst`: ExoPlayer mit `OkHttpDataSource.Factory`, Bearer-Header **nur** für URLs des eigenen Servers; Playlist aus `spurUrl(id, i)`; Start an Server-`sekunden`; `MediaMetadata` (Titel, Autor, Cover-URL); ±30 s über `setSeekBack/ForwardIncrementMs`; `onTaskRemoved`/`onDestroy` → `HoerFortschritt.beenden()` in nicht abgebrochenem Scope.
  - `WiedergabeVerbindung`: `val zustand: StateFlow<WiedergabeZustand>` (`buchId`, `titel`, `autor`, `laeuft`, `sekunden`, `dauer`, `kapitel`, `tempo`, `fehler: String?`); Befehle `starten(buchId)`, `abspielenPause()`, `springen(sekunden)`, `vor30()`, `zurueck30()`, `tempo(f)`, `kapitel(index)`, `lautstaerke(f)`, `stoppen()`.
  - `fun fehlerText(e: PlaybackException): String`: HTTP 401 → «Anmeldung abgelaufen» (Wiedergabe stoppt), IO/Netz → «Server nicht erreichbar».

- [ ] **Step 1: Tests schreiben** – `ZeitachseTest.zeitUmrechnungAnSpurgrenzen` (3 Spuren à 100 s: 99.9 → (0, 99900), 100.0 → (1, 0), 300.0 → (2, 100000); Rundreise `zuGesamt(zuSpur(x)) == x`), `kapitelBeiRand`; `HoerFortschrittTest.speichertAlle15Sekunden`, `pauseSpeichertSofort`, `beendenSpeichertSofort`, `ersteFuenfSekundenSpeichernNicht`, `fertigAb98Prozent`; `WiedergabeFehlerTest.spur401StopptMitMeldung`, `netzfehlerWirdMeldung`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS. Gerät: `ANDROID_SERIAL=<handy-seriennummer> ./gradlew :app:installDebug` installiert «Dogear Debug» neben der Release-App (`pm list packages app.dogear` zeigt beide).
- [ ] **Step 5: Commit** – `git commit -m "App: Wiedergabe-Dienst für Hörbücher"`

### Task 3: App – Player-Oberfläche, Mini-Player, Schlaftimer

**Files:**
- Create: `…/app/hoeren/PlayerScreen.kt`, `…/app/hoeren/PlayerViewModel.kt`, `…/app/hoeren/MiniPlayer.kt`, `…/app/hoeren/Schlaftimer.kt`
- Modify: `…/app/ui/Navigation.kt` (Route Player, Mini-Player über der unteren Leiste), `…/app/detail/DetailScreen.kt` («Anhören»/«Weiterhören» aktiv, Restzeit), `…/app/start/StartScreen.kt` (Reihe «Weiterlesen & Weiterhören», Hörbuch-Kachel mit Restzeit), `MainActivity` (Abfrage `POST_NOTIFICATIONS` beim ersten Abspielen ab Android 13)
- Test: `app/src/test/kotlin/app/dogear/app/hoeren/{SchlaftimerTest,PlayerViewModelTest}.kt`

**Interfaces:**
- Consumes: `WiedergabeVerbindung`, `Zeitachse` (Task 2).
- Produces:
  - Player: grosses Cover, Titel, Autor, aktuelles Kapitel, Regler über das Kapitel (darunter Gesamt-Restzeit), Knöpfe ⏮ Kapitel, −30 s, ▶/⏸, +30 s, ⏭ Kapitel; Tempo 0.75 / 1.0 / 1.25 / 1.5 / 1.75 / 2.0; Schlaftimer 15 / 30 / 45 / 60 min / «Kapitelende» / aus; Kapitelliste als Blatt.
  - `class Schlaftimer(uhr: () -> Long, scope: CoroutineScope, aufStopp: () -> Unit, lautstaerke: (Float) -> Unit)`: `fun minuten(n: Int)`, `fun kapitelende(ende: Double)`, `fun aus()`, `fun positionGeaendert(sekunden: Double, kapitelEnde: Double)`, `val restMs: StateFlow<Long?>`; letzte 10 s Lautstärke-Rampe 1 → 0, dann Pause und Lautstärke zurück auf 1.
  - Mini-Player: Cover, Titel, ▶/⏸; Tipp öffnet den Player; sichtbar, solange eine Wiedergabe geladen ist.
  - `fun restzeitText(sekunden: Double): String` → «2:14 h übrig» / «14 min übrig».

- [ ] **Step 1: Tests schreiben** – `SchlaftimerTest.minutenStopptNachAblauf` (virtuelle Zeit), `schlaftimerKapitelendeFolgtSprung`, `ausBrichtAb`, `rampeEndetBeiNull`; `PlayerViewModelTest.kapitelReglerIstKapitelrelativ`, `restzeitText` (8040 s → «2:14 h übrig», 840 s → «14 min übrig»).
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**, dann am Handy mit «Dogear Debug» (Anmeldung im Debug-Build macht der Betreiber; Controller fragt): «Qwert» starten → Ton; Hintergrund + Sperre → läuft, Sperrbildschirm-Steuerung da; ±30 s, Tempo 1.5, Kapitelsprung; App wegwischen, neu öffnen → Position (±15 s) da; Schlaftimer 15 min sichtbar. Bildschirmfotos nach `docs/bilder/` (ignoriert).
- [ ] **Step 5: Commit** – `git commit -m "App: Player, Mini-Player, Schlaftimer"`

### Task 4: Abschluss Teil 2

- [ ] **Step 1:** `./gradlew :shared:test :server:test :app:testDebugUnitTest` grün; `nix build .#server` grün.
- [ ] **Step 2:** `versionCode 2`, `versionName "0.2.0"`; `:app:assembleRelease` mit dem vorhandenen Schlüssel; APK nach `apk/dogear-0.2.0.apk`; `adb -s <handy-seriennummer> install -r` (Release über Release, Anmeldung bleibt).
- [ ] **Step 3:** README/README.de: Status «Teil 2: Hörbücher»; THIRD_PARTY_NOTICES um Media3 (Apache-2.0) ergänzen.
- [ ] **Step 4:** `git commit -m "Teil 2 fertig: Hörbücher"`.
