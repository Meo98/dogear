# Liber Teil 7 – Verwaltung in Liber – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Alltägliche Pflege der Bibliothek geht in Liber, in App und Web gleich: Bibliothek scannen, fehlende und doppelte Einträge anzeigen und entfernen (nur den Eintrag, nie Dateien), Titel, Autor, Reihe, Beschreibung und Cover bearbeiten, Metadaten abgleichen («Match», z. B. für Titel aus Dateinamen mit Unterstrichen). Was Liber nicht kann, öffnet ein Knopf direkt in Audiobookshelf.

**Architecture:** Der Liber-Server bekommt unter `/api/verwaltung/` eine dünne, geprüfte Schicht über die ABS-API. Jede Aktion läuft mit dem ABS-Token des Aufrufers (Bearer der App oder Web-Sitzung). Liber prüft die Rechte vorher selbst (saubere Meldung, kein halber Aufruf), ABS prüft sie danach noch einmal. Abgleich-Treffer und ihre Cover-URLs bleiben im Server (Register mit Zufalls-IDs). Clients schicken nie eine URL. App und Web nutzen dieselben Routen und dieselben DTOs aus `shared`.

**Tech Stack:** Wie Teil 6, ohne neue Abhängigkeit. Server: Ktor 3.0.3 (Multipart über `ktor-client-core`). Web: Svelte 5, Vitest. App: Compose, `ActivityResultContracts.PickVisualMedia`, `ImageDecoder` (ab API 28 = minSdk).

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md`, Abschnitt «Verwaltung in Liber (Wunsch des Betreibers, 2026-12-27)» und «Reihenfolge» Punkt 7. KI-Vorlesen (Teil 8) gehört nicht hierher. Vorbild für Verhalten und Texte: Teil 5b (Löschen, «Falsches Buch») in `app/…/detail/` und `web/src/seiten/Detail.svelte`.

## Rulings (Claudes Entscheide nach Recherche vom 2026-12-28 im Quelltext von ABS 2.38.0, vom Betreiber prüfbar)

Quelle: `/nix/store/4fjpx898qw64yhk1pp09r73zmlamsgwk-audiobookshelf-2.38.0/lib/node_modules/audiobookshelf/dist-server/server/` (`routers/ApiRouter.js`, `controllers/LibraryController.js`, `controllers/LibraryItemController.js`, `controllers/SearchController.js`, `models/User.js`, `managers/CoverManager.js`, `scanner/Scanner.js`).

1. **Rechte kommen aus ABS, je Aufruf aus dem Token des Aufrufers.**
   - `POST /api/authorize` liefert `user.type`, `user.permissions` (`update`, `delete`, `upload`, …), `user.isActive` und `serverSettings.storeCoverWithItem` in einer Antwort.
   - Abbildung: `admin = type in {root, admin}`, `aendern = permissions.update && isActive`, `loeschen = permissions.delete && isActive`, `hochladen = permissions.upload && isActive`.
   - Was ABS verlangt:
     - Scan (`POST /api/libraries/:id/scan`) und Sammel-Entfernen (`DELETE /api/libraries/:id/issues`) brauchen `isAdminOrUp`.
     - Jedes `PATCH`/`POST` auf `/api/items/:id/…` braucht `canUpdate`, jedes `DELETE` `canDelete` (`LibraryItemController.middleware`).
     - Cover hochladen und Cover per `url` brauchen zusätzlich `canUpload` (`requireUploadPermission`, `uploadCover`).
     - Dazu kommt immer der Bibliothekszugriff (`checkCanAccessLibrary(Item)`).
   - Liber cacht die Rechte 60 s je Token. ABS bleibt die letzte Instanz: Ein 403 von ABS wird zu 403 «Keine Berechtigung».
   - **Der Admin-Schlüssel wird in Teil 7 nie benutzt.** Er bleibt allein für den bestehenden Scan nach einer Anfrage (`Abgleich`). Befund: Auf meo ist `ABS_ADMIN_TOKEN_FILE` heute gar nicht gesetzt (`modules/meo/liber.nix`). In `/var/lib/medien-geheimnisse` liegen nur SABnzbd-, Eweka- und Shelfmark-Schlüssel, kein ABS-Token.
   - Ohne Rechte blendet die Oberfläche die Funktion aus. Der Server antwortet trotzdem 403, falls sie jemand direkt aufruft.
2. **Entfernen heisst immer `DELETE /api/items/:id` ohne `hard`.** ABS löscht dann nur den Datenbankeintrag (`handleDeleteLibraryItem`), `fs.remove` läuft nur bei `hard=1`.
   - Das Sammel-Endpunkt `/issues` nutzt Liber nicht, weil es nur für Admins geht und blind alles entfernt. Liber entfernt Eintrag für Eintrag und prüft direkt vorher frisch bei ABS, ob der Grund noch gilt (409 sonst).
   - Folge, die die Oberfläche sagt: Liegen die Dateien noch im Bibliotheksordner, legt der nächste Scan den Eintrag neu an. Bei echten Doppelten (beide Dateien da) hilft darum nur «Aus Bibliothek löschen» (Teil 5b, mit Dateien) auf der Detailseite. Das bleibt unverändert, wird aber neu nur Konten mit `loeschen` angezeigt.
3. **Fehlend** heisst `isMissing || isInvalid` (Felder in `toOldJSONMinified`, also schon in der Item-Liste).
4. **Doppelt: ABS erkennt keine Doppelten** (kein Code dafür in 2.38.0). Liber-Regel in `verwaltung/Regeln.kt`:
   - Schlüssel A ist `normalisiert(anzeigeTitel(title)) | normalisiert(authorName ?: "") | Format` (Format wie `zuKurz`). Er gilt nur bei einem normalisierten Titel ab 2 Zeichen.
   - Schlüssel B ist die ISBN (nur Ziffern und X, Länge 10 oder 13) mit dem Format.
   - Items mit einem gemeinsamen Schlüssel kommen in dieselbe Gruppe (Union-Find). Es zählen nur Gruppen ab 2.
   - Buch und Hörbuch desselben Titels sind **keine** Doppelten, ebenso EPUB und PDF. Ein Eintrag ohne Autor trifft nur Einträge ohne Autor.
5. **Titel aus Dateinamen** (`siehtWieDateinameAus`):
   - Der rohe Titel hat `_` und kein Leerzeichen, oder
   - er endet auf eine Buch-/Audio-Endung (`.epub .pdf .cbr .cbz .mp3 .m4b .m4a`), oder
   - er hat kein Leerzeichen und mindestens zwei Trenner aus `_.-` («Kafka-Der-Process»).
   - Abgleichen sucht mit `anzeigeTitel` (Unterstriche zu Leerzeichen), denn ABS sucht sonst mit dem rohen Titel (`quickMatchLibraryItem`: `options.title || media.title`).
6. **Abgleich = suchen, wählen, übernehmen, nie blind.**
   - `POST /api/items/:id/match` übernimmt ungefragt den ersten Treffer (`results[0]`) und wird darum nicht benutzt. Auch kein Sammel-Abgleich (`matchall`).
   - Liber sucht über `GET /api/search/books?provider=&title=&author=` (ABS-eigene Anbieter, ABS fragt sie an).
   - Anbieter-Liste fest in `shared`: `google`, `openlibrary`, `audible.de`, `itunes`. Vorgabe ist `audible.de` für Hörbücher, sonst `google`.
   - Der Benutzer wählt einen Treffer und die Felder (Titel, Autor, Reihe, Beschreibung, Cover). Der Server baut den `PATCH /api/items/:id/media` allein aus dem gespeicherten Treffer.
7. **Kein SSRF.** Liber nimmt nie eine URL vom Client an.
   - Treffer liegen im `TrefferRegister`:
     - ID aus 16 Zufallsbytes (base64url).
     - Gebunden an ABS-Benutzer und Buch.
     - 30 min gültig, höchstens 200 je Benutzer.
   - Das Cover eines Treffers setzt ABS selbst über `url` im Media-PATCH. ABS lädt es mit seinem `ssrf-req-filter`, nur `image/*` ohne SVG.
   - Die Vorschau holt Liber selbst, aber nur von einer festen Host-Liste der ABS-Anbieter:
     - `books.google.com`, `books.googleusercontent.com`, `covers.openlibrary.org`, `archive.org` und `*.us.archive.org` (Weiterleitung von Open Library), `m.media-amazon.com`, `*.mzstatic.com`.
     - Nur `https` auf Port 443.
     - Höchstens 3 Weiterleitungen, jede neu geprüft.
     - Nur `image/*` ohne SVG, höchstens 5 MiB, 10 s Zeitlimit.
   - Andere Hosts zeigen «Keine Vorschau». Übernehmen geht trotzdem, dann lädt ABS.
8. **Cover-Upload:**
   - `PUT` mit rohem Bild im Body (kein Multipart vom Client) und `Content-Length` Pflicht.
   - Höchstens 10 MiB, sonst 413. Gezählt wird auch beim Lesen, nicht nur der Header.
   - Typ nach Magic Bytes (JPEG `FF D8 FF`, PNG `89 50 4E 47 0D 0A 1A 0A`, WebP `RIFF….WEBP`), sonst 415. ABS kennt nur `png jpg jpeg webp` (`globals.SupportedImageTypes`) und hat selbst kein Grössenlimit.
   - Weiter an ABS als Multipart-Feld `cover` mit dem Dateinamen `cover.<ext>`.
   - Die App wandelt andere Formate (HEIC vom Handy) und Bilder über 10 MiB vorher in JPEG um, längste Kante höchstens 2000 px. Das Web lehnt sie mit Meldung ab.
9. **Cover nur, wenn ABS sie nicht im Buchordner speichert.**
   - Bei `storeCoverWithItem = true` schreibt ABS `cover.<ext>` in den Buchordner unter `/srv/medien`. `removeOldCovers` löscht dort dann `cover.*` mit anderer Endung, also Dateien des Buchs.
   - Liber bietet dann weder Upload noch Treffer-Cover an (409 «Cover liegen in ABS im Buchordner – bitte in Audiobookshelf ändern»), nur den ABS-Knopf.
   - Bei `false` (ABS-Vorgabe) liegen Cover unter ABS' `/metadata/items/<id>/`.
   - Metadaten-Änderungen schreiben bei `storeMetadataWithItem` eine `metadata.json` in den Buchordner (`saveMetadataFile`). Das ist ein Schreiben, kein Löschen, und bleibt erlaubt.
10. **Bearbeiten:**
    - Felder: Titel (roh), Autoren (Liste, im Formular durch Komma getrennt), Reihe, Nummer und Beschreibung.
    - Der Server schickt nur Felder, die sich vom aktuellen ABS-Stand unterscheiden.
    - Beschreibung:
      - ABS speichert HTML, Liber zeigt Text. Eine unveränderte Beschreibung (gleich `descriptionPlain`) wird nicht geschickt, so bleibt das ABS-HTML erhalten.
      - Eine geänderte geht als maskierter Text mit `<br>` statt Zeilenumbruch an ABS.
    - Reihe: ABS-Bücher können mehrere Reihen haben. Liber ändert nur die erste und schickt die übrigen unverändert mit (`metadata.series` ersetzt sonst alle).
    - Gleichzeitige Änderung: Jede Änderung trägt `stand` (ABS-`updatedAt` beim Laden). Weicht er ab, kommt 409 «Inzwischen geändert – bitte neu laden».
11. **Scan:**
    - Liber stösst `POST /api/libraries/:id/scan` für jede Buch-Bibliothek an, mit dem Token des Admins, der den Knopf drückt (`AbsClient.scan`, Parameter umbenannt).
    - ABS antwortet sofort 200 und scannt im Hintergrund. Liber antwortet 202, die Oberfläche sagt «Scan gestartet – neue und fehlende Bücher erscheinen nach einigen Minuten.».
    - Ein zweiter Scan während des ersten ist harmlos (`isLibraryScanning`).
12. **Ausweichweg «In Audiobookshelf öffnen»:**
    - ABS-Web ist heute vom Handy erreichbar: tailscale serve `https://<host>:8922` → `127.0.0.1:13378`. Gemessen am 2026-12-28: `/audiobookshelf/item/x` antwortet 200 (SPA). Das nixpkgs-Paket setzt `ROUTER_BASE_PATH=/audiobookshelf`.
    - Neue Einstellung `ABS_WEB_URL` (z. B. `https://<host>:8922/audiobookshelf`). Nicht gesetzt heisst kein Knopf.
    - Ziele: Buch `"$absWebUrl/item/<id>"`, Bibliothek und Scan-Einstellungen `"$absWebUrl/config/libraries"`.
    - Android: Zuerst `ACTION_VIEW` mit der URL und `setPackage("com.audiobookshelf.app")`, falls die ABS-App installiert ist und die URL annimmt (`resolveActivity`). Sonst `ACTION_VIEW` ohne Paket (Browser).
    - Ob die ABS-App solche Links annimmt, prüft Task 15 am Handy. Wenn nicht, öffnet immer der Browser die genaue Stelle. Ein reiner App-Start ohne Ziel wäre kein Ausweichweg «an der passenden Stelle».
13. **Kein Live-Risiko:**
    - Alle Tests laufen mit MockEngine bzw. gemocktem `fetch`.
    - Neue Einstellung `VERWALTUNG_NUR_LESEN=1`: Alle ändernden Verwaltungsrouten antworten 503 «Prüfmodus: nur lesen», ohne ABS aufzurufen. Der lokale Prüfserver gegen das echte ABS läuft nur so.
    - Gegen die echte Bibliothek laufen höchstens lesende Aufrufe (Rechte, Übersicht, Metadaten lesen, Treffer suchen, Vorschau).
    - Kein Scan, kein Entfernen, kein Abgleich, kein Bearbeiten, kein Cover durch Claude. Das macht nur der Betreiber selbst nach dem Ausrollen.

## Global Constraints

- Alles aus Teil 1–6 gilt weiter:
  - ABS ist Quelle der Wahrheit.
  - Das Repo ist öffentlich (keine Tailnet-Namen, Tokens oder persönlichen Daten, nur `<host>`).
  - Oberfläche und Kommentare sind deutsch.
  - Das Web ruft nur `/api/…` auf, ohne `{@html}`.
  - Für Cookie-Mutationen gilt `X-Liber-Web: 1` (CsrfSchutz).
- Alle neuen Routen liegen unter `/api/verwaltung/`, Buch-IDs werden mit `BuchIdPruefen` geprüft (aus `Routen.kt`, wird `internal`).
- Feste Fehlertexte (als `Fehler(meldung)`):
  - `KEINE_BERECHTIGUNG = "Keine Berechtigung"` (403)
  - `"Inzwischen geändert – bitte neu laden"` (409)
  - `"Eintrag hat sich geändert – Liste neu laden"` (409)
  - `"Cover zu gross (höchstens 10 MB)"` (413)
  - `"Nur JPEG, PNG oder WebP"` (415)
  - `"Cover liegen in ABS im Buchordner – bitte in Audiobookshelf ändern"` (409)
  - `"Treffer abgelaufen – bitte neu suchen"` (404)
  - `"Prüfmodus: nur lesen"` (503)
  - `"Ungültig: <feld>"` (400)
- Eingabegrenzen:
  - `titel`: 1–300 Zeichen nach `trim`, mindestens ein Buchstabe oder eine Ziffer.
  - `autoren`: höchstens 10, je 1–200.
  - `reihe`: höchstens 200.
  - `reihenNummer`: höchstens 20, Muster `[0-9A-Za-z.,-]*`.
  - `beschreibung`: höchstens 20 000.
  - Steuerzeichen sind verboten, ausser `\n` und `\t` in der Beschreibung.
  - Suchtext `titel`/`autor`: je höchstens 300.
  - `anbieter` muss aus `METADATEN_ANBIETER` sein.
- Oberflächentexte (App und Web gleich):
  - Konto-Menü «Verwaltung».
  - Seite «Verwaltung» mit den Abschnitten:
    - «Bibliothek scannen» mit dem Knopf «Jetzt scannen».
    - «Fehlende Einträge», leer: «Keine fehlenden Einträge».
    - «Doppelte Einträge», leer: «Keine doppelten Einträge».
    - «Titel aus Dateinamen», leer: «Alle Titel sehen gut aus».
    - Knopf «In Audiobookshelf öffnen».
  - Entfernen-Dialog:
    - Titel «Eintrag entfernen?».
    - Text «Nur der Eintrag in der Bibliothek wird entfernt, die Dateien bleiben. Liegen sie noch im Bibliotheksordner, erscheint der Eintrag beim nächsten Scan wieder.».
    - Knöpfe «Eintrag entfernen» / «Abbrechen».
  - Detail-Menü neu: «Bearbeiten», «Metadaten abgleichen», «Cover ändern», «In Audiobookshelf öffnen».
  - Formular:
    - Felder «Titel», «Autor» (Hilfetext «Mehrere mit Komma trennen»), «Reihe», «Nr.», «Beschreibung».
    - Knöpfe «Speichern» / «Abbrechen».
  - Abgleich:
    - Felder «Titel», «Autor» und Knopf «Suchen».
    - Chips «Google Books», «Open Library», «Audible.de», «iTunes».
    - Je Treffer Häkchen «Titel», «Autor», «Reihe», «Beschreibung», «Cover» und der Knopf «Übernehmen».
    - Leer: «Keine Treffer». Ohne Vorschaubild: «Keine Vorschau».
- Sichtbarkeit:
  - «Verwaltung» erscheint bei `admin || aendern || loeschen`.
  - «Jetzt scannen» bei `admin`.
  - «Eintrag entfernen» und «Aus Bibliothek löschen» bei `loeschen`.
  - «Bearbeiten» und «Metadaten abgleichen» bei `aendern`.
  - «Cover ändern» bei `aendern && hochladen && !coverImBuchordner`.
  - «In Audiobookshelf öffnen» bei `absWebUrl != null`.
  - Häkchen «Cover» im Abgleich nur bei `hochladen && !coverImBuchordner`.
- Gerätetests macht nur der Controller mit dem Betreiber, mit «Liber Debug» (`app.liber.debug`). Die Release-App wird nie angefasst.
- Version am Schluss:
  - App: `versionCode = 9`, `versionName = "0.8.0"`.
  - Server und Web: `0.8.0` an denselben Stellen wie in Teil 6.

## Review Focus

1. **Doppelter Eintrag entfernt, Dateien noch da.** Der Eintrag kommt beim nächsten Scan zurück. Der Dialog muss das vorher sagen. Der Server entfernt nur, wenn der Eintrag frisch geprüft noch in einer Doppel-Gruppe steht.
   - Test: Task 4 `doppeltEntfernenNurWennNochDoppelt`; Task 9 `entfernenDialogNenntScan`.
2. **Gleichzeitig in ABS oder auf dem anderen Gerät geändert.** Speichern darf den neueren Stand nicht still überschreiben. Es kommt 409 mit «Inzwischen geändert – bitte neu laden», das Formular bleibt gefüllt.
   - Test: Task 5 `alterStand409OhnePatch`; Task 10 `konfliktBehaeltEingaben`.
3. **Rechte in ABS entzogen, während die Seite offen ist.** ABS antwortet 403. Liber zeigt «Keine Berechtigung», lädt die Rechte neu und blendet die Knöpfe aus. Es gibt keinen 502 «Audiobookshelf antwortet nicht».
   - Test: Task 2 `absVerweigert403WirdKeineBerechtigung`; Task 9 `nach403RechteNeu`.
4. **Falsches oder riesiges Cover** (50-MB-Foto, umbenanntes SVG, HEIC vom Handy, falscher `Content-Length`). Abgelehnt mit 413/415, bevor ABS etwas sieht. Die App wandelt HEIC und Übergrösse in JPEG um.
   - Test: Task 6 `zuGross413OhneAbs`, `laengeGelogen413`, `svgAlsJpeg415`; Task 14 `heicWirdUmgewandelt`.
5. **Treffer abgelaufen, von einem anderen Benutzer oder für ein anderes Buch.** Übernehmen und Vorschau antworten 404 «Treffer abgelaufen – bitte neu suchen». Kein PATCH und kein Abruf.
   - Test: Task 7 `fremderOderAbgelaufenerTreffer404`; Task 8 `vorschauFremderTreffer404`.

---

### Task 1: Shared – DTOs der Verwaltung und Vertrag mit dem Web

**Files:**
- Create: `shared/src/main/kotlin/app/liber/shared/Verwaltung.kt`
- Modify: `server/src/test/kotlin/app/liber/server/web/VertragTest.kt` (neue Einträge), `web/src/lib/api/modelle.ts`, `web/src/lib/api/vertrag.test.ts`
- Create (vom VertragTest erzeugt): `web/test/vertrag/VerwaltungsRechte.json`, `VerwaltungUebersicht.json`, `MetadatenStand.json`, `MetadatenAendern.json`, `Treffer.json`, `TrefferUebernehmen.json`

**Interfaces:**
- Produces (`app.liber.shared`, alle `@Serializable`):
  - `data class VerwaltungsRechte(val admin: Boolean, val aendern: Boolean, val loeschen: Boolean, val hochladen: Boolean, val coverImBuchordner: Boolean, val absWebUrl: String?)` mit `companion object { val KEINE = VerwaltungsRechte(false, false, false, false, false, null) }`
  - `data class VerwaltungsEintrag(val buch: BuchKurz, val pfad: String, val fehlt: Boolean, val ungueltig: Boolean)`. `pfad` ist ABS-`relPath`.
  - `data class VerwaltungUebersicht(val fehlend: List<VerwaltungsEintrag>, val doppelt: List<List<VerwaltungsEintrag>>, val dateinamenTitel: List<VerwaltungsEintrag>)`
  - `enum class EntfernGrund { FEHLT, DOPPELT }`
  - `data class MetadatenStand(val buchId: String, val titel: String, val autoren: List<String>, val reihe: String?, val reihenNummer: String?, val beschreibung: String?, val stand: Long)`
  - `data class MetadatenAendern(val titel: String, val autoren: List<String>, val reihe: String?, val reihenNummer: String?, val beschreibung: String?, val stand: Long)`
  - `data class Treffer(val trefferId: String, val anbieter: String, val titel: String, val untertitel: String?, val autoren: String?, val jahr: String?, val reihe: String?, val reihenNummer: String?, val beschreibung: String?, val hatCover: Boolean)`
  - `enum class TrefferFeld { TITEL, AUTOREN, REIHE, BESCHREIBUNG, COVER }`
  - `data class TrefferUebernehmen(val trefferId: String, val felder: List<TrefferFeld>, val stand: Long)`
  - `val METADATEN_ANBIETER: List<String> = listOf("google", "openlibrary", "audible.de", "itunes")`
- Produces (web `modelle.ts`): gleichnamige Typen, `EntfernGrund = 'FEHLT' | 'DOPPELT'`, `TrefferFeld` als String-Union, `METADATEN_ANBIETER` als `const`-Array und `ANBIETER_NAME: Record<string, string>` mit den Chip-Texten aus den Global Constraints.

- [ ] **Step 1: Tests schreiben**: Je DTO ein Beispiel in `VertragTest.alleDtosWieImWeb` (`eintrag("VerwaltungsRechte", …)` usw.). In `vertrag.test.ts` je einen Wächter (`objekt<M.VerwaltungsRechte>({ … })`, `liste(liste(VerwaltungsEintrag))` für `doppelt`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*VertragTest*'` → FAIL (Typen fehlen).
- [ ] **Step 3: Umsetzen**: DTOs wie unter Interfaces, dann `modelle.ts`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test --tests '*VertragTest*'` → PASS, dann `cd web && npm test -- vertrag && npm run check` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Shared: DTOs für die Verwaltung, Vertrag mit dem Web"`

### Task 2: Server – Rechte, Einstellungen, 403 von ABS

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/verwaltung/AbsVerwaltung.kt`, `…/verwaltung/VerwaltungRouten.kt`
- Modify:
  - `…/abs/AbsClient.kt`: `HttpResponse.geprueft()` wird top-level `internal suspend fun`; `scan(adminToken)` wird zu `scan(token)` (nur der Name des Parameters).
  - `…/abs/AbsDto.kt`
  - `…/Einstellungen.kt`
  - `…/Routen.kt`: `BuchIdPruefen`, `ApplicationCall.token()`, `nichtAngemeldet()` und `nachAbsLoeschung` werden `internal`; `verwaltungRouten(…)` wird in `route("/api")` vor der Fang-Route eingehängt; in StatusPages kommt `403 -> Forbidden Fehler(KEINE_BERECHTIGUNG)` dazu.
  - `…/Main.kt`
- Test: `server/src/test/kotlin/app/liber/server/verwaltung/VerwaltungTestHilfe.kt` (eigenes `mitAbs` wie in `RoutenTest`, mit `VerwaltungRouten` und frei wählbaren `Einstellungen`), `…/verwaltung/RechteTest.kt`, `server/src/test/resources/abs/authorize-admin.json`, `authorize-leser.json`, `EinstellungenTest.kt` (erweitert)

**Interfaces:**
- Produces:
  - `Einstellungen.absWebUrl: String?` aus `ABS_WEB_URL`:
    - Nur absolute `https://`-URLs, oder `http://` nur bei Host `localhost`/`127.0.0.1`.
    - Ohne Query und Fragment, abschliessendes `/` wird entfernt.
    - Ungültig heisst `null`, mit einer Warnung im Log.
  - `Einstellungen.verwaltungNurLesen: Boolean` aus `VERWALTUNG_NUR_LESEN == "1"`.
  - `AbsAuthorize`-DTOs in `AbsDto.kt`:
    - `user { id, type, isActive, permissions { update, delete, upload } }`
    - `serverSettings { storeCoverWithItem }`
    - Alles mit Vorgabewert `false`.
  - `class AbsVerwaltung(basisUrl: String, http: HttpClient)` mit `suspend fun rechte(token: String): AbsRechte` (`POST /api/authorize`). `data class AbsRechte(val benutzerId: String, val admin: Boolean, val aendern: Boolean, val loeschen: Boolean, val hochladen: Boolean, val coverImBuchordner: Boolean)`.
  - `class RechteCache(abs: AbsVerwaltung, dauerMs: Long = 60_000, uhr: () -> Long)` mit:
    - `suspend fun von(token): AbsRechte`
    - `fun vergessen(token)`, aufgerufen bei jedem 403 von ABS in einer Verwaltungsroute.
  - `fun Route.verwaltungRouten(abs: AbsClient, verwaltung: AbsVerwaltung, rechte: RechteCache, einst: Einstellungen, anfragenDb: AnfrageDb?, vorschlaege: VorschlagDienst?)`. In diesem Task nur `GET /api/verwaltung/rechte` → `VerwaltungsRechte` (mit `absWebUrl` aus den Einstellungen).
  - Hilfen für spätere Tasks in `VerwaltungRouten.kt`:
    - `suspend fun ApplicationCall.mitRecht(pruefen: (AbsRechte) -> Boolean): Pair<String, AbsRechte>?`. Sie antwortet selbst mit 401 bzw. 403 und gibt dann null.
    - `suspend fun ApplicationCall.nurLesenGesperrt(einst): Boolean`. Sie antwortet 503 «Prüfmodus: nur lesen».

- [ ] **Step 1: Tests schreiben**:
  - `RechteTest`:
    - `adminHatAlles`
    - `leserHatNichts`: ABS-`type: "user"`, alle `permissions` false → `VerwaltungsRechte.KEINE` mit `absWebUrl`.
    - `inaktivHatNichts`
    - `coverImBuchordnerAusServerSettings`
    - `ohneTokenIst401`
    - `rechteWerden60sGecacht`: Die Uhr wird gesteuert, das ist der zweite `authorize`-Aufruf erst nach 60 s.
    - `absVerweigert403WirdKeineBerechtigung`: Eine bestehende Route (`GET /api/buch/x`), ABS antwortet 403 → 403 `{"meldung":"Keine Berechtigung"…}`, nicht 502.
    - `nieAdminToken`: Die Test-App bekommt `Abgleich(…, adminToken = "ADMIN")`; über alle Verwaltungsaufrufe sieht MockEngine nie `Bearer ADMIN`.
  - `EinstellungenTest`:
    - `absWebUrlNurHttpsOhneQuery`
    - `absWebUrlLocalhostHttpErlaubt`
    - `nurLesenAusUmgebung`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*verwaltung*' --tests '*EinstellungenTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces. In `Main.kt` werden `AbsVerwaltung(einst.absUrl, http)` und `RechteCache` angelegt und an `liber(…)` gegeben (neuer Parameter mit Vorgabe `null`; ohne ihn antwortet `/api/verwaltung/*` mit 503).
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS. Bestehende Tests, die bei einem ABS-403 einen 502 erwarten, werden auf 403 angepasst und im Commit genannt.
- [ ] **Step 5: Commit**: `git commit -m "Server: Verwaltungsrechte aus ABS, ABS_WEB_URL, Prüfmodus, 403 statt 502"`

### Task 3: Server – Regeln und Übersicht (fehlend, doppelt, Titel aus Dateinamen)

**Files:**
- Create: `server/src/main/kotlin/app/liber/server/verwaltung/Regeln.kt`
- Modify: `…/abs/AbsDto.kt` (`AbsItem` bekommt `libraryId: String = ""`, `relPath: String = ""`, `isMissing: Boolean = false`, `isInvalid: Boolean = false`, `updatedAt: Long = 0`; `AbsMetadaten` bekommt `isbn: String? = null`), `…/verwaltung/VerwaltungRouten.kt`
- Test: `…/verwaltung/RegelnTest.kt`, `…/verwaltung/UebersichtTest.kt`, `server/src/test/resources/abs/items-verwaltung.json` (ausgedacht, ohne echte Pfade)

**Interfaces:**
- Produces (`Regeln.kt`, alle `internal`):
  - `fun fehlend(items: List<AbsItem>): List<AbsItem>` = `isMissing || isInvalid`, nach Titel sortiert.
  - `fun doppelteGruppen(items: List<AbsItem>): List<List<AbsItem>>`: Ruling 4. Innerhalb der Gruppe nach `addedAt` aufsteigend, die Gruppen nach dem Titel des ersten Eintrags.
  - `fun siehtWieDateinameAus(titel: String): Boolean`: Ruling 5.
  - `fun AbsItem.zuEintrag(): VerwaltungsEintrag` (über `zuKurz(null)`).
- Route: `GET /api/verwaltung/uebersicht` → `VerwaltungUebersicht` aus `abs.itemsRoh(token)`. Recht: `admin || aendern || loeschen`, sonst 403.

- [ ] **Step 1: Tests schreiben**:
  - `RegelnTest`:
    - `fehlendUndUngueltig`
    - `gleicherTitelAutorFormatIstDoppelt`
    - `unterstrichUndLeerzeichenGleich`: «Die_Verwandlung» und «Die Verwandlung», gleicher Autor.
    - `grossKleinUndSatzzeichenEgal`
    - `buchUndHoerbuchNichtDoppelt`
    - `epubUndPdfNichtDoppelt`
    - `ohneAutorTrifftNurOhneAutor`
    - `gleicheIsbnAndererTitelDoppelt`
    - `transitivUeberIsbnUndTitel`: A~B über den Titel, B~C über die ISBN, ergibt eine Gruppe aus 3.
    - `kurzerTitelZaehltNicht`: Titel «X».
    - `dateinameUnterstrich`
    - `dateinameEndung`
    - `dateinameZweiTrenner`
    - `echterTitelMitBindestrichNicht`: «Jean-Paul» hat nur einen Trenner, «Der Process» hat ein Leerzeichen.
  - `UebersichtTest`:
    - `uebersichtFuerAdmin`
    - `uebersichtOhneRecht403OhneItemAbruf`: MockEngine zählt, dass kein `/items` abgerufen wird.
    - `pfadIstRelPath`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*RegelnTest*' --tests '*UebersichtTest*'` → FAIL.
- [ ] **Step 3: Umsetzen**: `normalisiert` und `anzeigeTitel` wiederverwenden. ISBN: `filter { it.isDigit() || it == 'X' || it == 'x' }.uppercase()`, Länge 10 oder 13.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Übersicht fehlender und doppelter Einträge, Titel aus Dateinamen"`

### Task 4: Server – Scan und Eintrag entfernen (ohne Dateien)

**Files:**
- Modify: `…/verwaltung/AbsVerwaltung.kt`, `…/verwaltung/VerwaltungRouten.kt`
- Test: `…/verwaltung/EntfernenTest.kt`, `…/verwaltung/ScanTest.kt`

**Interfaces:**
- Produces:
  - `AbsVerwaltung.item(token, id): AbsItem` (`GET /api/items/{id}?expanded=1`).
  - `AbsVerwaltung.eintragEntfernen(token, id)` = `DELETE /api/items/{id}` **ohne** Query-Parameter.
  - `POST /api/verwaltung/scan`: Recht `admin`, dann `abs.scan(token)` und 202 ohne Body.
  - `DELETE /api/verwaltung/eintrag/{id}?grund=fehlt|doppelt`:
    - Recht `loeschen`, `grund` fehlt oder ist unbekannt → 400 `Ungültig: grund`.
    - Frisch prüfen:
      - `FEHLT`: `item(token,id)` muss `isMissing || isInvalid` sein.
      - `DOPPELT`: `id` muss in `doppelteGruppen(abs.itemsRoh(token))` stehen.
    - Gilt der Grund nicht mehr → 409 «Eintrag hat sich geändert – Liste neu laden», ohne DELETE.
    - Danach `eintragEntfernen` und, in `nachAbsLoeschung("Eintrag entfernen")`, `anfragenDb?.buchGeloescht(ich.id, id, GELOESCHT_MELDUNG)` und `vorschlaege?.veraltet(ich.id)`. Antwort 204.
  - Beide Routen sind im Prüfmodus mit 503 gesperrt (vor jedem ABS-Aufruf ausser den Rechten).

- [ ] **Step 1: Tests schreiben**:
  - `EntfernenTest`:
    - `fehlendEntfernenOhneHard`: MockEngine sieht `DELETE /api/items/li_1` mit `req.url.parameters.isEmpty()`.
    - `doppeltEntfernenNurWennNochDoppelt`: Der zweite Eintrag der Gruppe ist inzwischen weg → 409, kein DELETE.
    - `nichtMehrFehlend409`
    - `ohneLoeschrecht403OhneAbs`
    - `absVerweigert403`: ABS-DELETE antwortet 403 → 403 und `RechteCache.vergessen`.
    - `unbekannterGrund400`
    - `nurLesen503OhneDelete`
    - `anfrageWirdNachgefuehrt`
  - `ScanTest`:
    - `scanAlleBuchbibliothekenMitEigenemToken`: zwei Bibliotheken, eine davon Podcast → genau ein `POST …/scan` mit `Bearer TOKEN`.
    - `scanOhneAdmin403OhneAbs`
    - `nurLesen503OhneScan`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*EntfernenTest*' --tests '*ScanTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Bibliothek scannen und Einträge ohne Dateien entfernen"`

### Task 5: Server – Metadaten lesen und ändern

**Files:**
- Modify: `…/verwaltung/AbsVerwaltung.kt`, `…/verwaltung/Regeln.kt`, `…/verwaltung/VerwaltungRouten.kt`, `…/abs/AbsDto.kt` (`AbsMetadaten` bekommt `authors: List<AbsName> = emptyList()` und `series: List<AbsReihe> = emptyList()`; `AbsName(val name: String)`, `AbsReihe(val name: String, val sequence: String? = null)`)
- Test: `…/verwaltung/MetadatenTest.kt`, `…/verwaltung/RegelnTest.kt` (erweitert), `server/src/test/resources/abs/item-expanded-reihen.json`

**Interfaces:**
- Produces:
  - `internal fun metadatenPruefen(m: MetadatenAendern): String?`: Der Name des ersten ungültigen Felds (`titel`, `autoren`, `reihe`, `reihenNummer`, `beschreibung`) oder null, mit den Grenzen aus den Global Constraints.
  - `internal fun beschreibungAlsHtml(text: String): String`: `& < > "` maskieren, `\r?\n` → `<br>`.
  - `internal fun mediaPatch(alt: AbsItem, neu: MetadatenAendern): JsonObject?` (null = nichts geändert). Der `{"metadata":{…}}` enthält nur geänderte Felder, `authors` als `[{name}]`, und `series` mit der ersten Reihe ersetzt und den übrigen unverändert (Ruling 10).
  - `AbsVerwaltung.mediaSetzen(token, id, patch: JsonObject)` = `PATCH /api/items/{id}/media`.
  - `GET /api/verwaltung/buch/{id}/metadaten` → `MetadatenStand`:
    - `titel` ist roh.
    - `beschreibung` ist `descriptionPlain ?: description`.
    - `stand` ist `updatedAt`.
    - Recht: `aendern`.
  - `PUT /api/verwaltung/buch/{id}/metadaten` (`MetadatenAendern`):
    - Ablauf: Recht `aendern`, dann Prüfmodus, dann `metadatenPruefen` (400).
    - Danach frisch `item`. Ist `stand != updatedAt`, kommt 409 «Inzwischen geändert – bitte neu laden».
    - Ist `mediaPatch` null, geht kein PATCH an ABS.
    - Antwort: der neue `MetadatenStand` (frisch geholt).

- [ ] **Step 1: Tests schreiben**:
  - `RegelnTest`:
    - `pruefenTitelLeer`
    - `pruefenTitelNurSatzzeichen`
    - `pruefenZuVieleAutoren`
    - `pruefenNummerMuster`
    - `pruefenSteuerzeichen`
    - `beschreibungMaskiert`: `"<b>x</b>\nZeile"` → `"&lt;b&gt;x&lt;/b&gt;<br>Zeile"`.
    - `patchNurGeaendertes`
    - `unveraenderteBeschreibungNichtGeschickt`
    - `zweiteReiheBleibt`
    - `reiheLeerEntferntNurErste`
  - `MetadatenTest`:
    - `lesenLiefertRohtitelUndStand`
    - `speichernSchicktPatch`
    - `alterStand409OhnePatch`
    - `ungueltig400OhneAbs`
    - `ohneAenderrecht403`
    - `nichtsGeaendertKeinPatch`
    - `nurLesen503OhnePatch`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*MetadatenTest*' --tests '*RegelnTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Titel, Autor, Reihe und Beschreibung bearbeiten"`

### Task 6: Server – Cover hochladen

**Files:**
- Modify: `…/verwaltung/AbsVerwaltung.kt`, `…/verwaltung/Regeln.kt`, `…/verwaltung/VerwaltungRouten.kt`
- Test: `…/verwaltung/CoverTest.kt`

**Interfaces:**
- Produces:
  - `internal fun bildEndung(kopf: ByteArray): String?` → `"jpg" | "png" | "webp" | null` (Magic Bytes, Ruling 8).
  - `const val MAX_COVER_BYTES = 10L * 1024 * 1024`
  - `AbsVerwaltung.coverHochladen(token, id, bytes: ByteArray, endung: String)` = `POST /api/items/{id}/cover` als `MultiPartFormDataContent(formData { append("cover", bytes, Headers.build { ContentDisposition "filename=cover.<endung>"; ContentType image/… }) })`.
  - `PUT /api/verwaltung/buch/{id}/cover`, roher Body. Ablauf:
    1. Recht `aendern && hochladen`, sonst 403.
    2. Prüfmodus.
    3. `coverImBuchordner` → 409.
    4. Ohne `Content-Length` 411, über `MAX_COVER_BYTES` 413.
    5. Den Body höchstens `MAX_COVER_BYTES + 1` Bytes weit lesen. Mehr ergibt 413.
    6. `bildEndung` null → 415.
    7. Weiter an ABS, dann 204.

- [ ] **Step 1: Tests schreiben**:
  - `jpegPngWebpErkannt`
  - `zuGross413OhneAbs`
  - `laengeGelogen413`: Header 100, Body 11 MiB.
  - `ohneLaenge411`
  - `svgAlsJpeg415`: `<svg …>` mit `Content-Type: image/jpeg`.
  - `multipartAnAbs`: Feld `cover`, Dateiname `cover.png`, Bytes identisch.
  - `ohneUploadrecht403`
  - `coverImBuchordner409OhneAbs`
  - `nurLesen503`
  - `webOhneCsrfHeader403`: Cookie-Sitzung ohne `X-Liber-Web`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*CoverTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces (`call.receiveChannel()`, in einen `ByteArrayOutputStream` mit Zähler lesen).
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Cover hochladen mit Grössen- und Typprüfung"`

### Task 7: Server – Treffer suchen und übernehmen

**Files:**
- Create: `…/verwaltung/TrefferRegister.kt`
- Modify: `…/verwaltung/AbsVerwaltung.kt`, `…/verwaltung/VerwaltungRouten.kt`
- Test: `…/verwaltung/TrefferRegisterTest.kt`, `…/verwaltung/AbgleichTest.kt`, `server/src/test/resources/abs/search-books-google.json`, `search-books-audible.json`

**Interfaces:**
- Produces:
  - `@Serializable data class AbsTreffer(val title: String? = null, val subtitle: String? = null, val author: String? = null, val publishedYear: String? = null, val description: String? = null, val cover: String? = null, val isbn: String? = null, val series: JsonElement? = null)`. Aus `series` (Audible: `[{series, sequence}]`, sonst fehlt es) liest `reiheVon()` den ersten Namen und die erste Nummer.
  - `AbsVerwaltung.suchen(token, anbieter, titel, autor): List<AbsTreffer>` = `GET /api/search/books?provider=&title=&author=` (URL-kodiert über `parameter`). Ein Nicht-Array zählt als leer.
  - `class TrefferRegister(uhr: () -> Long = System::currentTimeMillis, zufall: SecureRandom = SecureRandom(), ttlMs: Long = 30 * 60_000, maxProBenutzer: Int = 200)`:
    - `fun ablegen(benutzerId: String, buchId: String, t: AbsTreffer): String`
    - `fun holen(benutzerId: String, buchId: String?, trefferId: String): AbsTreffer?`. Bei `buchId == null` wird das Buch nicht verglichen (Vorschau). Abgelaufene sind null.
    - Beim Überlauf gehen die ältesten zuerst.
  - `GET /api/verwaltung/buch/{id}/treffer?anbieter=&titel=&autor=` → `List<Treffer>` (höchstens 20). Recht `aendern`. Prüfen: `anbieter` in `METADATEN_ANBIETER`, `titel` nicht leer und höchstens 300, `autor` höchstens 300. `hatCover = cover != null`.
  - `POST /api/verwaltung/buch/{id}/abgleich` (`TrefferUebernehmen`):
    1. Recht `aendern`.
    2. Prüfmodus.
    3. Treffer holen, sonst 404 «Treffer abgelaufen – bitte neu suchen».
    4. `COVER` gewählt, aber `!hochladen || coverImBuchordner` → 403 bzw. 409.
    5. Stand prüfen (409).
    6. Patch nur aus dem Treffer bauen:
       - `TITEL` → `title`.
       - `AUTOREN` → `author.split(", ")`.
       - `REIHE` → erste Reihe wie in Task 5.
       - `BESCHREIBUNG` → `description` unverändert, ABS säubert das HTML.
       - `COVER` → Top-Level `url` = gespeichertes `cover`.
    7. `mediaSetzen`, dann der neue `MetadatenStand`.
    - Leere Feldliste → 400 `Ungültig: felder`.

- [ ] **Step 1: Tests schreiben**:
  - `TrefferRegisterTest`:
    - `ablegenHolen`
    - `nach30MinWeg`
    - `fremderBenutzerNull`
    - `anderesBuchNull`
    - `ueberlaufAeltesteZuerst`
    - `idIst22ZeichenBase64Url`
  - `AbgleichTest`:
    - `sucheMitAnzeigeTitel`: Der Client schickt `titel=Die Stadt`, ABS sieht `title=Die%20Stadt`.
    - `unbekannterAnbieter400`
    - `trefferOhneUrlNachAussen`: Die JSON-Antwort enthält keine `http`-Zeichenkette.
    - `uebernehmenNurGewaehlteFelder`
    - `coverAlsUrlAusRegister`: PATCH-Body `url` ist gleich der Fixture-URL. Ein `url` im Client-Body wird ignoriert, weil `TrefferUebernehmen` es nicht kennt.
    - `fremderOderAbgelaufenerTreffer404`: kein PATCH.
    - `coverOhneUploadrecht403`
    - `coverImBuchordner409`
    - `alterStand409`
    - `nurLesen503OhnePatch`
    - `sucheErlaubtImPruefmodus`: Suchen ist lesend.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*TrefferRegisterTest*' --tests '*AbgleichTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces. Das Register lebt einmal in `liber(…)`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Metadaten-Treffer suchen und gezielt übernehmen"`

### Task 8: Server – Vorschau der Treffer-Cover mit fester Host-Liste

**Files:**
- Create: `…/verwaltung/CoverVorschau.kt`
- Modify: `…/verwaltung/VerwaltungRouten.kt`, `…/Main.kt` (eigener `HttpClient(CIO) { followRedirects = false; install(HttpTimeout) { requestTimeoutMillis = 10_000 } }`)
- Test: `…/verwaltung/CoverVorschauTest.kt`

**Interfaces:**
- Produces:
  - `internal fun vorschauErlaubt(url: String): Boolean`: Ruling 7 (Schema `https`, Port 443 oder keiner, Host exakt in der Liste oder mit erlaubter Endung, kein Userinfo, keine IP-Literale).
  - `class CoverVorschau(http: HttpClient)` mit `suspend fun <T> holen(url: String, block: suspend (ContentType, ByteArray) -> T): T?`:
    - Liefert null, wenn etwas nicht passt.
    - Weiterleitungen folgen von Hand, höchstens 3, jedes Ziel mit `vorschauErlaubt`.
    - Typ `image/*` ohne `svg+xml`.
    - Höchstens 5 MiB, gezählt beim Lesen.
  - `GET /api/verwaltung/treffer/{trefferId}/cover`:
    - Recht `aendern`.
    - Treffer über `holen(benutzerId, null, trefferId)`, sonst 404 «Treffer abgelaufen – bitte neu suchen».
    - Nicht erlaubt oder Fehler → 404 «Keine Vorschau».
    - Erfolg: Bild mit `Cache-Control: private, max-age=1800` und `DATEI_CSP`.

- [ ] **Step 1: Tests schreiben**:
  - `erlaubteHosts`: alle Hosts aus Ruling 7.
  - `verboteneUrls`: `http://books.google.com/…`, `https://127.0.0.1/…`, `https://[::1]/`, `https://books.google.com.evil.test/`, `https://user@covers.openlibrary.org/`, `https://covers.openlibrary.org:8443/`, `file:///etc/passwd`, `https://localhost/`.
  - `weiterleitungZuArchiveOk`
  - `weiterleitungNachInnenAbgelehnt`: `Location: http://127.0.0.1:13378/…` → null, kein zweiter Abruf.
  - `vierWeiterleitungenAbgelehnt`
  - `svgAbgelehnt`
  - `zuGrossAbgelehnt`
  - `vorschauFremderTreffer404`
  - `vorschauOhneRecht403`
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*CoverVorschauTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Cover-Vorschau nur von den Hosts der ABS-Anbieter"`

### Task 9: Web – API, Rechte, Seite «Verwaltung»

**Files:**
- Create: `web/src/verwaltung/rechte.svelte.ts`, `web/src/verwaltung/EntfernenDialog.svelte`, `web/src/seiten/Verwaltung.svelte`
- Modify:
  - `web/src/lib/api/api.ts`: `Optionen.datei?: Blob`. Dann gilt `Content-Type = datei.type` und `body = datei`.
  - `web/src/lib/router.ts`: neues Ziel `{ seite: 'verwaltung' }` ↔ `/verwaltung`.
  - `web/src/App.svelte`
  - `web/src/lib/ui/KontoMenue.svelte`
  - `web/src/lib/sitzung.svelte.ts`: beim Abmelden die Rechte zurücksetzen.
- Test: `web/src/lib/api/api.test.ts` (erweitert), `web/src/lib/router.test.ts` (erweitert), `web/src/verwaltung/rechte.test.ts`, `web/src/seiten/Verwaltung.test.ts`

**Interfaces:**
- Produces:
  - `api`:
    - `rechte()`
    - `uebersicht()`
    - `scan()`
    - `eintragEntfernen(id, grund: EntfernGrund)` (`?grund=fehlt|doppelt`)
    - `metadaten(id)`
    - `metadatenSetzen(id, m: MetadatenAendern)`
    - `coverHochladen(id, datei: Blob)` (PUT)
    - `treffer(id, anbieter, titel, autor, signal?)`
    - `trefferCoverUrl(trefferId)`
    - `abgleichen(id, t: TrefferUebernehmen)`
  - `rechte.svelte.ts`:
    - `export const verwaltung: { rechte: VerwaltungsRechte }` (Vorgabe `KEINE`)
    - `rechteLaden(): Promise<void>`: Fehler heisst `KEINE`, kein Fehlerbanner.
    - `rechteZuruecksetzen()`
    - `absLink(buchId?: string): string | null`
    - `irgendeinRecht(): boolean`
    - Geladen wird nach der Anmeldung und nach jedem 403 aus einer Verwaltungsaktion.
  - `KontoMenue`: Eintrag «Verwaltung» (→ `/verwaltung`) nur bei `irgendeinRecht()`.
  - `Verwaltung.svelte`: die Abschnitte aus den Global Constraints, jeder nur mit seinem Recht.
    - Zeilen zeigen Cover, Titel, Autor und `pfad` (klein).
    - Bei «Titel aus Dateinamen» steht der Knopf «Abgleichen». Er öffnet das Abgleich-Blatt aus Task 11, bis dahin einen Platzhalter.
    - Ein Klick auf den Titel öffnet `/buch/<id>`.
    - Nach dem Entfernen wird die Übersicht neu geladen.
    - Nach dem Scan erscheint die Meldung aus Ruling 11.
  - `EntfernenDialog`: Texte aus den Global Constraints, Props `eintrag`, `grund` und `onEntfernt`.

- [ ] **Step 1: Tests schreiben**:
  - `api.test.ts`:
    - `coverHochladenSendetBlobMitTypUndWebHeader`
    - `eintragEntfernenMitGrund`
  - `router.test.ts`: `verwaltungHinUndZurueck`
  - `rechte.test.ts`:
    - `fehlerHeisstKeine`
    - `absLinkBuchUndBibliothek`: `https://abs.test/audiobookshelf/item/li_1` bzw. `/config/libraries`.
    - `ohneUrlKeinLink`
  - `Verwaltung.test.ts`:
    - `abschnitteNachRecht`: Ohne `admin` gibt es «Jetzt scannen» nicht. Ohne `loeschen` gibt es «Eintrag entfernen» nicht.
    - `entfernenNurNachBestaetigung`
    - `entfernenDialogNenntScan`: Der Dialogtext enthält «beim nächsten Scan wieder».
    - `scanMeldung`
    - `konflikt409LaedtNeu`
    - `nach403RechteNeu`: 403 ruft `rechteLaden` und zeigt «Keine Berechtigung».
    - `leereAbschnitte`
- [ ] **Step 2: Rot prüfen**: `cd web && npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces, mit den Bausteinen aus Teil 6 (`Dialog`, `Kachel`/`Cover`, `Laden`, `Meldung`).
- [ ] **Step 4: Grün prüfen**: `npm test && npm run check` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Seite Verwaltung mit Scan und Entfernen von Einträgen"`

### Task 10: Web – Detail: Bearbeiten, Cover ändern, ABS öffnen

**Files:**
- Create: `web/src/verwaltung/BearbeitenBlatt.svelte`, `web/src/verwaltung/coverPruefen.ts`
- Modify: `web/src/seiten/Detail.svelte`
- Test: `web/src/verwaltung/BearbeitenBlatt.test.ts`, `web/src/verwaltung/coverPruefen.test.ts`, `web/src/seiten/Detail.test.ts` (erweitert)

**Interfaces:**
- Consumes: `api.metadaten`, `api.metadatenSetzen`, `api.coverHochladen`, `verwaltung.rechte`, `absLink` (Task 9).
- Produces:
  - Detail-Menü (⋮):
    - «Bearbeiten», «Metadaten abgleichen» (bis Task 11 Platzhalter), «Cover ändern» und «In Audiobookshelf öffnen» (`target="_blank" rel="noopener noreferrer"`), sichtbar nach den Regeln in den Global Constraints.
    - «Aus Bibliothek löschen» nur noch bei `loeschen`.
    - «Falsches Buch» bleibt wie in Teil 6 (eigene Anfrage, ABS prüft).
  - `BearbeitenBlatt`:
    - Lädt `metadaten(id)` und zeigt das Formular.
    - «Autor» wird an `,` getrennt und getrimmt, Leere fallen weg.
    - «Speichern» schickt `MetadatenAendern` mit dem geladenen `stand`, schliesst danach und lädt das Detail neu.
    - Bei 409 bleibt das Formular gefüllt, mit Meldung und Knopf «Neu laden».
    - Bei 400 erscheint die Meldung beim Feld.
  - `coverPruefen(datei: File): string | null` → `"Nur JPEG, PNG oder WebP"` bzw. `"Cover zu gross (höchstens 10 MB)"`.
  - «Cover ändern» öffnet `<input type="file" accept="image/jpeg,image/png,image/webp">`, ruft `coverPruefen` und dann `coverHochladen`. Danach lädt das Cover neu (Cache-Buster `?v=<Date.now()>` am `coverUrl`).

- [ ] **Step 1: Tests schreiben**:
  - `BearbeitenBlatt.test.ts`:
    - `zeigtRohtitel`
    - `autorenAnKommaGetrennt`
    - `speichernMitStand`
    - `konfliktBehaeltEingaben`
    - `feldFehlerBeimFeld`
  - `coverPruefen.test.ts`:
    - `heicAbgelehnt`
    - `elfMbAbgelehnt`
    - `pngOk`
  - `Detail.test.ts`:
    - `menueNachRechten`: Leser sieht keinen der neuen Punkte und kein «Aus Bibliothek löschen». Admin sieht alle.
    - `coverAendernVerstecktWennImBuchordner`
    - `absLinkOeffnetNeuenTab`
    - `coverHochgeladenLaedtBildNeu`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces (`Blatt` aus Teil 6).
- [ ] **Step 4: Grün prüfen**: `npm test && npm run check` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Buch bearbeiten, Cover ändern, in Audiobookshelf öffnen"`

### Task 11: Web – Abgleich-Blatt

**Files:**
- Create: `web/src/verwaltung/AbgleichBlatt.svelte`, `web/src/verwaltung/abgleich.svelte.ts`
- Modify: `web/src/seiten/Detail.svelte`, `web/src/seiten/Verwaltung.svelte` (Platzhalter ersetzen), `web/src/App.svelte` (Blatt global eingehängt)
- Test: `web/src/verwaltung/abgleich.test.ts`, `web/src/verwaltung/AbgleichBlatt.test.ts`

**Interfaces:**
- Produces:
  - `abgleich` (global, Rune-State):
    - `oeffnen(buch: BuchKurz, stand: number)`:
      - Füllt `titel = buch.titel` (schon `anzeigeTitel`) und `autor = buch.autor ?? ''`.
      - `anbieter` ist `'audible.de'` bei `HOERBUCH`, sonst `'google'`.
      - Sucht sofort.
    - `suchen()`: Ein laufender Abruf wird per `AbortController` abgebrochen.
    - `anbieterWaehlen(a)`
    - `uebernehmen(trefferId, felder: TrefferFeld[])`
    - `schliessen()`
    - `onFertig`-Rückruf, damit Detail bzw. Verwaltung neu laden.
  - `AbgleichBlatt`:
    - Oben die Suchfelder und die Anbieter-Chips.
    - Je Treffer: Vorschau (`<img src={api.trefferCoverUrl(id)}>`, bei Fehler «Keine Vorschau»), Titel, Untertitel, Autoren, Jahr, Reihe + Nr. und die ersten 3 Zeilen der Beschreibung als Text (`ohneHtml`).
    - Häkchen mit Vorgabe: alle Felder an, «Cover» nur bei `hatCover` und Recht (Global Constraints).
    - «Übernehmen» ist ohne Häkchen gesperrt.
    - Bei 404 erscheint «Treffer abgelaufen – bitte neu suchen» und es wird neu gesucht. Bei 409 erscheint die Meldung.

- [ ] **Step 1: Tests schreiben**:
  - `abgleich.test.ts`:
    - `hoerbuchStartetMitAudible`
    - `buchStartetMitGoogle`
    - `neueSucheBrichtAlteAb`
    - `uebernehmenSchicktStandUndFelder`
    - `abgelaufenSuchtNeu`
  - `AbgleichBlatt.test.ts`:
    - `beschreibungOhneHtml`: `<img src=x onerror=…>` erscheint als Text.
    - `coverHaekchenNurMitRecht`
    - `ohneHaekchenGesperrt`
    - `keineTreffer`
    - `vorschauFehlerZeigtText`
- [ ] **Step 2: Rot prüfen**: `npm test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `npm test && npm run check` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Web: Metadaten abgleichen mit Trefferwahl"`

### Task 12: App – API und Rechte

**Files:**
- Create: `app/src/main/kotlin/app/liber/app/verwaltung/RechteViewModel.kt`, `…/verwaltung/AbsOeffnen.kt`
- Modify: `app/src/main/kotlin/app/liber/app/daten/ServerApi.kt`, `app/src/main/AndroidManifest.xml` (`<queries>` mit `<package android:name="com.audiobookshelf.app"/>` und `<intent><action VIEW/><data android:scheme="https"/></intent>`)
- Test: `app/src/test/kotlin/app/liber/app/daten/ServerApiTest.kt` (erweitert), `…/verwaltung/RechteViewModelTest.kt`, `…/verwaltung/AbsOeffnenTest.kt`

**Interfaces:**
- Produces:
  - `ServerApi`: dieselben Methoden wie das Web in Task 9.
    - `coverHochladen(id: String, bytes: ByteArray, mime: String)` sendet `ByteArrayContent` per PUT.
    - `treffer(id, anbieter, titel, autor): List<Treffer>`
    - `trefferCoverUrl(trefferId): String` (mit Bearer über den bestehenden Coil-/Bild-Weg wie die `/cover`-Bilder in `ui/Cover.kt`)
    - 403 wird zu `ApiFehler.Server("Keine Berechtigung")`, wie die bestehende Fehlerabbildung.
  - `RechteViewModel(api)`:
    - `rechte: StateFlow<VerwaltungsRechte>` (Vorgabe `KEINE`)
    - `laden()`: Fehler heisst `KEINE`.
    - In `Hauptansicht` mit `sitzungsSchluessel("rechte", sitzungId)`.
  - `AbsOeffnen.kt`:
    - `fun absZiel(absWebUrl: String, buchId: String?): String` mit derselben Regel wie `absLink` im Web.
    - `fun absOeffnen(kontext: Context, url: String)`: Ruling 12. Zuerst Intent mit `setPackage(ABS_PAKET)`, falls `resolveActivity != null`, sonst ohne Paket. `ActivityNotFoundException` wird zur Meldung «Kein Browser gefunden».
    - `const val ABS_PAKET = "com.audiobookshelf.app"`

- [ ] **Step 1: Tests schreiben**:
  - `ServerApiTest`:
    - `coverHochladenPutMitTyp`
    - `eintragEntfernenGrundKlein`
    - `trefferMitParametern`
    - `verwaltung403WirdKeineBerechtigung`
  - `RechteViewModelTest`:
    - `fehlerHeisstKeine`
    - `ladenSetztRechte`
  - `AbsOeffnenTest`:
    - `zielBuch`
    - `zielBibliothek`
    - `abschliessenderSchraegstrichEgal`
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*Verwaltung*' --tests '*ServerApiTest*' --tests '*Rechte*' --tests '*AbsOeffnen*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "App: Verwaltungs-API, Rechte und Audiobookshelf öffnen"`

### Task 13: App – Verwaltung-Bildschirm

**Files:**
- Create: `app/src/main/kotlin/app/liber/app/verwaltung/VerwaltungScreen.kt`, `…/verwaltung/VerwaltungViewModel.kt`
- Modify: `app/src/main/kotlin/app/liber/app/ui/Navigation.kt` (`KontoMenue` bekommt `onVerwaltung: (() -> Unit)?`, sichtbar bei einem Recht; `verwaltungOffen` als `rememberSaveable` und Vollbild wie `downloadsOffen`; ein Tipp auf einen Eintrag öffnet das Detail)
- Test: `app/src/test/kotlin/app/liber/app/verwaltung/VerwaltungViewModelTest.kt`

**Interfaces:**
- Consumes: `ServerApi`, `RechteViewModel`, `absZiel`/`absOeffnen` (Task 12).
- Produces: `VerwaltungViewModel(api)`:
  - `zustand: StateFlow<Laden<VerwaltungUebersicht>>`
  - `meldung: StateFlow<String?>`
  - `frage: StateFlow<Pair<VerwaltungsEintrag, EntfernGrund>?>`
  - `entfernenFragen(e, grund)`, `bestaetigen()`, `abbrechen()`, `scannen()`, `nochmals()`
  - `rechteVeraltet: SharedFlow<Unit>`, ausgelöst bei 403. Navigation ruft darauf `RechteViewModel.laden()`.
  - Der Bildschirm hat dieselben Abschnitte, Texte und Sichtbarkeitsregeln wie das Web. «Abgleichen» öffnet das Blatt aus Task 15, bis dahin ist es ausgeblendet.

- [ ] **Step 1: Tests schreiben** (MockEngine über `testApi`, nie echte Aufrufe):
  - `laedtUebersicht`
  - `entfernenNurNachBestaetigung`
  - `entfernenLaedtNeu`
  - `konflikt409MeldungUndNeuLaden`
  - `scanMeldung`
  - `nach403RechteVeraltet`
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*VerwaltungViewModelTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces. Der Dialog ist `AlertDialog` wie «Aus Bibliothek löschen» in `DetailScreen.kt`.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest` → PASS. `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.
- [ ] **Step 5: Commit**: `git commit -m "App: Bildschirm Verwaltung mit Scan und Entfernen"`

### Task 14: App – Detail: Bearbeiten und Cover ändern

**Files:**
- Create: `app/src/main/kotlin/app/liber/app/verwaltung/BearbeitenScreen.kt`, `…/verwaltung/BearbeitenViewModel.kt`, `…/verwaltung/CoverVorbereiten.kt`
- Modify: `app/src/main/kotlin/app/liber/app/detail/DetailScreen.kt` (Menü nach Rechten), `…/detail/DetailViewModel.kt` (`rechte: VerwaltungsRechte` als Parameter der Fabrik), `…/ui/Navigation.kt` (`bearbeitenId` als Vollbild über dem Detail)
- Test: `…/verwaltung/BearbeitenViewModelTest.kt`, `…/verwaltung/CoverVorbereitenTest.kt`, `…/detail/DetailViewModelTest.kt` (erweitert)

**Interfaces:**
- Produces:
  - `BearbeitenViewModel(api, id)`:
    - `zustand: StateFlow<Laden<MetadatenStand>>` und die Formularfelder als `MutableStateFlow<String>`.
    - `speichern()`, `fehlerFeld: StateFlow<String?>`, `konflikt: StateFlow<Boolean>`, `gespeichert: StateFlow<Boolean>`.
    - Dasselbe Verhalten wie das `BearbeitenBlatt` im Web.
  - `CoverVorbereiten.kt`:
    - `fun brauchtUmwandlung(mime: String?, groesse: Long): Boolean`: true, wenn `mime !in {image/jpeg, image/png, image/webp}` oder `groesse > MAX_COVER_BYTES`. `MAX_COVER_BYTES = 10L * 1024 * 1024`, gleich wie im Server.
    - `suspend fun coverVorbereiten(kontext, uri): Pair<ByteArray, String>`:
      - Ohne Umwandlung die Bytes unverändert.
      - Sonst `ImageDecoder` mit `setTargetSize`, längste Kante höchstens 2000, dann `Bitmap.compress(JPEG, 90)` mit `"image/jpeg"`.
      - Ist das Ergebnis noch über 10 MiB, kommt die Meldung «Cover zu gross (höchstens 10 MB)».
  - DetailScreen:
    - Menüpunkte wie im Web, sichtbar nach den Regeln in den Global Constraints.
    - «Cover ändern» startet `rememberLauncherForActivityResult(PickVisualMedia())` mit `ImageOnly`, dann `coverVorbereiten` und `api.coverHochladen`. Danach lädt das Detail neu, der Cover-Cache des Buchs wird geleert.
    - «In Audiobookshelf öffnen» ruft `absOeffnen(kontext, absZiel(url, id))`.

- [ ] **Step 1: Tests schreiben**:
  - `BearbeitenViewModelTest`:
    - `speichernMitStand`
    - `konfliktBehaeltEingaben`
    - `feldFehler`
    - `autorenGetrennt`
  - `CoverVorbereitenTest`:
    - `heicWirdUmgewandelt`: `brauchtUmwandlung("image/heic", 3_000_000)` ist true.
    - `grossesJpegWirdUmgewandelt`
    - `kleinesPngBleibt`
    - `ohneMimeWirdUmgewandelt`
  - `DetailViewModelTest`:
    - `loeschenNurMitRecht`: Ohne `loeschen` fragt `loeschenFragen()` nicht.
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*Bearbeiten*' --tests '*CoverVorbereiten*' --tests '*DetailViewModelTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest :app:assembleDebug` → PASS / BUILD SUCCESSFUL.
- [ ] **Step 5: Commit**: `git commit -m "App: Buch bearbeiten, Cover ändern, in Audiobookshelf öffnen"`

### Task 15: App – Abgleich-Blatt und ABS-App-Prüfung am Handy

**Files:**
- Create: `app/src/main/kotlin/app/liber/app/verwaltung/AbgleichBlatt.kt`, `…/verwaltung/AbgleichViewModel.kt`
- Modify: `…/detail/DetailScreen.kt`, `…/verwaltung/VerwaltungScreen.kt` (Knopf «Abgleichen» einblenden)
- Test: `…/verwaltung/AbgleichViewModelTest.kt`

**Interfaces:**
- Produces:
  - `AbgleichViewModel(api, buch: BuchKurz, stand: Long, rechte: VerwaltungsRechte)`: Felder, Anbieterwahl, Treffer als `Laden<List<Treffer>>`, `uebernehmen(trefferId, felder)` und `fertig: StateFlow<Boolean>`. Verhalten wie `abgleich.svelte.ts`, auch der Abbruch einer laufenden Suche (`Job.cancel`).
  - `AbgleichBlatt` als `ModalBottomSheet` wie `suche/AngeboteBlatt.kt`, mit Vorschaubild über `trefferCoverUrl` und Text «Keine Vorschau» bei Fehler.

- [ ] **Step 1: Tests schreiben**:
  - `hoerbuchStartetMitAudible`
  - `neueSucheBrichtAlteAb`
  - `uebernehmenSchicktStandUndFelder`
  - `abgelaufenSuchtNeu`
  - `coverHaekchenNurMitRecht`
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest --tests '*AbgleichViewModelTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest :app:assembleDebug` → PASS / BUILD SUCCESSFUL.
- [ ] **Step 5 (Controller mit Betreiber, nur lesend):**
  - Ermitteln: `adb -s <handy> shell pm list packages | grep audiobookshelf` und `adb -s <handy> shell dumpsys package com.audiobookshelf.app | grep -A4 'android.intent.action.VIEW'`.
  - Ergebnis in `docs/superpowers/notizen/2026-12-28-teil7-abs.md` notieren: Ist die ABS-App installiert? Nimmt sie `https://<host>:8922/audiobookshelf/item/…` an? Ohne Tailnet-Namen, nur `<host>`.
  - Nimmt sie die Links nicht an, bleibt der Code wie er ist (Browser-Rückfall).
- [ ] **Step 6: Commit**: `git commit -m "App: Metadaten abgleichen mit Trefferwahl"`

### Task 16: Abnahme gegen das echte ABS, nur lesend

Kein neuer Code ausser Fehlerbehebungen, jede mit eigenem rotem Test und Commit.

- [ ] **Step 1:** Prüfserver starten mit:
  - `nix build .#server`
  - `LIBER_PORT=8099 ABS_URL=http://127.0.0.1:13378 SHELFMARK_URL=http://127.0.0.1:9 VORSCHLAG_QUELLEN= MEDIEN_DIR=/srv/medien VERWALTUNG_NUR_LESEN=1 ABS_WEB_URL=https://<host>:8922/audiobookshelf STATE_DIR=$(mktemp -d) CACHE_DIR=$(mktemp -d) ./result/bin/liber-server`
  - Der Betreiber meldet sich im Web auf `http://localhost:8099` selbst an.
- [ ] **Step 2 (Controller mit chrome-devtools-MCP):**
  - `/api/verwaltung/rechte` passt zum Konto des Betreibers.
  - Die Seite «Verwaltung» zeigt die Zahlen für fehlend, doppelt und Titel aus Dateinamen. Stichprobe: Jede Doppel-Gruppe ist in ABS wirklich dasselbe Buch im selben Format. Falsche Treffer der Regel bekommen einen Test in `RegelnTest`.
  - Detail → «Bearbeiten» zeigt die Rohwerte, wird aber nur abgebrochen.
  - «Metadaten abgleichen» für einen Titel aus Dateinamen zeigt Treffer und Vorschaubilder. Nicht übernehmen.
  - «In Audiobookshelf öffnen» öffnet die richtige Buchseite.
  - Ändernde Knöpfe einmal drücken: Erwartet ist «Prüfmodus: nur lesen», ABS bleibt unberührt (`updatedAt` des Buchs vorher und nachher gleich).
- [ ] **Step 3:** Befund ohne Bildschirmfotos und ohne Buchtitel aus der privaten Bibliothek, nur Zahlen, unter «Abnahme» in `docs/superpowers/notizen/2026-12-28-teil7-abs.md`. `git commit -m "Teil 7: Abnahme nur lesend notiert"`

### Task 17: Abschluss Teil 7 – Version 0.8.0, README

**Files:**
- Modify: `build.gradle.kts`, `app/build.gradle.kts` (`versionCode = 9`, `versionName = "0.8.0"`), `nix/server.nix`, `nix/server-jvm.nix`, `nix/web.nix`, `web/package.json` (+ Lock), `README.md`, `README.de.md`

- [ ] **Step 1:** Alles grün:
  - `./gradlew :shared:test :server:test :app:testDebugUnitTest`
  - `cd web && npm test && npm run check`
  - `nix build .#server .#web`
- [ ] **Step 2: Versionen** auf 0.8.0. `grep -rn "0\.7\.0" --include=*.kts --include=*.nix --include=package.json .` findet nichts mehr.
- [ ] **Step 3: README/README.de**:
  - Status «Teil 7: Verwaltung».
  - Abschnitt «Verwaltung»:
    - Was es gibt, und dass die Rechte aus ABS kommen (Admin / Update / Delete / Upload).
    - Entfernen nimmt nur den Eintrag weg, der nächste Scan bringt ihn zurück, solange die Dateien liegen.
    - Cover nur bei `storeCoverWithItem = false`.
  - Neue Umgebungsvariablen `ABS_WEB_URL` und `VERWALTUNG_NUR_LESEN`.
  - THIRD_PARTY_NOTICES bleibt unverändert (keine neue Abhängigkeit), das steht im Commit.
- [ ] **Step 4: Commit**: `git commit -m "Teil 7 fertig: Verwaltung in Liber, Version 0.8.0"`
- [ ] **Step 5 (Controller):**
  - Nicht pushen ohne Entscheid des Betreibers.
  - Auf meo wirkt der Teil erst nach `ABS_WEB_URL` in `~/nixos-config/modules/meo/liber.nix` (Wert `https://<host>:8922/audiobookshelf`). Das eignet sich als Mitmach-Schritt für den Betreiber (Lernpfad).
  - Danach `nix flake update liber` und `fr`.
  - Release-APK erst nach einem eigenen Test des Betreibers.
