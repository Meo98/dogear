# Dogear Teil 6 – Web-Oberfläche – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Eine Web-Oberfläche, die der Dogear-Server selbst ausliefert und die alles kann, was die App kann, nur ohne Offline-Downloads. Dazu gehören Anmelden, Start, Bibliothek, Detail (mit Löschen und «Falsches Buch»), Suche mit Anfordern und Angebote-Blatt, Meine Anfragen, Verlauf, Comic-, EPUB- und PDF-Leser sowie der Hörbuch-Player. Die Leseposition wird in denselben Formaten wie in der App gespeichert, sodass ein EPUB-Absatz zwischen App und Web genau mitwandert.

**Architecture:** Das Web ist eine statische Svelte-5-SPA (Vite) in `web/`. Der Ktor-Server liefert sie auf demselben Origin aus (`DOGEAR_WEB_DIR`). Darum braucht es kein CORS, und Bilder, Audio und EPUB-Ressourcen laden mit einem HttpOnly-Sitzungscookie statt mit einem Token im Browser. EPUBs öffnet das Readium-TS-Toolkit (`@readium/navigator`). Die Readium Web Publication (Manifest, Ressourcen, Positionsliste) erzeugt das offizielle Readium-CLI aus nixpkgs (`readium serve`, go-toolkit). Der Dogear-Server startet es als Kindprozess nur auf 127.0.0.1 und reicht es unter `/api/buch/{id}/pub/…` durch, mit Anmeldung, Pfadprüfung und Skriptsperre. PDF zeigt PDF.js, Comics zeigen die vorhandenen Server-Seitenbilder, Hörbücher spielt HTML5-Audio mit der Media-Session-API. In der App kommt ein kleiner Zusatz dazu: Sie speichert im Locator zusätzlich die Textstelle (`text`), damit beide Seiten denselben Absatz treffen.

**Tech Stack:** Server wie bisher (Ktor 3.0.3, ohne neue Gradle-Abhängigkeit), dazu das Laufzeitprogramm `readium` 0.11.0 (nixpkgs, BSD-3-Clause). Web: Svelte 5, Vite 8, TypeScript, Vitest + @testing-library/svelte + jsdom, `@readium/navigator ~2.19.1` und `@readium/shared ~2.11.0` (BSD-3-Clause), `pdfjs-dist ~6.5.438` (Apache-2.0). Nix: `buildNpmPackage` mit `importNpmLock`.

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md`. Massgeblich sind die Abschnitte «Web-Oberfläche (SvelteKit, statischer Build)», «Aussehen», «Leseposition genau zwischen Geräten» und «Entscheide nach Builder-Prüfung». Als Vorbild für Verhalten und Texte dient die App in `app/src/main/kotlin/app/dogear/app/`. Teil 7 (Verwaltung) und Teil 8 (KI-Vorlesen) gehören nicht in diesen Teil. Die Web-Struktur (eigene Seiten, Router, API-Client) soll sie aber ohne Umbau aufnehmen können.

## Rulings (Claudes Entscheide nach Recherche vom 2026-12-28, vom Betreiber prüfbar)

1. **Svelte 5 + Vite statt SvelteKit.** Das weicht von der Spec ab (dort stand «SvelteKit, statisch», ebenfalls Claudes Entscheid).
   - Grund 1: Die SPA-Fallback-Seite von SvelteKit hat ein Inline-Bootstrap-Skript. Das verlangt CSP-Hashes oder Nonces, während Vites `index.html` mit `script-src 'self'` auskommt.
   - Grund 2: Ohne Node-Backend bringen `+page.ts`, `load` und Adapter nichts.
   - Routing übernimmt ein eigener kleiner History-Router (`web/src/lib/router.ts`). Den Fallback auf `index.html` macht der Server.
   - Versionen am 2026-12-28: svelte 5.63.0, vite 8.4.6, vitest 5.1.2.
2. **RWPM kommt vom offiziellen Readium-CLI, nicht aus eigenem Kotlin-Code.**
   - Das TS-Toolkit liest kein rohes EPUB. Es braucht Manifest, Ressourcen und eine Positionsliste über HTTP (`@readium/shared` hat keinen Parser).
   - `readium` 0.11.0 (go-toolkit v0.16.2, 2026-11-16) liegt fertig in nixpkgs. Das geprüfte Flake-nixpkgs ist `a349d4b`.
   - Gemessen an `Die_Verwandlung.epub`:
     - Die Hrefs sind relativ zur ZIP-Wurzel, ohne führenden Schrägstrich (`OEBPS/380337140494991823_22367-h-0.htm.xhtml`). Das ist dasselbe Schema wie im Kotlin-Toolkit 3.x.
     - Die Positionen sind `ceil(komprimierte Eintragslänge / 1024)`. Das ist dieselbe Regel wie im Kotlin-`EpubPositionsService`.
   - Ein eigener Generator müsste OPF, NAV/NCX, Font-Obfuskation und FXL selbst nachbauen und würde mit jedem Sonderfall abweichen.
   - Der Server startet `readium serve` selbst als Kindprozess. Dafür braucht es kein neues NixOS-Modul und keinen festen Port, denn der Port wird zur Laufzeit frei gewählt.
   - Rückfallweg, falls der Spike (Task 1) scheitert: ein Kotlin-Generator. Der Controller ergänzt dann den Plan, die Tasks ab 4 bleiben gleich, nur die Quelle wechselt.
3. **Web-Anmeldung über eine Server-Sitzung im HttpOnly-Cookie, nie das ABS-Token im Browser.**
   - Das ABS-Token aus `/login` ist das langlebige Legacy-Token des Kontos (`AbsClient.anmelden`, läuft nicht ab). In `localStorage` könnte ein einziges XSS es dauerhaft stehlen.
   - `<img>`, `<audio>` und die Readium-iframes können ohnehin keinen `Authorization`-Header setzen.
   - Der Server legt darum eine eigene Sitzung an:
     - Zufalls-ID mit 32 Byte, base64url.
     - In `dogear.db` steht nur `sha256(id)` mit dem ABS-Token.
     - Cookie `__Host-dogear_sitzung`, `HttpOnly; Secure; SameSite=Strict; Path=/`.
     - Gültig 30 Tage, gleitend.
     - Abmelden löscht die Zeile.
   - CSRF-Schutz: Cookie-Anfragen mit `POST/PUT/DELETE` brauchen den Header `X-Dogear-Web: 1`, und ein vorhandener `Origin` muss zum eigenen Host passen. Sonst kommt 403.
   - Bearer-Anfragen der App bleiben unverändert.
4. **XSS-Härtung.**
   - Strenge CSP auf **allen** Antworten:
     ```
     default-src 'self'; script-src 'self' blob: 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline' blob:; img-src 'self' blob: data:; font-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self' blob:; worker-src 'self' blob:; frame-src 'self' blob:; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'self'
     ```
     Readium baut EPUB-Dokumente als blob:-iframes, die die CSP erben. PDF.js braucht `wasm-unsafe-eval` für seine Decoder.
   - Dazu `X-Content-Type-Options: nosniff` und `Referrer-Policy: same-origin`.
   - Im Svelte-Code gibt es kein `{@html}`. Buchbeschreibungen werden als Text gezeigt (Tags entfernt).
   - Der Pub-Proxy liefert keine Skripte aus EPUBs. JavaScript-Medientypen und die Endungen `.js`/`.mjs` ergeben 403. Inline-Skripte und `on…`-Attribute im EPUB blockiert die CSP, weil sie kein `'unsafe-inline'` für Skripte erlaubt.
5. **Positionsformate wie in der App** (Quelle: `LocatorUmwandlung.kt`, `Doppelseiten.kt`, `HoerFortschritt.kt`):
   - **EPUB:** Readium-Locator-JSON in `locator`, `anteil = totalProgression`, `fertig = true` ab `0.99`, sonst `null`.
   - **Comic:** `{"typ":"comic","seite":n}` (0-basiert), `anteil = (n+1)/anzahl`, `fertig = true` nur auf der letzten Seite.
   - **Hörbuch:** `sekunden` und `dauer`, `locator = null`, `fertig = true` nur, wenn die letzte Spur zu Ende gespielt hat.
   - **Allgemein:** Nie `fertig = false`. «Von vorn» geht nur als `vonVorn = true`. Online-Schreibvorgänge gehen direkt durch (Spec: Sync-Regel nur für Offline-Nachreichungen).
   - **PDF:** Das Format des Kotlin-PDF-Navigators (Readium 3.1.2) ermittelt der Spike. Das Web schreibt es identisch und legt den Scrollanteil innerhalb der Seite zusätzlich unter `locations.dogearSeitenAnteil` ab. Kotlin bewahrt unbekannte `locations`-Schlüssel in `otherLocations` und ignoriert diesen.
6. **«Genau derselbe Absatz»: der Locator trägt die Textstelle.**
   - Heute speichert die App `currentLocator`. Der enthält nur `progression`, und das trifft je nach Fenstergrösse und Schrift nur ungefähr dieselbe Seite.
   - Beide Seiten ergänzen darum `text` (`before`/`highlight`/`after`) der ersten sichtbaren Stelle:
     - Die App nimmt sie aus `firstVisibleElementLocator()`.
     - Das Web nimmt sie aus `caretPositionFromPoint`/`caretRangeFromPoint` im sichtbaren iframe.
   - Readium sucht beim Öffnen zuerst nach dieser Textstelle, Kotlin wie TS. Fehlt sie oder wird sie nicht gefunden, gilt `progression`, dann `totalProgression` (Spec-Risiko «Rückfall»).
7. **Nix:**
   - `nix/web.nix` baut mit `buildNpmPackage` + `importNpmLock`. Das braucht keinen Hash, liest `package-lock.json`, und `npmConfigHook = importNpmLock.npmConfigHook` ist Pflicht.
   - Der Gradle-Teil zieht nach `nix/server-jvm.nix` um und bleibt unverändert.
   - `nix/server.nix` wird zur dünnen Hülle: `makeWrapper` mit `--set-default DOGEAR_WEB_DIR <web>` und `--set-default READIUM <readium>`.
   - So baut eine Web-Änderung Gradle nicht neu, und das NixOS-Modul (`callPackage …/nix/server.nix`) bleibt unverändert.
8. **Kein Live-Risiko in Tests und Prüfungen.**
   - Server-Tests laufen mit MockEngine.
   - Web-Tests mocken `fetch`.
   - Ein lokaler Prüfserver läuft mit `SHELFMARK_URL=http://127.0.0.1:9` (geschlossener Port). Damit kann kein Anfordern einen Download auslösen.
   - Löschen und «Falsches Buch» werden live nie angeklickt.

## Global Constraints

- Alles aus Teil 1–5b gilt weiter:
  - ABS ist Quelle der Wahrheit.
  - Das Repo ist öffentlich (keine persönlichen Daten, keine Tailnet-Namen, keine Tokens, keine Fotos vom eigenen Bildschirm).
  - Oberfläche und Code-Kommentare sind deutsch, die Marke heisst Dogear.
  - Kein Name, kein Logo und keine Farbe von Google.
