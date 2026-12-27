# Dogear Teil 5 – Offline-Downloads und Sync – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Schritt 5 der Spec-Reihenfolge: Bücher, Comics und Hörbücher einzeln aufs Handy laden, im Flugmodus lesen und hören, Speicher anzeigen und löschen; offline gesammelter Fortschritt wird lokal gehalten und beim nächsten Kontakt nach der Regel «weiterer Stand gewinnt, ausser ausdrückliche Aktion» nachgereicht.

**Architecture:** Die App bekommt eine Room-DB mit zwei Tabellen: `download` (Stand je heruntergeladenem Buch) und `stand` (letzter bekannter Fortschritt je Konto und Buch, mit Flag «offen» = noch nicht übertragen). Jeder Fortschritt aus Lesern und Player läuft über einen `FortschrittSpeicher`: online direkt zum Server (auch rückwärts), bei Netzfehler lokal mit Zeitstempel. Ein `SyncWorker` (WorkManager, nur mit Netz) reicht offene Stände später nach und wendet dabei die Sync-Regel an. Downloads laufen als `DownloadWorker` und nutzen die bestehenden Server-Routen (`/datei`, `/comic/seite/{n}?groesse=gross`, `/spur/{index}`, `/cover`) und legen alles unter `filesDir/downloads/<buchId>/` ab. Leser und Player fragen zuerst die `DownloadAblage` und nehmen die lokale Kopie, wenn sie fertig ist. Am Server ändert sich nur ein Feld: `vonVorn` für «Von vorn beginnen».

