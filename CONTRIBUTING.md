# Contributing

Thanks for wanting to improve Dogear. This is a small hobby project, so keep it
simple: open an issue or send a pull request.

## Reporting a bug

Please say whether the problem is in the app or the server, and include:

- phone model and Android version (app problems)
- the book format (EPUB, PDF, CBR, CBZ) and roughly how large the file is
- Dogear and Audiobookshelf version
- a log if you have one: `adb logcat -d | grep -i dogear` for the app,
  `journalctl -u dogear` or the console output for the server

Remove tokens, passwords and server addresses you do not want to share.

## Building

```bash
./gradlew :shared:test :server:test        # server and shared models, JVM only
./gradlew :app:testDebugUnitTest           # app unit tests
./gradlew :app:assembleDebug               # APK in app/build/outputs/apk/debug/
nix build .#server                         # server package, result/bin/dogear-server
```

You need JDK 17; the app also needs the Android SDK with platform 35. The server
reads CBR files with the external program `unrar`; without it, CBZ still works.

If you change dependencies of `:shared` or `:server`, regenerate the Nix lock file
for Gradle dependencies:

```bash
nix build .#server.mitmCache.updateScript && ./result
```

## Where things are

| You want to | Look at |
| --- | --- |
| change a data model shared by app and server | `shared/` (`Modelle.kt`) |
| change how Audiobookshelf is called | `server/…/abs/AbsClient.kt` |
| change a server route | `server/…/Routen.kt` |
| change comic page rendering | `server/…/comic/` |
| change the sign-in screen | `app/…/anmelden/` |
| change colours and type | `app/…/ui/Thema.kt` |

## Pull requests

- One topic per pull request.
- Logic that can be tested without a phone gets a unit test. Run the tests above
  before pushing; CI runs them too.
- The user interface is German first. Code comments are in German; English is fine
  too.
- Audiobookshelf stays the source of truth for library and progress. Dogear does not
  keep its own copy.

## License

By contributing you agree that your contribution is licensed under the MIT license
of this project.
