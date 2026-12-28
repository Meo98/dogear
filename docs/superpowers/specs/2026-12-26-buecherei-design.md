# Liber – Design

Stand: 2026-12-26. Status: vom Betreiber freigegeben (2026-12-26).

> Name: bis 0.6.0 hiess das Projekt **Dogear** (Eselsohr-Icon, Pakete `app.dogear.*`, Dienst `dogear`).
> Seit 0.6.1 (Entscheid 2026-12-28) heisst es **Liber** (lat. «Buch»), Icon Pergamentrolle, Pakete
> `app.liber.*`. Die Pläne unter `docs/superpowers/plans/` bis Teil 5b sind historisch und behalten
> den alten Namen; neue Pläne heissen `…-liber-…`.

## Absicht und Warum

Der Betreiber hat auf meo einen Medienserver (siehe `~/nixos-config/modules/meo/medien-anfragen.nix`).
Für Bücher laufen heute zwei getrennte Apps:

- **Audiobookshelf (ABS)** :13378, Tailnet :8922 – Bibliothek, Hörbuch-Wiedergabe, E-Book-Anzeige,
  Fortschritt pro Konto.
- **Shelfmark** :8084, Tailnet :8923 – Suche über Prowlarr, Download über SABnzbd (Usenet),
  legt Dateien nach `/srv/medien/buecher` bzw. `/srv/medien/hoerbuecher`.

Was stört (den Betreiber):

1. Das Aussehen beider Apps.
2. Das Hin und Her zwischen zwei Apps (suchen/anfordern hier, lesen/hören dort).
3. Auf dem Handy lassen sich Bücher nicht öffnen. Befund: in `/srv/medien/buecher` liegen nur zwei
   **CBR**-Comics (RAR, je ~430–550 MB); die ABS-Handy-App kommt damit nicht klar.

Liber ist **eine** Oberfläche für Suchen, Anfordern, Lesen und Hören, im Stil von Google Books,
als **echte Android-App** und als **Web-Oberfläche mit gleichem Funktionsumfang** (beides Vorgabe des
Betreibers).

## Erfolg

- Der Betreiber öffnet nur noch Liber (Handy und Browser), nie mehr ABS oder Shelfmark direkt.
- Ein Titel, der nicht da ist, lässt sich in Liber suchen, anfordern und nach dem Download
  lesen/hören, ohne die App zu wechseln.
- Die zwei vorhandenen CBR-Comics öffnen sich auf dem Handy flüssig.
- Ein Hörbuch läuft im Hintergrund mit Sperrbildschirm- und Kopfhörersteuerung.
- Heruntergeladene Bücher/Hörbücher gehen im Flugmodus; der Fortschritt erscheint danach im Web.

## Ziele

- Startseite: «Weiterlesen / Weiterhören» (mit Fortschritt), «Meine Bücher» als Cover-Raster,
  Filter Alle | Bücher | Hörbücher, «Neu hinzugefügt».
- Detailseite wie ein Shop-Eintrag: grosses Cover, Titel, Autor, Reihe, Beschreibung, Dauer bzw.
  Seiten, Knöpfe «Lesen»/«Anhören», «Herunterladen», Fortschritt.
- Suche: zuerst Treffer aus der eigenen Bibliothek, darunter Treffer aus den Quellen (Shelfmark)
  mit «Anfordern». Danach sichtbarer Stand: wartet → lädt → fertig (→ erscheint in der Bibliothek).
- Verlauf: was zuletzt gelesen/gehört wurde, mit Datum und Stand; abgeschlossene Bücher.
- Reader: EPUB, PDF, CBZ, CBR; MOBI/FB2/AZW3 über Umwandlung nach EPUB (siehe unten).
  Schriftgrösse, Hell/Sepia/Dunkel, Inhaltsverzeichnis, Fortschritt in %.
- Comic-Ansicht: Seiten blättern, zoomen, Doppelseite im Querformat.
- Hörbuch-Player: Kapitel, ±30 s, Geschwindigkeit, Schlaftimer, Hintergrund, Media-Session.
- Offline (nur App, Vorgabe des Betreibers): pro Buch herunterladen, Speicherplatz anzeigen, löschen;
  Fortschritt wird lokal gespeichert und beim nächsten Kontakt synchronisiert.
- Anmeldung mit dem bestehenden ABS-Konto.

## Nicht-Ziele

- Kein Ersatz des Unterbaus: ABS und Shelfmark bleiben, nur unsichtbar.
- Kein Zugriff aus dem offenen Internet (nur Tailnet, wie die anderen Dienste).
- Keine Filme/Serien/Musik. Kein Play-Store-Release, kein iOS.
- Keine Auswahl von Indexern/Quellen durch Claude – das entscheidet der Betreiber.

