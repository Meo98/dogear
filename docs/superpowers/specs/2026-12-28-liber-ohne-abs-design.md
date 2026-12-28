# Liber ohne Audiobookshelf – Design

Stand: 2026-12-28. Status: Entwurf, Freigabe durch den Betreiber offen.
Ausgangslage: Liber 0.8.0 (main `22feb34`), ABS 2.38.0 auf meo.

Grundlagen (Recherche, nicht im Repo eingecheckt):
`.superpowers/sdd/abloesung-recherche-abs.md` (Abhängigkeiten, Migrationsfakten) und
`.superpowers/sdd/abloesung-recherche-scanner.md` (Scanner, Metadaten, Auth, Suche, Anbieter).
Dieses Dokument ersetzt im Haupt-Design (`2026-12-26-buecherei-design.md`) das Nicht-Ziel
«Kein Ersatz des Unterbaus: ABS bleibt» und den Ausweichknopf «In Audiobookshelf öffnen».
Shelfmark bleibt unverändert.

## Absicht und Warum

Liber reicht heute Bibliothek, Konten, Fortschritt und Verwaltung an ABS durch. ABS ist damit
Quelle der Wahrheit, obwohl der Betreiber es nie mehr öffnet. Das kostet:

1. Workarounds für ABS-Eigenheiten im Code (zweistufiges «von vorn», `isFinished` nur true
   weiterreichen, Auto-unfertig, `extraData.progress`).
2. ABS-Formen (`AbsItem`, `AbsFortschritt`, `zuKurz()`) stecken tief in `Leseprofil`, `Regeln`,
   `Vorschlaege` und `Abgleich`. Jede neue Funktion (Teil 9 Markieren, Podcasts) müsste wieder
   um ABS herumbauen.
3. Ein zweiter Dienst mit eigener Oberfläche, eigenem Port im Tailnet (:8922) und eigener
   Angriffsfläche läuft nur, damit Liber ihn fragen kann.
4. Verwaltung geht nur so weit, wie die ABS-API reicht (Scan nur mit Admin-Token, Cover nur in
   ABS-Metadaten, kein echtes Löschen ohne ABS).

Vorgabe des Betreibers (2026-12-28): **Weg A.** Der Liber-Server übernimmt Bibliothek, Konten
und Fortschritt. ABS läuft parallel weiter, bis die Übernahme geprüft ist, dann wird es
abgeschaltet.

## Erfolg

- App und Web verhalten sich für den Betreiber wie vorher: gleiche Bücher, gleiche Cover,
  gleicher Stand, gleiche Offline-Downloads. Einziger sichtbarer Unterschied: einmal neu anmelden.
- Ein Download über Shelfmark erscheint ohne ABS in der Bibliothek (Watcher).
- `services.audiobookshelf` ist aus der NixOS-Config entfernt, Liber läuft trotzdem.
- Kein Fortschritt, keine von Hand geänderte Angabe und kein Cover ging verloren
  (Prüfliste unten ist grün).

## Ziele

- Eigene Bibliothek im Liber-Server: Scanner, Watcher, Metadaten aus den Dateien, Cover, Suche.
- Eigene Konten: Anmeldung, Tokens, Passwörter, minimale Benutzerverwaltung in App und Web.
- Eigener Fortschritt mit Libers eigenen Regeln statt ABS-Semantik.
- Eigene Verwaltung: Metadaten und Cover bearbeiten, Abgleich mit Anbietern, Eintrag entfernen,
  Buch samt Dateien löschen.
- Einmalige, geprüfte Übernahme aller Daten aus ABS mit gleichen IDs.
- Umschalten und Rückfall sind eine Einstellung, kein Umbau.
- Eigenes Backup von `liber.db` und Cover-Ablage.

## Nicht-Ziele

- Kein Chromecast, kein HLS/Transcoding (Liber streamt Dateien direkt, wie heute).
- Keine Podcasts in dieser Stufe (später eigene Stufe, RSS). Keine ABS-Collections, Playlists,
  Freigaben, RSS-Feeds nach aussen, E-Mail/E-Reader, Apprise, API-Keys, OIDC.
- Keine Hörstatistik und keine ABS-Lesezeichen (beide leer; Schema für Lesezeichen kommt mit
  Teil 9).
- Keine Bibliotheks- oder Tag-Grenzen je Benutzer. Kein Upload von Büchern über die Oberfläche
  (Zufluss bleibt Shelfmark).
- Keine Übernahme der ABS-Hörsitzungen, Geräte, Sessions und des `tokenSecret`.
- Keine Übungen für den Betreiber; gebaut wird subagent-getrieben.

## Anti-Ziele (wäre ein Fehlschlag, auch wenn es technisch läuft)