**Tech Stack:** wie bisher, dazu AndroidX Room 2.6.1 (mit KSP `2.1.0-1.0.29`) und WorkManager 2.10.0 (`work-runtime-ktx`), beide Apache-2.0.

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md` (Ziel «Offline (nur App)», Erfolg «Flugmodus», Anti-Ziel «Offline gelesener Fortschritt geht verloren oder überschreibt einen weiteren Stand», Android-Abschnitt «Offline» und «Sync-Regel», Entscheid «Geltung der Sync-Regel», Aufbau «Offline-Download eines Comics = verkleinerte Seitenbilder»).

## Global Constraints

- Alles aus Teil 1–3 gilt weiter (Ports, ABS Quelle der Wahrheit, öffentliches Repo ohne persönliche Daten, deutsche Oberfläche und Kommentare, Marke Dogear).
- Handy: immer `adb -s <handy-seriennummer>` bzw. `ANDROID_SERIAL`; ein Chromecast hängt ebenfalls an adb. Die Seriennummer steht nicht im Repo.
- Geräteprüfungen nur mit «Dogear Debug» (`app.dogear.debug`); die Release-App `app.dogear` wird nie deinstalliert, überschrieben oder angemeldet. Gerätetests macht der Controller mit dem Betreiber, nicht der Implementierer.
- Sync-Regel (Spec): Nur Stände, die **offline gesammelt** wurden (Netzfehler beim Schreiben), werden beim Nachreichen verglichen. Online-Schreibvorgänge gehen direkt durch, auch rückwärts.
- Vergleich: Der lokale Stand wird gesendet, wenn es serverseitig keinen Stand gibt, wenn er weiter ist, oder wenn er eine ausdrückliche Aktion trägt, deren Zeitstempel neuer ist als `Fortschritt.aktualisiert` des Servers. Sonst wird er verworfen und der Server-Stand lokal übernommen.
- «Weiter»: lokal fertig und Server nicht → weiter; Server fertig und lokal nicht → nicht weiter; Hörbuch: `sekunden` > Server-`sekunden` (null = 0) + 1.0; sonst `anteil` > Server-`anteil` + 0.0001.
- Ausdrückliche Aktionen (nur diese): «Von vorn beginnen» (Detail), Rücksprung im Hörbuch um mehr als 31 s (Kapitel zurück, Kapitelliste, Regler; −30 s und Kopfhörer-Rückspulen zählen nicht), Rücksprung über das Inhaltsverzeichnis im EPUB/PDF.
- Offline-Fortschritt geht nie verloren: Löschen eines Downloads, Abmelden und 401 löschen keine `stand`-Zeilen. Offene Stände werden nur für das Konto (`<serverUrl>|<benutzer>`) nachgereicht, unter dem sie entstanden sind.
- Comic-Download = Seiten in Grösse `gross` (lange Seite 2000 px, JPEG), nie das Originalarchiv.
- Ein Download gilt erst ab Zustand `FERTIG` als lokale Kopie; halbe Dateien heissen `*.teil` und werden erst am Schluss umbenannt.
- Downloads brauchen nur «irgendein Netz» (`NetworkType.CONNECTED`); keine WLAN-Option in Teil 5.
- Version am Schluss: App `versionCode 5`, `versionName "0.5.0"`; Server ebenfalls `0.5.0` (`build.gradle.kts`, `nix/server.nix`).

## Review Focus

1. Offline auf Seite 30, auf einem anderen Gerät inzwischen Seite 80; das Netz kommt zurück, während der Leser noch offen ist, und es wird weitergeblättert → Server bleibt bei 80, auch nach weiteren Speicherungen derselben Lesesitzung. Test: Task 2 `offlineHinterServerVerwirft`, `nachVerwerfenKeinDirektesUeberschreiben`.
2. Offline «Von vorn», danach ein paar Seiten weitergelesen → beim Nachreichen gewinnt trotzdem der neue Anfang. Test: Task 2 `vonVornDannWeiterlesenBleibtAusdruecklich`.
3. Abmelden bzw. 401 mit offenen Ständen → Stände bleiben und gehen nach erneuter Anmeldung desselben Kontos raus, nie an ein anderes Konto. Test: Task 2 `abmeldenBehaeltOffene`, `anderesKontoSynctNicht`.
4. Netz bricht mitten im Comic-Download ab → keine halben Seiten, der Neustart überspringt fertige Seiten, der Leser nutzt den halben Download nicht. Test: Task 3 `abbruchLaesstKeineHalbenDateien`, `fortsetzenUeberspringtFertigeSeiten`, `nurFertigGiltAlsLokal`.
5. Hörbuch nach langer Offline-Pause: ▶ mit wiederhergestelltem Netz holt den Server-Stand (Teil 2, `fremdeSekunden`) → darf nicht auf den älteren Server-Stand zurückspringen, weil vorher nachgereicht wird. Test: Task 4 `nachSyncKeinRuecksprungAufAltenServerStand`.

---

### Task 1: Server und Shared – «Von vorn»

**Files:**
- Modify: `shared/src/main/kotlin/app/dogear/shared/Modelle.kt`, `server/src/main/kotlin/app/dogear/server/abs/AbsClient.kt` (`fortschrittSetzen`)
- Test: `shared/src/test/kotlin/app/dogear/shared/ModelleTest.kt`, `server/src/test/kotlin/app/dogear/server/abs/AbsClientTest.kt`

**Interfaces:**
- Produces: `FortschrittSetzen` bekommt `val vonVorn: Boolean = false` (Standardwert → ältere Clients bleiben kompatibel).
- `AbsClient.fortschrittSetzen`: bei `vonVorn` PATCH mit `isFinished: false` (ABS setzt dann `finishedAt` zurück), `progress: 0`, und je nach Art `ebookProgress: 0`, `ebookLocation: null` bzw. `currentTime: 0`. Die bestehende Regel «nie isFinished:false» gilt weiter für alle anderen Anfragen.

- [ ] **Step 1: Tests schreiben** – `ModelleTest.vonVornAltKompatibel` (JSON ohne `vonVorn` → `false`); `AbsClientTest.vonVornSchicktIsFinishedFalse` (E-Book: Body hat `isFinished=false`, `ebookProgress=0`, `ebookLocation=null`), `vonVornHoerbuchSetztCurrentTimeNull` (`sekunden=0.0` → `currentTime=0`, `isFinished=false`), `ohneVonVornNieIsFinishedFalse` (bestehender Fall bleibt).
- [ ] **Step 2: Rot prüfen** – `./gradlew :shared:test :server:test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `nix build .#server` grün.
- [ ] **Step 5: Commit** – `git commit -m "Server: Fortschritt «von vorn» setzt fertig zurück"`

### Task 2: App – Room, lokaler Fortschritt, Sync-Regel, SyncWorker