## Anti-Ziele (wäre ein Fehlschlag, auch wenn es technisch läuft)

- Sieht aus wie ABS mit anderer Farbe.
- Man muss für einen Schritt doch wieder ABS oder Shelfmark öffnen.
- Ein 500-MB-CBR wird am Stück aufs Handy geladen, bevor die erste Seite erscheint.
- Offline gelesener Fortschritt geht verloren oder überschreibt einen weiteren Stand.
- Name, Logo oder Farben von Google werden kopiert (nur Aufbau und Bedienidee übernehmen).

## Randbedingungen

- Server: meo (NixOS-Flake `~/nixos-config`), später Umzug auf N100-Mini-PC. Dienst deklarativ als
  NixOS-Modul, keine imperativen Installationen.
- Tailnet-Freigabe über `tailscale serve` wie die anderen Dienste. Vorschlag: intern
  `127.0.0.1:8095`, Tailnet **:8924** (8920–8923 belegt; nie derselbe Port wie der Dienst,
  sonst EADDRINUSE).
- Geheimnisse (ABS-/Shelfmark-Schlüssel) zur Laufzeit aus `/var/lib/medien-geheimnisse`,
  nie im Repo (nixos-config ist öffentlich).
- Handy: Android-Gerät des Betreibers, adb-Seriennummer `<handy-seriennummer>` (immer `adb -s` verwenden,
  sonst trifft adb den Chromecast). Android-SDK auf meo unter `~/Android/Sdk` (android-dev.nix).
- Code-Kommentare und Oberfläche auf Deutsch.

## Bauweisen (Approaches)

- **A) Eine Web-App, per Capacitor als APK verpackt.** Ein Code, am schnellsten. Verworfen:
  Der Betreiber will eine echte Android-App.
- **B) Echte Android-App (Kotlin/Compose) + eigene Web-Oberfläche + kleiner Vermittler-Server.**
  Bestes Handy-Gefühl, zwei Oberflächen-Codebasen. **Vom Betreiber gewählt.**
- **C) ABS-Web und ABS-App forken und umgestalten.** Schnell alle Funktionen, aber Dauerkonflikte
  mit Upstream, Shelfmark müsste eingeflickt werden, CBR-Problem bleibt. Verworfen.

## Aufbau

```
 Android-App (Kotlin)        Browser (SvelteKit, statisch)
          \                     /
           \  HTTPS (Tailnet :8924)
            v                 v
        Liber-Server (Kotlin/Ktor, 127.0.0.1:8095)
          |            |                 |
   ABS-API :13378   Shelfmark :8084   /srv/medien/buecher (Comics lesen)
```

Technikwahl Server Kotlin/Ktor und Web SvelteKit: **Claudes Entscheid** (geteilte Datenmodelle mit
der App; statischer Web-Build, den der Server ausliefert). Der Betreiber hat nicht widersprochen.

### Liber-Server

- Einzige Schnittstelle für App und Web; liefert auch die statische Web-Oberfläche aus.
- **Anmeldung:** reicht Benutzername/Passwort an ABS `/login` weiter; der Client erhält ein Token,
  mit dem der Server im Namen des Kontos bei ABS anfragt.
- **Bibliothek/Fortschritt/Verlauf:** Durchreichen bzw. Umformen der ABS-API (Bibliotheken,
  Items, `/api/me/progress`, Hörsitzungen, Cover). ABS bleibt Quelle der Wahrheit.
- **Suche/Anfordern/Stand:** über die Shelfmark-HTTP-API (Endpunkte aus Shelfmark-Quellcode bzw.
  laufender Instanz ermitteln). Nach fertigem Download ABS-Bibliotheksscan anstossen.
- **Comics:** CBR/CBZ serverseitig öffnen (unrar/libarchive), Seitenliste liefern, einzelne
  Seiten als verkleinertes WebP/JPEG mit Platten-Cache. Offline-Download eines Comics = die
  verkleinerten Seitenbilder, nicht das Original-Archiv (Claudes Entscheid: spart Platz am Handy).
- **Gemeinsame Datenmodelle** als Kotlin-Modul, das Server und App teilen.
- NixOS-Modul `modules/meo/liber.nix` in nixos-config: systemd-Dienst, eigener Benutzer in
  Gruppe `medien` (lesend auf `/srv/medien`), tailscale-serve-Unit für :8924. Paket per Nix gebaut.

### Android-App (Kotlin, Jetpack Compose, Material 3)

- Lesen: **Readium Kotlin Toolkit** für EPUB und PDF; eigener Compose-Seitenblätterer für Comics
  (Seiten vom Server, Zoom, Doppelseite quer).
- Hören: **Media3/ExoPlayer** mit `MediaSessionService` (Hintergrund, Sperrbildschirm,
  Bluetooth-Tasten), Kapitel aus ABS.
