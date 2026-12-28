# Dogear

[![CI](https://github.com/Meo98/dogear/actions/workflows/ci.yml/badge.svg)](https://github.com/Meo98/dogear/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android 9+](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](#voraussetzungen)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-blueviolet.svg)](https://kotlinlang.org)

Eine selbst gehostete App, um die Bücher auf dem eigenen
[Audiobookshelf](https://www.audiobookshelf.org)-Server zu lesen und zu hören:
EPUB, PDF, Comics als CBR und CBZ sowie Hörbücher. Der Aufbau folgt Google Books (Regal,
Detailseite, Leseansicht), mit eigenem Namen, Logo und Farben, ohne Bezug zu Google
und nur mit dem eigenen Server dahinter.

*[English](README.md)*

> **Stand: Teil 5b: Startseite mit Vorschlägen (gebaut; der Test am
> echten Handy steht noch aus).** Start zeigt «Weiterlesen» und Vorschlagsreihen. Die
> Vorschläge kommen von Open Library (nach Thema, trending, Deutsch zuerst); liefert
> das nichts, ist Shelfmark/Hardcover die Ausweichquelle (Wort-Suche, kein echter
> Genre-Filter). Angefordert wird alles über Shelfmark. Neu ausserdem: Angebote
> werden nach Titel und Autor geprüft (inkl. übersetzter Titel, Umlautfaltung) und
> bewertet (deutsch zuerst, Format, plausible Grösse), eine deutsche Zusatzsuche läuft
> nur bei Bedarf; Buch löschen und «Falsches Buch» (Sperre pro Benutzer; Löschen läuft
> über die ABS-Berechtigung des eigenen Kontos und gilt für alle Konten); Cover
> überstehen Neustarts; Unterstrich-Titel sind lesbar; fremde Medien-Controller
> (Widgets) dürfen abspielen, pausieren und spulen; neues Eselsohr-Icon. Teil 5:
> Offline-Downloads und Sync. Teil 3 brachte Suchen und Anfordern über Shelfmark. Teil 2 brachte Hörbücher (Player mit Kapiteln, Tempo, Schlaftimer). Teil 1 (Server + Lesen am Handy: EPUB,
> PDF, CBR/CBZ) ist fertig. Anmeldung, Bibliothek, Lesefortschritt und die drei
> Leseansichten laufen. Eine
> Web-Oberfläche folgt in einem späteren Teil. Der Debug-Build läuft als
> «Dogear Debug» neben der Release-App.
> Entwurf: [Spec](docs/superpowers/specs/2026-12-26-buecherei-design.md), Umsetzung:
> [Teil 1](docs/superpowers/plans/2026-12-26-buecherei-teil1-server-und-lesen.md),
> [Teil 2](docs/superpowers/plans/2026-12-27-dogear-teil2-hoerbuch.md),
> [Teil 3](docs/superpowers/plans/2026-12-27-dogear-teil3-suche-anfordern.md),
> [Teil 5](docs/superpowers/plans/2026-12-27-dogear-teil5-offline.md),
> [Teil 5b](docs/superpowers/plans/2026-12-27-dogear-teil5b-startseite.md).

## Aufbau

```
  Android-App (Kotlin, Jetpack Compose)
            |
            |  HTTPS, z. B. über VPN oder Tailnet
            v
  Dogear-Server (Kotlin, Ktor)  ---- liest ---->  Bücherordner
            |                                     (CBR/CBZ-Seiten, gerendert und zwischengespeichert)
            |  HTTP-API
            v
  Audiobookshelf  (Bibliothek, Konten, Lesefortschritt)
```

- **Audiobookshelf bleibt die Quelle der Wahrheit.** Angemeldet wird mit dem
  Audiobookshelf-Konto; Bibliothek und Fortschritt liegen dort und bleiben mit allen
  anderen Audiobookshelf-Clients im Gleichstand.
- **Comics öffnen sofort.** Der Server öffnet CBR/CBZ-Archive selbst und schickt
  Seite für Seite verkleinert, ein 500-MB-Comic muss also nicht erst ganz aufs Handy.
- **Die Leseposition stimmt genau.** EPUB und PDF speichern einen Readium-Locator in
  Audiobookshelf, Comics die Seitenzahl.

## Voraussetzungen

- Ein laufender Audiobookshelf-Server (geprüft mit 2.38.0)
- Ein Linux-Rechner für den Dogear-Server mit Lesezugriff auf den Bücherordner, dazu
  `unrar` für CBR-Comics (CBZ geht auch ohne)
- Android 9 oder neuer für die App
- Ein Weg vom Handy zum Server, am besten über HTTPS (die App erlaubt kein
  unverschlüsseltes HTTP). Ein VPN wie Tailscale mit `tailscale serve` passt gut.

## Server betreiben

### Mit Nix

```bash
nix build github:Meo98/dogear#server
DOGEAR_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/dogear ./result/bin/dogear-server
curl http://127.0.0.1:8095/api/status   # {"app":"dogear","version":"0.1.0"}
```

| Variable | Vorgabe | Bedeutung |
| --- | --- | --- |
| `DOGEAR_PORT` | `8095` | Port des Servers (nur 127.0.0.1) |
| `ABS_URL` | `http://127.0.0.1:13378` | Adresse von Audiobookshelf |
| `MEDIEN_DIR` | `/srv/medien` | Ordner mit den Buchdateien, auf die Audiobookshelf zeigt |
| `CACHE_DIR` | `/var/cache/dogear` | Zwischenspeicher für gerenderte Comic-Seiten |
| `UNRAR` | `unrar` | Pfad zum Programm `unrar` |

### Unter NixOS

Den Flake als Input eintragen und ein kleines Modul schreiben. Geheimnisse braucht es
keine: jede Anfrage bringt das Audiobookshelf-Token des Benutzers selbst mit.

```nix
# flake.nix
inputs.dogear = {
  url = "github:Meo98/dogear";
  inputs.nixpkgs.follows = "nixpkgs";
};
```

```nix
# dogear.nix
{ config, lib, pkgs, inputs, ... }:
let
  # callPackage mit den System-pkgs; unrar ist unfrei und muss dort erlaubt sein.
  dogear = pkgs.callPackage "${inputs.dogear}/nix/server.nix" {};
  books = "/srv/books";
in {
  # Gibt es schon ein allowUnfreePredicate, "unrar" dort ergänzen,
  # oder nixpkgs.config.allowUnfree = true setzen.
  nixpkgs.config.allowUnfreePredicate = p: lib.getName p == "unrar";

  users.users.dogear = { isSystemUser = true; group = "dogear"; };
  users.groups.dogear = {};

  systemd.services.dogear = {
    wantedBy = [ "multi-user.target" ];
    after = [ "network.target" "audiobookshelf.service" ];
    environment = {
      DOGEAR_PORT = "8095";
      ABS_URL = "http://127.0.0.1:${toString config.services.audiobookshelf.port}";
      MEDIEN_DIR = books;
      CACHE_DIR = "/var/cache/dogear";
      UNRAR = lib.getExe pkgs.unrar;
      LANG = "C.UTF-8"; # Dateinamen mit Umlauten
    };
    serviceConfig = {
      ExecStart = lib.getExe dogear;
      User = "dogear";
      Group = "dogear";
      SupplementaryGroups = [ "audiobookshelf" ]; # die Gruppe, die die Bücher lesen darf
      CacheDirectory = "dogear";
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
`tailscale serve --bg --https=8924 http://127.0.0.1:8095`.

### Ohne Nix

```bash
./gradlew :server:installDist
DOGEAR_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/dogear server/build/install/dogear-server/bin/dogear-server
```

## App bauen

Nötig sind JDK 17 und das Android-SDK mit Plattform 35.

```bash
./gradlew :app:assembleDebug        # APK unter app/build/outputs/apk/debug/
./gradlew :app:installDebug         # auf ein angeschlossenes Handy installieren
```

Eine signierte Release-APK braucht einen eigenen Schlüssel. Mit `keytool` erzeugen und
ausserhalb der Versionsverwaltung aufbewahren:

```bash
keytool -genkeypair -v -keystore /pfad/zu/dogear-release.jks -alias dogear \
  -keyalg RSA -keysize 4096 -validity 10000
```

Dann in `keystore.properties` im Repo-Wurzelordner beschreiben (steht in `.gitignore`):

```properties
storeFile=/pfad/zu/dogear-release.jks
storePassword=...
keyAlias=dogear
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
dogear.server=https://dein-server.example:8924
```

## Tests

```bash
./gradlew :shared:test :server:test :app:testDebugUnitTest
```

## Datenschutz

Die App spricht nur mit dem Server, den du einträgst. Keine Werbung, keine Analyse,
keine Tracker. Siehe [PRIVACY.md](PRIVACY.md).

## Unterstützen

Dogear ist gratis und bleibt es. Wer Danke sagen möchte:

- **Einmalig:** [paypal.me/meo98](https://paypal.me/meo98), beliebiger Betrag
- **Regelmässig:** [Liberapay](https://liberapay.com/Meo98/donate)

## Mitmachen

Fehlermeldungen, Ideen und Pull Requests sind willkommen, siehe
[CONTRIBUTING.md](CONTRIBUTING.md).

## Danksagungen

- [Audiobookshelf](https://github.com/advplyr/audiobookshelf) übernimmt Bibliothek,
  Konten und Fortschritt. Dogear spricht nur mit seiner HTTP-API.
- [Readium](https://readium.org): Auf den Kotlin- und TypeScript-Toolkits und dem
  Locator-Modell bauen die Leseansichten von Dogear auf.
- [Thorium Web](https://github.com/edrlab/thorium-web) ist die Vorlage für die
  geplante Web-Leseansicht.
- Die Bibliotheken in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Lizenz

MIT, siehe [LICENSE](LICENSE). Lizenzen von Drittanbietern:
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