- Farben wie in der App (`app/src/main/kotlin/app/dogear/app/ui/Thema.kt`), als CSS-Variablen in `web/src/lib/thema.css`:

  | Variable | Hell | Dunkel |
  | --- | --- | --- |
  | `--primary` | `#2E6B4F` | `#9CD3B5` |
  | `--on-primary` | `#FFFFFF` | `#003824` |
  | `--primary-container` | `#B7EFD0` | `#14513A` |
  | `--on-primary-container` | `#002114` | `#B7EFD0` |
  | `--secondary` | `#4D6357` | `#B3CCBD` |
  | `--surface` | `#F6FBF6` | `#101512` |
  | `--on-surface` | `#171D1A` | `#DFE4DF` |
  | `--surface-container` | `#EAEFEA` | `#1C211E` |
  | `--outline` | `#707973` | `#89938C` |

  - Der Dunkelmodus folgt `prefers-color-scheme`.
  - Schrift ist der System-Stack (`system-ui, sans-serif`), keine Webfont von Google.
- Layout:
  - Unter 840 px: Leiste oben mit Suche, Navigation unten (Start, Bibliothek, Suchen, Verlauf).
  - Ab 840 px: Leiste oben mit Suchfeld, Navigationsleiste links (Rail).
  - Cover-Raster `grid-template-columns: repeat(auto-fill, minmax(140px, 1fr))`.
  - Leser und Player laufen im Vollbild ohne Navigation.
- Texte wie in der App (gleiche Wörter): «Weiterlesen & Weiterhören», «Lieblingsgenres», «Buch anfordern», «Hörbuch anfordern», «Andere Version», «Schon in deiner Bibliothek», «Trotzdem anfordern», «Meine Anfragen», «Nochmals», «Gelesen & gehört», «Aus Bibliothek löschen», «Falsches Buch … andere Version wählen», «Von vorn beginnen», «Format wird noch nicht unterstützt», «Angefordert – du findest es unter Meine Anfragen».
- Kein Offline im Web: kein «Herunterladen», kein Service-Worker.
- Werkzeuge kommen aus `nix develop` (devShell aus Task 3 mit `nodejs_24` und `readium`), keine globale Installation. `npm` läuft nur in `web/`.
- Das Web ruft nur Pfade unter `/api/` auf. Neue Server-Routen für das Web liegen unter `/api/web/` (Sitzung) und `/api/buch/{id}/pub/` (Readium).
- Abhängigkeiten sind exakt gepinnt (`~` bei Readium wegen Brüchen in Minor-Versionen). `package-lock.json` ist eingecheckt (lockfileVersion 3, unter Linux x64 erzeugt).
- Gerätetests (Handy) macht nur der Controller mit dem Betreiber, mit «Dogear Debug» (`app.dogear.debug`) und `adb -s <handy-seriennummer>`. Die Release-App wird nie angefasst.
- Version am Schluss:
  - App: `versionCode 7`, `versionName "0.7.0"`.
  - Server und Web: `0.7.0` in `build.gradle.kts`, `nix/server.nix`, `nix/server-jvm.nix`, `nix/web.nix` und `web/package.json`.
  - Der Teil wirkt auf meo erst, wenn der Betreiber `nix flake update dogear` und `fr` ausführt.

## Review Focus

1. **Sitzung läuft ab oder ABS widerruft das Token, mitten im Lesen.** Die nächste Antwort ist 401. Das Web zeigt die Anmeldung, und die noch nicht gespeicherte Position geht nicht verloren: Sie liegt in `sessionStorage` und wird nach dem Anmelden gesendet.
   - Test: Task 9 `nach401AnmeldungUndOffenerStandWirdNachgereicht`.
2. **Dasselbe Buch ist im Web offen, während auf dem Handy weitergelesen wird.** Ein Web-Tab, der lange verborgen war, darf beim Schliessen nicht den älteren Stand zurückschreiben.
   - Wird der Tab nach mehr als 60 s wieder sichtbar, holt der Leser zuerst den Server-Stand. Weicht der ab, bietet er «Weiter bei 42 % (anderes Gerät)» an. Eine unveränderte Position wird nie gespeichert.
   - Test: Task 9 `unveraenderteStelleWirdNichtGespeichert`, `nachLangerPauseFremdenStandAnbieten`.
3. **EPUB mit unbequemen Dateinamen** (Leerzeichen, Umlaut, `#`, `%` im Ressourcenpfad). Ressourcen müssen laden, und der Locator-Href muss byte-gleich zum Kotlin-Href sein.
   - Test: Task 5 `ressourceMitLeerzeichenUmlautUndRaute`; Task 6 `hrefKodierungWieKotlin`.
4. **Ein untergeschobenes EPUB mit Skript** (aus dem Usenet). Es darf weder Cookies noch die API erreichen.
   - Test: Task 6 `skriptRessourceGesperrt`; Task 4 `cspAufAllenAntworten`; Task 2 `cookieOhneWebHeaderBeiPut403`.
5. **Unbekannter Pfad und alte Assets nach einem Update.** `/api/gibtsnicht` muss JSON 404 bleiben, kein `index.html`. Ein fehlendes `/assets/x.js` muss 404 sein, damit die Seite nicht mit HTML als Skript stirbt. `/bibliothek` beim Neuladen liefert `index.html`.
   - Test: Task 4 `apiUnbekanntBleibt404Json`, `fehlendesAssetIst404`, `spaPfadLiefertIndex`.

---

### Task 1: Spike – EPUB über `readium serve` im TS-Navigator öffnen, Locator hin und zurück

Ziel: Bevor Code im Repo entsteht, ist belegt, dass Ruling 2, 5 und 6 tragen. Der Spike-Code bleibt im Scratchpad. Ins Repo kommen nur die Befundnotiz und zwei Locator-Fixtures, die spätere Tests nutzen.

**Files:**
- Create: `docs/superpowers/notizen/2026-12-28-teil6-spike.md` (Befund), `web/test/fixtures/locator-kotlin-verwandlung.json`, `web/test/fixtures/manifest-verwandlung.json`, `web/test/fixtures/positions-verwandlung.json`
- Testbuch: `Die_Verwandlung.epub` aus `/srv/medien/buecher/Testbücher/Die Verwandlung (EPUB)/`. Kafka ist gemeinfrei, die Datei ist ein Gutenberg-EPUB. Für den Spike wird sie ins Scratchpad kopiert, nie ins Repo. Die Fixtures enthalten nur Manifest-Auszüge und kurze Textstellen.

**Interfaces:**
- Produces:
  - Die Befundnotiz mit diesen Feldern:
    1. readingOrder-Hrefs.
    2. Anzahl Positionen.
    3. Ob `self`-Link oder andere absolute URLs auf `127.0.0.1:<port>` im Manifest stehen. Davon hängt die Umschreibung in Task 6 ab.
    4. Das JSON eines `positionChanged`-Locators aus dem TS-Navigator.
    5. Ob `go()` mit `text.highlight` ohne `cssSelector` zur Textstelle springt.
    6. Ob `caretPositionFromPoint` (Firefox) bzw. `caretRangeFromPoint` (Chromium) im Readium-iframe die erste sichtbare Textstelle liefert, im paginierten und im Scroll-Modus.
    7. Ob die CSP aus Ruling 4 den Navigator laufen lässt (Konsole ohne CSP-Fehler).
    8. Das genaue PDF-Locator-Format des Kotlin-PDF-Navigators. Es wird aus dem Quelltext von readium/kotlin-toolkit Tag `3.1.2` gelesen (`PdfNavigatorFragment`, `locatorFromLink`): `href`, `type`, `fragments` (`page=N`), `position`, `progression`, `totalProgression`.
  - Die drei Fixtures:
    - `manifest-verwandlung.json` und `positions-verwandlung.json`: Live-Antworten von `readium serve`, in denen `self`-/Host-URLs durch `…` ersetzt sind.
    - `locator-kotlin-verwandlung.json`: ein Locator, wie ihn `Locator.toJSON()` der App schreibt (Task 17 prüft ihn in der App mit Robolectric). Er hat `href` aus dem Manifest, `type: "application/xhtml+xml"`, `locations.progression: 0.5`, `position` und `totalProgression` aus der Positionsliste sowie `text.highlight` mit einem Satz aus der Mitte des Kapitels.

- [ ] **Step 1: Readium starten**:
  ```bash
  cp ".../Die_Verwandlung.epub" $SCRATCH/pub/
  nix run --inputs-from . nixpkgs#readium -- serve --file-directory $SCRATCH/pub --address 127.0.0.1 --port 15080
  ```
  Dann `curl` auf `/webpub/RGllX1ZlcndhbmRsdW5nLmVwdWI/manifest.json` (base64url ohne Padding von `Die_Verwandlung.epub`) und auf den Positions-Link.
  Erwartet: Manifest mit readingOrder `OEBPS/…xhtml`, insgesamt 58 Positionen.
- [ ] **Step 2: Minimalseite**: In `$SCRATCH/spike` eine Vite-Seite mit `@readium/navigator@~2.19.1`. Sie hat einen Proxy `/pub` → `http://127.0.0.1:15080/webpub/RGll…/` und setzt den CSP-Header aus Ruling 4 über `server.headers`. Sie öffnet das Manifest (`HttpFetcher`, `Manifest.deserialize`, `setSelfLink`) und lädt `EpubNavigator` mit `positionChanged` → `console.log(JSON.stringify(locator.serialize()))`.
- [ ] **Step 3: Prüfen mit echtem Browser**: chrome-devtools-MCP oder `chromium --headless=new --remote-debugging-port`. Erwartet:
  - Das Buch erscheint.
  - Blättern liefert Locators mit demselben `href` wie das Manifest.
  - `go(<locator-kotlin-verwandlung.json>)` zeigt den Satz aus `text.highlight` oben auf der Seite, einmal mit und einmal ohne `progression` (also nur Text).
  - Die Konsole zeigt keine CSP-Verletzung.
- [ ] **Step 4: Textstelle**: Im iframe `caretPositionFromPoint(16, 16)` bzw. `caretRangeFromPoint` aufrufen und ±40 Zeichen um den Treffer ausgeben. Erwartet: Das ist der Anfang der sichtbaren Seite. Im paginierten Modus wird das nach zwei Mal Blättern nochmals geprüft.
- [ ] **Step 5: PDF-Format aus Kotlin-Quelltext**: Das Format aus Readium 3.1.2 wird in die Notiz übernommen, mit Datei- und Zeilenverweis auf GitHub.
- [ ] **Step 6: Gate**: Klappen Step 3 oder 4 nicht, hält der Implementierer an und meldet den Befund. Der Controller wählt dann zwischen dem Rückfallweg (Ruling 2) und einer Ruling-6-Variante mit `cssSelector`. Sonst geht es weiter.
- [ ] **Step 7: Commit**: Notiz und Fixtures. `git commit -m "Teil 6: Spike Readium-Web mit Befund und Locator-Fixtures"`

