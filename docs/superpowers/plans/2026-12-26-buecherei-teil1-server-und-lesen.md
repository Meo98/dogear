# Bücherei Teil 1 – Server und Lesen auf dem Handy – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Schritte 1 und 2 der Spec-Reihenfolge: Bücherei-Server auf meo (Anmeldung, Bibliothek, Fortschritt, Comics) und Android-App mit Start, Bibliothek, Detailseite, Comic-Reader und Readium-Reader für EPUB/PDF.

**Architecture:** Gradle-Multimodul-Repo `~/Dokumente/Private/buecherei` mit `shared` (Kotlin/JVM, Datenmodelle), `server` (Ktor 3, spricht mit ABS, liest Comic-Archive von Platte) und `app` (Android, Compose). Die App spricht nur mit dem Server; der Server reicht das ABS-Token des Benutzers durch. Das NixOS-Modul in `~/nixos-config` baut den Server per Nix und hängt ihn ins Tailnet.

**Tech Stack:** Kotlin 2.1, JDK 17, Ktor 3 (Server + Client), kotlinx.serialization, Android AGP 8.7 / compileSdk 35 / minSdk 26, Jetpack Compose + Material 3, Coil 3, telephoto (Zoom), Readium Kotlin Toolkit 3.x (+ `readium-adapter-pdfium`), DataStore, `unrar`-CLI, nixpkgs `gradle.fetchDeps`.

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md` (freigegeben 2026-12-26). Hörbuch, Suche/Anfordern, Offline, Web und Calibre-Umwandlung folgen in eigenen Plänen (Teil 2–5).

## Global Constraints

- Server intern `127.0.0.1:8095`, Tailnet `https://meo.tailec8a46.ts.net:8924`. Nie derselbe Port für `tailscale serve` und Dienst.
- ABS: `http://127.0.0.1:13378`, Version 2.38.0. ABS bleibt Quelle der Wahrheit für Bibliothek und Fortschritt.
- Medien: `/srv/medien/buecher`, `/srv/medien/hoerbuecher`, Gruppe `medien` (gid 976). Server liest nur.
- Geheimnisse nur zur Laufzeit aus `/var/lib/medien-geheimnisse`, nie im Repo (nixos-config ist öffentlich).
- Handy: immer `adb -s <handy-seriennummer>` (ohne `-s` trifft adb den Chromecast <chromecast-ip>).
- Leseposition: EPUB/PDF als Readium-Locator-JSON in ABS `ebookLocation`, Prozent in `ebookProgress` (0..1). Comics: `{"typ":"comic","seite":n}`.
- Oberfläche und Code-Kommentare auf Deutsch. Eigene Marke «Bücherei»; kein Google-Name, -Logo, keine Google-Farben.
- der Betreiber bekommt keine Übungsaufgaben in diesem Projekt; er wird nur für `fr`, sudo-Befehle und Anmeldungen gebraucht.
- Dauerhafte Änderungen an meo nur deklarativ in `~/nixos-config`; vor Push beide Hosts bauen (`nh os build --hostname meo` und `--hostname meo-work`); aktivieren macht der Betreiber mit `fr`.

## Review Focus

1. ABS-Token abgelaufen/falsch → Server 401, App zurück zur Anmeldung (nicht leerer Bildschirm). Tests: Task 3 `abs401WirdZu401`, Task 6 `401MeldetAb`.
2. Umlaute und Leerzeichen in Archiv- und Seitennamen (`Die_Stadt_der_Träumenden_Bücher_01…cbr`) → `unrar` ohne Shell mit Argumentliste. Test: Task 4 `umlautPfadFunktioniert`.
3. Archiv ohne Bilder oder kaputt → Server 422 mit deutscher Meldung, App zeigt Text statt Absturz. Test: Task 4 `archivOhneBilderGibt422`.
4. Server nicht erreichbar (Tailnet aus) → App zeigt «Server nicht erreichbar» mit «Nochmals». Test: Task 7 `netzfehlerWirdZuMeldung`.
5. Zwei gleichzeitige Anfragen für dieselbe ungecachte Seite → genau eine fertige Cache-Datei, nie eine halb geschriebene ausliefern (Temp-Datei + atomares Umbenennen). Test: Task 4 `parallelerAbrufLiefertGanzesBild`.

---