**Files:**
- Modify: `gradle/libs.versions.toml` (room, ksp, work), `build.gradle.kts` (`alias(libs.plugins.ksp) apply false`), `app/build.gradle.kts` (Plugin `ksp`; `ksp { arg("room.schemaLocation", "$projectDir/schemas") }`; room-runtime, room-ktx, ksp(room-compiler), work-runtime-ktx; test: work-testing), `app/src/main/kotlin/app/dogear/app/App.kt`, `…/app/daten/ServerApi.kt` (implementiert `FortschrittServer`)
- Create: `app/src/main/kotlin/app/dogear/app/daten/lokal/{DogearDb,Entitaeten,Daos}.kt`, `…/daten/sync/{SyncRegel,FortschrittSpeicher,SyncWorker}.kt`, `app/schemas/` (exportiertes Schema v1, eingecheckt)
- Test: `app/src/test/kotlin/app/dogear/app/daten/sync/{SyncRegelTest,FortschrittSpeicherTest}.kt`, `…/daten/lokal/DaosTest.kt` (Robolectric, In-Memory-Room)

**Interfaces:**
- Consumes: `Fortschritt`, `FortschrittSetzen(vonVorn)` (Task 1); `Sitzung.zustand` (`serverUrl`, `benutzer`).
- Produces:
  - `@Entity("stand", primaryKeys = ["konto", "buchId"]) data class LokalerStand(val konto: String, val buchId: String, val fortschritt: String /* FortschrittSetzen als JSON */, val zeit: Long, val offen: Boolean, val vergleichen: Boolean, val ausdruecklichSeit: Long?)`
  - `enum class DownloadZustand { WARTET, LAEDT, FERTIG, FEHLER }`; `@Entity("download") data class Download(@PrimaryKey val buchId: String, val titel: String, val format: BuchFormat, val detail: String /* BuchDetail als JSON */, val zustand: DownloadZustand, val anteil: Float, val groesse: Long, val fehler: String?, val erstellt: Long)`
  - `StandDao`: `suspend fun holen(konto: String, buchId: String): LokalerStand?`, `suspend fun offene(konto: String): List<LokalerStand>`, `@Upsert suspend fun speichern(s: LokalerStand)`.
  - `DownloadDao`: `fun alle(): Flow<List<Download>>` (neueste zuerst), `fun beobachten(buchId: String): Flow<Download?>`, `suspend fun holen(buchId: String): Download?`, `@Upsert suspend fun speichern(d: Download)`, `suspend fun stand(buchId: String, zustand: DownloadZustand, anteil: Float, groesse: Long, fehler: String?): Int` (UPDATE, legt nie an), `suspend fun loeschen(buchId: String)`.
  - `@Database(entities = [LokalerStand::class, Download::class], version = 1) abstract class DogearDb`; `fun dogearDb(context: Context): DogearDb` (Datei `dogear.db`).
  - `SyncRegel.kt`: `fun istWeiter(lokal: FortschrittSetzen, server: Fortschritt): Boolean`; `sealed interface SyncEntscheid { data object Senden; data class Verwerfen(val server: Fortschritt) }`; `fun syncEntscheid(lokal: LokalerStand, server: Fortschritt?): SyncEntscheid`; `fun zusammenfuehren(alt: LokalerStand?, konto: String, buchId: String, neu: FortschrittSetzen, ausdruecklich: Boolean, zeit: Long, offen: Boolean): LokalerStand` – `ausdruecklichSeit` bleibt erhalten, solange die Zeile offen ist (eine spätere normale Speicherung hebt eine offene ausdrückliche Aktion nicht auf), und wird beim erfolgreichen Senden gelöscht. Werte aus Global Constraints.
  - `interface FortschrittServer { suspend fun fortschritt(id: String): Fortschritt?; suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen) }` (ServerApi hat beide schon).
  - `interface FortschrittWeg { suspend fun lesen(buchId: String): Fortschritt?; suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean = false) }`
  - `class FortschrittSpeicher(server: FortschrittServer, staende: StandDao, konto: suspend () -> String?, uhr: () -> Long, syncAnstossen: () -> Unit) : FortschrittWeg`, zusätzlich `suspend fun abgleichen()` und `suspend fun merken(buchId: String, server: Fortschritt?)`. Ablauf, pro Buch unter einem Mutex:
    - `schreiben`: ohne Konto nichts tun. Ist die Zeile nicht `vergleichen`: direkt `fortschrittSetzen`, bei Erfolg Zeile mit `offen=false`; bei `ApiFehler.NichtErreichbar` oder `AnmeldungAbgelaufen` Zeile mit `offen=true, vergleichen=true` speichern und `syncAnstossen()`. Ist die Zeile `vergleichen`: Zeile `offen=true` speichern und sofort für dieses Buch abgleichen (Fehler still). Wirft nie Netz- oder Anmeldefehler nach aussen.
    - Abgleich eines Buchs: Server-Stand lesen → `syncEntscheid`; `Senden` → setzen, `offen=false`, `ausdruecklichSeit=null`; `Verwerfen` → Server-Stand als Zeile übernehmen (`offen=false`, `vergleichen` bleibt `true`).
    - `lesen`: offene Zeile zuerst abgleichen; dann Server-Stand lesen, lokal merken und `vergleichen=false` setzen (neue Lesesitzung, ab jetzt wieder direkt). Offline: lokale Zeile als `Fortschritt(buchId, anteil, locator, fertig ?: false, aktualisiert = zeit, sekunden)` liefern; ohne Zeile den ursprünglichen `ApiFehler` werfen.
    - `merken(buchId, null)` legt eine Zeile «Anfang» an (`anteil 0`, `sekunden 0.0`, `zeit 0`, nicht offen), damit ein heruntergeladenes Buch ohne Server-Stand offline startet.
    - `abgleichen()`: alle offenen Zeilen des aktuellen Kontos; wirft `NichtErreichbar` weiter (für den Worker).
  - `class SyncWorker : CoroutineWorker` ruft `app.fortschritt.abgleichen()`; `NichtErreichbar` → `Result.retry()`, sonst `success()`. `fun syncPlanen(context: Context)`: eindeutige Arbeit `fortschritt-sync`, `ExistingWorkPolicy.KEEP`, `NetworkType.CONNECTED`, exponentielles Backoff ab 30 s.
  - `App`: `val db`, `val fortschritt: FortschrittSpeicher` (Konto = `"${z.serverUrl}|${z.benutzer}"` aus `sitzung.zustand.first()`); `syncPlanen` beim Start und jedes Mal, wenn die Sitzung von null auf angemeldet wechselt.