### Task 2: Server – Web-Sitzung im Cookie, CSRF-Schutz

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/web/WebSitzungen.kt`, `…/web/WebRouten.kt`
- Modify:
  - `…/anfrage/AnfrageDb.kt`: Migration `user_version = 6` mit der Tabelle `web_sitzung(hash TEXT PRIMARY KEY, abs_token TEXT NOT NULL, benutzer TEXT NOT NULL, erstellt INTEGER NOT NULL, zuletzt INTEGER NOT NULL)`.
  - `…/Routen.kt`: `ApplicationCall.token()` wird `suspend` und nimmt nach dem Bearer-Header das Cookie.
  - `…/Main.kt`
  - `shared/src/main/kotlin/app/dogear/shared/Modelle.kt`
- Test: `server/src/test/kotlin/app/dogear/server/web/WebSitzungenTest.kt`, `…/web/WebRoutenTest.kt`, `…/anfrage/AnfrageDbTest.kt` (`migrationAuf6BehaeltAnfragen`)

**Interfaces:**
- Produces (shared): `@Serializable data class WebIch(val benutzer: String)`.
- Produces (server):
  - `class WebSitzungen(db: AnfrageDb, uhr: () -> Long = System::currentTimeMillis, zufall: SecureRandom = SecureRandom())`:
    - `fun anlegen(absToken: String, benutzer: String): String` liefert die rohe Sitzungs-ID (32 Byte, base64url ohne Padding). Gespeichert wird `sha256(id)` als Hex.
    - `fun aufloesen(id: String): WebSitzung?` (`data class WebSitzung(val absToken: String, val benutzer: String)`). null, wenn sie fehlt oder `zuletzt` älter als `GUELTIG_MS = 30 Tage` ist. Sie setzt `zuletzt`, höchstens einmal pro Stunde je Sitzung, und hält einen Speicher-Cache für 60 s.
    - `fun beenden(id: String)`.
    - `fun aufraeumen()` löscht Abgelaufene und läuft bei jedem `anlegen`.
  - `const val SITZUNG_COOKIE = "__Host-dogear_sitzung"`; Cookie-Attribute `HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=2592000`.
  - Routen in `fun Route.webRouten(abs: AbsClient, sitzungen: WebSitzungen?)` unter `/api/web`:
    - `POST /anmelden` (`AnmeldeAnfrage`) → ABS-Login wie `/api/anmelden`, dann Cookie setzen und `WebIch` liefern. Das Token steht **nicht** im Body. Falsche Daten → 401 «Benutzername oder Passwort falsch». Ohne DB → 503 «Web-Anmeldung gerade nicht verfügbar».
    - `POST /abmelden` → Zeile löschen, Cookie mit `Max-Age=0`, 204.
    - `GET /ich` → `WebIch` oder 401.
  - `suspend fun ApplicationCall.token(): String?` nimmt zuerst `Authorization: Bearer`, dann das Cookie über `WebSitzungen.aufloesen`. Alle bestehenden Aufrufe bleiben gleich (`call.token() ?: return@get …`).
  - Route-Plugin `CsrfSchutz` auf `/api`:
    - Kommt die Anmeldung aus dem Cookie (kein Bearer) und ist die Methode nicht `GET`/`HEAD`, braucht es `X-Dogear-Web: 1`. Sonst 403 «Anfrage abgelehnt».
    - Gibt es einen `Origin`-Header, muss sein Host gleich dem `Host`-Header sein. Sonst 403.
    - `POST /api/web/anmelden` braucht ebenfalls `X-Dogear-Web: 1`.

- [ ] **Step 1: Tests schreiben**:
  - `WebSitzungenTest`:
    - `anlegenUndAufloesen`
    - `speichertNurHash`: In der Tabelle steht die rohe ID nicht.
    - `nach30TagenAbgelaufen`: Die Uhr wird gesteuert.
    - `zuletztGleitet`
    - `beendenLoescht`
  - `WebRoutenTest`:
    - `anmeldenSetztCookieOhneTokenImBody`: `Set-Cookie` enthält `HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/`. Der Body ist `{"benutzer":"…"}` und enthält das ABS-Token nicht.
    - `cookieReichtFuerBibliothek`: MockEngine-ABS bekommt `Bearer <abs-token>`.
    - `bearerGehtWeiter`
    - `cookieOhneWebHeaderBeiPut403`: `PUT /api/buch/x/fortschritt`; ABS wird nicht aufgerufen.
    - `fremderOrigin403`
    - `abmeldenMachtCookieWertlos`
    - `ichOhneCookie401`
    - `anmeldenOhneDb503`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*web*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces. Hash mit `MessageDigest.getInstance("SHA-256")`, Vergleich über den Primärschlüssel.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Web-Sitzung im HttpOnly-Cookie mit CSRF-Schutz"`

### Task 3: Web – Grundgerüst, Thema, Layout, Router, devShell

**Files:**
- Create:
  - `web/package.json` (name `dogear-web`, version `0.6.0`, private, scripts `dev`, `build`, `test` = `vitest run`, `check` = `svelte-check`)
  - `web/package-lock.json`, `web/vite.config.ts` (mit Vitest-Konfiguration: `environment: 'jsdom'`, `resolve.conditions: ['browser']`; Dev-Proxy `/api` → `http://127.0.0.1:8099`), `web/tsconfig.json`, `web/svelte.config.js`
  - `web/index.html` (`lang="de"`, nur `<script type="module" src="/src/main.ts">`, kein Inline-Skript oder -Stil)
  - `web/src/main.ts`, `web/src/App.svelte`
  - `web/src/lib/router.ts`, `web/src/lib/Verweis.svelte`
  - `web/src/lib/thema.css`, `web/src/lib/basis.css`
  - `web/src/lib/ui/Rahmen.svelte` (Leiste oben, Navigation unten bzw. links), `web/src/lib/ui/Navigation.svelte`
  - `web/src/lib/ui/Symbol.svelte`: Material Symbols als eingebettete SVG-Pfade (Apache-2.0), keine Webfont.
  - `web/src/seiten/Leer.svelte`: Platzhalter je Ziel.
  - `web/.gitignore` (`node_modules/`, `dist/`)
- Modify: `flake.nix` mit `devShells.x86_64-linux.default = pkgs.mkShell { packages = [pkgs.nodejs_24 pkgs.readium]; }`
- Test: `web/src/lib/router.test.ts`, `web/src/lib/ui/Rahmen.test.ts`

**Interfaces:**
- Produces:
  - `type Ziel` ist eine dieser Varianten:
    - `{ seite: 'start' }`
    - `{ seite: 'anmelden' }`
    - `{ seite: 'bibliothek', typ?: 'buecher' | 'hoerbuecher' }`
    - `{ seite: 'suche', q?: string }`
    - `{ seite: 'verlauf', reiter?: 'anfragen' }`
    - `{ seite: 'genres' }`
    - `{ seite: 'buch', id: string }`
    - `{ seite: 'fund' }` (der Fund liegt in `history.state`)
    - `{ seite: 'lesen', id: string }`
    - `{ seite: 'hoeren', id: string }`
    - `{ seite: 'unbekannt' }`
  - `function zielAus(url: URL): Ziel`
  - `function pfadVon(z: Ziel): string`. Pfade: `/`, `/anmelden`, `/bibliothek?typ=`, `/suche?q=`, `/verlauf`, `/verlauf/anfragen`, `/genres`, `/buch/<id>`, `/fund`, `/lesen/<id>`, `/hoeren/<id>`.
  - `const route: { readonly ziel: Ziel; readonly zustand: unknown }` als Svelte-5-Rune-State in `router.ts`. Dazu `function gehe(z: Ziel, zustand?: unknown, ersetzen = false)` (pushState/replaceState), `function zurueck()` und einen `popstate`-Listener. Buch-IDs werden mit `/^[A-Za-z0-9_-]+$/` geprüft, sonst gilt `unbekannt`.
  - `Rahmen.svelte` mit den Props `{ ziel: Ziel; kinder: Snippet }`. Es zeigt Leiste und Navigation, bei `lesen`/`hoeren`/`anmelden` keine. Das Suchfeld der Leiste führt bei Enter zu `gehe({seite:'suche', q})`.
  - Wechsel bei `matchMedia('(min-width: 840px)')`.

- [ ] **Step 1: Tests schreiben**:
  - `router.test.ts`:
    - `zielAusPfaden`: alle Pfade aus Interfaces hin und zurück.
    - `ungueltigeBuchIdUnbekannt`: `/buch/../x`, `/buch/a%2Fb`.
    - `suchtextKodiert`: `q=Kafka & Co` ergibt hin und zurück dasselbe.
  - `Rahmen.test.ts`:
    - `schmalNavigationUnten`, `breitNavigationLinks`: `matchMedia`-Mock.
    - `leserOhneNavigation`
    - `sucheEnterNavigiert`
- [ ] **Step 2: Rot prüfen**: `nix develop -c sh -c 'cd web && npm test'` → FAIL.
- [ ] **Step 3: Umsetzen**: `npm install` der Pakete aus dem Tech Stack in genau diesen Versionen, dazu `@sveltejs/vite-plugin-svelte`, `svelte-check`, `@testing-library/svelte`, `jsdom`, `typescript`. Für TypeScript gilt die höchste Version, die `svelte-check` unterstützt. Lockfile unter Linux x64.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS; `npm run check` ohne Fehler; `npm run build` erzeugt `web/dist/index.html` und `web/dist/assets/*`.
- [ ] **Step 5: Commit**: `git commit -m "Web: Grundgerüst mit Svelte 5, Thema, Layout und Router"`

