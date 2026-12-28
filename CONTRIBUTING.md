# Contributing

Thanks for wanting to improve Liber. This is a small hobby project, so keep it
simple: open an issue or send a pull request.

## Reporting a bug

Please say whether the problem is in the app, the web interface or the server, and include:

- phone model and Android version (app problems), or browser and version (web problems)
- the book format (EPUB, PDF, CBR, CBZ) and roughly how large the file is
- Liber and Audiobookshelf version
- a log if you have one: `adb logcat -d | grep -i liber` for the app,
  `journalctl -u liber` or the console output for the server

Remove tokens, passwords and server addresses you do not want to share.

## Building

```bash
./gradlew :shared:test :server:test        # server and shared models, JVM only
./gradlew :app:testDebugUnitTest           # app unit tests
./gradlew :app:assembleDebug               # APK in app/build/outputs/apk/debug/
nix build .#server                         # server package incl. web, result/bin/liber-server
nix build .#web                            # web interface alone (static files)
```

You need JDK 17; the app also needs the Android SDK with platform 35. The server
reads CBR files with the external program `unrar`; without it, CBZ still works.

If you change dependencies of `:shared` or `:server`, regenerate the Nix lock file
for Gradle dependencies:

```bash
nix build .#server.mitmCache.updateScript && ./result
```

## Web development

The web interface lives in `web/` (Svelte 5, Vite, TypeScript). Node.js comes from the
dev shell; nothing needs to be installed globally.

```bash
nix develop
cd web && npm ci
npm run dev       # Vite on http://localhost:5173, /api is proxied to 127.0.0.1:8099
npm test          # Vitest (jsdom)
npm run check     # svelte-check (types)
npm run build     # dist/, what LIBER_WEB_DIR points to
```

For `npm run dev`, run a local Liber server on port 8099 (`LIBER_PORT=8099`, and
`SHELFMARK_URL=http://127.0.0.1:9` so it does not reach a real Shelfmark). Use a test
account on a test Audiobookshelf where you can. `nix build .#web` uses
`package-lock.json` directly (no hash to update), so commit the lock file with every
dependency change. If you add or update a runtime dependency, list it in
`THIRD_PARTY_NOTICES.md`; `node web/scripts/lizenzen.mjs` prints the table.

## Where things are

| You want to | Look at |
| --- | --- |
| change a data model shared by app and server | `shared/` (`Modelle.kt`) |
| change how Audiobookshelf is called | `server/…/abs/AbsClient.kt` |
| change a server route | `server/…/Routen.kt` |
| change comic page rendering | `server/…/comic/` |
| change the sign-in screen | `app/…/anmelden/` |
| change colours and type | `app/…/ui/Thema.kt` |
| change a page of the web interface | `web/src/seiten/` |
| change a web reader or the web player | `web/src/lesen/`, `web/src/hoeren/` |
| change how the server serves the web | `server/…/web/` |

## Pull requests

- One topic per pull request.
- Logic that can be tested without a phone gets a unit test. Run the tests above
  before pushing; CI runs them too.
- The user interface is German first. Code comments are in German; English is fine
  too.
- Audiobookshelf stays the source of truth for library and progress. Liber does not
  keep its own copy.

## License

By contributing you agree that your contribution is licensed under the MIT license
of this project.
