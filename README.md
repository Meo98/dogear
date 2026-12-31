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

> **Status: Stage 3 of replacing Audiobookshelf, without the shutdown: takeover of accounts,
> metadata and reading progress, daily backup (built; version 0.11.0).** The tool
> `liber-server uebernahme` takes them over from a copy of the Audiobookshelf database; the
> switch follows [docs/umschalten-von-abs.md](docs/umschalten-von-abs.md) (German). See
> [Taking over from Audiobookshelf](#taking-over-from-audiobookshelf), stage 3:
> [plan](docs/superpowers/plans/2026-12-31-liber-etappe3-uebernahme.md).
> Stage 2 brought own accounts, progress, management and providers: with
> `LIBER_KONTEN=eigen` Liber runs without a single Audiobookshelf call; the live default stays
> the hybrid of stage 1 until the switch. See [Own accounts (preview)](#own-accounts-preview), stage 2:
> [spec](docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md),
> [plan](docs/superpowers/plans/2026-12-29-liber-etappe2-konten.md).
> Stage 1 made Liber scan the media folders itself and serve the library from its own
> index by default; there, sign-in and reading progress still go through Audiobookshelf. See
> [Own library (preview)](#own-library-preview). Part 7 brought
> [management](#management) (scan, edit details and covers, remove entries, reconcile;
> only with `LIBER_BACKEND=abs`), part 6 the web interface (the acceptance test in
> the browser over HTTPS is still pending). The server also serves a web interface: open the
> server address in a browser and sign in with your Audiobookshelf account. It has
> home with suggestions, library, search and requests, history, genres, the detail
> page, readers for EPUB, PDF and comics, and the audiobook player, with the same
> reading positions as the app. Part 5b brought the home screen with suggestions from
> Open Library and Shelfmark/Hardcover, part 5 offline downloads and sync, part 3
> search and requests via Shelfmark, part 2 audiobooks (player with chapters, speed,
> sleep timer), part 1 the server and reading on the phone (EPUB, PDF, CBR/CBZ). The
> debug build installs as "Liber Debug" next to the release app.
> Design: [spec](docs/superpowers/specs/2026-12-26-buecherei-design.md), implementation:
> [part 1](docs/superpowers/plans/2026-12-26-buecherei-teil1-server-und-lesen.md),
> [part 2](docs/superpowers/plans/2026-12-27-dogear-teil2-hoerbuch.md),
> [part 3](docs/superpowers/plans/2026-12-27-dogear-teil3-suche-anfordern.md),
> [part 5](docs/superpowers/plans/2026-12-27-dogear-teil5-offline.md),
> [part 5b](docs/superpowers/plans/2026-12-27-dogear-teil5b-startseite.md),
> [part 6](docs/superpowers/plans/2026-12-28-liber-teil6-web.md),
> [part 7](docs/superpowers/plans/2026-12-28-liber-teil7-verwaltung.md).
> Stage 1: [spec](docs/superpowers/specs/2026-12-28-liber-ohne-abs-design.md),
> [plan](docs/superpowers/plans/2026-12-28-liber-etappe1-bibliothek.md),
> [acceptance notes](docs/superpowers/notizen/2026-12-28-etappe1-schatten.md).

## How it works

```
  Android app (Kotlin, Jetpack Compose)     Browser (Svelte web interface)
            |                                  |  session cookie
            |  HTTPS, e.g. through your VPN or Tailnet
            v                                  v
  Liber server (Kotlin, Ktor)  ---- reads ---->  your book folder
            |        |                            (CBR/CBZ pages, rendered and cached)
            |        +-- starts locally: readium CLI (EPUB for the browser)
            |  HTTP API
            v
  Audiobookshelf  (library, accounts, reading progress)
```

- **Audiobookshelf keeps accounts and reading progress.** You sign in with your
  Audiobookshelf account; reading progress lives there and stays in sync with every
  other Audiobookshelf client. The library comes from Liber's own scan (default) or,
  with `LIBER_BACKEND=abs`, from Audiobookshelf, see [Own library](#own-library-preview).
- **Comics open instantly.** The server opens CBR/CBZ archives itself and sends
  one downscaled page at a time, so a 500 MB comic does not have to be downloaded
  before the first page appears.
- **Reading positions are exact.** EPUB and PDF positions are stored as Readium
  locators in Audiobookshelf, comics as a page number. App and web share them.
- **The web interface comes from the same server.** The server serves the built
  Svelte app (`LIBER_WEB_DIR`) and the same API. The browser signs in once; the server
  keeps the Audiobookshelf token and gives the browser only a session cookie.
- **EPUB in the browser goes through Readium.** The server starts the
  [`readium` CLI](https://github.com/readium/cli) as a local child process (only on
  127.0.0.1, only for `MEDIEN_DIR`) and passes its Readium Web Publication on to the
  web reader, with scripts from the book filtered out. PDFs are shown with PDF.js
  and need no `readium`.

## Requirements

- A running Audiobookshelf server (tested with 2.38.0)
- A Linux machine for the Liber server with read access to the book folder, and
  `unrar` for CBR comics (CBZ works without it)
- Android 9 or newer for the app, or a current browser for the web interface
- For reading EPUB in the browser: the `readium` CLI (the Nix package brings it)
- For audiobooks in the own library: `ffmpeg` with `ffprobe` (the Nix package brings it)
- A way to reach the server from your phone, ideally over HTTPS (the app does not
  allow plain HTTP). A VPN such as Tailscale with `tailscale serve` works well. The
  web interface needs HTTPS or `localhost`, because its session cookie is `Secure`.

## Run the server

### With Nix

```bash
nix build github:Meo98/liber#server
LIBER_BACKEND=abs LIBER_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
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
| `LIBER_WEB_DIR` | set by the Nix package | Folder with the built web interface (`index.html`, `assets/`, `pdfjs/`); unset = no web interface, the API still works |
| `READIUM` | set by the Nix package | Path of the `readium` program; unset = EPUB cannot be read in the browser (PDF still works) |
| `ABS_WEB_URL` | empty | Address of the Audiobookshelf web interface (e.g. `https://<server>:8922/audiobookshelf`, https only, http only for localhost); unset = no "Open in Audiobookshelf" button |
| `VERWALTUNG_NUR_LESEN` | unset | `1` = test mode: every management action that changes something, plus deleting a book and "Wrong book", answers 503 before Audiobookshelf is called. Reading progress is still saved |
| `LIBER_ORIGIN` | empty | Extra allowed `Origin` values for the web interface (comma-separated, e.g. `https://<server>:8924`), only needed if a proxy rewrites the `Host` header |
| `LIBER_BACKEND` | `nativ` | Where library and progress come from: `nativ` = Liber's own library (scanned from `BUECHER_DIR`/`HOERBUECHER_DIR`; needs `liber.db`; hybrid until Audiobookshelf is retired: login and reading progress stay in Audiobookshelf, Audiobookshelf admins read from the own library, all other accounts are served from Audiobookshelf per request; no management), `abs` = everything via Audiobookshelf as up to 0.8.0. Empty values mean `nativ`; an unknown value (typo) stops the start with an error. Set `abs` explicitly to keep the old behaviour |
| `LIBER_SCHATTEN` | unset | `1` = with `LIBER_BACKEND=abs`, the own library still scans in the background (fills `liber.db`) without serving requests |
| `ABS_ADMIN_TOKEN_FILE` | unset | File with the API key of an Audiobookshelf account of type *User* (read access is enough; Download, Update, Delete and Upload off; at most 4 KB; readable only by the service user, e.g. `chmod 600`; never in the repo). Used read-only: the scanner of the own library adopts the Audiobookshelf item ID when exactly one item has the same absolute path, so reading progress in Audiobookshelf keeps working. Without it the own library does **not scan** (`nativ` and `LIBER_SCHATTEN=1`): "Erstscan braucht ABS_ADMIN_TOKEN_FILE"; reading what is already in `liber.db` keeps working |
| `BUECHER_DIR` | `$MEDIEN_DIR/buecher` | E-book folder of the own library; must lie inside `MEDIEN_DIR` |
| `HOERBUECHER_DIR` | `$MEDIEN_DIR/hoerbuecher` | Audiobook folder of the own library; must lie inside `MEDIEN_DIR` and not inside `BUECHER_DIR` |
| `LIBER_SCAN_ZEIT` | `03:30` | Local time (`HH:mm`) of the nightly full scan of the own library; invalid values fall back to `03:30` (logged) |
| `LIBER_KONTEN` | `abs` | Where accounts come from (only with `LIBER_BACKEND=nativ`; ignored under `abs`): `abs` = hybrid as in 0.9.0 (sign-in and progress via Audiobookshelf), `eigen` = own accounts, progress and management from `liber.db`, without Audiobookshelf. Empty means `abs`; an unknown value stops the start. `eigen` is **not for production yet**, only after the takeover in stage 3, see [Own accounts](#own-accounts-preview) |
| `LIBER_ERSTER_ADMIN_DATEI` | unset | Only with `LIBER_KONTEN=eigen`: file `name:passwort` (split at the first `:`) from which the first admin account is created if `liber.db` has no account yet. Only for test instances and new installations; delete the file afterwards (with accounts present it is ignored). Without an account and without this file the start stops |
| `GOOGLE_BOOKS_KEY_FILE` | unset | Only with `LIBER_KONTEN=eigen`: file with a Google Books API key for metadata search (at most 4 KB, readable only by the service user); unset = Google Books with the anonymous quota |
| `AUDIBLE_REGION` | `de` | Only with `LIBER_KONTEN=eigen`: Audible catalogue for metadata search, as a domain ending such as `de`, `com` or `co.uk` |
| `LIBER_ABS_WARTEN_H` | `24` | Hours a new book that Audiobookshelf does not know yet waits for its Audiobookshelf item before it gets an ID of its own (whole hours ≥ 0). The wait only counts while Audiobookshelf is reachable; while it is unreachable, no new book is added at all. Waiting books are re-checked by short follow-up scans of their folder (after 2, 5, 15 and 60 minutes); a later full scan re-keys a book to its Audiobookshelf ID once Audiobookshelf reports its path (as long as it has no local reading progress) |

The Nix package (`nix build .#server`) presets `LIBER_WEB_DIR` and `READIUM`; values
you set yourself win.

### On NixOS

Add the flake as an input and a small module. With `LIBER_BACKEND=abs` no secrets are
needed: every request brings the user's own Audiobookshelf token. The own library
(`nativ`, the default) needs one read-only key, see [Own library](#own-library-preview).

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
      LIBER_BACKEND = "abs"; # own library: "nativ" (hybrid, needs ABS_ADMIN_TOKEN_FILE)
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
`tailscale serve --bg --https=8924 http://127.0.0.1:8095`. The web interface is then at
`https://<server>:8924/`.

### Without Nix

```bash
./gradlew :server:installDist
LIBER_BACKEND=abs LIBER_PORT=8095 ABS_URL=http://127.0.0.1:13378 MEDIEN_DIR=/srv/books \
  CACHE_DIR=$HOME/.cache/liber server/build/install/liber-server/bin/liber-server
```

For the web interface, also build it (`cd web && npm ci && npm run build`) and set
`LIBER_WEB_DIR=$PWD/web/dist`, plus `READIUM` to the path of the `readium` program.

## Web interface

Open the server address in a browser (`https://<server>:8924/`) and sign in with your
Audiobookshelf account, the same as in the app. The web interface has:

- home with "Continue" and suggestion rows, library, history and genres
- one search field in the top bar; search results and requests via Shelfmark
- the detail page with progress, "Start over", delete and "Wrong book"
- readers for EPUB (scrolled or paginated), PDF and comics, and the audiobook player
- the same reading and listening positions as the app, saved in Audiobookshelf

Limitations: EPUB books with a `#` in a file name inside the book cannot be opened
in the browser (a limitation of the Readium web toolkit); the reader then says so,
read them in the app. There are no offline downloads in the browser.

Security in short:

- The session lives in an `HttpOnly`, `Secure`, `SameSite=Strict` cookie
  (`__Host-` prefix). The Audiobookshelf token stays on the server; the browser never
  sees it. API requests from another origin are refused, and changes need an
  extra header that other sites cannot send.
- Every response carries a strict Content Security Policy (no inline scripts).
  Book content (EPUB via Readium, book files, covers, audio) is served with
  `script-src 'none'` in a sandbox and only with an allowed file type; scripts and
  `on…` attributes in EPUB files are removed on the server, and script files are
  never served.

## Own library (preview)

Stage 1 of running without Audiobookshelf: Liber scans the media folders itself.

- A watcher picks up new and changed files, and a full scan runs every night
  (`LIBER_SCAN_ZEIT`). Metadata comes from EPUB, PDF, comics (ComicInfo) and audio
  tags, together with covers and a search index (whole words and word parts).
- **Default `LIBER_BACKEND=nativ` (hybrid):** sign-in and reading progress stay in
  Audiobookshelf. Audiobookshelf admins read from the own library as soon as a complete
  first scan has finished; until then, and for all other accounts, each request goes
  through Audiobookshelf. The hybrid has no [management](#management); that needs
  `abs` or [own accounts](#own-accounts-preview).
- **Progress** goes to Audiobookshelf with the caller's own token, because the scanner
  takes over the Audiobookshelf item ID of each book. A book Audiobookshelf does not
  know keeps its progress locally in `liber.db` (`fortschritt_lokal`, per account). If
  Audiobookshelf is down, nothing is written locally.
- **`LIBER_BACKEND=abs`** is the explicit fallback: everything via Audiobookshelf as up
  to 0.8.0, management included. With `LIBER_SCHATTEN=1` the own library scans along
  without serving anything; the comparison report is at `/api/verwaltung/schatten`
  (admins only).
- **The scan needs `ABS_ADMIN_TOKEN_FILE`**, under `nativ` and with `LIBER_SCHATTEN=1`.
  A new installation without it does not scan at all. The file holds the API key of an
  Audiobookshelf account of type *User*; read access to the book libraries is enough.
  Switch off Download, Update, Delete and Upload for that account, and make the file
  readable only by the service user. Liber only reads with it, to match each scanned
  book to the Audiobookshelf item with the same path.
- New variables: `BUECHER_DIR`, `HOERBUECHER_DIR`, `LIBER_SCAN_ZEIT`,
  `LIBER_ABS_WARTEN_H` (see the table above), and `FFPROBE`, `FFMPEG` (program paths;
  the Nix package sets them). Without Nix, install `ffmpeg`.
- Liber never changes the media files. Covers and the index live in `STATE_DIR`
  (`liber.db`, original covers) and `CACHE_DIR` (cover previews).

On NixOS, add this to the module above:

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
    LoadCredential = [ "abs-token:/path/to/abs-api-key" ]; # file outside the Nix store
  };
};
```

## Own accounts (preview)

Stage 2: with `LIBER_BACKEND=nativ` and `LIBER_KONTEN=eigen` Liber keeps accounts, sign-in,
reading progress and management itself, in `liber.db`, and makes no Audiobookshelf call at
all (`ABS_ADMIN_TOKEN_FILE` is not read; the scanner gives books IDs of its own). Live this
stays `nativ` with `LIBER_KONTEN=abs` until the [takeover](#taking-over-from-audiobookshelf)
has brought over the accounts and progress from Audiobookshelf; do not switch a production
server to `eigen` before that.

- **First admin:** on a new installation (or a test copy) put `name:passwort` into a file
  readable only by the service user and point `LIBER_ERSTER_ADMIN_DATEI` at it. Liber
  creates the admin account on the first start and logs that the file can go; delete it
  then. Name and password are never logged.
- **Passwords:** `liber.db` stores only hashes. New ones are Argon2id; bcrypt hashes
  (as taken over from Audiobookshelf) still work and become Argon2id at the next sign-in.
  Passwords have 8 to 256 characters.
- **Tokens and devices:** each sign-in (app or browser) is a device with its own token;
  the database keeps only its hash. Under "Account" you can change your password, see your
  devices, sign out one device or all of them. Revoking, locking or deleting an account
  works at once, also for an open EPUB in the browser.
- **User management** (admins only): create accounts, set rights (change, delete,
  upload; admins have all), lock and delete accounts. The last active admin cannot be
  demoted, locked or deleted (409).
- **Reading progress** lives in `liber.db`. On the first start under `eigen` the local
  progress of the hybrid (`fortschritt_lokal`) is copied over; the source stays, so going
  back to the hybrid loses nothing.
- **Management** works as under `abs` (scan, overview, details, covers, remove entries),
  plus an **ignore list**: a removed entry is not brought back by the next scan; taking it
  back off the list starts a scan. Fields you edit by hand are not overwritten by the
  scanner.
- **Metadata providers** are queried by the server itself: Open Library, Google Books
  (optional key in `GOOGLE_BOOKS_KEY_FILE`), the Audible catalogue (`AUDIBLE_REGION`) and
  iTunes (cover preview only, not adoptable). Answers are cached for 30 days; a provider
  that answers 429 or 403 is left alone for a while.
- **Deleting with files** (delete a book, "Wrong book") needs write access to the media
  folders. On NixOS that means `ReadWritePaths` for `BUECHER_DIR` and `HOERBUECHER_DIR`
  (a `ReadOnlyPaths` on the parent folder may stay); without it Liber answers 503
  ("Medienordner schreibgeschützt") and changes nothing. The files are first moved into
  `.liber-papierkorb` inside the same root folder (`BUECHER_DIR` or `HOERBUECHER_DIR`) and
  removed from there; leftovers are cleaned up on the next start.
- **Sign-in brake:** per name, 5 failed sign-ins within 15 minutes block that name; per IP
  address, 20 failed sign-ins within 15 minutes. Both are fixed windows that start with the
  first attempt: the block lasts until the window ends (429 with `Retry-After`); a
  successful sign-in resets the name counter. Unknown tokens count separately (20
  different ones per IP in a sliding 15-minute window); a valid token is never blocked. Anyone who knows an admin's name can
  therefore delay that admin's sign-in by up to 15 minutes; tokens already issued keep
  working. Behind a local proxy (requests from 127.0.0.1) the last `X-Forwarded-For`
  entry counts as the IP.
- **Switching** from `abs` to `eigen` needs one fresh sign-in in the app and the
  browser; downloads on the phone stay.

A test instance on NixOS, next to the module above:

```nix
systemd.services.liber = {
  environment = {
    LIBER_BACKEND = "nativ";
    LIBER_KONTEN = "eigen";
    STATE_DIR = "/var/lib/liber";
    LIBER_ERSTER_ADMIN_DATEI = "/run/credentials/liber.service/erster-admin"; # remove after the first start
    GOOGLE_BOOKS_KEY_FILE = "/run/credentials/liber.service/google-books"; # optional
  };
  serviceConfig = {
    StateDirectory = "liber";
    StateDirectoryMode = "0700";
    LoadCredential = [
      "erster-admin:/path/to/first-admin"
      "google-books:/path/to/google-books-key"
    ];
    ReadWritePaths = [ "/srv/books/buecher" "/srv/books/hoerbuecher" ]; # for deleting with files
  };
};
```

## Taking over from Audiobookshelf

Stage 3: the subcommand `liber-server uebernahme` takes over accounts (with their existing
password hashes), metadata, covers and reading progress from a **copy** of the Audiobookshelf
database into `liber.db`, keeping the book IDs of Audiobookshelf. After that,
`LIBER_KONTEN=eigen` applies. The whole procedure with parallel phase, test instance, switch,
fallback and checklist is in [docs/umschalten-von-abs.md](docs/umschalten-von-abs.md) (German).

- **The copy** lives only at the fixed place `STATE_DIR/uebernahme/absdatabase.sqlite`, with the
  covers next to it under `cover/<item-id>/`. The folder must be 0700 and owned by the service
  user; a symlink, a folder under `/home` or inside a Syncthing folder is refused. The tool takes
  no path argument. The copy contains password hashes and tokens: never put it into the repo,
  never into Syncthing, delete it with `--aufraeumen` after the switch. The tool prints this as:
  «Die Kopie enthält Passwort-Hashes und Tokens: nie ins Repo, nie in Syncthing, nach dem Umschalten mit --aufraeumen löschen.»
- **Audiobookshelf is never written to.** The tool only reads the copy and makes no network
  calls.
- **Options:** `--probe [--json]` (dry run on a throwaway copy, writes nothing to `liber.db`,
  the cover store or the copy), `--echt`, `--zurueck`, `--aufraeumen`, `--neu-lesen`,
  `--sperre-pruefen` (only checks whether the server is running, changes nothing), `--hilfe`.
  All except `--probe`, `--sperre-pruefen` and `--hilfe` need the server stopped. Exit codes: 0 ok,
  1 difference or error, 2 wrong call, 3 server running.
- **Dry run and WAL:** the throwaway copy is made with `VACUUM INTO` over an ordinary
  connection. If a crashed server left a `liber.db-wal` behind, the dry run writes it back into
  `liber.db`: the bytes change, the content does not.
- **`--zurueck`** resets accounts and progress in `liber.db` to the state before the first real
  run that has not been taken back yet. Progress from the time since then is only listed in the report, to be entered into
  Audiobookshelf by hand. The list goes by the client's timestamp: progress collected offline
  before the run and synced only afterwards is missing from it. Progress for books Audiobookshelf
  does not know ends up in the hybrid's `fortschritt_lokal`: enter it through the app or the web,
  not in Audiobookshelf.
- **Aborted real run:** the run log `lauf-*.json` is written before the first step and marked
  finished at the end. If the process dies in between (kill, out of memory, power loss), `--echt`
  refuses until `--zurueck` has taken that run back.
- **`--aufraeumen`** deletes the Audiobookshelf copy and the cover copy. `vorher-*`,
  `vor-zurueck-*` and `lauf-*` stay for `--zurueck`; they need the same protection as
  `liber.db`.
- **Backup:** `nix/sicherung.nix` (package `liber-sicherung`) saves `liber.db` with
  `VACUUM INTO` plus an integrity check, the covers and the cover key into a new snapshot and
  keeps the 14 newest: `liber-sicherung <state-dir> <ziel-dir> [behalten=14]`. An existing
  target with group or other permissions aborts, a missing one is created 0700. `uebernahme/`
  is never backed up.

Call: `liber-server uebernahme <option>` as the service user with the same environment variables
as the server. [docs/umschalten-von-abs.md](docs/umschalten-von-abs.md) assumes two wrappers in
the NixOS config: `sudo liber-uebernahme <option>` runs the tool via `systemd-run` as the service
user with the service environment and no network, and passes the exit code on;
`sudo liber-uebernahme-kopie` puts the copy at the fixed place.

## Upgrade to 0.11.0

0.11.0 does not change the schema (stays at 12). New are the subcommand `uebernahme`, the
package `liber-sicherung` and `nix/sicherung.nix`. Coming from 0.9.0, read
[Upgrade to 0.10.0](#upgrade-to-0100) first. On NixOS keep this order: 0.11.0 on GitHub `main`,
`nix flake update liber` in the config repo, then the changes to `liber.nix` (which read
`nix/sicherung.nix` from the flake input), then `nixos-rebuild switch`. The other way
round the evaluation fails, because the old input has no `nix/sicherung.nix`.

## Upgrade to 0.10.0

0.10.0 moves `liber.db` to schema 12. This is a one-way step: 0.9.0 cannot read a
database at schema 12, so going back needs the old file. Before the update, stop Liber
and back up `liber.db` together with `liber.db-wal` and `liber.db-shm` (all in
`STATE_DIR`), for example:

```sh
systemctl stop liber
cp -a /var/lib/liber/liber.db* /path/to/backup/
```

## Management

Liber can manage the library without leaving the app or the browser (with
`LIBER_BACKEND=abs`, or with [own accounts](#own-accounts-preview); not in the hybrid):

- start a library scan and see an overview of the library
- edit details (title, authors, series, description, genres, tags)
- replace a cover (upload or from a search hit)
- remove an entry
- reconcile the library, only when you ask for it

What you may do comes from your Audiobookshelf account (admin, update, delete,
upload), or with own accounts from the rights in `liber.db`; Liber only shows the
buttons your account is allowed to use, and the server checks every change again.
The notes below describe the behaviour under `abs`.

Good to know:

- **Remove** takes only the entry out of Audiobookshelf; the files stay. The next
  scan brings the book back as long as the files are there. The reading progress of
  all accounts, collections and playlists for that entry are lost. Liber says so in
  the confirmation.
- **Offline protection:** if more than 20 % of the entries of a library are missing
  (at least 5), Liber refuses to remove them (409) because the media folder is
  probably not reachable. Check the folder first.
- **Reconcile** never runs by itself.
- **Covers** can only be replaced if `storeCoverWithItem` is `false` in the
  Audiobookshelf library settings. Upload: JPEG, PNG or WebP, at most 10 MiB. The app
  removes EXIF data (such as GPS) before uploading.
- With `VERWALTUNG_NUR_LESEN=1` all management actions that change something are
  refused, and so are deleting a book (with its files) and "Wrong book". Reading
  progress is still saved to Audiobookshelf. Useful for a test copy next to the live
  server.

## Develop the web interface

```bash
nix develop                 # Node.js 24 and readium
cd web && npm ci
npm run dev                 # Vite on http://localhost:5173, /api goes to 127.0.0.1:8099
```

Run a local Liber server on port 8099 next to it (e.g. `LIBER_PORT=8099` with the
commands above; `SHELFMARK_URL=http://127.0.0.1:9` keeps it away from a real
Shelfmark). `localhost` counts as secure, so the `Secure` cookie works there.
`npm test` runs Vitest, `npm run check` runs svelte-check.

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
nix shell nixpkgs#ffmpeg-headless -c env LIBER_TESTS_STRENG=1 \
  ./gradlew :shared:test :server:test :app:testDebugUnitTest
cd web && npm test && npm run check     # inside nix develop
```

The audiobook tests need `ffprobe` and `ffmpeg`. Without them they are skipped; with
`LIBER_TESTS_STRENG=1` (Nix check, CI) a missing program makes them fail instead.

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
- [Thorium Web](https://github.com/edrlab/thorium-web), the model for the web
  reader.
- The libraries listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## License

MIT, see [LICENSE](LICENSE). Third-party licenses: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