- Ein offline geladenes Buch in der App ist nach dem Umschalten weg, wird neu geladen oder
  zeigt einen anderen Stand (Buch-ID oder Spur-Index hat sich geändert).
- Ein Rescan überschreibt einen von Hand korrigierten Titel oder ein hochgeladenes Cover.
- Ein verschobener oder neu geladener Ordner verliert seinen Fortschritt.
- Ein fehlendes Buch wird automatisch samt Fortschritt gelöscht.
- Die ABS-DB-Kopie (Hashes, Tokens) landet im Repo, in Syncthing (`~/Dokumente`!) oder bleibt
  nach der Übernahme liegen.
- Rückfall auf ABS geht nur mit Code-Änderung.
- Die Startseite «Weiterlesen» zeigt nach dem Umschalten andere Bücher als vorher.

## Randbedingungen

- Datenbestand heute: 1 Benutzer (`meo`, root), 2 Bibliotheken (`/srv/medien/buecher`,
  `/srv/medien/hoerbuecher`), 5 Items, 3 Fortschrittseinträge, sonst alles leer.
  Das Design muss trotzdem für einige tausend Titel tragen.
- ABS-Einstellungen `storeMetadataWithItem=false`, `storeCoverWithItem=false`: von Hand
  geänderte Metadaten und Cover leben **nur** in der ABS-DB und in
  `/var/lib/audiobookshelf/metadata/items/<id>/cover.jpg`.
- Die libraryItem-UUIDs und die User-UUID stecken in `liber.db` (`anfrage`, `lieblingsgenre`,
  `gesperrt`, `vorschlag_cache`), in der App (Room `stand`, `downloads/<buchId>/`,
  `spuren/<index>.audio`) und in Caches. Der App-Konto-Schlüssel ist `"<serverUrl>|<benutzer>"`.
- Server: Kotlin/Ktor, SQLite über sqlite-jdbc 3.55.0.0 (FTS5 enthalten). Nix-Wrapper
  `nix/server-jvm.nix`; Abhängigkeiten über `deps.json`.
- NixOS-Modul `~/nixos-config/modules/meo/liber.nix`, heute `ReadOnlyPaths=[/srv/medien]`.
  nixos-config ist öffentlich: keine Geheimnisse hinein.
- Beide Hosts dry-builden vor dem Push (Liber läuft nur auf meo, das Modul darf meo-work nicht
  brechen).

## Bauweisen

- **Status quo: ABS behalten.** Nullaufwand, alles läuft. Bleibt der Vergleichsmassstab: Die
  Ablösung lohnt sich nur, wenn sie nichts verliert und die Workarounds wirklich verschwinden.
- **A) Liber-Server übernimmt nativ** (Bibliothek, Konten, Fortschritt, Verwaltung im Server,
  eine SQLite-DB). App und Web sprechen weiter nur mit dem Liber-Server und merken kaum etwas.
  **Vom Betreiber gewählt.**
- **B) Nur die App macht es selbst** (Bibliothek und Stand lokal, Server nur Dateiablage).
  Verworfen: Das Web hätte keine Quelle für Stand und Bibliothek, mehrere Geräte und Konten
  bräuchten trotzdem einen Server, die Sync-Regel würde zum verteilten Problem, und Shelfmark,
  Abgleich, Vorschläge und Verwaltung leben schon im Server.

## Aufbau

```
 Android-App              Browser (Svelte-SPA)
        \                    /
         \  HTTPS (Tailnet :8924)
          v                  v
        Liber-Server (Ktor, 127.0.0.1:8095)
          |  Routen (unverändert für Clients)
          |  Domäne: Buch, Fortschritt, Konto
          |  Bibliothek-Schnittstelle
          +-- AbsBibliothek   (heute: AbsClient, AbsVerwaltung)
          +-- NativeBibliothek (liber.db, Scanner, Watcher, /srv/medien)
          |
        Shelfmark :8084        ffprobe, unrar, PDFBox, readium
```

### Eine Schnittstelle, zwei Umsetzungen (Entscheid Claude)

- Im Server gibt es eine Schnittstelle für alles, was heute an ABS geht: Konto
  (anmelden, Token prüfen, Rechte), Bibliothek (Liste, Buch, Datei, Spur, Cover, Suche),
  Fortschritt (lesen, schreiben, «weiter», Verlauf), Verwaltung (Metadaten, Cover, Treffer,
  Eintrag entfernen, Löschen, Scan).
- Routen, `Leseprofil`, `Regeln`, `Vorschlaege` und `Abgleich` arbeiten nur noch mit eigenen
  Domänenobjekten (`Buch`, `Spur`, `Kapitel`, `Fortschritt`, `Konto`), nie mehr mit `AbsItem`.
  Die ABS-Umsetzung übersetzt an ihrer Grenze.