- Offline: Downloads per WorkManager in den App-Speicher; lokale Datenbank (Room) mit Titeln,
  Dateien und ausstehenden Fortschritts-Updates.
- Sync-Regel (Claudes Entscheid): Jedes Update trägt einen Zeitstempel. Beim Abgleich gewinnt der
  **weitere** Stand. Bewusstes Zurückspringen («von vorn», Kapitel zurück) wird als ausdrückliche
  Aktion mit Zeitstempel übertragen und gewinnt dann.
- Server-Adresse in der Anmeldemaske einstellbar (Vorgabe: Tailnet-URL von meo :8924).
- Debug-Build mit eigenem Schlüssel, per `adb -s <handy-seriennummer> install` aufs Handy.

### Web-Oberfläche (SvelteKit, statischer Build)

- Gleiche Seiten und Funktionen wie die App, ausser Offline-Downloads.
- Lesen: **Readium TS-Toolkit** (bzw. Thorium Web als Vorlage) für EPUB, **PDF.js** für PDF,
  Comics über dieselben Server-Seitenbilder wie die App.
- Hören: HTML5-Audio mit Media-Session-API.

### Aussehen

Aufbau nach Google Books, eigene Marke «Liber»:

```
┌──────────────────────────────────────┐
│ 🔍 Bücher und Hörbücher suchen        │
│ Weiterlesen / Weiterhören             │
│ [Cover 37%] [Cover 🎧 2:14 h übrig]   │
│ Meine Bücher   ·  Alle | Bücher | 🎧  │
│ [▢][▢][▢][▢]                          │
├──────────────────────────────────────┤
│ Start   Bibliothek   Suchen   Verlauf │
└──────────────────────────────────────┘
```

Viel Weissraum, Cover im Mittelpunkt, Material 3 mit eigener Akzentfarbe, Dunkelmodus.
Im Web: obere Leiste mit Suche, links Navigation, Raster passt sich der Breite an.

## Entscheide nach Builder-Prüfung (Claudes Entscheide, vom Betreiber prüfbar)

- **Eigener Speicher:** Der Server hat eine kleine SQLite-DB in `/var/lib/liber`
  (StateDirectory). Sie hält: Zuordnung Shelfmark-Anfrage → späteres ABS-Item, Anfrage-Stand,
  Fortschritts-Ereignisse mit Zeitstempel (für die Sync-Regel). ABS bekommt weiterhin jeden
  gültigen Stand und bleibt Quelle der Wahrheit für Bibliothek und letzten Fortschritt.
- **Geltung der Sync-Regel:** Nur für Updates, die die App offline gesammelt hat und später
  nachreicht. Online-Schreibvorgänge (Web und App) gehen direkt durch, auch rückwärts.
- **Mehrere Konten:** Jedes ABS-Konto darf suchen und anfordern und sieht nur seine eigenen
  Anfragen. Den Bibliotheksscan stösst der Server mit einem eigenen ABS-Admin-Schlüssel an
  (aus `/var/lib/medien-geheimnisse`), nicht mit dem Benutzer-Token.
- **MOBI/FB2/AZW3:** Der Server wandelt beim ersten Öffnen mit Calibre `ebook-convert` nach EPUB
  um und legt das Ergebnis in den Cache. App und Web lesen dann dasselbe EPUB. Beim Anfordern
  wird EPUB bevorzugt, wenn Shelfmark mehrere Formate anbietet.
- **Audio:** läuft durch den Liber-Server (Range-Requests durchreichen). So bleibt es bei
  einer einzigen Adresse; ABS muss nicht mehr im Tailnet hängen.

## Leseposition genau zwischen Geräten (Vorgabe des Betreibers: «genau»)

- Auf beiden Seiten läuft **dieselbe Reader-Familie: Readium**. Die App nutzt das Kotlin-Toolkit, das
  Web das TS-Toolkit. Beide verwenden das **Readium-Locator**-Format (JSON mit `href`,
  `progression`, `totalProgression`, `position` und Textausschnitt vor/nach der Stelle). Ein
  Locator aus der App lässt sich deshalb im Web direkt öffnen und umgekehrt. Es braucht keine
  Umrechnung. Google Books macht es im Prinzip gleich: eine Engine, die Position liegt auf dem Server.
- Das TS-Toolkit liest kein rohes EPUB, sondern Readium-Web-Publications. Diese liefert ein
  **Readium-Publikationsserver** (go-toolkit) auf meo, nur auf localhost. Der Liber-Server reicht
  ihn durch. Ob das go-toolkit in nixpkgs ist oder ob man es paketiert, prüft der Builder.