- [ ] **Step 1: Tests schreiben** – `SyncRegelTest`: `ohneServerStandSenden`, `weiterSenden` (lokal 0.5 vs Server 0.4), `gleichNichtSenden` (Differenz < 0.0001), `hoerbuchVergleichtSekunden` (lokal 120 s / Server 100 s → Senden, Anteil egal), `serverFertigGewinnt`, `lokalFertigGewinnt`, `ausdruecklichNeuerGewinnt` (lokal 0.1, `ausdruecklichSeit=2000`, Server 0.8 `aktualisiert=1000` → Senden), `ausdruecklichAelterVerliert` (`ausdruecklichSeit=500` → Verwerfen), `vonVornDannWeiterlesenBleibtAusdruecklich` (`zusammenfuehren` von offener ausdrücklicher Zeile mit normaler Speicherung → `ausdruecklichSeit` unverändert). `FortschrittSpeicherTest` mit Fake-Server und Fake-`StandDao` (Map): `onlineGehtDirektAuchRueckwaerts` (Server 0.8, schreiben 0.2 → Server 0.2), `offlineWirdOffenUndStoesstSyncAn`, `offlineHinterServerVerwirft` (offline 0.3, Server inzwischen 0.8, `abgleichen` → Server bleibt 0.8, Zeile 0.8 nicht offen), `nachVerwerfenKeinDirektesUeberschreiben` (danach online schreiben 0.31 → Server bleibt 0.8), `lesenBeendetVergleich` (danach `lesen`, dann schreiben 0.2 → Server 0.2), `lesenOfflineLiefertLokal`, `lesenOhneAllesWirft`, `abmeldenBehaeltOffene` (Konto null → `abgleichen` sendet nichts, Zeile bleibt offen; Konto zurück → gesendet), `anderesKontoSynctNicht`, `merkenOhneServerStandLegtAnfangAn`. `DaosTest`: `standUpsertUndOffene`, `downloadStandLegtNieAn` (UPDATE auf fehlende Zeile → 0), `alleNeuesteZuerst`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `./gradlew :app:assembleDebug` grün, `app/schemas/app.dogear.app.daten.lokal.DogearDb/1.json` erzeugt.
- [ ] **Step 5: Commit** – `git commit -m "App: lokaler Fortschritt mit Sync-Regel und SyncWorker"`