- Umschalten per Env `LIBER_BACKEND=abs|nativ` (Vorgabe `abs`, bis umgeschaltet ist).
  Parallelphase, Umschalten und Rückfall sind damit je eine Zeile in `liber.nix`.
- Die ABS-Umsetzung wird nach geprüftem Umschalten und Ablauf des Rückfallfensters entfernt
  (eigener kleiner Schritt in Etappe 3), nicht vorher.

### Bibliothek: Scanner, Watcher, Identität

- Wurzeln: `/srv/medien/buecher` und `/srv/medien/hoerbuecher` (Env, wie `MEDIEN_DIR`).
  Ein Item ist eine Einzeldatei (EPUB, PDF, CBZ, CBR, MOBI, AZW3, FB2) oder ein Ordner mit
  mindestens einer Audiodatei. Regeln für Item-Grenzen wie ABS (gleicher Ordner = ein Item).
- Identität (Entscheid Claude): 1. exakter Pfad, 2. `(dev, ino)` unter den fehlenden Items,
  3. Fingerprint (Summe der Dateigrössen + Hash über erste und letzte 64 KiB der grössten
  Datei). Nichts gefunden = neues Item mit neuer UUID. Fehlende Items werden nur markiert
  (`fehlt_seit`), nie automatisch gelöscht; Fortschritt bleibt.
- Watcher: JDK-`WatchService` (inotify) mit eigener Rekursion, Debounce 10 s je Item-Ordner,
  Stabilitätsprüfung (Grösse und mtime zweimal gleich), temporäre Namen ignoriert (`.*`,
  `*.part`, `*.tmp`, `_UNPACK_*` usw.). `OVERFLOW` löst einen Vollscan aus.
- Netz darunter: Vollscan nächtlich (systemd-Timer oder interner Zeitplan), Schnellscan nur über
  `stat` beim Start. «Bibliothek scannen» in der Verwaltung löst denselben Vollscan aus.
- Entfernte Einträge («Eintrag entfernen», Datei bleibt) kommen auf eine Ignorierliste, damit der
  nächste Scan sie nicht wieder anlegt. In der Verwaltung lässt sich das zurücknehmen.

### Metadaten aus den Dateien (Entscheid Claude)

- EPUB: eigener Parser (`java.util.zip` + jsoup-XML): Titel, Autoren mit Rolle, Sprache, ISBN,
  Beschreibung, Verlag, Datum, Reihe (zuerst EPUB3 `belongs-to-collection`, dann `calibre:series`),
  Cover (EPUB3 `cover-image`, EPUB2 `meta name=cover`, `guide`, erstes Bild).
- PDF: PDFBox 3.x (`/Info` plus XMP), Cover = Seite 1 gerendert, mit Timeout und Temp-Datei-Cache.
- CBZ/CBR: `ComicInfo.xml` (Titel, Reihe, Nummer, Autor, Zusammenfassung, Jahr, Sprache), Cover
  = FrontCover-Seite oder erstes Bild in natürlicher Sortierung. CBR über das vorhandene `unrar`.
- Audio: `ffprobe -of json -show_format -show_chapters -show_streams`. Nix-Wrapper bekommt
  `ffmpeg-headless` in den PATH (Env `FFPROBE` wie `UNRAR`). Tag-Mapping wie ABS
  (Buchtitel aus `album`, Autor `album_artist`/`artist`, Sprecher `narrator`/`composer`,
  Reihe `series`/`mvnm`/`grouping`). Spur-Reihenfolge: Track-/Disc-Tag, sonst natürliche
  Sortierung des Dateinamens, nie mtime. Ohne eingebettete Kapitel: eine Spur je Kapitel,
  Titel = Dateiname (wie heute).
- Rangfolge: eingebettete Metadaten > OPF/NFO/`metadata.json` im Ordner > Ordnername
  (`Autor/Reihe/Titel`, Muster wie ABS `getBookDataFromDir`, plus «Reihe Nr - Titel»).
- Ein Feld, das jemand von Hand oder per Abgleich gesetzt hat, überschreibt kein Scan mehr
  (Merker je Buch und Feld). Übernommene ABS-Metadaten gelten als von Hand gesetzt.

### Cover

- Ablage: Original je Buch in `/var/lib/liber/cover/<buchId>/` (Upload, Abgleich, Übernahme aus
  ABS, extrahiertes Bild). Daraus JPEG-Vorschauen (q ≈ 85, 400 px Breite wie ABS heute, weitere
  Grössen nach Bedarf) im Cache, Schlüssel enthält einen Hash der Quelle.
