# Liber

[![CI](https://github.com/Meo98/liber/actions/workflows/ci.yml/badge.svg)](https://github.com/Meo98/liber/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android 9+](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](#voraussetzungen)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-blueviolet.svg)](https://kotlinlang.org)

Eine selbst gehostete App, um die Bücher auf dem eigenen
[Audiobookshelf](https://www.audiobookshelf.org)-Server zu lesen und zu hören:
EPUB, PDF, Comics als CBR und CBZ sowie Hörbücher. Der Aufbau folgt Google Books (Regal,
Detailseite, Leseansicht), mit eigenem Namen, Logo und Farben, ohne Bezug zu Google
und nur mit dem eigenen Server dahinter.

*[English](README.md)*

> **Früher Dogear.** Bis Version 0.6.0 hiess das Projekt Dogear
> (`github.com/Meo98/dogear`, App-ID `app.dogear`). Seit 0.6.1 heisst es Liber
> (lateinisch «Buch», ursprünglich der Bast, auf den man schrieb). Die App hat eine neue ID
> (`app.liber`), installiert sich also neben der alten und braucht eine neue Anmeldung. Der Server
> übernimmt beim ersten Start eine vorhandene `dogear.db` in `STATE_DIR` als `liber.db` und
> liest weiterhin `DOGEAR_PORT`, wenn `LIBER_PORT` fehlt.

> **Stand: Etappe 3 der Ablösung von Audiobookshelf, ohne Abschalten: Übernahme von Konten,
> Metadaten und Lesestand, tägliche Sicherung (gebaut; Version 0.11.0).** Das Werkzeug
> `liber-server uebernahme` übernimmt aus einer Kopie der ABS-Datenbank; das Umschalten läuft
> nach [docs/umschalten-von-abs.md](docs/umschalten-von-abs.md). Siehe
> [Übernahme aus Audiobookshelf](#übernahme-aus-audiobookshelf), Etappe 3:
> [Plan](docs/superpowers/plans/2026-12-31-liber-etappe3-uebernahme.md).
> Etappe 2 brachte eigene Konten, Fortschritt, Verwaltung und Anbieter: Mit
> `LIBER_KONTEN=eigen` läuft Liber ohne einen einzigen Audiobookshelf-Aufruf; live bleibt bis
> zum Umschalten der Hybrid aus Etappe 1. Siehe [Eigene Konten (Vorschau)](#eigene-konten-vorschau), Etappe 2:
> [Spec](docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md),
> [Plan](docs/superpowers/plans/2026-12-29-liber-etappe2-konten.md).
> Mit Etappe 1 scannt Liber die Medienordner selbst und liefert die Bibliothek standardmässig
> aus dem eigenen Index; dort laufen Anmeldung und Lesestand weiter über Audiobookshelf. Siehe
> [Eigene Bibliothek (Vorschau)](#eigene-bibliothek-vorschau). Teil 7 brachte die
> [Verwaltung](#verwaltung) (scannen, Angaben und Cover bearbeiten, Einträge entfernen,
> abgleichen; nur mit `LIBER_BACKEND=abs`), Teil 6 die Web-Oberfläche (die Abnahme im Browser über HTTPS steht noch aus). Der Server liefert auch eine Web-Oberfläche aus: die
> Server-Adresse im Browser öffnen und mit dem Audiobookshelf-Konto anmelden. Sie hat
> Start mit Vorschlägen, Bibliothek, Suchen und Anfragen, Verlauf, Genres, die
> Detailseite, Leseansichten für EPUB, PDF und Comics und den Hörbuch-Player, mit
> denselben Lesepositionen wie die App. Teil 5b brachte die Startseite mit
> Vorschlägen von Open Library und Shelfmark/Hardcover, Teil 5 Offline-Downloads und
> Sync, Teil 3 Suchen und Anfordern über Shelfmark, Teil 2 Hörbücher (Player mit
> Kapiteln, Tempo, Schlaftimer), Teil 1 den Server und das Lesen am Handy (EPUB, PDF,
> CBR/CBZ). Der Debug-Build läuft als «Liber Debug» neben der Release-App.
> Entwurf: [Spec](docs/superpowers/specs/2026-12-26-buecherei-design.md), Umsetzung:
> [Teil 1](docs/superpowers/plans/2026-12-26-buecherei-teil1-server-und-lesen.md),
> [Teil 2](docs/superpowers/plans/2026-12-27-dogear-teil2-hoerbuch.md),
> [Teil 3](docs/superpowers/plans/2026-12-27-dogear-teil3-suche-anfordern.md),
> [Teil 5](docs/superpowers/plans/2026-12-27-dogear-teil5-offline.md),
> [Teil 5b](docs/superpowers/plans/2026-12-27-dogear-teil5b-startseite.md),
> [Teil 6](docs/superpowers/plans/2026-12-28-liber-teil6-web.md),
> [Teil 7](docs/superpowers/plans/2026-12-28-liber-teil7-verwaltung.md).
> Etappe 1: [Spec](docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md),
> [Plan](docs/superpowers/plans/2026-12-28-liber-etappe1-bibliothek.md),
> [Abnahme-Notiz](docs/superpowers/notizen/2026-12-28-etappe1-schatten.md).

## Aufbau

```
  Android-App (Kotlin, Jetpack Compose)     Browser (Web-Oberfläche, Svelte)
            |                                  |  Sitzungs-Cookie
            |  HTTPS, z. B. über VPN oder Tailnet
            v                                  v
  Liber-Server (Kotlin, Ktor)  ---- liest ---->  Bücherordner
            |        |                            (CBR/CBZ-Seiten, gerendert und zwischengespeichert)
            |        +-- startet lokal: readium-CLI (EPUB für den Browser)
            |  HTTP-API
            v
  Audiobookshelf  (Bibliothek, Konten, Lesefortschritt)
```

- **Konten und Lesestand bleiben in Audiobookshelf.** Angemeldet wird mit dem
  Audiobookshelf-Konto; der Fortschritt liegt dort und bleibt mit allen anderen
  Audiobookshelf-Clients im Gleichstand. Die Bibliothek kommt aus Libers eigenem Scan
  (Vorgabe) oder mit `LIBER_BACKEND=abs` aus Audiobookshelf, siehe
  [Eigene Bibliothek](#eigene-bibliothek-vorschau).
- **Comics öffnen sofort.** Der Server öffnet CBR/CBZ-Archive selbst und schickt
  Seite für Seite verkleinert, ein 500-MB-Comic muss also nicht erst ganz aufs Handy.
- **Die Leseposition stimmt genau.** EPUB und PDF speichern einen Readium-Locator in
  Audiobookshelf, Comics die Seitenzahl. App und Web teilen sie.
- **Die Web-Oberfläche kommt vom selben Server.** Der Server liefert die gebaute
  Svelte-App (`LIBER_WEB_DIR`) und dieselbe API aus. Der Browser meldet sich einmal an;
  das Audiobookshelf-Token behält der Server, der Browser bekommt nur ein
  Sitzungs-Cookie.
- **EPUB im Browser läuft über Readium.** Der Server startet das
  [`readium`-CLI](https://github.com/readium/cli) als lokalen Kindprozess (nur auf
  127.0.0.1, nur für `MEDIEN_DIR`) und reicht dessen Readium Web Publication an die
  Web-Leseansicht weiter, ohne die Skripte aus dem Buch. PDFs zeigt PDF.js an, dafür
  braucht es kein `readium`.

## Voraussetzungen

- Ein laufender Audiobookshelf-Server (geprüft mit 2.38.0)
- Ein Linux-Rechner für den Liber-Server mit Lesezugriff auf den Bücherordner, dazu
  `unrar` für CBR-Comics (CBZ geht auch ohne)
- Android 9 oder neuer für die App, oder ein aktueller Browser für die Web-Oberfläche
- Für EPUB im Browser: das `readium`-CLI (das Nix-Paket bringt es mit)
- Für Hörbücher in der eigenen Bibliothek: `ffmpeg` mit `ffprobe` (das Nix-Paket bringt es mit)
- Ein Weg vom Handy zum Server, am besten über HTTPS (die App erlaubt kein
  unverschlüsseltes HTTP). Ein VPN wie Tailscale mit `tailscale serve` passt gut. Die
  Web-Oberfläche braucht HTTPS oder `localhost`, weil ihr Sitzungs-Cookie `Secure` ist.

## Server betreiben

### Mit Nix

```bash
nix build github:Meo98/liber#server
LIBER_BACKEND=abs LIBER_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/liber ./result/bin/liber-server
curl http://127.0.0.1:8095/api/status   # {"app":"liber","version":"0.1.0"}
```

| Variable | Vorgabe | Bedeutung |
| --- | --- | --- |
| `LIBER_PORT` | `8095` | Port des Servers (nur 127.0.0.1); der alte Name `DOGEAR_PORT` gilt weiter |
| `ABS_URL` | `http://127.0.0.1:13378` | Adresse von Audiobookshelf |
| `MEDIEN_DIR` | `/srv/medien` | Ordner mit den Buchdateien, auf die Audiobookshelf zeigt |
| `CACHE_DIR` | `/var/cache/liber` | Zwischenspeicher für gerenderte Comic-Seiten |
| `STATE_DIR` | `/var/lib/liber` | Anfragen-Datenbank `liber.db` und Cover-Schlüssel; eine alte `dogear.db` wird beim Start übernommen |
| `UNRAR` | `unrar` | Pfad zum Programm `unrar` |
| `LIBER_WEB_DIR` | vom Nix-Paket gesetzt | Ordner mit der gebauten Web-Oberfläche (`index.html`, `assets/`, `pdfjs/`); fehlt er, gibt es keine Web-Oberfläche, die API läuft weiter |
| `READIUM` | vom Nix-Paket gesetzt | Pfad zum Programm `readium`; fehlt er, lassen sich EPUB nicht im Browser lesen (PDF geht trotzdem) |
| `ABS_WEB_URL` | leer | Adresse der Audiobookshelf-Weboberfläche (z. B. `https://<server>:8922/audiobookshelf`, nur https, http nur für localhost); leer = kein Knopf «In Audiobookshelf öffnen» |
| `VERWALTUNG_NUR_LESEN` | nicht gesetzt | `1` = Prüfmodus: jede ändernde Verwaltungsaktion, dazu Löschen eines Buchs und «Falsches Buch», antwortet 503, bevor Audiobookshelf aufgerufen wird. Der Lesestand wird weiter gespeichert |
| `LIBER_ORIGIN` | leer | Zusätzlich erlaubte `Origin`-Werte für die Web-Oberfläche (Komma-Liste, z. B. `https://<server>:8924`), nur nötig, wenn ein Proxy den `Host`-Header umschreibt |
| `LIBER_BACKEND` | `nativ` | Woher Bibliothek und Lesestand kommen: `nativ` = Libers eigene Bibliothek (gescannt aus `BUECHER_DIR`/`HOERBUECHER_DIR`; braucht `liber.db`; Hybrid bis zur Ablösung von Audiobookshelf: Anmeldung und Lesestand bleiben in Audiobookshelf, Audiobookshelf-Admins lesen aus der eigenen Bibliothek, alle anderen Konten je Anfrage über Audiobookshelf; keine Verwaltung), `abs` = alles über Audiobookshelf wie bis 0.8.0. Leere Werte heissen `nativ`; ein unbekannter Wert (Tippfehler) bricht den Start mit Fehlermeldung ab. Für das alte Verhalten `abs` ausdrücklich setzen |
| `LIBER_SCHATTEN` | nicht gesetzt | `1` = bei `LIBER_BACKEND=abs` scannt die eigene Bibliothek im Hintergrund mit (füllt `liber.db`), bedient aber keine Anfrage |
| `ABS_ADMIN_TOKEN_FILE` | nicht gesetzt | Datei mit dem API-Schlüssel eines Audiobookshelf-Kontos vom Typ *User* (Leserechte reichen; Download, Update, Delete und Upload aus; höchstens 4 KB; nur für den Dienstbenutzer lesbar, z. B. `chmod 600`; nie ins Repo). Nur lesend genutzt: Der Scanner der eigenen Bibliothek übernimmt die Audiobookshelf-Item-ID, wenn genau ein Item denselben absoluten Pfad hat, damit der Lesestand in Audiobookshelf weiter passt. Ohne sie **scannt** die eigene Bibliothek **nicht** (`nativ` und `LIBER_SCHATTEN=1`): «Erstscan braucht ABS_ADMIN_TOKEN_FILE»; was schon in `liber.db` steht, bleibt lesbar |
| `BUECHER_DIR` | `$MEDIEN_DIR/buecher` | E-Book-Ordner der eigenen Bibliothek; muss in `MEDIEN_DIR` liegen |
| `HOERBUECHER_DIR` | `$MEDIEN_DIR/hoerbuecher` | Hörbuch-Ordner der eigenen Bibliothek; muss in `MEDIEN_DIR` und nicht in `BUECHER_DIR` liegen |
| `LIBER_SCAN_ZEIT` | `03:30` | Ortszeit (`HH:mm`) des nächtlichen Vollscans der eigenen Bibliothek; Ungültiges fällt auf `03:30` zurück (mit Log) |
| `LIBER_KONTEN` | `abs` | Woher die Konten kommen (nur mit `LIBER_BACKEND=nativ`; unter `abs` ignoriert): `abs` = Hybrid wie in 0.9.0 (Anmeldung und Lesestand über Audiobookshelf), `eigen` = eigene Konten, eigener Lesestand und Verwaltung aus `liber.db`, ohne Audiobookshelf. Leer heisst `abs`; ein unbekannter Wert bricht den Start ab. `eigen` ist **noch nicht für den Betrieb**, erst nach der Übernahme in Etappe 3, siehe [Eigene Konten](#eigene-konten-vorschau) |
| `LIBER_ERSTER_ADMIN_DATEI` | nicht gesetzt | Nur mit `LIBER_KONTEN=eigen`: Datei `name:passwort` (getrennt am ersten `:`), aus der das erste Admin-Konto entsteht, wenn `liber.db` noch kein Konto hat. Nur für Prüfinstanzen und Neuinstallationen; die Datei danach löschen (gibt es Konten, wird sie ignoriert). Ohne Konto und ohne diese Datei bricht der Start ab |
| `GOOGLE_BOOKS_KEY_FILE` | nicht gesetzt | Nur mit `LIBER_KONTEN=eigen`: Datei mit einem Google-Books-API-Schlüssel für die Metadaten-Suche (höchstens 4 KB, nur für den Dienstbenutzer lesbar); fehlt sie, fragt Liber Google Books mit der anonymen Quote |
| `AUDIBLE_REGION` | `de` | Nur mit `LIBER_KONTEN=eigen`: Audible-Katalog für die Metadaten-Suche, als Domain-Endung wie `de`, `com` oder `co.uk` |
| `LIBER_ABS_WARTEN_H` | `24` | So viele Stunden wartet ein neues Buch, das Audiobookshelf noch nicht kennt, auf sein Audiobookshelf-Item, bevor es eine eigene ID bekommt (ganze Stunden ≥ 0). Die Wartezeit zählt nur, solange Audiobookshelf erreichbar ist; ist es nicht erreichbar, kommt gar kein neues Buch dazu. Wartende Bücher prüfen kurze Nach-Scans ihres Ordners erneut (nach 2, 5, 15 und 60 Minuten); ein späterer Vollscan schlüsselt ein Buch auf seine Audiobookshelf-ID um, sobald Audiobookshelf seinen Pfad meldet (solange es keinen lokalen Lesestand hat) |

Das Nix-Paket (`nix build .#server`) belegt `LIBER_WEB_DIR` und `READIUM` vor; selbst
gesetzte Werte gewinnen.

### Unter NixOS

Den Flake als Input eintragen und ein kleines Modul schreiben. Mit `LIBER_BACKEND=abs`
braucht es keine Geheimnisse: jede Anfrage bringt das Audiobookshelf-Token des Benutzers
selbst mit. Die eigene Bibliothek (`nativ`, die Vorgabe) braucht einen Lese-Schlüssel,
siehe [Eigene Bibliothek](#eigene-bibliothek-vorschau).

```nix
# flake.nix
inputs.liber = {
  url = "github:Meo98/liber";
  inputs.nixpkgs.follows = "nixpkgs";
};
```

```nix
# liber.nix
{ config, lib, pkgs, inputs, ... }:
let
  # callPackage mit den System-pkgs; unrar ist unfrei und muss dort erlaubt sein.
  liber = pkgs.callPackage "${inputs.liber}/nix/server.nix" {};
  books = "/srv/books";
in {
  # Gibt es schon ein allowUnfreePredicate, "unrar" dort ergänzen,
  # oder nixpkgs.config.allowUnfree = true setzen.
  nixpkgs.config.allowUnfreePredicate = p: lib.getName p == "unrar";

  users.users.liber = { isSystemUser = true; group = "liber"; };
  users.groups.liber = {};

  systemd.services.liber = {
    wantedBy = [ "multi-user.target" ];
    after = [ "network.target" "audiobookshelf.service" ];
    environment = {
      LIBER_BACKEND = "abs"; # eigene Bibliothek: "nativ" (Hybrid, braucht ABS_ADMIN_TOKEN_FILE)
      LIBER_PORT = "8095";
      ABS_URL = "http://127.0.0.1:${toString config.services.audiobookshelf.port}";
      MEDIEN_DIR = books;
      CACHE_DIR = "/var/cache/liber";
      UNRAR = lib.getExe pkgs.unrar;
      LANG = "C.UTF-8"; # Dateinamen mit Umlauten
    };
    serviceConfig = {
      ExecStart = lib.getExe liber;
      User = "liber";
      Group = "liber";
      SupplementaryGroups = [ "audiobookshelf" ]; # die Gruppe, die die Bücher lesen darf
      CacheDirectory = "liber";
      ProtectSystem = "strict";
      ReadOnlyPaths = [ books ];
      ProtectHome = true;
      PrivateTmp = true;
      NoNewPrivileges = true;
    };
  };
}
```

Danach per HTTPS erreichbar machen, zum Beispiel mit
`tailscale serve --bg --https=8924 http://127.0.0.1:8095`. Die Web-Oberfläche liegt
dann unter `https://<server>:8924/`.

### Ohne Nix

```bash
./gradlew :server:installDist
LIBER_BACKEND=abs LIBER_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/liber server/build/install/liber-server/bin/liber-server
```

Für die Web-Oberfläche diese zusätzlich bauen (`cd web && npm ci && npm run build`)
und `LIBER_WEB_DIR=$PWD/web/dist` setzen, dazu `READIUM` auf den Pfad des Programms
`readium`.

## Web-Oberfläche

Die Server-Adresse im Browser öffnen (`https://<server>:8924/`) und mit dem
Audiobookshelf-Konto anmelden, wie in der App. Die Web-Oberfläche hat:

- Start mit «Weiterlesen» und Vorschlagsreihen, Bibliothek, Verlauf und Genres
- ein Suchfeld in der oberen Leiste; Suchergebnisse und Anfragen über Shelfmark
- die Detailseite mit Fortschritt, «Von vorn», Löschen und «Falsches Buch»
- Leseansichten für EPUB (scrollend oder geblättert), PDF und Comics sowie den
  Hörbuch-Player
- dieselben Lese- und Hörpositionen wie die App, gespeichert in Audiobookshelf

Einschränkungen: EPUB-Bücher mit `#` in einem Dateinamen im Buch lassen sich im
Browser nicht öffnen (eine Grenze des Readium-Web-Toolkits); die Leseansicht sagt das
dann, solche Bücher in der App lesen. Offline-Downloads gibt es im Browser nicht.

Sicherheit in Kürze:

- Die Sitzung liegt in einem `HttpOnly`-, `Secure`-, `SameSite=Strict`-Cookie
  (Präfix `__Host-`). Das Audiobookshelf-Token bleibt auf dem Server; der Browser
  sieht es nie. API-Anfragen von fremden Origins werden abgelehnt, und Änderungen
  brauchen einen Zusatz-Header, den fremde Seiten nicht schicken können.
- Jede Antwort trägt eine strenge Content Security Policy (keine Inline-Skripte).
  Buchinhalte (EPUB über Readium, Buchdateien, Cover, Audio) kommen mit
  `script-src 'none'` in einer Sandbox und nur mit erlaubtem Dateityp; Skripte und
  `on…`-Attribute in EPUB-Dateien entfernt der Server, Skriptdateien liefert er nie aus.

## Eigene Bibliothek (Vorschau)

Etappe 1 auf dem Weg ohne Audiobookshelf: Liber scannt die Medienordner selbst.

- Ein Watcher bemerkt neue und geänderte Dateien, jede Nacht läuft ein Vollscan
  (`LIBER_SCAN_ZEIT`). Die Angaben kommen aus EPUB, PDF, Comics (ComicInfo) und
  Audio-Tags, dazu Cover und ein Suchindex (ganze Wörter und Wortteile).
- **Vorgabe `LIBER_BACKEND=nativ` (Hybrid):** Anmeldung und Lesestand bleiben in
  Audiobookshelf. Audiobookshelf-Admins lesen aus der eigenen Bibliothek, sobald ein
  vollständiger Erstscan gelaufen ist; bis dahin, und für alle anderen Konten, geht jede
  Anfrage über Audiobookshelf. Im Hybrid gibt es keine [Verwaltung](#verwaltung); dafür
  braucht es `abs` oder [eigene Konten](#eigene-konten-vorschau).
- **Fortschritt** geht mit dem Token des Aufrufers an Audiobookshelf, denn der Scanner
  übernimmt die Audiobookshelf-Item-ID jedes Buchs. Ein Buch, das Audiobookshelf nicht
  kennt, behält seinen Fortschritt lokal in `liber.db` (`fortschritt_lokal`, je Konto).
  Ist Audiobookshelf weg, wird nichts lokal geschrieben.
- **`LIBER_BACKEND=abs`** ist der ausdrückliche Rückfall: alles über Audiobookshelf wie
  bis 0.8.0, Verwaltung eingeschlossen. Mit `LIBER_SCHATTEN=1` scannt die eigene
  Bibliothek mit, ohne etwas auszuliefern; der Vergleichsbericht liegt unter
  `/api/verwaltung/schatten` (nur Admins).
- **Der Scan braucht `ABS_ADMIN_TOKEN_FILE`**, unter `nativ` und mit `LIBER_SCHATTEN=1`.
  Eine neue Installation ohne diese Datei scannt gar nicht. Sie enthält den API-Schlüssel
  eines Audiobookshelf-Kontos vom Typ *User*; Leserechte auf die Buch-Bibliotheken
  reichen. Download, Update, Delete und Upload für dieses Konto ausschalten und die Datei
  nur für den Dienstbenutzer lesbar machen. Liber liest damit nur, um jedes gescannte Buch
  dem Audiobookshelf-Item mit demselben Pfad zuzuordnen.
- Neue Variablen: `BUECHER_DIR`, `HOERBUECHER_DIR`, `LIBER_SCAN_ZEIT`,
  `LIBER_ABS_WARTEN_H` (siehe Tabelle oben) sowie `FFPROBE`, `FFMPEG` (Programmpfade; das
  Nix-Paket setzt sie). Ohne Nix `ffmpeg` installieren.
- Liber verändert die Mediendateien nie. Cover und Index liegen in `STATE_DIR`
  (`liber.db`, Original-Cover) und `CACHE_DIR` (Cover-Vorschauen).

Unter NixOS kommt das zum Modul oben dazu:

```nix
systemd.services.liber = {
  environment = {
    LIBER_BACKEND = "nativ";
    STATE_DIR = "/var/lib/liber";
    ABS_ADMIN_TOKEN_FILE = "/run/credentials/liber.service/abs-token";
  };
  serviceConfig = {
    StateDirectory = "liber";
    StateDirectoryMode = "0700";
    LoadCredential = [ "abs-token:/pfad/zum/abs-api-schluessel" ]; # Datei ausserhalb des Nix-Stores
  };
};
```

## Eigene Konten (Vorschau)

Etappe 2: Mit `LIBER_BACKEND=nativ` und `LIBER_KONTEN=eigen` führt Liber Konten, Anmeldung,
Lesestand und Verwaltung selbst, in `liber.db`, und ruft Audiobookshelf gar nicht mehr auf
(`ABS_ADMIN_TOKEN_FILE` wird nicht gelesen; der Scanner vergibt eigene IDs). Live bleibt es
bei `nativ` mit `LIBER_KONTEN=abs`, bis die [Übernahme](#übernahme-aus-audiobookshelf) Konten
und Lesestand aus Audiobookshelf geholt hat; einen Betriebsserver vorher nicht auf `eigen`
umstellen.

- **Erster Admin:** Bei einer Neuinstallation (oder einer Testkopie) `name:passwort` in eine
  Datei schreiben, die nur der Dienstbenutzer lesen kann, und `LIBER_ERSTER_ADMIN_DATEI`
  darauf zeigen lassen. Liber legt das Admin-Konto beim ersten Start an und meldet im Log,
  dass die Datei weg kann; dann löschen. Name und Passwort stehen nie im Log.
- **Passwörter:** `liber.db` speichert nur Hashes. Neue sind Argon2id; bcrypt-Hashes (wie
  aus Audiobookshelf übernommen) gelten weiter und werden beim nächsten Anmelden zu
  Argon2id. Passwörter haben 8 bis 256 Zeichen.
- **Tokens und Geräte:** Jede Anmeldung (App oder Browser) ist ein Gerät mit eigenem Token;
  die Datenbank kennt nur seinen Hash. Unter «Konto» lassen sich das Passwort ändern, die
  Geräte ansehen, ein Gerät oder alle abmelden. Widerrufen, Sperren oder Löschen eines
  Kontos wirkt sofort, auch für ein offenes EPUB im Browser.
- **Benutzerverwaltung** (nur Admins): Konten anlegen, Rechte setzen (ändern, löschen,
  hochladen; Admins haben alle), Konten sperren und löschen. Das letzte aktive Admin-Konto
  lässt sich nicht herabstufen, sperren oder löschen (409).
- **Lesestand** liegt in `liber.db`. Beim ersten Start unter `eigen` wird der lokale
  Lesestand des Hybrids (`fortschritt_lokal`) übernommen; die Quelle bleibt stehen, ein
  Zurück zum Hybrid verliert also nichts.
- **Verwaltung** wie unter `abs` (scannen, Übersicht, Angaben, Cover, Einträge entfernen),
  dazu eine **Ignorierliste**: Ein entfernter Eintrag kommt mit dem nächsten Scan nicht
  zurück; ihn von der Liste zu nehmen stösst einen Scan an. Von Hand geänderte Felder
  überschreibt der Scanner nicht.
- **Metadaten-Anbieter** fragt der Server selbst: Open Library, Google Books (Schlüssel
  optional in `GOOGLE_BOOKS_KEY_FILE`), den Audible-Katalog (`AUDIBLE_REGION`) und iTunes
  (nur Cover-Vorschau, nicht übernehmbar). Antworten bleiben 30 Tage im Cache; ein Anbieter,
  der mit 429 oder 403 antwortet, hat eine Weile Ruhe.
- **Löschen mit Dateien** (Buch löschen, «Falsches Buch») braucht Schreibrecht auf die
  Medienordner. Unter NixOS heisst das `ReadWritePaths` für `BUECHER_DIR` und
  `HOERBUECHER_DIR` (ein `ReadOnlyPaths` auf den Oberordner darf bleiben); ohne antwortet
  Liber 503 («Medienordner schreibgeschützt») und ändert nichts. Die Dateien wandern zuerst
  nach `.liber-papierkorb` im selben Wurzelordner (`BUECHER_DIR` oder `HOERBUECHER_DIR`) und
  werden dort entfernt; Reste räumt der nächste Start auf.
- **Anmeldebremse:** je Name sperren 5 Fehlversuche in 15 Minuten diesen Namen, je
  IP-Adresse 20 Fehlversuche in 15 Minuten. Beides sind feste Fenster ab dem ersten
  Versuch: Die Sperre gilt bis Fensterende (429 mit `Retry-After`); eine gelungene
  Anmeldung setzt den Namenszähler zurück. Unbekannte Tokens zählen getrennt (20
  verschiedene je IP im gleitenden 15-Minuten-Fenster); ein gültiger Token wird nie gebremst. Wer den Namen
  eines Admins kennt, kann dessen Anmeldung also bis zu 15 Minuten aufhalten; schon
  ausgegebene Tokens laufen weiter. Hinter einem lokalen Proxy (Anfragen von 127.0.0.1)
  gilt der letzte Eintrag von `X-Forwarded-For` als IP.
- **Umschalten** von `abs` auf `eigen` verlangt einmal neu anmelden in App und Browser;
  die Downloads auf dem Handy bleiben.

Eine Prüfinstanz unter NixOS, zusätzlich zum Modul oben:

```nix
systemd.services.liber = {
  environment = {
    LIBER_BACKEND = "nativ";
    LIBER_KONTEN = "eigen";
    STATE_DIR = "/var/lib/liber";
    LIBER_ERSTER_ADMIN_DATEI = "/run/credentials/liber.service/erster-admin"; # nach dem ersten Start entfernen
    GOOGLE_BOOKS_KEY_FILE = "/run/credentials/liber.service/google-books"; # optional
  };
  serviceConfig = {
    StateDirectory = "liber";
    StateDirectoryMode = "0700";
    LoadCredential = [
      "erster-admin:/pfad/zum/ersten-admin"
      "google-books:/pfad/zum/google-books-schluessel"
    ];
    ReadWritePaths = [ "/srv/books/buecher" "/srv/books/hoerbuecher" ]; # für Löschen mit Dateien
  };
};
```

## Übernahme aus Audiobookshelf

Etappe 3: Der Unterbefehl `liber-server uebernahme` übernimmt Konten (mit den bestehenden
Passwort-Hashes), Metadaten, Cover und Lesestand aus einer **Kopie** der Audiobookshelf-Datenbank
in `liber.db`, mit denselben Buch-IDs wie in Audiobookshelf. Danach gilt `LIBER_KONTEN=eigen`.
Der ganze Ablauf mit Parallelphase, Prüfinstanz, Umschalten, Rückfall und Prüfliste steht in
[docs/umschalten-von-abs.md](docs/umschalten-von-abs.md).

- **Die Kopie** liegt nur am festen Ort `STATE_DIR/uebernahme/absdatabase.sqlite`, daneben die
  Cover unter `cover/<item-id>/`. Der Ordner muss 0700 sein und dem Dienstbenutzer gehören; ein
  Symlink, ein Ordner unter `/home` oder in einem Syncthing-Ordner wird abgelehnt. Das Werkzeug
  nimmt keinen Pfad als Argument. Die Kopie enthält Passwort-Hashes und Tokens: nie ins Repo, nie in Syncthing, nach dem Umschalten mit --aufraeumen löschen.
- **ABS wird nie beschrieben.** Das Werkzeug liest nur die Kopie und macht keine Netzaufrufe.
- **Optionen:** `--probe [--json]` (Probelauf auf einer Wegwerfkopie, schreibt nichts in
  `liber.db`, die Cover-Ablage oder die Kopie), `--echt`, `--zurueck`, `--aufraeumen`,
  `--neu-lesen`, `--sperre-pruefen` (prüft nur, ob der Server läuft, ändert nichts), `--hilfe`.
  Alle ausser `--probe`, `--sperre-pruefen` und `--hilfe` brauchen einen gestoppten Server.
  Exit-Codes: 0 ok, 1 Abweichung oder Fehler, 2 falscher Aufruf, 3 Server läuft.
- **Probelauf und WAL:** Die Wegwerfkopie entsteht mit `VACUUM INTO` über eine gewöhnliche
  Verbindung. Hat ein abgestürzter Server ein `liber.db-wal` hinterlassen, schreibt der
  Probelauf es in `liber.db` zurück: Die Bytes ändern sich, der Inhalt nicht.
- **`--zurueck`** stellt Konten und Fortschritt in `liber.db` auf den Stand vor dem ersten
  noch nicht zurückgenommenen Lauf. Stände aus der Zeit danach stehen nur als Liste im Bericht und sind von Hand in
  Audiobookshelf nachzutragen. Die Liste richtet sich nach dem Zeitstempel des Clients: Ein Stand,
  der vor dem Lauf offline gesammelt und erst danach synchronisiert wurde, fehlt darin. Stände zu
  Büchern, die ABS nicht kennt, landen im Hybrid in `fortschritt_lokal`: über App oder Web
  nachtragen, nicht in ABS.
- **Abgebrochener echter Lauf:** Das Protokoll `lauf-*.json` entsteht vor dem ersten Schritt und
  wird am Ende als fertig markiert. Stirbt der Prozess dazwischen (kill, Speicher, Strom),
  verweigert `--echt`, bis `--zurueck` diesen Lauf zurückgenommen hat.
- **`--aufraeumen`** löscht die ABS-Kopie und die Cover-Kopie. `vorher-*`, `vor-zurueck-*` und
  `lauf-*` bleiben für `--zurueck` liegen; sie sind gleich schutzwürdig wie `liber.db`.
- **Sicherung:** `nix/sicherung.nix` (Paket `liber-sicherung`) sichert `liber.db` per
  `VACUUM INTO` samt Integritätsprüfung, die Cover und den Cover-Schlüssel in einen neuen Stand
  und behält die 14 jüngsten: `liber-sicherung <state-dir> <ziel-dir> [behalten=14]`. Ein
  vorhandenes Ziel mit Gruppen- oder Fremdrechten bricht ab, ein fehlendes wird 0700 angelegt.
  Nie gesichert wird `uebernahme/`.

Aufruf: `liber-server uebernahme <option>` als Dienstbenutzer mit denselben Umgebungsvariablen
wie der Server. [docs/umschalten-von-abs.md](docs/umschalten-von-abs.md) geht von zwei Hüllen in
der NixOS-Config aus: `sudo liber-uebernahme <option>` startet das Werkzeug per `systemd-run` als
Dienstbenutzer mit der Umgebung des Dienstes und ohne Netz und gibt den Exit-Code weiter;
`sudo liber-uebernahme-kopie` legt die Kopie an den festen Ort.

## Upgrade auf 0.11.0

0.11.0 ändert das Schema nicht (bleibt 12). Neu sind der Unterbefehl `uebernahme`, das Paket
`liber-sicherung` und `nix/sicherung.nix`. Wer von 0.9.0 kommt, liest zuerst
[Upgrade auf 0.10.0](#upgrade-auf-0100). Unter NixOS diese Reihenfolge: 0.11.0 auf GitHub `main`,
im Config-Repo `nix flake update liber`, dann die Änderungen an `liber.nix` (die
`nix/sicherung.nix` aus dem Flake-Input lesen), dann `nixos-rebuild switch`. In
umgekehrter Reihenfolge bricht die Auswertung ab, weil der alte Input `nix/sicherung.nix` nicht hat.

## Upgrade auf 0.10.0

0.10.0 hebt `liber.db` auf Schema 12. Das ist eine Einbahnstrasse: 0.9.0 kann eine
Datenbank mit Schema 12 nicht lesen, zurück geht es nur mit der alten Datei. Vor dem
Update Liber anhalten und `liber.db` samt `liber.db-wal` und `liber.db-shm` (alle in
`STATE_DIR`) sichern, zum Beispiel:

```sh
systemctl stop liber
cp -a /var/lib/liber/liber.db* /pfad/zur/sicherung/
```

## Verwaltung

Liber kann die Bibliothek verwalten, ohne die App oder den Browser zu verlassen (mit
`LIBER_BACKEND=abs` oder mit [eigenen Konten](#eigene-konten-vorschau); nicht im Hybrid):

- Bibliothek scannen und eine Übersicht ansehen
- Angaben bearbeiten (Titel, Autoren, Serie, Beschreibung, Genres, Tags)
- Cover ersetzen (Upload oder aus einem Suchtreffer)
- Einträge entfernen
- Bibliothek abgleichen, nur auf ausdrücklichen Wunsch

Was erlaubt ist, kommt aus dem Audiobookshelf-Konto (Admin, Update, Delete, Upload), mit
eigenen Konten aus den Rechten in `liber.db`: Liber zeigt nur die Knöpfe, die das Konto
nutzen darf, und der Server prüft jede Änderung nochmals. Die Hinweise unten beschreiben
das Verhalten unter `abs`.

Gut zu wissen:

- **Entfernen** nimmt nur den Eintrag aus Audiobookshelf, die Dateien bleiben. Der
  nächste Scan bringt das Buch zurück, solange die Dateien liegen. Der Lesestand aller
  Konten sowie Sammlungen und Playlists zu diesem Eintrag gehen verloren. Liber sagt das
  im Bestätigungsdialog.
- **Offline-Schutz:** fehlen in einer Bibliothek mehr als 20 % der Einträge (mindestens 5),
  verweigert Liber das Entfernen (409), weil der Medienordner wohl nicht erreichbar ist.
  Erst den Ordner prüfen.
- **Abgleich** läuft nie von selbst.
- **Cover** lassen sich nur ersetzen, wenn `storeCoverWithItem` in den
  Audiobookshelf-Bibliothekseinstellungen auf `false` steht. Upload: JPEG, PNG oder
  WebP, höchstens 10 MiB. Die App entfernt EXIF-Daten (etwa GPS) vor dem Hochladen.
- Mit `VERWALTUNG_NUR_LESEN=1` werden alle ändernden Verwaltungsaktionen abgelehnt,
  ebenso das Löschen eines Buchs (samt Dateien) und «Falsches Buch». Der Lesestand wird
  weiter in Audiobookshelf gespeichert. Praktisch für eine Testkopie neben dem
  Live-Server.

## Web entwickeln

```bash
nix develop                 # Node.js 24 und readium
cd web && npm ci
npm run dev                 # Vite auf http://localhost:5173, /api geht an 127.0.0.1:8099
```

Daneben einen lokalen Liber-Server auf Port 8099 laufen lassen (z. B. `LIBER_PORT=8099`
mit den Befehlen oben; `SHELFMARK_URL=http://127.0.0.1:9` hält ihn von einem echten
Shelfmark fern). `localhost` gilt als sicher, dort klappt das `Secure`-Cookie.
`npm test` startet Vitest, `npm run check` svelte-check.

## App bauen

Nötig sind JDK 17 und das Android-SDK mit Plattform 35.

```bash
./gradlew :app:assembleDebug        # APK unter app/build/outputs/apk/debug/
./gradlew :app:installDebug         # auf ein angeschlossenes Handy installieren
```

Eine signierte Release-APK braucht einen eigenen Schlüssel. Mit `keytool` erzeugen und
ausserhalb der Versionsverwaltung aufbewahren:

```bash
keytool -genkeypair -v -keystore /pfad/zu/liber-release.jks -alias liber \
  -keyalg RSA -keysize 4096 -validity 10000
```

Dann in `keystore.properties` im Repo-Wurzelordner beschreiben (steht in `.gitignore`):

```properties
storeFile=/pfad/zu/liber-release.jks
storePassword=...
keyAlias=liber
keyPassword=...
```

```bash
./gradlew :app:assembleRelease      # APK unter app/build/outputs/apk/release/
```

Ohne `keystore.properties` (oder die Umgebungsvariablen `KEYSTORE_FILE`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) bleibt der Release-Build unsigniert.

Die Server-Adresse wird in der Anmeldemaske eingetragen. Um sie vorzubelegen, die
eigene Adresse in `~/.gradle/gradle.properties` (ausserhalb des Repos) eintragen:

```properties
liber.server=https://dein-server.example:8924
```

## Tests

```bash
nix shell nixpkgs#ffmpeg-headless -c env LIBER_TESTS_STRENG=1 \
  ./gradlew :shared:test :server:test :app:testDebugUnitTest
cd web && npm test && npm run check     # in nix develop
```

Die Hörbuch-Tests brauchen `ffprobe` und `ffmpeg`. Fehlen sie, werden die Tests
übersprungen; mit `LIBER_TESTS_STRENG=1` (Nix-Check, CI) schlagen sie dann fehl.

## Datenschutz

Die App spricht nur mit dem Server, den du einträgst. Keine Werbung, keine Analyse,
keine Tracker. Siehe [PRIVACY.md](PRIVACY.md).

## Unterstützen

Liber ist gratis und bleibt es. Wer Danke sagen möchte:

- **Einmalig:** [paypal.me/meo98](https://paypal.me/meo98), beliebiger Betrag
- **Regelmässig:** [Liberapay](https://liberapay.com/Meo98/donate)

## Mitmachen

Fehlermeldungen, Ideen und Pull Requests sind willkommen, siehe
[CONTRIBUTING.md](CONTRIBUTING.md).

## Danksagungen

- [Audiobookshelf](https://github.com/advplyr/audiobookshelf) übernimmt Bibliothek,
  Konten und Fortschritt. Liber spricht nur mit seiner HTTP-API.
- [Readium](https://readium.org): Auf den Kotlin- und TypeScript-Toolkits und dem
  Locator-Modell bauen die Leseansichten von Liber auf.
- [Thorium Web](https://github.com/edrlab/thorium-web) ist die Vorlage für die
  Web-Leseansicht.
- Die Bibliotheken in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Lizenz

MIT, siehe [LICENSE](LICENSE). Lizenzen von Drittanbietern:
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