### Task 1: Gradle-Gerüst und gemeinsame Datenmodelle

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, `gradle.properties`, Gradle-Wrapper (`gradle wrapper --gradle-version 8.11`), `.gitignore`
- Create: `shared/build.gradle.kts`, `shared/src/main/kotlin/ch/buecherei/shared/Modelle.kt`
- Test: `shared/src/test/kotlin/ch/buecherei/shared/ModelleTest.kt`

**Interfaces:**
- Produces (Paket `ch.buecherei.shared`, alle `@Serializable`):
  - `enum class BuchFormat { EPUB, PDF, CBR, CBZ, HOERBUCH, ANDERES; companion object { fun ausEndung(endung: String?): BuchFormat } }`
  - `data class BuchKurz(val id: String, val titel: String, val autor: String?, val reihe: String?, val format: BuchFormat, val hinzugefuegt: Long, val fortschritt: Double?)`
  - `data class BuchDetail(val kurz: BuchKurz, val beschreibung: String?, val seiten: Int?, val dauerSekunden: Double?, val dateiGroesse: Long?)`
  - `data class Fortschritt(val buchId: String, val anteil: Double, val locator: String?, val fertig: Boolean, val aktualisiert: Long)`
  - `data class FortschrittSetzen(val anteil: Double, val locator: String?, val fertig: Boolean = false)`
  - `data class AnmeldeAnfrage(val benutzer: String, val passwort: String)`, `data class AnmeldeAntwort(val token: String, val benutzer: String)`
  - `data class ComicSeite(val index: Int, val name: String)`, `data class ComicInhalt(val buchId: String, val seiten: List<ComicSeite>)`
  - `data class Fehler(val meldung: String)`
  - `val BuecherJson: Json` (`ignoreUnknownKeys = true`, `encodeDefaults = true`)