- Cover-URL bleibt `/api/buch/{id}/cover`; mit Versionsparameter darf der Client lange cachen.
- ImageIO + TwelveMonkeys (schon da, `imageio-jpeg` für CMYK ergänzen). Nie hochskalieren.

### Suche

- SQLite FTS5 mit `unicode61 remove_diacritics 2` über Titel, Autor, Reihe (und Beschreibung mit
  kleinem Gewicht, `bm25`). Eigene deutsche Normalisierung vor dem Indexieren und Abfragen
  (Entscheid Claude): Kleinschrift, `ß→ss`, Umlaute zusätzlich als `ae/oe/ue` indexiert,
  damit «Strasse», «maerchen» und «Marchen» treffen. Nutzereingabe wird escaped, Präfixsuche
  für das letzte Wort. Verhalten bleibt Wort-UND wie heute.

### Dateien und Streaming

- E-Book-Datei und Audiospur liefert der Server selbst aus der eigenen DB (Pfad), mit Range
  (Ktor `LocalFileContent`/PartialContent), MIME nach Endung, gleicher `medienDir`-Prüfung und
  gleicher CSP wie heute. Comics, Readium-Proxy und Calibre-Umwandlung bleiben, nur der Pfad
  kommt aus der eigenen DB.
- Der Spur-Index muss gleich bleiben wie unter ABS (App-Downloads `spuren/<index>.audio`).
  Die Übernahme prüft das je Hörbuch gegen ABS `audioFiles` (siehe Übernahme).

### Konten und Anmeldung

- Benutzer-ID bleibt die ABS-UUID. Benutzername case-insensitiv eindeutig, Anzeige wie
  gespeichert (der App-Konto-Schlüssel hängt daran).
- Passwörter: ABS-Hashes sind bcrypt `$2a$`, cost 8. Der Server prüft sie auf der JVM
  (`at.favre.lib:bcrypt` oder Password4j) und hasht beim nächsten erfolgreichen Login mit
  Argon2id neu (OWASP-Parameter, auf meo gemessen). Neue Passwörter direkt Argon2id. Präfix
  unterscheidet. Leeres Passwort ist verboten (ABS erlaubt es für root ohne Hash).
- Tokens: Zufall 256 bit, in der DB nur als SHA-256, unbefristet bis widerrufen, mit
  `zuletzt_genutzt`. Neu: «Überall abmelden» und Abmelden einzelner Geräte in den Einstellungen.
  Web-Sitzung hält statt `abs_token` einen Verweis auf den Token.
- **ABS-Legacy-Tokens werden nicht übernommen (Entscheid Claude).** Sie sind unbefristete JWTs,
  die auch in der DB-Kopie stehen. Es gibt genau ein Konto; einmal neu anmelden ist billiger als
  ein importiertes Ewig-Token. Folge: Nach dem Umschalten (und nach einem Rückfall) meldet sich
  der Betreiber in App und Web je einmal neu an. Downloads und Offline-Stand bleiben, weil
  Server-URL und Benutzername gleich bleiben.
- Login-Rate-Limit je Benutzername und IP (ABS hat eines).

### Rechte und Benutzerverwaltung (Entscheid Claude)

- Typen: Admin und Normal. Rechte je Konto: `aendern`, `loeschen`, `hochladen` (Cover).
  ABS `root`/`admin` werden Admin, `user` Normal, `guest` Normal ohne Rechte; ABS-Rechte
  `update/delete/upload` werden übernommen. `aktiv` wird übernommen.
- Admin kann in App und Web: Konto anlegen, Passwort setzen, Rechte ändern, sperren, löschen.
  Jeder kann das eigene Passwort ändern. Das letzte aktive Admin-Konto lässt sich weder sperren,
  löschen noch herabstufen.
- `GET /api/verwaltung/rechte` behält seine Form, ohne `absWebUrl` und `coverImBuchordner`.

### Fortschritt (Libers eigene Regeln, Entscheid Claude)

- Eine Zeile je (Benutzer, Buch): Sekunden, Dauer, Anteil, Locator (freier String, unverändert:
  EPUB-Locator-JSON, PDF-Seite, Comic-JSON), fertig, fertig_am, begonnen, aktualisiert
  (Serverzeit, ms).
- Für Clients sichtbare Regeln bleiben:
  - «fertig» setzt nur ein ausdrückliches true; ein false aus dem Client löscht es nie.
    Ausnahme: die ausdrückliche Aktion «von vorn».
  - Hörbuch wird nur am Ende automatisch fertig (Rest < 10 s, wie bisher eingestellt).
    Kein automatisches «wieder unfertig».
  - Sync-Regel: Offline nachgereichte Updates – der weitere Stand gewinnt; ausdrückliche
    Aktionen («von vorn», Kapitel zurück) mit Zeitstempel gewinnen. Online-Schreiben geht direkt
    durch, auch rückwärts.