### Task 3: App – Downloads (Ablage, Herunterlader, DownloadWorker)

**Files:**
- Modify: `…/app/daten/ServerApi.kt` (Download-Funktionen, implementiert `DownloadQuelle`), `app/src/main/AndroidManifest.xml` (`FOREGROUND_SERVICE_DATA_SYNC`; `SystemForegroundService` von WorkManager mit `foregroundServiceType="dataSync"`, `tools:node="merge"`), `…/app/App.kt` (`val downloads: DownloadAblage`)
- Create: `app/src/main/kotlin/app/dogear/app/offline/{DownloadAblage,Herunterlader,DownloadWorker}.kt`
- Test: `app/src/test/kotlin/app/dogear/app/offline/{HerunterladerTest,DownloadAblageTest}.kt`, `app/src/test/kotlin/app/dogear/app/daten/ServerApiTest.kt` (ergänzt)

**Interfaces:**
- Consumes: `DownloadDao`, `Download`, `DownloadZustand`, `FortschrittSpeicher.merken` (Task 2); bestehende Routen.
- Produces:
  - `ServerApi`: `dateiLaden(id, ziel, laenge: (Long?) -> Unit = {})` (bestehende Funktion um den Rückruf mit `Content-Length` erweitert), `seiteLaden(id: String, index: Int, ziel: OutputStream)` (`/comic/seite/{index}?groesse=gross`), `spurLaden(id: String, index: Int, ziel: OutputStream, laenge: (Long?) -> Unit = {})`, `coverLaden(id: String, ziel: OutputStream)`; alle über einen gemeinsamen privaten Streaming-Weg (401 meldet ab wie bisher).
  - `interface DownloadQuelle` mit `buch`, `comicInhalt`, `hoerbuch`, `fortschritt` und den vier Ladefunktionen oben (ServerApi implementiert es).
  - Ablage-Layout unter `filesDir/downloads/<buchId>/`: `detail.json`, `cover.jpg`, `buch.epub` | `buch.pdf`, `inhalt.json` + `seiten/<index>.jpg` (Comic), `inhalt.json` + `spuren/<index>.audio` (Hörbuch). Buch-IDs nur `^[A-Za-z0-9_-]+$` (Regel aus `Publikationen` hierher verschieben).
  - `class Herunterlader(quelle: DownloadQuelle, ordner: File, freierSpeicher: () -> Long, merken: suspend (String, Fortschritt?) -> Unit)`: `suspend fun laden(detail: BuchDetail, anteil: suspend (Float) -> Unit): Long` (Bytes auf der Platte). Jede Datei über `<name>.teil` + Umbenennen; vorhandene fertige Seiten/Spuren werden übersprungen; Comic-Seiten zu zweit parallel, Anteil = fertige Seiten / Seiten; Hörbuch-Anteil = (fertige Spuren + Bruchteil der laufenden) / Spuren; Cover-Fehler werden ignoriert; zum Schluss `merken(id, quelle.fortschritt(id))`. Vorab: frei < `(dateiGroesse ?: 0) + 200 MB` → `ZuWenigSpeicher(frei: Long)`.
  - `class DownloadAblage(context: Context, dao: DownloadDao)`: `fun alle(): Flow<List<Download>>`, `fun beobachten(buchId: String): Flow<Download?>`, `suspend fun starten(detail: BuchDetail)` (Zeile `WARTET` + `DownloadWorker` als eindeutige Arbeit `download-<buchId>`, `REPLACE`, `CONNECTED`), `suspend fun loeschen(buchId: String)` (Arbeit abbrechen, Ordner und Zeile löschen; `stand` bleibt), `fun belegt(): Flow<Long>` (Summe `groesse`), `fun frei(): Long` (`StatFs(filesDir)`); lokale Kopie nur bei `FERTIG`: `suspend fun buchDatei(id): File?`, `comicInhalt(id): ComicInhalt?`, `seite(id, index): File?`, `hoerbuch(id): HoerbuchInhalt?`, `spur(id, index): File?`, `detail(id): BuchDetail?`, `cover(id): File?` (Cover auch schon ab `LAEDT`).
  - `class DownloadWorker : CoroutineWorker`: `setForeground` mit Benachrichtigung «Dogear lädt „<Titel>“» (Kanal «Downloads», Fortschrittsbalken), ruft `Herunterlader.laden`, schreibt `LAEDT`/Anteil höchstens alle 500 ms über `DownloadDao.stand` (gelöschte Zeile → Arbeit beenden, Ordner entfernen). Fehler → `FEHLER` mit Meldung: `NichtErreichbar` → `Result.retry()` bis `runAttemptCount` 5, dann «Server nicht erreichbar»; `AnmeldungAbgelaufen` → «Anmeldung abgelaufen»; `ZuWenigSpeicher` bzw. IOException «No space» → «Zu wenig Speicher (frei: 120 MB)»; Erfolg → `FERTIG`, `anteil 1`, `groesse`.
  - `fun groesseText(bytes: Long): String` in `DownloadAblage.kt`: < 1 MB → «< 1 MB», < 1000 MB → «123 MB», sonst «1.2 GB» (1 MB = 1 000 000 B).

