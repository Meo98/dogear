# Dogear

[![CI](https://github.com/Meo98/dogear/actions/workflows/ci.yml/badge.svg)](https://github.com/Meo98/dogear/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android 9+](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](#requirements)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-blueviolet.svg)](https://kotlinlang.org)

A self-hosted app for reading and listening to the books on your own
[Audiobookshelf](https://www.audiobookshelf.org) server: EPUB, PDF, comics in
CBR and CBZ, and audiobooks. The layout follows Google Books (shelf, detail page, reader), with
its own name, logo and colours, no connection to Google and nothing but your own
server behind it.

*[Deutsch](README.de.md)*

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
> new dog-ear icon. Part 5: offline downloads and sync. Part 3 added search and requests via Shelfmark. Part 2 added audiobooks (player with chapters, speed, sleep timer). Part 1 (server + reading on the phone:
> EPUB, PDF, CBR/CBZ) is done. Sign-in, library, reading progress and the three
> readers work. A web interface comes in
> a later part. The debug build installs as "Dogear Debug" next to the release app.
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
  Dogear server (Kotlin, Ktor)  ---- reads ---->  your book folder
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
- A Linux machine for the Dogear server with read access to the book folder, and
  `unrar` for CBR comics (CBZ works without it)
- Android 9 or newer for the app
- A way to reach the server from your phone, ideally over HTTPS (the app does not
  allow plain HTTP). A VPN such as Tailscale with `tailscale serve` works well.

## Run the server

### With Nix

```bash
nix build github:Meo98/dogear#server
DOGEAR_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/dogear ./result/bin/dogear-server
curl http://127.0.0.1:8095/api/status   # {"app":"dogear","version":"0.1.0"}
```

| Variable | Default | Meaning |
| --- | --- | --- |
| `DOGEAR_PORT` | `8095` | Port the server listens on (127.0.0.1 only) |
| `ABS_URL` | `http://127.0.0.1:13378` | Address of Audiobookshelf |
| `MEDIEN_DIR` | `/srv/medien` | Folder that contains the book files Audiobookshelf points to |
| `CACHE_DIR` | `/var/cache/dogear` | Cache for rendered comic pages |
| `UNRAR` | `unrar` | Path of the `unrar` program |

### On NixOS

Add the flake as an input and a small module. No secrets are needed: every request
brings the user's own Audiobookshelf token.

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
  # callPackage with your system pkgs; unrar is unfree, so allow it there.
  dogear = pkgs.callPackage "${inputs.dogear}/nix/server.nix" {};
  books = "/srv/books";
in {
  # If you already have an allowUnfreePredicate, add "unrar" to it instead,
  # or use nixpkgs.config.allowUnfree = true.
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
      LANG = "C.UTF-8"; # file names with umlauts
    };
    serviceConfig = {
      ExecStart = lib.getExe dogear;
      User = "dogear";
      Group = "dogear";
      SupplementaryGroups = [ "audiobookshelf" ]; # whatever group can read the books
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

Then make it reachable over HTTPS, for example with
`tailscale serve --bg --https=8924 http://127.0.0.1:8095`.

### Without Nix

```bash
./gradlew :server:installDist
DOGEAR_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/dogear server/build/install/dogear-server/bin/dogear-server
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
keytool -genkeypair -v -keystore /path/to/dogear-release.jks -alias dogear \
  -keyalg RSA -keysize 4096 -validity 10000
```

Then describe it in `keystore.properties` in the repository root (git-ignored):

```properties
storeFile=/path/to/dogear-release.jks
storePassword=...
keyAlias=dogear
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
dogear.server=https://your-server.example:8924
```

## Tests

```bash
./gradlew :shared:test :server:test :app:testDebugUnitTest
```

## Privacy

The app talks only to the server you enter. No ads, no analytics, no trackers. See
[PRIVACY.md](PRIVACY.md).

## Support

Dogear is free and stays free. If you like it and want to say thanks:

- **Once:** [paypal.me/meo98](https://paypal.me/meo98), any amount
- **Regularly:** [Liberapay](https://liberapay.com/Meo98/donate)

## Contributing

Bug reports, ideas and pull requests are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## Acknowledgements

- [Audiobookshelf](https://github.com/advplyr/audiobookshelf), which does the heavy
  lifting for library, accounts and progress. Dogear only talks to its HTTP API.
- [Readium](https://readium.org), whose Kotlin and TypeScript toolkits and locator
  model Dogear's readers build on.
- [Thorium Web](https://github.com/edrlab/thorium-web), the model for the planned
  web reader.
- The libraries listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## License

MIT, see [LICENSE](LICENSE). Third-party licenses: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