- Wegfallende ABS-Workarounds: zweistufiges «von vorn» (wird ein Update), `extraData.progress`,
  «isFinished nur true weiterreichen» als Sonderweg, `hideFromContinueListening`.
- «Weiter»: nicht fertig und (Sekunden > 0 oder Anteil > 0), nach `aktualisiert` absteigend.
  Verlauf: Anteil > 0 oder fertig, höchstens 100, `fertigAm` = fertig_am. Wie heute.

### Metadaten-Abgleich (Entscheid Claude)

- Anbieter direkt aus dem Server, ohne ABS: Open Library (Vorgabe für Bücher und Comics,
  `OpenLibraryQuelle` gibt es schon), Google Books (optionaler API-Key aus
  `/var/lib/medien-geheimnisse`, ohne Key nur, solange die Quote reicht), Audible-Katalog
  (inoffiziell, wie ABS; Region de, nur nutzergetriebene Einzelabfragen, eigener User-Agent).
- iTunes nur als Treffer-Vorschau: Das Cover wird gezeigt, aber nie gespeichert (Apple-Bedingungen
  erlauben Artwork nur zur Bewerbung des Store-Inhalts). «Übernehmen» übernimmt bei iTunes-
  Treffern nur Text.
- Antworten 30 Tage in `anbieter_cache`, Backoff bei 429/403. Die Host-Allowlist von
  `CoverVorschau` gilt weiter; Clients schicken nie eine URL (wie Teil 7).
- `METADATEN_ANBIETER` (shared) wird auf diese Liste angepasst.

### Löschen

- «Eintrag entfernen» (fehlt/doppelt): Zeile weg, Datei bleibt, Ignorierliste (siehe oben).
- «Löschen» und «Falsches Buch»: Datei bzw. Ordner wird gelöscht. Dafür braucht nur das native
  Backend Schreibrecht auf `/srv/medien/{buecher,hoerbuecher}`. Der Pfad wird vor dem Löschen
  real aufgelöst und muss unter einer Wurzel liegen; nie die Wurzel selbst.

## Datenmodell (neue Tabellen in `liber.db`)

Bestehende Tabellen (`anfrage`, `lieblingsgenre`, `gesperrt`, `vorschlag_cache`, `aufloesung`,
`cover`, `web_sitzung`) bleiben; ihre Schlüssel passen, weil die IDs gleich bleiben.
Namen und Spalten sind ein Vorschlag, der Builder darf sie schärfen.

| Tabelle | Inhalt |
|---|---|
| `benutzer` | id (UUID), name, name_klein (eindeutig), pw_hash, typ (admin/normal), darf_aendern, darf_loeschen, darf_hochladen, aktiv, erstellt, zuletzt_gesehen |
| `token` | hash (SHA-256, PK), benutzer, geraet (Text), erstellt, zuletzt_genutzt |
| `wurzel` | id, pfad, art (buecher/hoerbuecher) |
| `buch` | id (UUID), wurzel, pfad, relpfad, ist_datei, dev, ino, fingerprint, groesse, format, titel, untertitel, beschreibung (HTML bereinigt + Text), isbn, asin, sprache, verlag, jahr, genres (JSON), tags (JSON), dauer, hinzugefuegt, geaendert (Konkurrenz-«stand»), gescannt, fehlt_seit, ungueltig, von_hand (JSON-Liste der gesperrten Felder) |
| `buch_person` | buch, name, rolle (autor/sprecher), pos |
| `buch_reihe` | buch, name, folge (Text), pos |
| `datei` | buch, relpfad, dev, ino, groesse, mtime, art (ebook/audio/cover/sonst) |
| `spur` | buch, idx (stabil), datei, start, dauer, mime |
| `kapitel` | buch, idx, start, ende, titel |
| `fortschritt` | benutzer, buch (PK beide), sekunden, dauer, anteil, locator, fertig, fertig_am, begonnen, aktualisiert |
| `ignoriert` | pfad, dev, ino, grund, seit |
| `buch_fts` | FTS5: buch (unindexed), titel, personen, reihe, beschreibung (normalisiert) |
| `anbieter_cache` | anbieter, schluessel, json, geholt_am |

Schema-Version in `PRAGMA user_version`, Migrationen nur vorwärts. Lesezeichen und Markierungen
kommen mit Teil 9, Podcasts mit ihrer eigenen Stufe.

## Übernahme aus ABS (Entscheid Claude)

Ein einmaliges Werkzeug im Server-Paket (`liber-uebernahme`, eigener Einstieg wie `Main`),
zuerst immer als Probelauf.