- [ ] **Step 1: Tests schreiben** – `HerunterladerTest` (Fake-`DownloadQuelle`, `TemporaryFolder`): `epubLandetAlsBuchEpub`, `comicLaedtAlleSeitenGross` (Fake prüft `index` 0..n-1, `inhalt.json` vorhanden), `fortsetzenUeberspringtFertigeSeiten` (Seiten 0–4 liegen schon → nur 5..n-1 geladen), `abbruchLaesstKeineHalbenDateien` (Fake wirft bei Seite 3 `NichtErreichbar` → keine `*.teil`-Datei, Seiten 0–2 bleiben), `hoerbuchLaedtSpurenUndInhalt`, `coverFehlerStoertNicht`, `zuWenigSpeicherMeldet` (frei 100 MB, Datei 50 MB → `ZuWenigSpeicher`), `fortschrittWirdGemerkt`, `ungueltigeIdAbgelehnt` (`../x`). `DownloadAblageTest` (Robolectric): `nurFertigGiltAlsLokal` (Zeile `LAEDT` → `buchDatei` null, `FERTIG` → Datei), `loeschenEntferntOrdnerAberKeinenStand`, `groesseText` (999 999 → «< 1 MB», 123 400 000 → «123 MB», 1 234 000 000 → «1.2 GB»). `ServerApiTest.seiteLadenFragtGross`, `spurLadenMeldetLaenge`, `ladenMit401MeldetAb`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `assembleDebug` grün.
- [ ] **Step 5: Commit** – `git commit -m "App: Downloads per WorkManager"`

### Task 4: App – Leser und Player nutzen lokale Kopie und FortschrittSpeicher

**Files:**
- Modify: `…/app/lesen/readium/Publikationen.kt`, `…/lesen/readium/ReadiumReaderViewModel.kt`, `…/lesen/readium/ReadiumReaderScreen.kt` (Inhaltsverzeichnis meldet Sprung), `…/lesen/comic/ComicReaderViewModel.kt`, `…/lesen/comic/ComicReaderScreen.kt`, `…/hoeren/HoerFortschritt.kt`, `…/hoeren/WiedergabeDienst.kt`, `…/ui/Navigation.kt` (Fabriken bekommen `app.fortschritt`, `app.downloads`)
- Create: `…/app/lesen/comic/ComicQuelle.kt`
- Test: `app/src/test/kotlin/app/dogear/app/lesen/readium/ReadiumReaderViewModelTest.kt`, `…/lesen/comic/ComicReaderViewModelTest.kt`, `…/hoeren/HoerFortschrittTest.kt` (alle angepasst und ergänzt)