- Der Locator wird als JSON im ABS-Feld `ebookLocation` gespeichert, der Prozentwert zusätzlich in
  `ebookProgress`. Zur Sicherheit legt ihn die Liber-DB mit Zeitstempel ebenfalls ab.
- PDF: Die Position ist die Seitennummer plus Scrollanteil, auf beiden Seiten exakt.
  Comics: Seitenindex. Hörbücher: Sekunden.
- Abnahme: In der App mitten in einem Absatz eines EPUB stoppen, im Web öffnen. Derselbe Absatz
  muss oben stehen, ebenso in umgekehrter Richtung.
- Risiko: Das Readium-TS-Toolkit ist jünger als das Kotlin-Toolkit. Falls es für ein Buch
  versagt, fällt das Web auf `totalProgression` zurück. Die App bleibt davon unberührt.

## Reihenfolge (Vorgabe des Betreibers: Handy hat Vorrang)

1. Server-Grundgerüst + NixOS-Modul + Anmeldung + Bibliothek.
2. App: Start, Bibliothek, Detailseite, Comic-Reader (CBR), EPUB/PDF mit Readium, Fortschritt.
   Das ist der erste nutzbare Stand und löst das heutige Handy-Problem.
3. App: Hörbuch-Player.
4. App: Suche + Anfordern + Anfrage-Stand.
5. App: Offline-Downloads + Sync.
6. Web-Oberfläche mit allen Funktionen, inklusive Readium-Web und Prüfung der genauen Position.
7. Verwaltung in Liber (siehe unten).
8. KI-Vorlesen (siehe unten).

## Verwaltung in Liber (Wunsch des Betreibers, 2026-12-27)

Ziel: Für alltägliche Pflege muss niemand mehr die Audiobookshelf-Oberfläche öffnen.

- In Liber (App und Web), über die ABS-API durch den Liber-Server:
  Bibliothek scannen; fehlende und doppelte Einträge anzeigen und entfernen (nur den Eintrag,
  nie Dateien); Titel, Autor, Reihe, Beschreibung und Cover bearbeiten; Metadaten automatisch
  abgleichen («Match», z. B. für Titel, die nur Dateinamen mit Unterstrichen sind).
- Rechte: nur für ABS-Konten mit den nötigen Rechten (Admin bzw. Update/Delete); sonst ausgeblendet.
- Ausweichweg, wo eine Funktion nicht übertragbar ist: ein Knopf öffnet Audiobookshelf direkt an
  der passenden Stelle (z. B. die Seite genau dieses Buchs). Auf dem Handy die ABS-App per
  Deep-Link, falls installiert, sonst die ABS-Weboberfläche.

## KI-Vorlesen (Wunsch des Betreibers, 2026-12-27)

Ziel: Bücher ohne Hörbuch lassen sich als natürlich klingendes Hörbuch anhören – Figuren mit eigenen
Stimmen, Sachbücher lebendig erzählt, nicht elektronisch oder eintönig.

- Ein von Menschen gesprochenes Hörbuch hat immer Vorrang; KI-Vorlesen wird nur angeboten, wenn
  kein Hörbuch zum Buch vorhanden ist, und ist überall als «KI-Stimme» gekennzeichnet.
- Umsetzung als eigener Dienst auf meo mit der RTX-GPU: wandelt ein EPUB im Hintergrund in ein
  Hörbuch um (Kapitel, Erzählstimme, nach Möglichkeit Figurenstimmen); das Ergebnis landet als
  normales Hörbuch in Audiobookshelf, damit Liber-Player, Fortschritt und Offline unverändert gehen.
- Liber: Knopf «Mit KI-Stimme vorlesen lassen» auf der Detailseite eines Buchs ohne Hörbuch,
  Stand der Umwandlung wie bei «Meine Anfragen».
- Vor dem Bauen frisch recherchieren: TTS-Modelle mit gutem Deutsch und offener Lizenz
  (z. B. Chatterbox, XTTS-v2-Lizenz beachten, Kokoro, Piper), fertige Werkzeuge (ebook2audiobook),
  Sprecherzuordnung für Figuren (z. B. lokale KI), GPU-Bedarf und Dauer pro Buch.

## Dem Builder überlassen

- Genaue Shelfmark- und ABS-Endpunkte, Token-Handhabung zwischen Client und Server.
- Projektstruktur (Vorschlag: Gradle-Multimodul `shared`, `server`, `app`; `web/` daneben).
- Cache-Grössen, Bildgrössen für Comic-Seiten, Paginierung.
- Akzentfarbe, Icon, Schrift (nicht Google-eigen).
- Tests: Server mit Ktor-Testhost gegen aufgezeichnete ABS-/Shelfmark-Antworten; Sync-Regel mit
  Unit-Tests; Ende-zu-Ende auf dem echten Handy per adb.