1. **Kopie ziehen:** ABS stoppen oder `sqlite3 absdatabase.sqlite ".backup …"`. Ziel
   `/var/lib/liber/uebernahme/` (0700, Besitzer liber). **Nie** ins Repo, nie unter
   `~/Dokumente` oder einen anderen Syncthing-Ordner. Die Kopie enthält Passwort-Hashes,
   Legacy- und Refresh-Tokens und das `tokenSecret`.
2. **Lesen und abbilden:**
   - `users` → `benutzer` (id, username, pash, Typ, Rechte, aktiv). `token` wird nicht gelesen.
   - `libraryItems` + `books` + `authors`/`bookAuthors` + `series`/`bookSeries` → `buch`,
     `buch_person`, `buch_reihe`, mit **gleicher ID**, `hinzugefuegt` = `createdAt`,
     Pfad, `ino`. Metadaten (Titel, Untertitel, Beschreibung, ISBN, ASIN, Genres, Tags, Jahr,
     Sprache, Verlag) übernehmen und als «von Hand» sperren.
   - `mediaProgresses` → `fortschritt` über `extraData.libraryItemId` (sonst Join über
     `libraryItems.mediaId`). Anteil = `ebookProgress` wenn > 0, sonst `extraData.progress`.
     `ebookLocation` unverändert in `locator`. Zeitstempel aus Sequelize-Text in ms (UTC).
   - Cover: `books.coverPath` unter `metadata/items/<id>/` nach `/var/lib/liber/cover/<id>/`
     kopieren.
3. **Danach scannen:** Spuren, Kapitel, Dauer, Formate und Dateien liefert der eigene Scanner;
   das Werkzeug ordnet über Pfad bzw. `ino` den übernommenen IDs zu, bevor der Scanner neue IDs
   vergeben darf.
4. **Bericht (Probelauf):** je Buch ABS gegen nativ: Titel, Autoren, Reihe, Format, Dauer,
   Spuranzahl, jede Spurdauer und Reihenfolge (über `audioFiles.index`), Kapitel, Cover
   vorhanden, Fortschritt (Anteil, Locator, fertig). Je Benutzer: Hash prüfbar, Rechte. Jede
   Abweichung steht im Bericht; der Probelauf schreibt nichts in `liber.db`.
5. **Rot-Nachweis:** Der Vergleich wird in einem Test gegen eine gezielt verfälschte Zeile
   (andere Spurdauer, anderer Locator) rot. Der bcrypt-Check wird mit dem echten Hash und einem
   falschen Passwort rot.
6. **Aufräumen:** Nach geprüftem Umschalten wird die Kopie gelöscht (Werkzeug-Befehl, plus
   Punkt auf der Prüfliste).

Das Werkzeug ist wiederholbar: Ein späterer Lauf kurz vor dem Umschalten überschreibt die
Übernahme mit dem frischen ABS-Stand (Fortschritt aus der Parallelphase).

## Parallelphase, Umschalten, Rückfall

- **Parallelphase:** `LIBER_BACKEND=abs`. Der native Scanner läuft im Schatten mit (füllt
  `buch`, `spur` usw., bedient keine Anfrage). Übernahme als Probelauf, Bericht lesen,
  Abweichungen beheben. ABS bleibt die Quelle.
- **Umschalten:**
  1. Übernahme ein letztes Mal echt laufen lassen (ABS dafür kurz stoppen, damit kein Stand
     dazwischen kommt).
  2. Prüfliste (unten) grün.
  3. `LIBER_BACKEND=nativ`, `ReadWritePaths` für die zwei Medienordner, `fr`.
  4. App und Web neu anmelden, Stichprobe.
- **Rückfallfenster** (Vorschlag 14 Tage): ABS bleibt installiert, aber gestoppt (kein Watcher,
  der parallel schreibt). Rückfall = `LIBER_BACKEND=abs`, ABS starten, neu anmelden.
  Fortschritt, der nativ seit dem Umschalten entstanden ist, schreibt
  `liber-uebernahme --zurueck` per ABS-API zurück (nur Fortschritt; Metadaten-Änderungen aus
  dem Fenster nennt der Bericht, sie gehen bei Rückfall von Hand). Bei 1 Benutzer und wenigen
  Einträgen reicht das.
- **Abschalten** nach dem Fenster (eigener Schritt, Etappe 3):
  `services.audiobookshelf`, `audiobookshelf-tailscale-serve` (:8922), `ABS_URL`,
  `ABS_WEB_URL`, `ABS_ADMIN_TOKEN_FILE`, `after = audiobookshelf.service` aus der Config;
  ABS-Umsetzung, `AbsOeffnen`, Knopf «In Audiobookshelf öffnen», Paket-Query
  `com.audiobookshelf.app` und `LIBER_BACKEND` aus dem Code. `/var/lib/audiobookshelf` erst
  nach einem Backup-Lauf von Liber löschen (bzw. archivieren, ohne DB-Kopie mit Tokens).