**Interfaces:**
- Consumes: `FortschrittWeg` (Task 2), `DownloadAblage` (Task 3).
- Produces:
  - `Publikationen(context, api, downloads: DownloadAblage)`: `oeffnen` nimmt `downloads.buchDatei(id)`, wenn vorhanden (ohne Netz), sonst wie bisher den Cache. Lässt sich eine heruntergeladene Datei nicht öffnen: Meldung «Download beschädigt – bitte löschen und neu laden», die Datei bleibt (nur die Cache-Kopie wird wie bisher gelöscht).
  - `ReadiumReaderViewModel(fortschritt: FortschrittWeg, buchId, format, oeffnen, einstellungsSpeicher, speicherScope)` statt `api`; `fun inhaltGewaehlt()`: der nächste `locatorGewechselt` mit kleinerem `totalProgression` wird mit `ausdruecklich = true` gespeichert.
  - `class ComicQuelle(api: ServerApi, downloads: DownloadAblage)`: `suspend fun inhalt(buchId: String): ComicInhalt` (lokal zuerst), `suspend fun seite(buchId: String, index: Int, kontext: Context): ImageRequest` (lokale `File`, sonst URL mit `authHeader`). `ComicReaderViewModel(fortschritt: FortschrittWeg, inhaltLaden: suspend (String) -> ComicInhalt, buchId, speicherScope)`; `ComicReaderScreen` holt Seiten über `ComicQuelle`.
  - `HoerFortschritt(speichern: suspend (FortschrittSetzen, ausdruecklich: Boolean) -> Unit, …)`; `fun sprung(vonSekunden: Double, nachSekunden: Double)` speichert sofort, `ausdruecklich = vonSekunden - nachSekunden > 31.0` (`internal fun ausdruecklichZurueck(von: Double, nach: Double): Boolean`). Die Aufrufer in `WiedergabeDienst` (`onPositionDiscontinuity` mit Seek) geben alte und neue Gesamtzeit mit.
  - `WiedergabeDienst.laden`: `HoerbuchInhalt`, `BuchDetail` und Cover aus `app.downloads`, wenn fertig; MediaItem-URI dann `Uri.fromFile(spur)`; Datenquelle `DefaultDataSource.Factory(this, OkHttpDataSource.Factory(http))` (Datei und HTTP). Startstand über `app.fortschritt.lesen` (offline: lokaler Stand). Der Stand-Check vor ▶ nach langer Pause (`vorAbspielen`) nutzt ebenfalls `app.fortschritt.lesen` statt `api.fortschritt`, damit offene Stände vorher nachgereicht sind.

- [ ] **Step 1: Tests schreiben** – `ReadiumReaderViewModelTest`: bestehende Tests auf Fake-`FortschrittWeg` umstellen; `offlineStartetAmLokalenStand`, `inhaltRueckwaertsIstAusdruecklich`, `inhaltVorwaertsNichtAusdruecklich`, `kaputterDownloadWirdNichtGeloescht` (über `Publikationen`-Fake: Meldungstext). `ComicReaderViewModelTest`: umstellen; `offlineOeffnetLokalenInhalt`. `HoerFortschrittTest`: umstellen; `kapitelZurueckIstAusdruecklich` (600 → 300 s), `minus30NichtAusdruecklich` (600 → 570 s), `nachSyncKeinRuecksprungAufAltenServerStand` (Fake-`FortschrittWeg`: offener lokaler Stand 900 s, Server 300 s; `lesen` gleicht ab und liefert 900 → `fremdeSekunden(…, lokal = 900.0)` ist null).
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `assembleDebug` grün.
- [ ] **Step 5: Commit** – `git commit -m "App: Leser und Player offline mit lokalem Fortschritt"`

### Task 5: App – Detail-Knöpfe, Downloads-Seite, offline starten, «Von vorn»

**Files:**
- Modify: `…/app/detail/DetailViewModel.kt`, `…/detail/DetailScreen.kt`, `…/start/StartScreen.kt`, `…/ui/Navigation.kt` (Konto-Menü «Downloads», Downloads-Seite als Vollbild wie der Player), `…/ui/Cover.kt` (lokales `cover.jpg` zuerst, über `val LocalDownloads = staticCompositionLocalOf<DownloadAblage?> { null }`, gesetzt in `Navigation`)
- Create: `…/app/offline/DownloadsScreen.kt`, `…/app/offline/DownloadsViewModel.kt`
- Test: `app/src/test/kotlin/app/dogear/app/detail/DetailViewModelTest.kt`, `…/offline/DownloadsViewModelTest.kt`