### Task 4: Server – Web ausliefern, Sicherheits-Header

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/web/Auslieferung.kt`
- Modify: `…/Einstellungen.kt` (`webDir: Path?` aus `DOGEAR_WEB_DIR`, Vorgabe null), `…/Routen.kt`, `…/Main.kt`
- Test: `server/src/test/kotlin/app/dogear/server/web/AuslieferungTest.kt` (temporärer Ordner mit `index.html`, `assets/app-abc123.js`, `pdfjs/cmaps/x.bcmap`)

**Interfaces:**
- Produces:
  - `fun Application.sicherheitsHeader()`: eigenes `createApplicationPlugin`, das auf jede Antwort setzt:
    - `Content-Security-Policy` = `const val CSP` (wörtlich aus Ruling 4)
    - `X-Content-Type-Options: nosniff`
    - `Referrer-Policy: same-origin`
  - `fun Route.webAuslieferung(webDir: Path)` mit `staticFiles` aus ktor-server-core:
    - `/assets`: kein `default`, also 404 für Fehlendes. `Cache-Control: public, max-age=31536000, immutable`.
    - `/pdfjs`: `max-age=86400`.
    - `/`: `default("index.html")` mit `Cache-Control: no-cache`.
    - Ist `webDir` null oder fehlt `index.html`, wird nichts gemountet, und `/` gibt 404.
  - In `route("/api")` als letzte Route `route("{...}") { handle { call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden")) } }`.

- [ ] **Step 1: Tests schreiben**:
  - `spaPfadLiefertIndex`: `/bibliothek` und `/buch/abc` ergeben 200 `text/html`, `no-cache`.
  - `assetImmutable`
  - `fehlendesAssetIst404`
  - `apiUnbekanntBleibt404Json`: `/api/gibtsnicht` → 404 `application/json`.
  - `cspAufAllenAntworten`: `/`, `/assets/…`, `/api/status` und ein 404 tragen die CSP.
  - `ohneWebDirKeinIndex`
  - `pfadAusbruchVerboten`: `/..%2f..%2fetc/passwd` → 404/400, nie Dateiinhalt.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*AuslieferungTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Web-Oberfläche ausliefern, CSP und Sicherheits-Header"`

### Task 5: Server – Readium-Dienst als Kindprozess

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/lesen/ReadiumDienst.kt`
- Modify: `…/Einstellungen.kt` (`readium: String?` aus `READIUM`, Vorgabe null), `…/Main.kt` (starten, beim Beenden über einen Shutdown-Hook stoppen), `server/build.gradle.kts` (Test-Systemeigenschaft `dogear.readium` aus der Umgebungsvariable `READIUM`, wenn gesetzt)
- Test: `server/src/test/kotlin/app/dogear/server/lesen/ReadiumDienstTest.kt`, `…/lesen/TestEpub.kt` (baut im Test ein synthetisches EPUB 3 als ZIP: `mimetype` unkomprimiert zuerst, `META-INF/container.xml`, `OEBPS/content.opf`, `OEBPS/nav.xhtml`, `OEBPS/Kapitel 1 – Ä#.xhtml`, `OEBPS/stil.css`, `OEBPS/boese.js`; eigener Text, keine fremden Werke)

**Interfaces:**
- Produces:
  - `class ReadiumDienst(programm: String, medienDir: Path, uhr: () -> Long = System::currentTimeMillis)`:
    - `suspend fun basis(): String?` liefert `http://127.0.0.1:<port>/webpub` oder null, wenn der Dienst nicht läuft und gerade nicht startbar ist.
    - Beim ersten Aufruf und nach einem Absturz startet er:
      ```
      <programm> serve --file-directory <medienDir.toRealPath()> --address 127.0.0.1 --port <frei> --cors-allowed-origin https://dogear.invalid
      ```
      Der freie Port kommt aus `ServerSocket(0)`, das danach geschlossen wird.
    - Er wartet bis zu 10 s, bis `GET /` eine HTTP-Antwort gibt (jede Statusnummer zählt).
    - Nach einem Fehlstart versucht er es frühestens nach 30 s wieder.
    - Ausgabe des Kindprozesses geht ins Log (`app.dogear.server.lesen.Readium`), Zeile für Zeile, gekürzt auf 300 Zeichen.
    - `fun stoppen()`.
  - `fun pubPfad(medienDir: Path, datei: Path): String`: base64url ohne Padding (UTF-8) des Pfads relativ zu `medienDir.toRealPath()`. `Die_Verwandlung.epub` ergibt `RGllX1ZlcndhbmRsdW5nLmVwdWI`. Liegt die Datei nicht unter `medienDir`, wirft sie `PfadVerboten`.
  - `PfadVerboten` und die Pfadprüfung aus `comicPfad` (Routen.kt) ziehen als `internal suspend fun buchPfad(abs, einst, token, id): Path` in `lesen/BuchPfad.kt` um. Comics nutzen sie weiter.

- [ ] **Step 1: Tests schreiben**:
  - `pubPfadWieGemessen`: `Die_Verwandlung.epub` → `RGllX1ZlcndhbmRsdW5nLmVwdWI`.
  - `pubPfadUnterordnerUndUmlaut`
  - `pubPfadAusserhalbVerboten`
  - `ohneProgrammNull`: `programm = "/gibt/es/nicht"` → `basis()` null, kein Absturz, zweiter Aufruf vor 30 s startet nicht neu.
  - `startetEchtesReadium`: nur wenn `dogear.readium` gesetzt ist (`Assume`). Mit dem synthetischen EPUB liefert `basis()` eine URL, und `GET <basis>/<pubPfad>/manifest.json` enthält das Kapitel in der readingOrder. Erwartet wird etwa `OEBPS/Kapitel%201%20%E2%80%93%20%C3%84%23.xhtml`. Die tatsächliche Schreibweise von readium wird als `const val KAPITEL_HREF` wörtlich in `TestEpub.kt` übernommen. Task 6 und Task 17 vergleichen gegen diese Konstante.
  - `nachAbsturzNeuGestartet`: Prozess hart beenden; der nächste `basis()`-Aufruf liefert wieder eine URL.
- [ ] **Step 2: Rot prüfen**: `READIUM=$(nix build --inputs-from . nixpkgs#readium --print-out-paths)/bin/readium ./gradlew :server:test --tests '*ReadiumDienstTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces. `ProcessBuilder`, `redirectErrorStream(true)`, Lesethread als Daemon.
- [ ] **Step 4: Grün prüfen**: Gleicher Befehl → PASS. Ohne `READIUM` werden die zwei Live-Tests übersprungen, der Rest ist grün.
- [ ] **Step 5: Commit**: `git commit -m "Server: Readium-CLI als lokaler Kindprozess für Web-Publikationen"`

### Task 6: Server – Pub-Proxy `/api/buch/{id}/pub/…`

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/lesen/PubProxy.kt`
- Modify: `…/Routen.kt` (in `route("/buch/{id}")`, mit Token wie die anderen Buch-Routen), `…/Main.kt`
- Test: `server/src/test/kotlin/app/dogear/server/lesen/PubProxyTest.kt`. Upstream ist eine MockEngine für Readium. Für den Live-Fall wird das synthetische EPUB aus Task 5 genutzt.

**Interfaces:**
- Consumes: `ReadiumDienst.basis()`, `pubPfad`, `buchPfad` (Task 5).
- Produces:
  - `GET /api/buch/{id}/pub/{pfad...}`:
    1. Anmeldung (Bearer oder Cookie).
    2. ABS liefert den Pfad. Der Zuordnungs-Cache `(token, id) → Path` gilt 5 min, höchstens 500 Einträge.
    3. Nur EPUB (`BuchFormat.EPUB`), sonst 404.
    4. Segmente `.`, `..` oder leere Segmente → 400.
    5. Jedes Segment wird mit `encodeURLPathPart` neu kodiert, dann geht die Anfrage an `<basis>/<pubPfad>/<pfad>` mit `Range` falls vorhanden.
    6. Status, `Content-Type`, `Content-Length`, `Content-Range` und `Accept-Ranges` werden gestreamt durchgereicht (wie `durchreichen`).
  - Skriptsperre: Antwortet Readium mit `Content-Type` `application/javascript`, `text/javascript`, `application/ecmascript` oder `module`, oder endet der Pfad auf `.js`/`.mjs`, kommt 403 `Fehler("Skripte in Büchern sind gesperrt")`.
  - Manifest-Umschreibung: Bei `manifest.json` wird der Text gelesen (höchstens 5 MB). Jedes Vorkommen von `<basis>/<pubPfad>/` wird durch eine leere Zeichenkette ersetzt, damit alle Hrefs relativ werden. Links mit `"rel":"self"` werden entfernt. Antwort mit `Cache-Control: no-cache`, andere Ressourcen mit `private, max-age=3600`.
  - `ReadiumDienst.basis()` null → 503 `Fehler("EPUB im Web gerade nicht verfügbar")`. Readium nicht erreichbar → 502 mit derselben Meldung.

- [ ] **Step 1: Tests schreiben**:
  - `manifestRelativOhneSelf`: Fixture `web/test/fixtures/manifest-verwandlung.json` aus Task 1 als Upstream. Das Ergebnis enthält weder `127.0.0.1` noch `webpub`, und die readingOrder-Hrefs sind unverändert.
  - `ressourceGestreamtMitRange`
  - `skriptRessourceGesperrt`: per Endung und per Content-Type.
  - `punktSegmente400`
  - `nichtEpub404`
  - `ohneAnmeldung401`
  - `ohneReadium503`
  - `ressourceMitLeerzeichenUmlautUndRaute`: live, wenn `dogear.readium` gesetzt ist. Das synthetische EPUB über den Proxy: Manifest → Href des Kapitels → `GET` darauf liefert 200 und XHTML.
  - `hrefKodierungWieKotlin`: live. Der Kapitel-Href im durchgereichten Manifest ist byte-gleich zur Konstante `KAPITEL_HREF` aus `TestEpub.kt` (Task 5). Das ist die von readium in Task 5 festgehaltene Schreibweise, wörtlich. Dass Kotlin dieselbe Zeichenkette erzeugt, prüft Task 17 (`kapitelHrefWieReadium`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*PubProxyTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: Mit und ohne `READIUM` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Readium-Publikationen über Dogear durchreichen, Skripte gesperrt"`

### Task 7: Nix – Web-Paket, Hülle mit Readium, Prüfserver

**Files:**
- Create: `nix/web.nix`, `nix/server-jvm.nix` (bisheriger Inhalt von `nix/server.nix`, `pname = "dogear-server-jvm"`; zusätzlich `nativeCheckInputs = [unrar readium]` und `env.READIUM = lib.getExe readium` für die Live-Tests)
- Modify:
  - `nix/server.nix`, neu als Hülle:
    ```nix
    { lib, callPackage, runCommand, makeWrapper, readium }:
    let jvm = callPackage ./server-jvm.nix {}; web = callPackage ./web.nix {};
    in runCommand "dogear-server-${jvm.version}" {
      nativeBuildInputs = [makeWrapper];
      passthru = { inherit jvm web; inherit (jvm) mitmCache; };
      meta = jvm.meta;
    } ''makeWrapper ${lib.getExe jvm} $out/bin/dogear-server --set-default DOGEAR_WEB_DIR ${web} --set-default READIUM ${lib.getExe readium}''
    ```
  - `flake.nix` mit `packages.web` und `packages.server`. Der Hinweis zu `nix build .#server.mitmCache.updateScript` bleibt gültig.
  - `.gitignore` mit `web/node_modules/`, `web/dist/`.
- Test: der Nix-Bau selbst (Vitest im `checkPhase`, Gradle-Tests im JVM-Teil).

**Interfaces:**
- Produces:
  - `nix/web.nix` nach dem Muster aus der Recherche:
    - `buildNpmPackage` mit `src` = `web/` ohne `node_modules`/`dist` (`lib.fileset`)
    - `npmDeps = importNpmLock { npmRoot = ../web; }`
    - `npmConfigHook = importNpmLock.npmConfigHook`
    - `nodejs = nodejs_24`
    - `doCheck = true` mit `checkPhase` `npx vitest run`
    - `installPhase` = `cp -r dist $out`
    - `env.CI = "true"`
    - Lädt ein natives Rolldown- oder Lightningcss-Binding nicht, kommen `autoPatchelfHook` und `stdenv.cc.cc.lib` dazu.
  - Prüfserver (in README und Plan beschrieben, nicht als Datei):
    ```bash
    DOGEAR_PORT=8099 STATE_DIR=$SCRATCH/state CACHE_DIR=$SCRATCH/cache SHELFMARK_URL=http://127.0.0.1:9 VORSCHLAG_QUELLEN= MEDIEN_DIR=/srv/medien ./result/bin/dogear-server
    ```
    ABS ist die echte lokale Instanz (nur lesen, Fortschritt nur an Testbüchern).

- [ ] **Step 1: Rot prüfen**: `nix build .#web` → FAIL (Datei fehlt).
- [ ] **Step 2: Umsetzen** wie unter Interfaces.
- [ ] **Step 3: Grün prüfen**:
  - `nix build .#web` → `result/index.html`.
  - `nix build .#server` → `result/bin/dogear-server`. `grep -a DOGEAR_WEB_DIR result/bin/dogear-server` zeigt einen Store-Pfad.
  - `nix build .#server.mitmCache.updateScript` baut.
  - Den Prüfserver starten: `curl -s localhost:8099/` liefert HTML mit CSP-Header, und `curl -s localhost:8099/api/status` liefert JSON.
- [ ] **Step 4: Commit**: `git commit -m "Nix: Web-Paket mit importNpmLock, Server-Hülle mit Readium"`

### Task 8: Web – API-Client, Modelle, Vertrag mit dem Server

**Files:**
- Create: `web/src/lib/api/modelle.ts` (TS-Typen 1:1 zu `shared/…/Modelle.kt`, Namen gleich), `web/src/lib/api/api.ts`, `web/src/lib/api/fehler.ts`, `web/test/vertrag/*.json`
- Create (Server-Test): `server/src/test/kotlin/app/dogear/server/web/VertragTest.kt` schreibt je DTO ein Beispiel mit `DogearJson` und vergleicht es mit `web/test/vertrag/<Name>.json` (Pfad über `rootProject`-Systemeigenschaft). Mit `-Pvertrag.schreiben` wird neu geschrieben.
- Test: `web/src/lib/api/api.test.ts`, `web/src/lib/api/vertrag.test.ts`

**Interfaces:**
- Produces:
  - `class ApiFehler extends Error` mit `art: 'abgelaufen' | 'nichtErreichbar' | 'server' | 'schonVorhanden'` und `buchId?: string`. Die Regeln sind wie in `ServerApi.pruefen`:
    - 401 → `abgelaufen`.
    - 502–504 ohne Dogear-`Fehler` → `nichtErreichbar`.
    - 409 mit `buchId` → `schonVorhanden`.
    - Sonst `server` mit `Fehler.meldung` oder «Fehler <status>».
    - Netzfehler → `nichtErreichbar`.
    - Kaputtes JSON → `server` «Unerwartete Antwort vom Server».
  - `api` ist ein Objekt mit denselben Funktionen wie `ServerApi.kt`, ohne die Ladefunktionen:
    - `anmelden(benutzer, passwort): Promise<WebIch>` (`/api/web/anmelden`), `abmelden()`, `ich(): Promise<WebIch>`
    - `bibliothek(typ?)`, `weiter()`, `buch(id)`, `buchLoeschen(id)`, `falschesBuch(id): Promise<FalscheVersion>`
    - `fortschritt(id): Promise<Fortschritt | null>` (204 → null), `fortschrittSetzen(id, f, {keepalive?: boolean})`
    - `comicInhalt(id)`, `hoerbuch(id)`
    - `suche(text)`, `angebote(quelleId, art)` (Zeitlimit 150 s per `AbortSignal.timeout`), `anfordern(a)` (150 s)
    - `vorschlaege()`, `verlauf()`, `genres()`, `genresSetzen(schluessel)`
    - `anfragen()`, `nochmals(id)`
    - URL-Helfer `coverUrl(id)`, `seitenUrl(id, i, groesse)`, `spurUrl(id, i)`, `dateiUrl(id)`, `pubManifestUrl(id)` (`/api/buch/<id>/pub/manifest.json`)
  - Alle Aufrufe: `credentials: 'same-origin'`, Header `X-Dogear-Web: 1`, `Accept: application/json`.
  - `onAbgelaufen(cb)`: Rückruf bei jedem 401, für die Sitzung in Task 9.

- [ ] **Step 1: Tests schreiben**:
  - `api.test.ts` (fetch-Mock):
    - `sendetWebHeaderUndCookieModus`
    - `nichtAngemeldet401WirdAbgelaufen`
    - `gateway502OhneFehlerNichtErreichbar`
    - `gateway502MitFehlerZeigtMeldung`
    - `konfliktMitBuchIdSchonVorhanden`
    - `fortschritt204Null`
    - `suchtextKodiert`
    - `angeboteMitLangemTimeout`
    - `keinAufrufAusserhalbApi`: Alle erzeugten URLs beginnen mit `/api/`.
  - `vertrag.test.ts`: Jede Datei in `web/test/vertrag/` parst als entsprechender Typ. Ein Typ-Wächter je Typ prüft Pflichtfelder.
  - `VertragTest.kt`: `alleDtosWieImWeb`.
- [ ] **Step 2: Rot prüfen**: `npm test` und `./gradlew :server:test --tests '*VertragTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: beide PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: API-Client und Modelle mit Vertragstest gegen den Server"`

### Task 9: Web – Anmeldung, Sitzung, Speicherer für Fortschritt

**Files:**
- Create: `web/src/lib/sitzung.svelte.ts`, `web/src/seiten/Anmelden.svelte`, `web/src/lesen/speicherer.ts`, `web/src/lesen/fortschritt.ts`
- Modify: `web/src/App.svelte` (beim Start `api.ich()`, sonst `/anmelden`; Konto-Menü in der Leiste mit «Lieblingsgenres» und «Abmelden»)
- Test: `web/src/seiten/Anmelden.test.ts`, `web/src/lesen/speicherer.test.ts`, `web/src/lesen/fortschritt.test.ts`

**Interfaces:**
- Produces:
  - `sitzung`: Rune-State `{ benutzer: string | null; geprueft: boolean }`, dazu `anmelden(b, p)` und `abmelden()`. Bei `onAbgelaufen` gilt `benutzer = null` und `gehe({seite:'anmelden'}, {zurueck: aktuellerPfad})`. Nach dem Anmelden geht es zurück zu `zurueck` oder `/`.
  - `Anmelden.svelte`:
    - Felder «Benutzername», «Passwort». Kein Server-URL-Feld, denn es ist derselbe Origin.
    - Knopf «Anmelden».
    - Fehlertext aus `ApiFehler.message`.
  - `fortschritt.ts` (reine Funktionen, Werte aus der App):
    - `FERTIG_AB = 0.99`
    - `epubSetzen(locatorJson: string, totalProgression: number): FortschrittSetzen`
    - `comicLocator(seite)` → `{"typ":"comic","seite":n}`
    - `comicAnteil(seite, anzahl)`
    - `comicSetzen(seite, anzahl)`: `fertig` true nur auf der letzten Seite
    - `seiteAusLocator(json, anzahl)`: kaputt, fremd oder ausserhalb → 0
    - `vonVornSetzen(istHoerbuch)` wie `DetailViewModel.vonVorn`
  - `class Speicherer(buchId: string, opts: { verzoegerungMs = 2000; jetzt = Date.now })`:
    - `melden(f: FortschrittSetzen)` speichert nach 2 s Ruhe.
    - `sofort()`. Bei `pagehide` und `visibilitychange: hidden` gilt `fetch` mit `keepalive: true`.
    - Gleicher `locator`, gleiche `sekunden` und gleicher `anteil` wie zuletzt gespeichert → kein Aufruf.
    - Schlägt ein Aufruf fehl, bleibt der Stand offen und liegt in `sessionStorage` unter `dogear.offen.<buchId>`. Der nächste Anlass versucht es nochmals.
    - Statisch `nachreichen()` sendet nach dem Anmelden alle offenen Stände.
    - `pruefeFremd(lokalAnteil): Promise<Fortschritt | null>`: Wird der Tab nach mehr als `PAUSE_PRUEFEN_AB_MS = 60000` verborgen wieder sichtbar, holt er `api.fortschritt`. Er liefert den Server-Stand, wenn dessen `aktualisiert` jünger als der eigene letzte Save ist und der `locator` bzw. die `sekunden` anders sind.

- [ ] **Step 1: Tests schreiben**:
  - `Anmelden.test.ts`:
    - `falschesPasswortZeigtMeldung`
    - `erfolgFuehrtZurueck`
  - `fortschritt.test.ts` (Werte wie in den App-Tests):
    - `comicLetzteSeiteFertig`
    - `comicSonstFertigNull`
    - `epubAb099Fertig`
    - `nieFertigFalse`
    - `seiteAusFremdemLocatorNull`
    - `vonVornHoerbuchSekundenNull`
  - `speicherer.test.ts` (Fake-Timer):
    - `speichertNach2sRuhe`
    - `unveraenderteStelleWirdNichtGespeichert`
    - `pagehideMitKeepalive`
    - `fehlschlagBleibtOffenInSessionStorage`
    - `nach401AnmeldungUndOffenerStandWirdNachgereicht`
    - `nachLangerPauseFremdenStandAnbieten`
    - `kurzePauseFragtNicht`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Anmeldung, Sitzung und Fortschritt-Speicherer"`

### Task 10: Web – Gemeinsame Bausteine, Start und Lieblingsgenres

**Files:**
- Create:
  - `web/src/lib/ui/Kachel.svelte` (Cover, Titel 2 Zeilen, Autor, Fortschrittsbalken, bei Hörbuch «2:14 h übrig»), `web/src/lib/ui/FundKachel.svelte`, `web/src/lib/ui/Reihe.svelte` (waagrecht scrollbar, Pfeil-Knöpfe ab 840 px), `web/src/lib/ui/Raster.svelte`
  - `web/src/lib/ui/Dialog.svelte` (`<dialog>`, Fokus gefangen, Esc schliesst), `web/src/lib/ui/Blatt.svelte` (unten bzw. rechts ab 840 px), `web/src/lib/ui/Meldung.svelte` (Snackbar, 4 s), `web/src/lib/ui/Laden.svelte` (Laden/Fehler mit «Nochmals»)
  - `web/src/lib/format.ts` (`restText(dauer, anteil)`, `prozent(anteil)`, `datum(ms)` → `dd.MM.yyyy` in der Ortszeit des Browsers; Tests mit fester Zeitzone `TZ=Europe/Zurich`, `groesse(bytes)`)
  - `web/src/seiten/Start.svelte`, `web/src/seiten/Genres.svelte`
- Test: `web/src/lib/format.test.ts`, `web/src/seiten/Start.test.ts`, `web/src/seiten/Genres.test.ts`

**Interfaces:**
- Consumes: `api.weiter`, `api.vorschlaege`, `api.genres`, `api.genresSetzen` (Task 8).
- Produces:
  - Start lädt `weiter` und `vorschlaege` parallel und getrennt. Scheitern die Vorschläge, fehlen nur die Reihen, ohne Fehlermeldung. Das ist dasselbe Verhalten wie in der App, Teil 5b.
  - Inhalt von Start:
    - Reihe «Weiterlesen & Weiterhören». Ist sie leer, steht dort «Noch nichts angefangen.».
    - Je `VorschlagReihe` eine Reihe. Ein Tipp ruft `gehe({seite:'fund'}, fund)`.
    - Bei `hinweis` eine Karte mit dem Text und «Genres wählen».
    - Am Ende «Genres anpassen».
  - Genres:
    - Titel «Lieblingsgenres», Text «Wähle, wovon du mehr sehen willst.».
    - Chips, bei `ausLesen` mit dem Zusatz «aus deinem Lesen».
    - Höchstens 8 wählbar, danach sind die übrigen deaktiviert.
    - «Speichern» → zurück zu Start.
  - Bausteine: `Kachel` mit `{ buch: BuchKurz }` (Klick → `/buch/<id>`), `Reihe` mit `{ titel: string; kinder: Snippet }`, `Dialog` mit `{ offen: boolean; titel: string; schliessen: () => void; kinder; knoepfe }`, `meldung(text)` als globale Funktion.
  - Cover über `<img loading="lazy" src={api.coverUrl(id)}>` mit Platzhalter (Titel auf `--primary-container`), wenn das Bild nicht lädt.

- [ ] **Step 1: Tests schreiben**:
  - `format.test.ts`:
    - `restTextStundenMinuten`: `dauer 10000, anteil 0.2` → «2:13 h übrig».
    - `datumFormat`
    - `prozentGerundet`
  - `Start.test.ts`:
    - `weiterUndVorschlaegeGezeigt`
    - `vorschlagFehlerVersteecktNurReihen`
    - `leerZeigtNochNichtsAngefangen`
    - `hinweisMitGenreKnopf`
    - `fundKlickOeffnetFundDetail`
  - `Genres.test.ts`:
    - `umschaltenUndSpeichern`: PUT-Körper `{"schluessel":["fantasy","krimi"]}`.
    - `hoechstensAcht`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Bausteine, Startseite und Lieblingsgenres"`

### Task 11: Web – Bibliothek und Detail

**Files:**
- Create: `web/src/seiten/Bibliothek.svelte`, `web/src/seiten/Detail.svelte`, `web/src/lib/text.ts` (`ohneHtml(s): string` über `DOMParser` → `textContent`)
- Test: `web/src/seiten/Bibliothek.test.ts`, `web/src/seiten/Detail.test.ts`, `web/src/lib/text.test.ts`

**Interfaces:**
- Consumes: `api.bibliothek`, `api.buch`, `api.fortschritt`, `api.fortschrittSetzen`, `api.buchLoeschen`, `api.falschesBuch`; `Raster`, `Kachel`, `Dialog`; `vonVornSetzen` (Task 9); `oeffneAngebote(fund, art)` (Task 12). Bis Task 12 gibt es dafür einen Platzhalter.
- Produces:
  - Bibliothek:
    - Filter-Chips «Alle | Bücher | Hörbücher» über `?typ=` in der URL.
    - Raster nach `hinzugefuegt` absteigend.
    - Leer: «Noch keine Bücher».
  - Detail:
    - Ab 840 px grosses Cover links, sonst oben. Titel, Autor, Reihe.
    - Beschreibung mit `ohneHtml`, auf 6 Zeilen gekürzt, mit «Mehr»/«Weniger».
    - Seiten bzw. Dauer, Fortschritt in %.
    - Knöpfe:
      - «Anhören» → `/hoeren/<id>` (HOERBUCH).
      - «Lesen» → `/lesen/<id>` (EPUB, PDF, CBR, CBZ).
      - Sonst «Format wird noch nicht unterstützt».
    - «Von vorn beginnen», wenn Fortschritt > 0.
    - Menü (⋮):
      - «Aus Bibliothek löschen» mit Dialog «Endgültig löschen»/«Abbrechen».
      - «Falsches Buch … andere Version wählen», nur bei `ausAnfrage`, mit Dialog «Löschen und andere wählen». Danach `oeffneAngebote(FalscheVersion → Fund)` und zurück zur Bibliothek.
      - Bei 403 erscheint die Meldung aus dem Server-Fehler.
    - Kein «Herunterladen».

- [ ] **Step 1: Tests schreiben**:
  - `Bibliothek.test.ts`:
    - `filterSetztTypInUrl`
    - `rasterSortiert`
    - `leerText`
  - `Detail.test.ts`:
    - `hoerbuchZeigtAnhoeren`
    - `mobiNichtUnterstuetzt`
    - `vonVornSendetVonVorn`: Körper `{"anteil":0,"locator":null,"fertig":null,"sekunden":null,"dauer":null,"vonVorn":true}` bzw. `sekunden:0` beim Hörbuch.
    - `loeschenNurNachBestaetigung`: Ohne Bestätigung gibt es keinen DELETE-Aufruf.
    - `falschNurBeiAusAnfrage`
    - `falschOeffnetAngebote`
    - `keinHerunterladen`
    - `beschreibungOhneHtml`: `<img src=x onerror=…>` wird als Text gezeigt, kein `img`-Element im DOM.
  - `text.test.ts`: `ohneHtml`.
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Bibliothek und Detailseite mit Löschen und Falsches Buch"`

### Task 12: Web – Suche, Anfordern, Angebote-Blatt, Fund-Detail

**Files:**
- Create: `web/src/suche/anforderer.svelte.ts`, `web/src/suche/AngeboteBlatt.svelte`, `web/src/suche/AnfordernKnopf.svelte`, `web/src/suche/VorhandenDialog.svelte`, `web/src/seiten/Suche.svelte`, `web/src/seiten/FundDetail.svelte`
- Modify: `web/src/seiten/Detail.svelte` (Platzhalter `oeffneAngebote` ersetzen), `web/src/App.svelte` (Blatt und Dialog global eingehängt)
- Test: `web/src/suche/anforderer.test.ts`, `web/src/seiten/Suche.test.ts`, `web/src/seiten/FundDetail.test.ts`

**Interfaces:**
- Produces:
  - `anforderer` (global, Rune-State), ein Abbild von `Anforderer.kt` mit denselben Feldern:
    - Zustand: `anfordernd: Set<string>`, `angefordert: Set<string>`, `blatt: { fund; art; angebote: Laden<Angebot[]> } | null`, `schonVorhanden: { buchId; fund; art; angebotId? } | null`.
    - `anfordern(fund, art, angebotId?, trotzdem = false)` sendet immer `warnungOk: true` und sperrt Doppelklicks über den Schlüssel `quelleId|ART`.
    - `trotzdemAnfordern()`, `blattOeffnen(fund, art = 'BUCH')`, `blattArt(art)`, `blattNochmals()`, `blattSchliessen()` (bricht das Laden per `AbortController` ab).
    - Meldung bei Erfolg: `ANGEFORDERT_MELDUNG`.
  - `AngeboteBlatt`:
    - Chips «Buch»/«Hörbuch».
    - Liste mit Format, Grösse, Quelle und Titel. Ein Klick fordert dieses Angebot an.
    - Leer: «Keine Angebote gefunden.».
    - Fehler mit «Nochmals».
    - Beim Laden der Hinweis «Suche in den Quellen … das kann eine Minute dauern».
  - `Suche`:
    - Suchfeld «Titel, Autor oder Reihe», `q` in der URL.
    - Abschnitte «In deiner Bibliothek» und «Aus deinen Quellen».
    - `quellenHinweis` als Text, «Keine Treffer in den Quellen.».
    - Je Fund «Buch anfordern», «Hörbuch anfordern» und «Andere Version».
  - `FundDetail`:
    - Liest den Fund aus `route.zustand`. Fehlt er (nach Neuladen), geht es mit `gehe({seite:'suche'}, undefined, true)` weiter.
    - Cover, Titel, Autoren, Jahr, Reihe mit Nummer, Beschreibung als Text und dieselben Knöpfe.
  - `VorhandenDialog`: Titel «Schon in deiner Bibliothek», Text ««<titel>» liegt schon in deiner Bibliothek. Öffnen oder trotzdem anfordern?», Knöpfe «Öffnen» (→ `/buch/<buchId>`) und «Trotzdem anfordern».

- [ ] **Step 1: Tests schreiben**:
  - `anforderer.test.ts`:
    - `sendetWarnungOk`
    - `doppelklickNurEinAufruf`
    - `konflikt409OeffnetVorhandenDialog`
    - `trotzdemSendetTrotzdem`
    - `blattArtWechselLaedtNeu`
    - `blattSchliessenBrichtAb`
    - `erfolgMeldung`
  - `Suche.test.ts`:
    - `zeigtBeideAbschnitte`
    - `quellenHinweisStattFehler`
    - `qAusUrl`
  - `FundDetail.test.ts`:
    - `ohneZustandZurSuche`
    - `andereVersionOeffnetBlatt`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Suche, Anfordern, Angebote-Blatt und Fund-Detail"`

### Task 13: Web – Verlauf und Meine Anfragen

**Files:**
- Create: `web/src/seiten/Verlauf.svelte`, `web/src/seiten/Anfragen.svelte`
- Test: `web/src/seiten/Verlauf.test.ts`, `web/src/seiten/Anfragen.test.ts`

**Interfaces:**
- Consumes: `api.verlauf`, `api.anfragen`, `api.nochmals`, `anforderer.blattOeffnen` (Task 12), `format.ts` (Task 10).
- Produces:
  - `/verlauf` mit Reitern «Gelesen & gehört» (Vorgabe) und «Meine Anfragen» (`/verlauf/anfragen`).
  - «Gelesen & gehört»:
    - Zwei Listen: zuletzt (`fertigAm == null`, nach `zuletzt` absteigend) und «Abgeschlossen» (nach `fertigAm` absteigend).
    - Zeilen «37 % · zuletzt 26.12.2026», «2:14 h übrig · zuletzt …» bzw. «Abgeschlossen am 20.12.2026».
    - Leer: «Noch nichts gelesen oder gehört».
  - Anfragen:
    - Je Anfrage Titel, Autoren, Art und Stand (wartet / lädt mit Balken / fertig / in der Bibliothek, mit Link zum Buch / fehlgeschlagen mit `meldung`).
    - «Nochmals», wenn `nochmalsMoeglich`.
    - «Andere Version» bei `FEHLGESCHLAGEN` mit `quelleId`.
    - Neu laden alle 10 s, aber nur, solange `document.visibilityState === 'visible'` und die Seite offen ist.
    - Leer: «Noch keine Anfragen. Such ein Buch und tippe auf «Buch anfordern».».

- [ ] **Step 1: Tests schreiben**:
  - `Verlauf.test.ts`:
    - `trenntZuletztUndAbgeschlossen`
    - `abgeschlosseneNachDatum`
    - `reiterInUrl`
  - `Anfragen.test.ts`:
    - `pollt10sNurSichtbar`: Fake-Timer, `visibilityState` wird umgeschaltet.
    - `pollingEndetBeimVerlassen`
    - `nochmalsNurWennMoeglich`
    - `andereVersionNurBeiFehlschlag`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Verlauf und Meine Anfragen"`

### Task 14: Web – Comic-Leser

**Files:**
- Create: `web/src/lesen/comic/doppelseiten.ts`, `web/src/lesen/comic/ComicLeser.svelte`, `web/src/seiten/Lesen.svelte`. Lesen wählt den Leser nach `BuchDetail.kurz.format`: CBR/CBZ den Comic-Leser. Für EPUB und PDF zeigt es vorerst «Format wird noch nicht unterstützt», bis Task 15 und 16 ihren Leser per dynamischem `import()` eintragen. So werden Readium und PDF.js nur bei Bedarf geladen.
- Test: `web/src/lesen/comic/doppelseiten.test.ts`, `web/src/lesen/comic/ComicLeser.test.ts`

**Interfaces:**
- Consumes: `api.comicInhalt`, `api.seitenUrl`, `api.fortschritt`, `Speicherer`, `comicSetzen`, `seiteAusLocator` (Task 9).
- Produces:
  - `doppelseiten(anzahl): number[][]`, `gruppeVonSeite(gruppen, seite)`, `neueSeite(gruppen, gruppe, bisher)`. Die Regeln stammen 1:1 aus `Doppelseiten.kt`: Seite 0 allein, dann Paare.
  - `ComicLeser`:
    - Doppelseite, wenn das Fenster breiter als hoch ist (`matchMedia('(orientation: landscape)')`), sonst Einzelseite.
    - Blättern mit ←/→, Klick auf die linke bzw. rechte Hälfte, Wischen.
    - Zoom per Doppelklick bzw. Pinch (CSS `transform`, Ziehen bei Zoom).
    - Vorladen der nächsten 2 Gruppen über `new Image()`, Grösse `gross`.
    - Leiste beim Antippen mit Zurück, «Seite n von m» und einem Regler.
    - Position über `Speicherer` mit `comicSetzen(seite, anzahl)`.
    - Die Startseite kommt aus `seiteAusLocator`.

- [ ] **Step 1: Tests schreiben**:
  - `doppelseiten.test.ts`: dieselben Fälle wie die App-Tests (0, 1, 2, 5 Seiten; Drehen verschiebt nichts).
  - `ComicLeser.test.ts`:
    - `startetBeiGespeicherterSeite`
    - `pfeilRechtsBlaettertUndSpeichert`: Körper `{"anteil":0.5,"locator":"{\"typ\":\"comic\",\"seite\":1}",…}` bei 4 Seiten.
    - `letzteSeiteFertig`
    - `laedtNurSichtbareUndZweiVoraus`: Es werden nur die Seiten-URLs n..n+2 angefragt, nie alle.
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Comic-Leser mit Doppelseiten und Zoom"`

### Task 15: Web – EPUB-Leser mit Readium und Textstelle

**Files:**
- Create: `web/src/lesen/epub/readium.ts` (Publikation laden, Navigator bauen), `web/src/lesen/epub/textstelle.ts`, `web/src/lesen/epub/leseEinstellungen.ts`, `web/src/lesen/epub/EpubLeser.svelte`
- Modify: `web/src/seiten/Lesen.svelte` (EPUB → `import('../lesen/epub/EpubLeser.svelte')`)
- Test: `web/src/lesen/epub/textstelle.test.ts`, `web/src/lesen/epub/leseEinstellungen.test.ts`, `web/src/lesen/epub/readium.test.ts` (mit `web/test/fixtures/*-verwandlung.json` aus Task 1; der Navigator wird gemockt)

**Interfaces:**
- Consumes: `api.pubManifestUrl`, `api.fortschritt`, `Speicherer`, `epubSetzen` (Task 9); Spike-Befund (Task 1, Felder 3–7).
- Produces:
  - `async function publikationLaden(manifestUrl: string): Promise<Publication>`: `HttpFetcher(undefined, manifestUrl)`, `Manifest.deserialize`, `setSelfLink(manifestUrl)`.
  - `function startLocator(json: string | null): Locator | undefined`: `Locator.deserialize(JSON.parse(json))`. Bei kaputtem JSON oder Comic-Locator (`typ`) → `undefined`.
  - `function mitTextstelle(locator: Locator, stelle: Textstelle | null): object`: `locator.serialize()`, dazu `text: {before, highlight, after}`, wenn eine `stelle` da ist und ihr `href` gleich ist. Alle anderen Felder bleiben unverändert.
  - `type Textstelle = { href: string; before: string; highlight: string; after: string }`
  - `function textstelle(doc: Document, href: string, punkt = {x: 16, y: 16}): Textstelle | null`: `caretPositionFromPoint` bzw. `caretRangeFromPoint`. Ausgehend vom Treffer ist `highlight` = Text bis zum nächsten Satzende, höchstens 120 Zeichen, mindestens bis zum Wortende. `before` sind die 40 Zeichen davor, `after` die 80 danach, innerhalb desselben Blockelements, Leerraum zusammengezogen. Kein Textknoten → null.
  - `LeseEinstellungen = { schriftgroesse: number; thema: 'HELL' | 'SEPIA' | 'DUNKEL' }`:
    - Schritt 0.1, Bereich 0.5–3.0, auf Zehntel gerundet (wie in der App).
    - Gespeichert in `localStorage['dogear.lesen']`.
    - Vorgabe ist das Thema nach `prefers-color-scheme`.
    - `alsPreferences(e)` → `{ fontSize, backgroundColor, textColor }`: Hell `#FFFFFF/#121212`, Sepia `#FAF4E8/#121212`, Dunkel `#000000/#FEFEFE` (Readium-CSS-Vorgaben).
  - `EpubLeser`:
    - `EpubNavigator` mit `positions` aus `publication.positionsFromManifest()`. Der Start-Locator kommt aus dem Server-Stand.
    - `positionChanged` → `Speicherer.melden(epubSetzen(JSON.stringify(mitTextstelle(loc, textstelle(frameDoc, loc.href))), loc.locations.totalProgression ?? 0))`. `frameDoc` ist das Dokument des aktuell sichtbaren Frames, nach dem Spike-Befund (Feld 6).
    - Ohne `totalProgression` wird nicht gespeichert (wie in der App).
    - Leiste mit Zurück, Inhaltsverzeichnis (Seitenblatt aus `publication.manifest.toc`, Klick → `goLink`), «Aa» (Schrift −/+, Hell/Sepia/Dunkel) und Prozentanzeige.
    - Blättern mit ←/→ und Klick auf die Ränder.
    - Fehler beim Laden (503 aus Task 6): «Buch lässt sich im Web gerade nicht öffnen» mit «Nochmals».

- [ ] **Step 1: Tests schreiben**:
  - `textstelle.test.ts`:
    - `nimmtSatzAbTreffer`: jsdom-Dokument, `caretPositionFromPoint` gestubbt auf einen Textknoten mit Offset.
    - `bleibtImBlock`
    - `ohneTrefferNull`
    - `leerraumZusammengezogen`
  - `readium.test.ts`:
    - `kotlinLocatorWirdUnveraendertGelesen`: `startLocator(locator-kotlin-verwandlung.json)` → `serialize()` ist tief gleich dem Fixture.
    - `comicLocatorIgnoriert`
    - `mitTextstelleBehaeltProgression`
    - `fremderHrefKeineTextstelle`
  - `leseEinstellungen.test.ts`:
    - `rundetAufZehntel`
    - `grenzen`
    - `dunkelVorgabeNachSystem`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS. Danach im Prüfserver (Task 7) mit echtem Browser: «Die Verwandlung (EPUB)» öffnen, blättern, neu laden, und dieselbe Stelle steht oben. In `GET /api/buch/<id>/fortschritt` stehen `locator.href` wie im Manifest und `text.highlight`.
- [ ] **Step 5: Commit**: `git commit -m "Web: EPUB-Leser mit Readium, Inhaltsverzeichnis und Textstelle im Locator"`

### Task 16: Web – PDF-Leser mit PDF.js

**Files:**
- Create: `web/src/lesen/pdf/pdfLocator.ts`, `web/src/lesen/pdf/PdfLeser.svelte`
- Modify: `web/src/seiten/Lesen.svelte` (PDF → `import('../lesen/pdf/PdfLeser.svelte')`), `web/vite.config.ts`. Ein Build-Schritt kopiert `node_modules/pdfjs-dist/{cmaps,standard_fonts,wasm,iccs}` nach `dist/pdfjs/`, als kleines eigenes Vite-Plugin mit `closeBundle` und `fs.cp`, ohne zusätzliches Paket.
- Test: `web/src/lesen/pdf/pdfLocator.test.ts`, `web/src/lesen/pdf/PdfLeser.test.ts` (pdfjs gemockt)

**Interfaces:**
- Consumes: `api.dateiUrl` (Range wird vom Server durchgereicht), `Speicherer` (Task 9), PDF-Format aus dem Spike (Task 1, Feld 8).
- Produces:
  - `function pdfLocator(seite: number, seiten: number, seitenAnteil: number, href: string): object`. Das Format ist genau das aus dem Spike-Befund, dazu `locations.dogearSeitenAnteil` (0..1, auf 3 Stellen).
    - `totalProgression` ergibt sich wie in Kotlin.
    - `anteil = totalProgression`.
    - `fertig = true` ab 0.99 bzw. auf der letzten Seite unten (`seite == seiten && seitenAnteil > 0.9`), sonst null.
  - `function pdfStart(json: string | null, seiten: number): { seite: number; seitenAnteil: number; href: string | null }`:
    - Die Seite kommt aus `locations.position` bzw. dem Fragment `page=N`, begrenzt auf 1..seiten.
    - Der Anteil kommt aus `dogearSeitenAnteil`, sonst 0.
    - `href` wird übernommen, damit beim Speichern der App-Href bleibt. Ohne gespeicherten Locator gilt der Href aus dem Spike-Befund.
  - `PdfLeser`:
    - `pdfjs-dist` und `pdfjs-dist/web/pdf_viewer.mjs` werden dynamisch geladen, `globalThis.pdfjsLib` vorher setzen.
    - `GlobalWorkerOptions.workerSrc` aus `?url`, `cMapUrl`, `standardFontDataUrl`, `wasmUrl` und `iccUrl` unter `/pdfjs/…/`, `enableScripting: false`.
    - Fortlaufend scrollen, `pagechanging`/`updateviewarea` → `Speicherer.melden`.
    - Start nach `pagesinit` mit `scrollPageIntoView`.
    - Zoom −/+/«Breite».

- [ ] **Step 1: Tests schreiben**:
  - `pdfLocator.test.ts`:
    - `formatWieKotlin`: tief gleich dem Beispiel aus der Spike-Notiz für Seite 3 von 10.
    - `kotlinLocatorOhneSeitenAnteilStartetSeitenanfang`
    - `hrefBleibtErhalten`
    - `letzteSeiteUntenFertig`
    - `seiteBegrenzt`
  - `PdfLeser.test.ts`:
    - `keinScripting`
    - `startSeiteAusLocator`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS. Dann `npm run build`: `dist/pdfjs/cmaps/` ist vorhanden. Im Prüfserver «Die Verwandlung (PDF)» öffnen, scrollen, neu laden, und dieselbe Seite steht oben. Die Konsole zeigt keine CSP-Fehler.
- [ ] **Step 5: Commit**: `git commit -m "Web: PDF-Leser mit PDF.js"`

### Task 17: App – Textstelle im Locator speichern

**Files:**
- Modify: `app/src/main/kotlin/app/dogear/app/lesen/readium/LocatorUmwandlung.kt`, `…/lesen/readium/ReadiumReaderScreen.kt` (Zeile ~132: beim Sammeln von `currentLocator` zusätzlich `navigator.firstVisibleElementLocator()` holen, nur EPUB), `…/lesen/readium/ReadiumReaderViewModel.kt` (`locatorGewechselt(neu, sichtbar: Locator? = null)`)
- Test: `app/src/test/kotlin/app/dogear/app/lesen/readium/LocatorTest.kt`, `…/ReadiumReaderViewModelTest.kt`; neues Fixture `app/src/test/resources/locator/web-verwandlung.json`. Das ist ein `positionChanged`-Locator aus dem Web-Leser (Task 15, Prüfserver), mit `text`.

**Interfaces:**
- Produces:
  - `fun mitTextstelle(aktuell: Locator, sichtbar: Locator?): Locator`: `aktuell` mit `text = sichtbar.text`, wenn `sichtbar?.href == aktuell.href` und `sichtbar.text.highlight` nicht leer ist. Sonst `aktuell` unverändert. `locations` (progression, position, totalProgression) bleiben immer die von `aktuell`.
  - `locatorSpeichern` bleibt. Der Vergleich «unverändert» in `speichern` nutzt weiter den ganzen JSON-Text, so geht eine neue Textstelle bei gleicher Progression mit.
  - Kein neuer Produktionscode für Hrefs. Der Test `kapitelHrefWieReadium` sichert, dass Kotlin für `OEBPS/Kapitel 1 – Ä#.xhtml` dieselbe Zeichenkette erzeugt wie readium (`KAPITEL_HREF` aus `TestEpub.kt`, Task 5, wörtlich kopiert). Weichen die beiden ab, hält der Implementierer an und meldet es. Der Server müsste dann Hrefs normalisieren (Review Focus 3).

- [ ] **Step 1: Tests schreiben**:
  - `LocatorTest`:
    - `mitTextstelleUebernimmtText`
    - `andererHrefOhneText`
    - `progressionBleibt`
    - `webLocatorLesbar`: `Locator.fromJSON(web-verwandlung.json)` ist nicht null; `href`, `totalProgression` und `text.highlight` wie im Fixture.
    - `kotlinFixtureGleichWeb`: `locatorLaden(web/test/fixtures/locator-kotlin-verwandlung.json)!!.toJSON()` ergibt dieselben Felder. Die Datei wird über einen relativen Pfad von der Projektwurzel gelesen.
    - `kapitelHrefWieReadium`: `Url.fromDecodedPath("OEBPS/Kapitel 1 – Ä#.xhtml").toString() == KAPITEL_HREF`.
  - `ReadiumReaderViewModelTest.textstelleGehtMit`
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*Locator*' --tests '*ReadiumReaderViewModelTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest` → PASS; `ANDROID_SERIAL=<handy-seriennummer> ./gradlew :app:installDebug` (nur Debug-App).
- [ ] **Step 5: Commit**: `git commit -m "App: Textstelle im Locator speichern für genaue Position im Web"`

### Task 18: Web – Hörbuch-Player mit Media Session

**Files:**
- Create:
  - `web/src/hoeren/zeitachse.ts`
  - `web/src/hoeren/hoerFortschritt.ts`
  - `web/src/hoeren/schlaftimer.ts`
  - `web/src/hoeren/spieler.svelte.ts` (globaler Zustand, ein `<audio>`-Element ausserhalb des Routers, damit die Wiedergabe beim Navigieren weiterläuft)
  - `web/src/hoeren/mediaSession.ts`
  - `web/src/seiten/Hoeren.svelte`
  - `web/src/hoeren/MiniPlayer.svelte` (unten über der Navigation bzw. unten in der Rail-Ansicht)
- Modify: `web/src/App.svelte`
- Test: `web/src/hoeren/zeitachse.test.ts`, `web/src/hoeren/hoerFortschritt.test.ts`, `web/src/hoeren/schlaftimer.test.ts`, `web/src/hoeren/spieler.test.ts` (HTMLMediaElement gemockt)

**Interfaces:**
- Consumes: `api.hoerbuch`, `api.spurUrl`, `api.fortschritt`, `api.fortschrittSetzen` (Task 8).
- Produces:
  - `zeitachse.ts`:
    - `spurBei(spuren: Spur[], gesamt: number): { index: number; offset: number }`
    - `gesamtVon(spuren, index, offset): number`
    - `kapitelBei(kapitel, gesamt): Kapitel | null`
  - `hoerFortschritt.ts` übernimmt die Werte 1:1 aus `HoerFortschritt.kt`:
    - Konstanten `SPEICHER_ABSTAND_MS = 15000`, `START_SCHUTZ_MS = 5000`, `SCHLUSS_S = 10`, `PAUSE_PRUEFEN_AB_MS = 60000`, `FREMD_ABWEICHUNG_S = 5`.
    - `startSekunden(stand, dauer)`
    - `fremdeSekunden(server, zuletztGespeichertSek, lokal)`
    - `class HoerFortschritt(speichern: (f: FortschrittSetzen) => Promise<void>, uhr: () => number, startSekunden?: number)` mit `position(sek, dauer)`, `pause()`, `ende(dauer)` (einziger Weg zu `fertig: true`), `sprung(von, nach)`, `beenden(keepalive = true)`, `standUebernommen(sek)`.
    - Nie `fertig: false`, `locator: null`.
    - Ausdrückliche Sprünge sind online nicht nötig, darum gibt es kein `sprungNr`. Gespeichert wird sofort bei Pause, Sprung und Ende, in der Schutzzeit nie.
  - `schlaftimer.ts`: `SCHLAFTIMER_MINUTEN = [15, 30, 45, 60]`, Modi Minuten und «Kapitelende». Beim Ablauf pausiert er, über die letzten 10 s wird leiser geblendet.
  - `TEMPI = [0.75, 1, 1.25, 1.5, 1.75, 2]` (`playbackRate`, `preservesPitch = true`).
  - `spieler`:
    - `starten(buchId)`. Ist der Fortschritt nicht lesbar, startet die Wiedergabe nicht (wie `StartStand.NichtLesbar`) und es kommt eine Meldung.
    - `abspielen()`. Nach mehr als 60 s Pause wird zuerst `fremdeSekunden` geprüft.
    - `pause()`, `vor30()`, `zurueck30()`, `kapitel(i)`, `suchen(gesamt)`, `tempo(t)`, `schlaftimer(n | 'kapitel' | null)`, `beenden()`.
    - Am Spurende geht es mit der nächsten Spur weiter (`ended` → `src` der nächsten, `play`).
    - Ist die letzte Spur zu Ende, gilt `ende(dauer)`.
  - `mediaSession.ts`: `navigator.mediaSession.metadata` mit Titel, Autor und Cover (`api.coverUrl`). Action-Handler `play`, `pause`, `seekbackward` (30), `seekforward` (30), `seekto`, `previoustrack`/`nexttrack` = Kapitel. `setPositionState` mit Gesamtzeit, nicht Spurzeit.
  - `Hoeren.svelte`: Cover, Titel, Kapitel, Zeitachse über das ganze Buch, «−30 s», ▶/⏸, «+30 s», Tempo-Chips, Schlaftimer-Menü und Kapitel-Liste.

- [ ] **Step 1: Tests schreiben**:
  - `zeitachse.test.ts`:
    - `spurUndOffset`
    - `grenzeGehoertZurNaechstenSpur`
    - `kapitelBeiZeit`
  - `hoerFortschritt.test.ts` (Werte wie in den App-Tests):
    - `startVonVornNurWennFertigAmSchluss`
    - `fremdNurUeber5s`
    - `fremdFertigZaehltNicht`
    - `nieInSchutzzeit`
    - `alle15sWaehrendWiedergabe`
    - `pauseSpeichertSofort`
    - `endeSetztFertig`
    - `sonstFertigNull`
  - `schlaftimer.test.ts`:
    - `minutenPausiert`
    - `kapitelendePausiert`
    - `abbrechen`
  - `spieler.test.ts`:
    - `naechsteSpurAmEnde`
    - `nichtLesbarSpieltNicht`
    - `mediaSessionHandlerGesetzt`
    - `tempoBleibtUeberSpurwechsel`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test` → PASS. Im Prüfserver ein Hörbuch starten, zu einer anderen Seite wechseln, und es läuft weiter. Die Medientasten der Tastatur bzw. von GNOME/niri steuern es. Nach dem Neuladen geht es an der gespeicherten Stelle weiter.
- [ ] **Step 5: Commit**: `git commit -m "Web: Hörbuch-Player mit Kapiteln, Tempo, Schlaftimer und Media Session"`

### Task 19: Abnahme Web gegen echten Server und Handy

Kein neuer Code ausser Fehlerbehebungen. Jede Fehlerbehebung bekommt einen eigenen roten Test und Commit.

- [ ] **Step 1:** `nix build .#server`, dann den Prüfserver aus Task 7 starten (Port 8099, Shelfmark geschlossen).
- [ ] **Step 2 (Controller mit chrome-devtools-MCP):**
  - Prüfen bei 390 px, 1024 px und 1440 px Breite, hell und dunkel: Anmelden, Start, Bibliothek mit Filter, Detail, Suche (Treffer aus der Bibliothek; Quellen zeigen den Hinweis, weil Shelfmark aus ist), Verlauf mit beiden Reitern, Comic (das kleinere CBR: erste Seite schnell, Doppelseite quer), EPUB, PDF, Hörbuch mit Mini-Player.
  - Nicht anklicken: Löschen, «Falsches Buch», Anfordern.
  - Die Konsole zeigt keine CSP-Fehler. Im Netzwerk-Tab gibt es keinen `Authorization`-Header und kein Token, und `document.cookie` ist leer (HttpOnly).
- [ ] **Step 3 (Controller mit Betreiber, nach `nix flake update dogear` + `fr` auf meo):** Abnahme der Spec «Leseposition genau», nur mit «Die Verwandlung»:
  - Erst in Dogear Debug auf dem Handy mitten in einem Absatz stoppen, dann im Web öffnen: Derselbe Absatz steht oben.
  - Dann umgekehrt, im Web an anderer Stelle stoppen und in der App öffnen.
  - Dasselbe für das PDF (Seite) und einen Comic (Seite) und ein Hörbuch (±5 s).
  - Echtes Anfordern im Web macht nur der Betreiber selbst.
- [ ] **Step 4:** Befund kurz in `docs/superpowers/notizen/2026-12-28-teil6-spike.md` unter «Abnahme» nachtragen (ohne Bildschirmfotos). `git commit -m "Teil 6: Abnahme Web notiert"`

### Task 20: Abschluss Teil 6 – Version 0.7.0, README, Lizenzhinweise

**Files:**
- Modify: `build.gradle.kts` (`version = "0.7.0"`), `app/build.gradle.kts` (`versionCode = 7`, `versionName = "0.7.0"`), `nix/server.nix`, `nix/server-jvm.nix`, `nix/web.nix`, `web/package.json` (+ Lock), `README.md`, `README.de.md`, `THIRD_PARTY_NOTICES.md`, `CONTRIBUTING.md` (Web-Entwicklung)
- Create: `web/scripts/lizenzen.mjs` (listet `npm ls --omit=dev --all --json` mit `license` aus jeder `package.json` als Markdown-Tabelle; nur Node-Bordmittel)

- [ ] **Step 1:** `./gradlew :shared:test :server:test :app:testDebugUnitTest` grün; `cd web && npm test && npm run check` grün; `nix build .#server .#web` grün.
- [ ] **Step 2: Versionen** auf 0.7.0 wie unter Files. `grep -rn "0\.6\.0" --include=*.kts --include=*.nix --include=package.json .` findet nichts mehr.
- [ ] **Step 3: THIRD_PARTY_NOTICES**:
  - Neuer Abschnitt «Shipped in the web interface (`nix build .#web`)» mit der Tabelle aus `node web/scripts/lizenzen.mjs`. Er enthält mindestens Svelte (MIT), @readium/navigator, @readium/shared, @readium/navigator-html-injectables, @readium/css (alle BSD-3-Clause), pdfjs-dist (Apache-2.0) und die Material Symbols (Apache-2.0).
  - Der BSD-3-Clause-Text von Readium wird wörtlich übernommen (Copyright-Zeile aus deren `LICENSE`), ebenso Apache-2.0-NOTICE-Dateien, falls vorhanden.
  - Unter «Programs used at runtime» kommt `readium` CLI (BSD-3-Clause) dazu: Der Server startet es lokal, um EPUBs als Readium Web Publication auszuliefern. Es kommt aus nixpkgs, ausserhalb von Nix wird `READIUM` gesetzt.
  - Unter «Test-only» kommen Vitest, @testing-library/svelte, jsdom, svelte-check und TypeScript dazu.
- [ ] **Step 4: README/README.de**:
  - Status «Teil 6: Web-Oberfläche».
  - «How it works» mit Web, Sitzung im Cookie und Readium-CLI.
  - Neue Umgebungsvariablen `DOGEAR_WEB_DIR` und `READIUM`, beide im Nix-Paket vorbelegt.
  - «Web entwickeln»: `nix develop`, `cd web && npm ci && npm run dev` gegen einen lokalen Server auf 8099.
  - Hinweis: Das Web braucht HTTPS oder `localhost` (Cookie `Secure`).
  - Keine Tailnet-Namen, nur `<server>`-Platzhalter.
- [ ] **Step 5: Commit**: `git commit -m "Teil 6 fertig: Web-Oberfläche, Version 0.7.0"`
- [ ] **Step 6 (Controller):** Nicht pushen ohne Entscheid des Betreibers. Release-APK erst nach der Abnahme in Task 19.