### Prüfliste vor dem Umschalten

- [ ] Übernahme-Bericht ohne ungeklärte Abweichung; Anzahl Bücher, Benutzer, Fortschritte gleich.
- [ ] Jedes Hörbuch: Spuranzahl, Reihenfolge und Dauern gleich wie ABS.
- [ ] Jedes Buch mit ABS-Cover hat dasselbe Cover in Liber.
- [ ] «Weiterlesen» und Verlauf zeigen dieselben Bücher in derselben Reihenfolge.
- [ ] Anmelden mit dem bestehenden Passwort geht, falsches Passwort scheitert; Hash danach Argon2id.
- [ ] App: ein offline geladenes Buch und ein offline geladenes Hörbuch öffnen nach Neu-Anmeldung
      ohne neuen Download an der richtigen Stelle; ein offline gesammelter Stand kommt an.
- [ ] Web: EPUB-Absatz App → Web und zurück trifft (Abnahme aus dem Haupt-Design).
- [ ] Neue Datei über Shelfmark erscheint ohne ABS; Anfrage wird «fertig» zugeordnet.
- [ ] Entfernter Eintrag bleibt nach Rescan weg; verschobener Ordner behält Fortschritt.
- [ ] Backup-Lauf hat `liber.db` und Cover gesichert, Wiederherstellung einmal probiert.
- [ ] Beide Hosts dry-gebaut.

## Betrieb (NixOS)

- `liber.nix`: `LIBER_BACKEND`; `ReadWritePaths = [/srv/medien/buecher /srv/medien/hoerbuecher]`
  nur, wenn `nativ` (sonst bleibt `ReadOnlyPaths`); Gruppe `medien` und setgid gibt es schon.
  `ffmpeg-headless` im Wrapper. Bei Bedarf `fs.inotify.max_user_watches` (heute 524288, reicht).
- **Backup (Entscheid Claude):** systemd-Timer täglich, `VACUUM INTO` bzw. SQLite-Online-Backup
  von `liber.db` plus Cover-Ablage (Original, nicht Cache) in ein eigenes Verzeichnis
  (Vorschlag `/var/backup/liber`, 0700, 14 Stände). Nicht in Syncthing: `liber.db` enthält
  Passwort-Hashes und Token-Hashes. Ein späterer Umzug auf den N100 nimmt dieses Verzeichnis mit.
- Geheimnisse (Google-Books-Key) aus `/var/lib/medien-geheimnisse`, nie im Repo.

## Etappen

Reihenfolge des Betreibers: 1) diese Ablösung, 2) Teil 9 Markieren (in der eigenen DB),
3) Podcasts (RSS) als eigene Stufe. Vorschlag für die Ablösung, drei Pläne:

1. **Schnittstelle und Bibliothek** (gross, etwa 15–20 Aufgaben): Domänenobjekte statt
   `AbsItem`, Schnittstelle mit ABS-Umsetzung (Verhalten unverändert, Tests grün),
   Schema, Scanner, Identität, Watcher, Extraktion (EPUB, PDF, Comic, ffprobe), Cover, Datei-
   und Spur-Auslieferung, FTS-Suche, Schattenbetrieb. Ende: `abs` läuft wie 0.8.0, nativ
   liefert im Test dieselben Listen.
2. **Konten, Fortschritt, Verwaltung** (gross, etwa 15 Aufgaben): Anmeldung, Tokens, bcrypt
   prüfen + Argon2id, Rate-Limit, Benutzerverwaltung in App und Web, Fortschritt mit den
   eigenen Regeln (App-Sync unverändert), Verwaltung nativ (Metadaten, Cover, Ignorierliste,
   Löschen mit Dateien), Anbieter (Open Library, Google Books, Audible, iTunes-Vorschau).
   Ende: `nativ` ist im Test voll nutzbar.
3. **Übernahme und Abschalten** (mittel, etwa 8–10 Aufgaben): `liber-uebernahme` mit Probelauf,
   Bericht, `--zurueck` und Aufräumen; Backup-Timer; `liber.nix`; Umschalten nach Prüfliste;
   nach dem Rückfallfenster ABS-Code, Knopf und ABS-Dienst entfernen.

Plan 3 Teil «Abschalten» läuft erst nach Freigabe des Betreibers.

## Risiken

- **Spur-Index weicht ab** (andere Sortierung als ABS) → Offline-Hörbücher an falscher Stelle.
  Gegenmittel: Übernahme prüft jede Reihenfolge gegen `audioFiles.index`; bei Abweichung gewinnt
  die ABS-Reihenfolge für übernommene Bücher (gespeichert in `spur.idx`).