**Interfaces:**
- Consumes: `DownloadAblage`, `groesseText` (Task 3), `FortschrittWeg.schreiben(…, ausdruecklich = true)` (Task 2), `FortschrittSetzen.vonVorn` (Task 1), `WiedergabeVerbindung.stoppen()`.
- Produces:
  - `DetailViewModel(api, downloads, fortschritt, id)`: `api.buch` offline → `downloads.detail(id)` (als `Fertig`); `val download: StateFlow<Download?>`; `fun herunterladen()`, `fun loeschen()`, `fun vonVorn(istHoerbuch: Boolean)` (schreibt `FortschrittSetzen(anteil = 0.0, locator = null, sekunden = if Hörbuch 0.0 else null, vonVorn = true)` ausdrücklich, dann `aktualisieren()`).
  - Detail (nur für lesbare Formate und Hörbücher): ohne Download bzw. `FEHLER` «Herunterladen» (bei Fehler Meldung darunter, Knopf heisst «Nochmals»); `WARTET` «Wartet auf Verbindung …»; `LAEDT` «Wird heruntergeladen … 42 %» mit Balken und «Abbrechen»; `FERTIG` «Heruntergeladen (123 MB)» und «Löschen» mit Rückfrage «„<Titel>“ vom Gerät löschen? Dein Fortschritt bleibt erhalten.» Läuft dieses Hörbuch gerade, stoppt «Löschen» zuerst die Wiedergabe. «Von vorn beginnen» als Textknopf, sobald Fortschritt > 0.
  - Downloads-Seite: Kopf «Belegt: 812 MB · Frei: 23.4 GB»; Liste (Cover, Titel, Zustand bzw. Grösse, Löschen mit derselben Rückfrage); Tipp → Detail; leer: «Noch nichts heruntergeladen». `DownloadsViewModel(downloads)`: `val eintraege: StateFlow<List<Download>>`, `val belegt: StateFlow<Long>`, `fun frei(): Long`, `fun loeschen(buchId)`.
  - Start: im Fehlerfall `NichtErreichbar` unter der Fehlermeldung die Reihe «Heruntergeladen» (Kacheln aus `Download.detail`), Tipp → Detail.

- [ ] **Step 1: Tests schreiben** (Robolectric, In-Memory-`DogearDb`, echte `DownloadAblage`, `WorkManagerTestInitHelper.initializeTestWorkManager`) – `DetailViewModelTest.offlineZeigtLokalesDetail`, `herunterladenStartetAblage` (Zeile `WARTET`, Arbeit `download-<id>` eingereiht), `vonVornIstAusdruecklich` (Fake-`FortschrittWeg` bekommt `vonVorn=true`, `ausdruecklich=true`, Hörbuch `sekunden=0.0`); `DownloadsViewModelTest.listeUndBelegt`, `loeschenRuftAblage`.
- [ ] **Step 2: Rot prüfen** – `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen** – PASS; `ANDROID_SERIAL=<handy-seriennummer> ./gradlew :app:installDebug` (nur Debug-App; `pm list packages app.dogear` zeigt weiterhin beide).
- [ ] **Step 5: Commit** – `git commit -m "App: Herunterladen, Downloads-Seite, von vorn"`

### Task 6: Abschluss Teil 5

- [ ] **Step 1:** `./gradlew :shared:test :server:test :app:testDebugUnitTest` grün; `nix build .#server` grün.
- [ ] **Step 2:** App `versionCode 5`, `versionName "0.5.0"`; Server-Version `0.5.0` in `build.gradle.kts` und `nix/server.nix`; README/README.de Status «Teil 5: Offline und Sync»; THIRD_PARTY_NOTICES um Room und WorkManager (Apache-2.0) ergänzen.
- [ ] **Step 3:** `git commit -m "Teil 5 fertig: Offline-Downloads und Sync"`.
- [ ] **Step 4 (Controller mit Betreiber, Debug-App):** je ein EPUB, einen CBR-Comic und ein Hörbuch herunterladen, Grössen in der Downloads-Seite prüfen; Flugmodus; App neu starten → Start zeigt «Heruntergeladen», alle drei öffnen sich, lesen bzw. hören; Netz an → Fortschritt erscheint im Web bzw. per `GET /api/buch/{id}/fortschritt`. Konflikt: offline bis 30 %, im Web auf 60 % → nach dem Sync bleibt 60 %. «Von vorn» offline → nach dem Sync 0 %. Server-Teil wirkt erst nach `nix flake update dogear` + `fr` durch den Betreiber. Release-APK erst nach diesem Test.
