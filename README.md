# Liber

[![CI](https://github.com/Meo98/liber/actions/workflows/ci.yml/badge.svg)](https://github.com/Meo98/liber/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android 9+](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](#requirements)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-blueviolet.svg)](https://kotlinlang.org)

A self-hosted app for reading and listening to the books on your own
[Audiobookshelf](https://www.audiobookshelf.org) server: EPUB, PDF, comics in
CBR and CBZ, and audiobooks. The layout follows Google Books (shelf, detail page, reader), with
its own name, logo and colours, no connection to Google and nothing but your own
server behind it.

*[Deutsch](README.de.md)*

> **Formerly Dogear.** Up to version 0.6.0 this project was called Dogear
> (`github.com/Meo98/dogear`, app ID `app.dogear`). Since 0.6.1 it is Liber
> (Latin for "book", originally the bast that people wrote on). The app has a new ID
> (`app.liber`), so it installs next to the old one and needs a fresh sign-in. The server
> takes over an existing `dogear.db` in `STATE_DIR` as `liber.db` on its first start and
> still reads `DOGEAR_PORT` if `LIBER_PORT` is not set.

> **Status: Part 5b: home screen with suggestions (built; the device test is
> still pending).** Home shows "Continue" plus suggestion rows. Suggestions come
> from Open Library (by topic, trending, German first); if that yields nothing,
> Shelfmark/Hardcover is the fallback (word search, no real genre filter). Everything
> is requested through Shelfmark. Also new: offers are checked against title and
> author (translated titles, umlaut folding) and rated (German first, format,
> plausible size), with an extra German search only when needed; delete a book or
> mark it "Wrong book" (blocked per user; deleting uses your own Audiobookshelf
> permission and applies to all accounts); covers survive restarts; underscore
> titles are readable; other media controllers (widgets) can play, pause and seek;
> new icon. Part 5: offline downloads and sync. Part 3 added search and requests via Shelfmark. Part 2 added audiobooks (player with chapters, speed, sleep timer). Part 1 (server + reading on the phone:
> EPUB, PDF, CBR/CBZ) is done. Sign-in, library, reading progress and the three
> readers work. A web interface comes in
> a later part. The debug build installs as "Liber Debug" next to the release app.
> Design: [spec](docs/superpowers/specs/2026-12-26-buecherei-design.md), implementation:
> [part 1](docs/superpowers/plans/2026-12-26-buecherei-teil1-server-und-lesen.md),
> [part 2](docs/superpowers/plans/2026-12-27-dogear-teil2-hoerbuch.md),
> [part 3](docs/superpowers/plans/2026-12-27-dogear-teil3-suche-anfordern.md),
> [part 5](docs/superpowers/plans/2026-12-27-dogear-teil5-offline.md),
> [part 5b](docs/superpowers/plans/2026-12-27-dogear-teil5b-startseite.md).

## How it works

```
  Android app (Kotlin, Jetpack Compose)
            |
            |  HTTPS, e.g. through your VPN or Tailnet
            v
  Liber server (Kotlin, Ktor)  ---- reads ---->  your book folder
            |                                     (CBR/CBZ pages, rendered and cached)
            |  HTTP API
            v
  Audiobookshelf  (library, accounts, reading progress)
```

- **Audiobookshelf stays the source of truth.** You sign in with your
  Audiobookshelf account; library and reading progress live there and stay in sync
  with every other Audiobookshelf client.
- **Comics open instantly.** The server opens CBR/CBZ archives itself and sends
  one downscaled page at a time, so a 500 MB comic does not have to be downloaded
  before the first page appears.
- **Reading positions are exact.** EPUB and PDF positions are stored as Readium
  locators in Audiobookshelf, comics as a page number.

## Requirements

- A running Audiobookshelf server (tested with 2.38.0)
- A Linux machine for the Liber server with read access to the book folder, and
  `unrar` for CBR comics (CBZ works without it)
- Android 9 or newer for the app
- A way to reach the server from your phone, ideally over HTTPS (the app does not
  allow plain HTTP). A VPN such as Tailscale with `tailscale serve` works well.

## Run the server

### With Nix

```bash
nix build github:Meo98/liber#server
LIBER_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/liber ./result/bin/liber-server
curl http://127.0.0.1:8095/api/status   # {"app":"liber","version":"0.1.0"}
```

| Variable | Default | Meaning |
| --- | --- | --- |
| `LIBER_PORT` | `8095` | Port the server listens on (127.0.0.1 only); the old name `DOGEAR_PORT` still works |
| `ABS_URL` | `http://127.0.0.1:13378` | Address of Audiobookshelf |
| `MEDIEN_DIR` | `/srv/medien` | Folder that contains the book files Audiobookshelf points to |
| `CACHE_DIR` | `/var/cache/liber` | Cache for rendered comic pages |
| `STATE_DIR` | `/var/lib/liber` | Requests database `liber.db` and cover key; an old `dogear.db` is taken over on start |
| `UNRAR` | `unrar` | Path of the `unrar` program |

### On NixOS

Add the flake as an input and a small module. No secrets are needed: every request
brings the user's own Audiobookshelf token.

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
  # callPackage with your system pkgs; unrar is unfree, so allow it there.
  liber = pkgs.callPackage "${inputs.liber}/nix/server.nix" {};
  books = "/srv/books";
in {
  # If you already have an allowUnfreePredicate, add "unrar" to it instead,
  # or use nixpkgs.config.allowUnfree = true.
  nixpkgs.config.allowUnfreePredicate = p: lib.getName p == "unrar";

  users.users.liber = { isSystemUser = true; group = "liber"; };
  users.groups.liber = {};

  systemd.services.liber = {
    wantedBy = [ "multi-user.target" ];
    after = [ "network.target" "audiobookshelf.service" ];
    environment = {
      LIBER_PORT = "8095";
      ABS_URL = "http://127.0.0.1:${toString config.services.audiobookshelf.port}";
      MEDIEN_DIR = books;
      CACHE_DIR = "/var/cache/liber";
      UNRAR = lib.getExe pkgs.unrar;
      LANG = "C.UTF-8"; # file names with umlauts
    };
    serviceConfig = {
      ExecStart = lib.getExe liber;
      User = "liber";
      Group = "liber";
      SupplementaryGroups = [ "audiobookshelf" ]; # whatever group can read the books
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

Then make it reachable over HTTPS, for example with
`tailscale serve --bg --https=8924 http://127.0.0.1:8095`.

### Without Nix

```bash
./gradlew :server:installDist
LIBER_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/liber server/build/install/liber-server/bin/liber-server
```

## Build the app

You need JDK 17 and the Android SDK with platform 35.

```bash
./gradlew :app:assembleDebug        # APK in app/build/outputs/apk/debug/
./gradlew :app:installDebug         # install on a connected phone
```

A signed release APK needs your own key. Create one with `keytool` and keep it outside
version control:

```bash
keytool -genkeypair -v -keystore /path/to/liber-release.jks -alias liber \
  -keyalg RSA -keysize 4096 -validity 10000
```

Then describe it in `keystore.properties` in the repository root (git-ignored):

```properties
storeFile=/path/to/liber-release.jks
storePassword=...
keyAlias=liber
keyPassword=...
```

```bash
./gradlew :app:assembleRelease      # APK in app/build/outputs/apk/release/
```

Without `keystore.properties` (or the `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD` environment variables) the release build stays unsigned.

The server address is entered on the sign-in screen. To prefill it, put your own
address into `~/.gradle/gradle.properties` (outside the repository):

```properties
liber.server=https://your-server.example:8924
```

## Tests

```bash
./gradlew :shared:test :server:test :app:testDebugUnitTest
```

## Privacy

The app talks only to the server you enter. No ads, no analytics, no trackers. See
[PRIVACY.md](PRIVACY.md).

## Support

Liber is free and stays free. If you like it and want to say thanks:

- **Once:** [paypal.me/meo98](https://paypal.me/meo98), any amount
- **Regularly:** [Liberapay](https://liberapay.com/Meo98/donate)

## Contributing

Bug reports, ideas and pull requests are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## Acknowledgements

- [Audiobookshelf](https://github.com/advplyr/audiobookshelf), which does the heavy
  lifting for library, accounts and progress. Liber only talks to its HTTP API.
- [Readium](https://readium.org), whose Kotlin and TypeScript toolkits and locator
  model Liber's readers build on.
- [Thorium Web](https://github.com/edrlab/thorium-web), the model for the planned
  web reader.
- The libraries listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## License

MIT, see [LICENSE](LICENSE). Third-party licenses: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