- **App verhält sich bei 401 schlecht** (verwirft Offline-Warteschlange oder Downloads statt nur
  zur Anmeldung zu führen). Vor dem Umschalten im Test nachweisen; sonst zuerst die App fixen.
- **Watcher verpasst Ereignisse** (Shelfmark-Kopien, Ordner-Umbenennungen, FUSE). Nächtlicher
  Vollscan und Scan-Knopf fangen es auf.
- **Fingerprint trifft falsch** (zwei Ausgaben gleicher Grösse). Nur unter fehlenden Items
  suchen, nur bei eindeutigem Treffer übernehmen, sonst neues Item.
- **PDFBox/ffprobe hängen bei kaputten Dateien.** Timeout je Datei, Fehler als `ungueltig`
  markieren, Scan läuft weiter.
- **Audible-Katalog bricht oder blockt** (inoffiziell). Ist nur ein Anbieter unter mehreren;
  Fehler sauber melden.
- **Rückfall verliert Änderungen**, wenn das Fenster lang wird. Fenster kurz halten,
  `--zurueck` für Fortschritt.
- **Schreibrecht auf die Medien** öffnet eine neue Fehlerquelle (Löschen). Pfadprüfung real,
  Wurzel nie löschbar, Tests mit Symlink-Ausbruch.

## Dem Builder überlassen

- Genaue Form der Schnittstelle, Paket- und Klassennamen, Spaltennamen im Detail.
- Wahl zwischen `at.favre.lib:bcrypt` + Argon2id-Lib oder Password4j; Argon2id-Parameter nach
  Messung auf meo. Versionen vor dem Pinnen in `deps.json` prüfen.
- WatchService selbst oder `io.methvin:directory-watcher` (mit `fileHashing(false)`).
- Liste der temporären Dateinamen, Debounce-Feinheiten, Zeitplan des Vollscans.
- Cover-Grössen über 400 px, Cache-Grenzen, ETag-Form.
- Ob ein Hörbuch-Ordner mit mehreren Büchern ohne gemeinsames `album` ein Sonderfall braucht.
- Länge des Rückfallfensters (Vorschlag 14 Tage) und Backup-Ziel, falls es einen besseren Ort
  als `/var/backup/liber` gibt.
- Tests: Ktor-Testhost gegen eine kleine Testbibliothek (je ein EPUB, PDF, CBZ, CBR, M4B,
  Mehrdatei-MP3), Übernahme gegen eine synthetische ABS-DB (nie die echte im Repo),
  Fortschrittsregeln als Unit-Tests, Ende-zu-Ende auf dem echten Handy per adb.

## Entscheide nach der Builder-Prüfung (Entscheid Claude, vom Betreiber prüfbar)

1. **Prüfliste vor und nach dem Umschalten.** Server- und Web-Punkte laufen vorher auf einer lokalen Prüfinstanz (Port 8099, Kopie von `liber.db` plus Übernahme-Stand, `LIBER_BACKEND=nativ`), wie bei der Abnahme von Teil 7. Die App-Punkte (Offline-Stand nach Neu-Anmeldung, EPUB-Absatz App ↔ Web, 401-Verhalten) werden nach dem Umschalten mit dem Betreiber geprüft. Deshalb muss der Rückfall (`LIBER_BACKEND=abs` plus `liber-uebernahme --zurueck`) **vor** dem Umschalten nachgewiesen sein, an der Prüfinstanz.
2. **Die Sync-Regel bleibt in der App** (`SyncRegel.kt`). Der Server schreibt jedes `PUT` durch und setzt `aktualisiert` mit seiner eigenen Uhr. Das gemeinsame Protokoll bleibt unverändert. Ein Test deckt eine Uhrabweichung zwischen Handy und meo ab (±1 h).
3. **Modus `abs` bleibt wie 0.8.0.** Neue Funktionen der Etappe 2 (eigene Anbieter, Ignorierliste, Benutzerverwaltung, Geräte abmelden) meldet der Server über ein Feld `faehigkeiten` in `/api/verwaltung/rechte`. App und Web blenden aus, was das laufende Backend nicht kann; keine 503-Fehler im Alltag. Der Abgleich läuft unter `abs` weiter über die ABS-Suche.
4. **Rückfall und neue Bücher:** Bücher, die im Rückfallfenster nativ dazugekommen sind, bekommen in ABS neue IDs. `--zurueck` listet sie im Bericht (Anfragen und Downloads dazu werden als «neu verknüpfen/neu laden» gemeldet); IDs werden nicht zurückgeschrieben.
5. **Oberflächen:** Benutzerverwaltung, Geräteliste («überall abmelden») und Ignorierliste kommen in Web **und** App, wie die übrige Verwaltung aus Teil 7.