- [ ] **Step 1: Tests schreiben** – `ausEndungErkenntFormate`: `"epub"→EPUB`, `"CBR"→CBR`, `"cbz"→CBZ`, `"pdf"→PDF`, `null→ANDERES`, `"mobi"→ANDERES`. `buchKurzRundreise`: encode/decode mit `BuecherJson` ergibt dasselbe Objekt; `fortschritt = null` bleibt `null`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :shared:test` → FAIL (Klassen fehlen).
- [ ] **Step 3: `Modelle.kt` umsetzen** – Versionen zentral in `libs.versions.toml`; `shared` ist reines `kotlin("jvm")` mit `jvmToolchain(17)`, damit die App es einbinden kann.
- [ ] **Step 4: Grün prüfen** – `./gradlew :shared:test` → PASS.
- [ ] **Step 5: Commit** – `git commit -m "Gerüst und gemeinsame Datenmodelle"`

### Task 2: ABS-Client

**Files:**
- Create: `server/build.gradle.kts`, `server/src/main/kotlin/ch/buecherei/server/abs/AbsClient.kt`, `server/src/main/kotlin/ch/buecherei/server/abs/AbsDto.kt`
- Test: `server/src/test/kotlin/ch/buecherei/server/abs/AbsClientTest.kt`, Fixtures `server/src/test/resources/abs/*.json`

**Interfaces:**
- Consumes: Modelle aus Task 1.
- Produces:
  - `class AbsFehler(val status: Int, meldung: String) : Exception(meldung)`
  - `class AbsClient(basisUrl: String, http: HttpClient)` mit
    - `suspend fun anmelden(benutzer: String, passwort: String): AnmeldeAntwort` – `POST /login`, Token aus `user.token`
    - `suspend fun buecher(token: String): List<BuchKurz>` – alle Bibliotheken (`GET /api/libraries`) mit `mediaType == "book"`, je `GET /api/libraries/{id}/items?sort=addedAt&desc=1&limit=0`
    - `suspend fun inArbeit(token: String): List<BuchKurz>` – `GET /api/me/items-in-progress`
    - `suspend fun buch(token: String, id: String): BuchDetail` – `GET /api/items/{id}?expanded=1`
    - `suspend fun dateipfad(token: String, id: String): String` – absoluter Pfad aus `media.ebookFile.metadata.path`
    - `suspend fun fortschritt(token: String, id: String): Fortschritt?` – `GET /api/me/progress/{id}`, 404 → `null`
    - `suspend fun fortschrittSetzen(token: String, id: String, f: FortschrittSetzen)` – `PATCH /api/me/progress/{id}` mit `ebookProgress`, `ebookLocation`, `isFinished`
    - `suspend fun cover(token: String, id: String): HttpResponse` und `suspend fun ebook(token: String, id: String, range: String?): HttpResponse` (`GET /api/items/{id}/ebook`, Header `Range` durchreichen)
- Format-Regel: `media.ebookFormat` → `BuchFormat.ausEndung`; kein `ebookFormat`, aber `numAudioFiles > 0` (bzw. `numTracks`) → `HOERBUCH`.

- [ ] **Step 1: Fixtures aufnehmen** – Token beschaffen, ohne dass es in Dateien oder Logs landet: der Betreiber führt dafür **einen** von Claude vorbereiteten Befehl aus (`! …`, Passwort per `read -s`, Token in eine Datei mit Rechten 600 im Scratchpad). Dann `curl`-Antworten von `/api/libraries`, `/api/libraries/{id}/items`, `/api/items/{id}?expanded=1` (ein CBR, ein Hörbuch), `/api/me/items-in-progress`, `/api/me/progress/{id}` in die Fixture-Dateien. Danach Token, `userId`, E-Mail und Serverpfade ausser `/srv/medien/...` aus den Dateien entfernen; `rg -i "token|@"` darüber muss leer sein.
- [ ] **Step 2: Tests mit Ktor `MockEngine` schreiben** – `anmeldenLiefertToken` (Body hat Benutzer + Passwort; Antwort-Token = Platzhalter der Fixture), `buecherErkenntCbrUndHoerbuch` (Formate `CBR` und `HOERBUCH`, Titel mit Umlaut korrekt), `fortschritt404IstNull`, `fortschrittSetzenSchicktPatch` (Methode PATCH, `ebookProgress=0.37`, `ebookLocation` unverändert durchgereicht), `abs401WirftAbsFehler` (`status == 401`).
- [ ] **Step 3: Rot prüfen** – `./gradlew :server:test --tests '*AbsClientTest*'` → FAIL.
- [ ] **Step 4: `AbsClient` und DTOs umsetzen** – Ktor-Client mit `ContentNegotiation(BuecherJson)`; `Authorization: Bearer <token>` auf jeder `/api`-Anfrage; Nicht-2xx → `AbsFehler(status)`.
- [ ] **Step 5: Grün prüfen** – gleicher Befehl → PASS.
- [ ] **Step 6: Commit** – `git commit -m "ABS-Client"`

### Task 3: Server-Routen und Anmeldung

**Files:**
- Create: `server/src/main/kotlin/ch/buecherei/server/Main.kt`, `…/server/Einstellungen.kt`, `…/server/Routen.kt`
- Test: `server/src/test/kotlin/ch/buecherei/server/RoutenTest.kt`

**Interfaces:**
- Consumes: `AbsClient` (Task 2). `ComicDienst` (Task 4) wird dort angehängt.
- Produces:
  - `data class Einstellungen(val port: Int, val absUrl: String, val medienDir: Path, val cacheDir: Path)` mit `fun ausUmgebung(env: Map<String,String>): Einstellungen`. Variablen/Vorgaben: `BUECHEREI_PORT=8095`, `ABS_URL=http://127.0.0.1:13378`, `MEDIEN_DIR=/srv/medien`, `CACHE_DIR=/var/cache/buecherei`.
  - `fun Application.buecherei(abs: AbsClient, einst: Einstellungen)` mit Routen (alle ausser `status` und `anmelden` verlangen `Authorization: Bearer`):
    - `GET /api/status` → `{"app":"buecherei","version":"<gradle-version>"}`
    - `POST /api/anmelden` (`AnmeldeAnfrage` → `AnmeldeAntwort`)
    - `GET /api/bibliothek?typ=alle|buecher|hoerbuecher` → `List<BuchKurz>`
    - `GET /api/weiter` → `List<BuchKurz>`
    - `GET /api/buch/{id}` → `BuchDetail`
    - `GET /api/buch/{id}/cover` (Bytes + Content-Type von ABS, `Cache-Control: max-age=86400`)
    - `GET /api/buch/{id}/datei` (Stream; `Range` → 206 durchreichen)
    - `GET /api/buch/{id}/fortschritt` → `Fortschritt` oder 204; `PUT /api/buch/{id}/fortschritt` (`FortschrittSetzen`) → 204
  - Fehlerabbildung: `AbsFehler(401)` → 401 `Fehler("Anmeldung abgelaufen")`; `AbsFehler(404)` → 404; sonst 502 `Fehler("Audiobookshelf antwortet nicht")`. Fehlendes Token → 401.

- [ ] **Step 1: Tests mit `testApplication` und `AbsClient` auf `MockEngine`** – `statusOhneToken200`, `bibliothekOhneToken401`, `filterBuecherOhneHoerbuecher` (`typ=buecher` liefert kein `HOERBUCH`), `abs401WirdZu401`, `rangeWirdDurchgereicht` (`Range: bytes=0-99` → 206), `fortschrittPutLeitetWeiter`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :server:test --tests '*RoutenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** – Ktor/Netty, bindet an `127.0.0.1`; `main()` liest `Einstellungen.ausUmgebung(System.getenv())`; Gradle-Plugin `application`, `mainClass = "ch.buecherei.server.MainKt"`.
- [ ] **Step 4: Grün prüfen** – gleicher Befehl → PASS. Zusätzlich `./gradlew :server:run` und `curl -s 127.0.0.1:8095/api/status` → enthält `"app":"buecherei"`.
- [ ] **Step 5: Commit** – `git commit -m "Server-Routen und Anmeldung"`

### Task 4: Comics vom Server (CBR/CBZ)

**Files:**
- Create: `server/src/main/kotlin/ch/buecherei/server/comic/ComicArchiv.kt` (Interface, `RarArchiv`, `ZipArchiv`), `…/comic/ComicDienst.kt`, `…/comic/Seitenreihenfolge.kt`
- Modify: `server/src/main/kotlin/ch/buecherei/server/Routen.kt` (zwei Routen)
- Test: `server/src/test/kotlin/ch/buecherei/server/comic/ComicTest.kt`

**Interfaces:**
- Consumes: `AbsClient.dateipfad`, `Einstellungen.cacheDir`, `Einstellungen.medienDir`.
- Produces:
  - `interface ComicArchiv { fun eintraege(): List<String>; fun lesen(eintrag: String): ByteArray }`; `fun oeffneArchiv(pfad: Path): ComicArchiv` wählt nach Magic Bytes, nicht nach Endung: `Rar!` → `RarArchiv`, `PK` → `ZipArchiv`, sonst `UngueltigesArchiv`.
  - `RarArchiv`: `ProcessBuilder(unrar, "lb", pfad)` und `ProcessBuilder(unrar, "p", "-inul", pfad, eintrag)`; `unrar`-Pfad aus Umgebungsvariable `UNRAR`, Vorgabe `unrar`. Keine Shell.
  - `fun seitenSortieren(namen: List<String>): List<String>`: nur `.jpg/.jpeg/.png/.webp/.gif`, ohne `__MACOSX/` und Dateien mit führendem `.`; natürliche Sortierung (`_2` vor `_10`), Gross/Klein egal.
  - `class ComicDienst(cacheDir: Path)` mit `fun inhalt(buchId: String, pfad: Path): ComicInhalt` (Seitenliste im Speicher je Buch gecacht) und `fun seite(buchId: String, pfad: Path, index: Int, groesse: Groesse): Path`.
  - `enum class Groesse(val langeSeite: Int) { GROSS(2000), KLEIN(400) }`
  - Seitenbild: längste Seite ≤ `langeSeite` px, JPEG Qualität 0.85 per `ImageIO`; Vorverkleinern beim Lesen mit `ImageReadParam.setSourceSubsampling`, damit grosse Seiten den Heap nicht sprengen. Cache `cacheDir/comics/<buchId>/<index>-<groesse>.jpg`; erst in Temp-Datei im selben Ordner, dann `Files.move(ATOMIC_MOVE)`; Sperre je Cache-Schlüssel (`ConcurrentHashMap<String, Mutex>`).
  - Routen: `GET /api/buch/{id}/comic` → `ComicInhalt`; `GET /api/buch/{id}/comic/seite/{n}?groesse=gross|klein` → `image/jpeg`, `Cache-Control: max-age=31536000, immutable`. Index ausserhalb → 404; keine Bilder oder `UngueltigesArchiv` → 422 `Fehler("Comic lässt sich nicht öffnen")`; Pfad nicht unter `medienDir` → 403.

- [ ] **Step 1: Tests schreiben** – `natuerlicheReihenfolge` (`["s_10.jpg","s_2.jpg","s_1.jpg"]` → `[s_1, s_2, s_10]`), `macosxUndXmlFallenWeg`, `cbzSeitenGeneriert` (Test baut per `ZipOutputStream` eine CBZ mit 3 PNG à 3000×4000 px; Inhalt hat 3 Seiten; Seite 0 GROSS ist 1500×2000), `umlautPfadFunktioniert` (dieselbe CBZ als `Die Träumenden Bücher 01.cbz`), `archivOhneBilderGibt422` (ZIP mit nur `info.txt`, über die Route), `parallelerAbrufLiefertGanzesBild` (20 Coroutines holen dieselbe Seite; alle Bytes gleich und als JPEG lesbar; im Ordner genau 1 Datei), `pfadAusserhalbMedienGibt403`, `echteCbrOeffnen` (nur wenn `/srv/medien/buecher` lesbar, per `assumeTrue`: erster Band 109 Seiten, erste `Mythenmetz_001.jpg`).
- [ ] **Step 2: Rot prüfen** – `./gradlew :server:test --tests '*ComicTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – gleicher Befehl → PASS, inkl. `echteCbrOeffnen` auf meo. Dann Server lokal starten, Seite 0 GROSS des ersten Bands per `curl` in den Scratchpad holen: < 1 MB, Hochformat.
- [ ] **Step 5: Commit** – `git commit -m "Comics: CBR/CBZ-Seiten vom Server"`

### Task 5: Nix-Paket, NixOS-Modul, Tailnet

**Files:**
- Create (buecherei): `flake.nix`, `nix/server.nix` (`stdenv.mkDerivation` mit `gradle`, `mitmCache = gradle.fetchDeps { pkg = …; data = ./deps.json; }`, Installation aus `:server:installDist`, Wrapper setzt `UNRAR=${unrar}/bin/unrar` und `JAVA_HOME=${jdk17_headless}`), `nix/deps.json` (erzeugt)
- Create (nixos-config): `modules/meo/buecherei.nix`
- Modify (nixos-config): `flake.nix` (Input `buecherei`), `hosts/meo/default.nix` (Import), Port-Kommentar `modules/meo/medien-anfragen.nix:16`

**Interfaces:**
- Consumes: Startbefehl `buecherei-server` (aus `installDist`), Umgebungsvariablen aus Task 3.
- Produces: `systemd.services.buecherei` (User `buecherei`, `SupplementaryGroups = medien`, `CacheDirectory = buecherei`, `StateDirectory = buecherei`, `ProtectSystem = strict`, `ReadOnlyPaths = /srv/medien`, `After = audiobookshelf.service`) und `systemd.services.buecherei-tailnet` (`tailscale serve --bg --https=8924 http://127.0.0.1:8095`).
- Entscheid: Flake-Input zuerst `git+file:///home/meo/Dokumente/Private/buecherei` (Probelauf, nur meo). Bricht das den CI-Build `meo-ci`: **anhalten** und der Betreiber fragen, ob ein privates GitHub-Repo `Meo98/buecherei` angelegt werden soll (Push nach aussen braucht sein Ja).

- [ ] **Step 1: `deps.json` erzeugen und Paket bauen** – `nix build .#server.mitmCache.updateScript && ./result`, dann `nix build .#server`. Erwartet: `result/bin/buecherei-server` existiert, startet, `/api/status` antwortet.
- [ ] **Step 2: `buecherei.nix` ohne Tailnet-Unit schreiben** – Dienst wie unter Interfaces. `unrar` ist unfree: mit `nix eval` prüfen, dass `allowUnfree` auf meo gilt.
- [ ] **Step 3: Tailnet-Unit schreiben** – `systemd.services.buecherei-tailnet` nach dem Muster der ABS-Unit in `medien-anfragen.nix` (Port 8924 → `http://127.0.0.1:8095`).
- [ ] **Step 4: Beide Hosts bauen** – `nh os build --hostname meo` und `nh os build --hostname meo-work` → beide grün; meo-work enthält den Dienst nicht. CI siehe Entscheid.
- [ ] **Step 5: der Betreiber aktiviert mit `fr`** – danach `systemctl status buecherei` → active; `curl -s https://meo.tailec8a46.ts.net:8924/api/status` → `"app":"buecherei"`; eine Comic-Seite über die Tailnet-URL holen.
- [ ] **Step 6: Commit** (buecherei: `flake.nix`, `nix/`) – `git commit -m "Nix-Paket für den Server"`. nixos-config committet `fr`.

### Task 6: Android-App – Gerüst, Design, Anmeldung

**Files:**
- Create: `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml` (Internet, `usesCleartextTraffic=false`), `app/src/main/kotlin/ch/buecherei/app/MainActivity.kt`, `…/app/App.kt`, `…/app/ui/Thema.kt`, `…/app/ui/Navigation.kt`, `…/app/daten/ServerApi.kt`, `…/app/daten/Sitzung.kt`, `…/app/anmelden/AnmeldenScreen.kt`, `…/app/anmelden/AnmeldenViewModel.kt`, Launcher-Icon
- Test: `app/src/test/kotlin/ch/buecherei/app/anmelden/AnmeldenViewModelTest.kt`, `…/daten/ServerApiTest.kt`

**Interfaces:**
- Consumes: `shared`-Modelle; Routen aus Task 3 und 4.
- Produces:
  - `class Sitzung(context)` (DataStore): `val zustand: Flow<SitzungZustand?>`, `suspend fun speichern(serverUrl: String, token: String, benutzer: String)`, `suspend fun abmelden()`; `data class SitzungZustand(val serverUrl: String, val token: String, val benutzer: String)`
  - `class ServerApi(http: HttpClient, sitzung: Sitzung)`: `anmelden`, `bibliothek(typ)`, `weiter()`, `buch(id)`, `fortschritt(id)`, `fortschrittSetzen(id, f)`, `comicInhalt(id)`, `seitenUrl(id, index, groesse): String`, `dateiUrl(id): String`, `coverUrl(id): String`, `authHeader(): Pair<String,String>`. Fehler als `sealed class ApiFehler : Exception { object AnmeldungAbgelaufen; object NichtErreichbar; data class Server(val meldung: String) }`; bei 401 ruft `ServerApi` zusätzlich `sitzung.abmelden()`.
  - Vorgabe-Server in der Anmeldemaske: `https://meo.tailec8a46.ts.net:8924`
  - `Thema.kt`: Material 3, eigene Akzentfarbe (Vorschlag Tannengrün `#2E6B4F`), helles + dunkles Schema, dynamische Farben **aus**.
  - Navigation: untere Leiste «Start», «Bibliothek», «Suchen» (Platzhalter «kommt in Teil 3»), «Verlauf» (Platzhalter). Ohne Sitzung → Anmeldung.
  - `App` (Application) hält die Instanzen von Hand; kein Hilt.

- [ ] **Step 1: Tests schreiben** – `ServerApiTest` (MockEngine): `401MeldetAb` (401 → `ApiFehler.AnmeldungAbgelaufen` und `abmelden()` aufgerufen), `bearerWirdGesetzt`. `AnmeldenViewModelTest`: `erfolgSpeichertSitzung`, `falschesPasswortZeigtMeldung` (401 → Text «Benutzername oder Passwort falsch», Sitzung leer).
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** – Ktor-Client mit OkHttp-Engine.
- [ ] **Step 4: Grün prüfen** – PASS. Dann `ANDROID_SERIAL=<handy-seriennummer> ./gradlew :app:installDebug`; der Betreiber meldet sich am Handy an → untere Leiste erscheint. Beleg: `adb -s <handy-seriennummer> exec-out screencap -p > docs/bilder/anmelden.png`.
- [ ] **Step 5: Commit** – `git commit -m "App: Gerüst, Design, Anmeldung"`

### Task 7: Start, Bibliothek, Detailseite

**Files:**
- Create: `…/app/start/StartScreen.kt`, `…/app/start/StartViewModel.kt`, `…/app/bibliothek/BibliothekScreen.kt`, `…/app/bibliothek/BibliothekViewModel.kt`, `…/app/detail/DetailScreen.kt`, `…/app/detail/DetailViewModel.kt`, `…/app/ui/Cover.kt`, `…/app/ui/FehlerAnzeige.kt`, `…/app/ui/Laden.kt`
- Test: `app/src/test/kotlin/ch/buecherei/app/start/StartViewModelTest.kt`, `…/bibliothek/BibliothekViewModelTest.kt`

**Interfaces:**
- Consumes: `ServerApi`, `ApiFehler` (Task 6).
- Produces:
  - `sealed interface Laden<out T> { object Laeuft; data class Fertig<T>(val wert: T); data class Fehler(val text: String) }`; `ApiFehler.NichtErreichbar` → «Server nicht erreichbar», `Server(m)` → `m`.
  - Start: Suchfeld oben (führt vorerst zum Platzhalter «Suchen»), Reihe «Weiterlesen» (`weiter()`, Cover mit Fortschrittsbalken), Reihe «Neu hinzugefügt» (10 neueste aus `bibliothek("alle")`), darunter «Meine Bücher» als Raster.
  - Bibliothek: Filter-Chips «Alle | Bücher | Hörbücher», `GridCells.Adaptive(110.dp)`, Cover 2:3.
  - `Cover.kt`: Coil 3 `AsyncImage` mit `authHeader()`; ohne Bild Fläche mit Titelinitialen.
  - Detail: grosses Cover, Titel, Autor, Reihe, Beschreibung (aufklappbar), Seiten bzw. Dauer, Fortschritt. Hauptknopf: «Lesen» (EPUB/PDF/CBR/CBZ; «Weiterlesen» wenn Fortschritt > 0), «Anhören» bei Hörbüchern deaktiviert mit Hinweis «kommt in Teil 2».
  - `FehlerAnzeige`: Meldung + Knopf «Nochmals».

- [ ] **Step 1: Tests schreiben** – `StartViewModelTest`: `neuHinzugefuegtMaximalZehn`, `netzfehlerWirdZuMeldung` (`NichtErreichbar` → `Laden.Fehler("Server nicht erreichbar")`), `nochmalsLaedtNeu`. `BibliothekViewModelTest`: `filterWechselLaedtTyp` (Chip «Hörbücher» → `bibliothek("hoerbuecher")`).
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**, dann `installDebug`. Screenshots Start, Bibliothek, Detail eines CBR nach `docs/bilder/` (der Betreiber sieht Read-Bilder nicht). Prüfen: Umlaute korrekt, Cover geladen; im Flugmodus «Server nicht erreichbar» mit «Nochmals».
- [ ] **Step 5: Commit** – `git commit -m "App: Start, Bibliothek, Detail"`

### Task 8: Comic-Reader

**Files:**
- Create: `…/app/lesen/comic/ComicReaderScreen.kt`, `…/app/lesen/comic/ComicReaderViewModel.kt`, `…/app/lesen/comic/Doppelseiten.kt`
- Test: `app/src/test/kotlin/ch/buecherei/app/lesen/comic/ComicReaderViewModelTest.kt`, `…/DoppelseitenTest.kt`

**Interfaces:**
- Consumes: `ServerApi.comicInhalt`, `seitenUrl`, `fortschritt`, `fortschrittSetzen`.
- Produces:
  - `fun doppelseiten(anzahl: Int): List<List<Int>>`: Seite 0 allein (Titel), dann Paare `[1,2],[3,4],…`, übrige letzte Seite allein.
  - `fun comicLocator(seite: Int): String` = `{"typ":"comic","seite":<n>}`; `fun comicAnteil(seite: Int, anzahl: Int): Double = (seite + 1).toDouble() / anzahl`; letzte Seite → `fertig = true`.
  - Speichern: 2 s nach dem letzten Blättern (Debounce) und beim Verlassen. Start auf Seite aus `fortschritt.locator`, ungültig → Seite 0.
- Ansicht: `HorizontalPager` mit `beyondViewportPageCount = 2`, Zoom per telephoto `ZoomableAsyncImage` (Doppeltipp, Pinch), Querformat → Doppelseiten, Tipp in die Mitte blendet Leiste + Seitenregler ein/aus. Rechts-nach-links nicht in Teil 1.

- [ ] **Step 1: Tests schreiben** – `DoppelseitenTest`: `doppelseiten(5) == [[0],[1,2],[3,4]]`, `doppelseiten(6) == [[0],[1,2],[3,4],[5]]`, `doppelseiten(1) == [[0]]`. `ComicReaderViewModelTest`: `startetAufGespeicherterSeite` (Locator Seite 41 → Start 41), `kaputterLocatorStartetBeiNull`, `speichertNachZweiSekunden` (virtuelle Zeit: drei Wechsel in 1 s → genau ein `fortschrittSetzen` mit letzter Seite), `letzteSeiteSetztFertig`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**, dann am Handy beide CBR-Bände: erste Seite < 3 s; auf Seite 20 blättern, App schliessen, neu öffnen → Seite 20; Querformat Doppelseiten; Doppeltipp zoomt. Screenshot nach `docs/bilder/`.
- [ ] **Step 5: Commit** – `git commit -m "App: Comic-Reader"`

### Task 9: Readium-Reader für EPUB und PDF

**Files:**
- Create: `…/app/lesen/readium/ReadiumReaderScreen.kt`, `…/app/lesen/readium/ReadiumReaderViewModel.kt`, `…/app/lesen/readium/Publikationen.kt`, `…/app/lesen/readium/LeseEinstellungen.kt`, `…/app/lesen/readium/LocatorUmwandlung.kt`
- Test: `app/src/test/kotlin/ch/buecherei/app/lesen/readium/LocatorTest.kt`

**Interfaces:**
- Consumes: `ServerApi.dateiUrl`, `authHeader`, `fortschritt`, `fortschrittSetzen`; Readium `readium-shared`, `readium-streamer`, `readium-navigator`, `readium-adapter-pdfium`.
- Produces:
  - `class Publikationen(context, api)` mit `suspend fun oeffnen(buchId: String, endung: String): Publication`: lädt mit Auth-Header nach `cacheDir/buecher/<id>.<endung>` (vorhanden → nicht neu laden), Temp-Datei + Umbenennen, dann `AssetRetriever` + `PublicationOpener`.
  - `fun locatorSpeichern(locator: Locator): FortschrittSetzen` = `FortschrittSetzen(anteil = locator.locations.totalProgression ?: 0.0, locator = locator.toJSON().toString())`
  - `fun locatorLaden(json: String?): Locator?` (`Locator.fromJSON`; Comic-Locator oder kaputtes JSON → `null`)
  - EPUB: `EpubNavigatorFragment` in `AndroidFragment`; Einstellungen Schriftgrösse, Thema Hell/Sepia/Dunkel; Inhaltsverzeichnis aus `publication.tableOfContents`; unten Fortschritt in %.
  - PDF: `PdfNavigatorFragment` mit Pdfium-Adapter.
  - Speichern: `currentLocator`-Flow, 2 s Debounce und beim Verlassen.
- Testmaterial: Es liegt kein EPUB/PDF in der Bibliothek. Claude lädt ein gemeinfreies EPUB und PDF (Projekt Gutenberg, z. B. Kafka «Die Verwandlung») in den Scratchpad. der Betreiber kopiert sie mit **einem** vorbereiteten sudo-Befehl nach `/srv/medien/buecher/Testbücher/` (Gruppe `medien`; meo ist nicht in der Gruppe). Danach ABS-Scan. Nach dem Abschluss von Teil 1 der Betreiber fragen, ob die Testbücher bleiben.

- [ ] **Step 1: Tests schreiben** – `LocatorTest`: `rundreise` (Locator mit `href="kap3.xhtml"`, `progression=0.4`, `totalProgression=0.27`, Textausschnitt → speichern → laden: gleiche `href`, `progression`, `text.highlight`; `anteil == 0.27`), `comicLocatorIstNull`, `kaputtesJsonIstNull`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest --tests '*LocatorTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**, dann am Handy mit des Betreibers Testdateien: EPUB mitten im Absatz stoppen, App neu starten → derselbe Absatz oben; `curl …/api/buch/<id>/fortschritt` zeigt Locator mit `href` und `text`. PDF → gleiche Seite. Dunkles Thema und Schriftgrösse wirken.
- [ ] **Step 5: Commit** – `git commit -m "App: Readium-Reader für EPUB und PDF"`

### Task 10: Abschluss Teil 1

- [ ] **Step 1: Ganze Testsuite** – `./gradlew :shared:test :server:test :app:testDebugUnitTest` → alles grün.
- [ ] **Step 2: Signierte APK** – Schlüssel unter `~/Dokumente/Private/buecherei/.keystore/` (in `.gitignore`); APK nach `~/Dokumente/Private/buecherei/apk/buecherei-0.1.0.apk`; `adb -s <handy-seriennummer> install -r …`.
- [ ] **Step 3: Doku** – `README.md` (Aufbau, Ports, Bauen, Installieren, Link auf Spec und Plan); Projektnotiz per Skill `notiz`.
- [ ] **Step 4: Commit** – `git commit -m "Teil 1 fertig: Lesen auf dem Handy"`
