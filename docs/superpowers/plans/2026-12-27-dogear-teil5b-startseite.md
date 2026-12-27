# Dogear Teil 5b – Neue Startseite mit Vorschlägen – Implementierungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Start zeigt nur noch «Weiterlesen & Weiterhören» und darunter Vorschläge («Für dich», «Beliebt in <Genre>») aus den Quellen, die man direkt anfordern kann. Lieblingsgenres lassen sich wählen, und der Tab «Verlauf» zeigt endlich, was zuletzt gelesen bzw. gehört und was abgeschlossen wurde. Die Bibliothek bleibt unverändert.

**Architecture:** Der Server baut die Vorschläge je ABS-Konto aus dem Leseprofil (Autoren, Reihen und Genres der angefangenen bzw. fertigen ABS-Einträge) und aus den gewählten Lieblingsgenres. «Für dich» kommt aus der Shelfmark-Metadatensuche (Hardcover, `author=`, `series=`). «Beliebt in <Genre>» kommt über eine Adapter-Schnittstelle `VorschlagQuelle`: zuerst Open Library (echte Genre-Themen, Sortierung «trending», Sprachfilter Deutsch), als Ausweichquelle Shelfmark mit `sort=popularity`. Treffer fremder Quellen löst der Server per Titel und Autor in Shelfmark auf, damit jeder Vorschlag anforderbar bleibt. Was Shelfmark nicht findet, fällt weg. Das Ergebnis liegt höchstens 6 h im Cache (SQLite, `dogear.db`). Beim Ausliefern filtert der Server jedes Mal frisch heraus, was schon in der Bibliothek liegt oder angefordert ist. Die App zeigt die Reihen auf Start. Ein Tipp öffnet ein Fund-Detail mit «Buch anfordern»/«Hörbuch anfordern». Die Anforderungs-Logik dafür wird aus der Suche herausgelöst und dort wiederverwendet.

**Tech Stack:** wie bisher (Ktor, sqlite-jdbc, Compose/Material 3). Keine neuen Abhängigkeiten. Neu ist ein ausgehender HTTPS-Zugriff des Servers auf `openlibrary.org` (ohne Schlüssel).

**Spec:** `docs/superpowers/specs/2026-12-26-buecherei-design.md` (Ziele «Startseite», «Suche», «Verlauf»; Aufbau «Suche/Anfordern/Stand»; Entscheide «Eigener Speicher», «Mehrere Konten»). Der Betreiber hat am 2026-12-27 vorgegeben: Start ohne «Neu hinzugefügt» und «Meine Bücher», dafür Vorschläge. Die Bibliothek bleibt.

## Befund Shelfmark/Hardcover (gelesen in 1.7.2 und an der laufenden Instanz, nur GET)

- Konfiguriert ist nur der Anbieter `hardcover`. `GET /api/metadata/search` nimmt `query`, `limit` (≤100), `page`, `sort` (`relevance|popularity|rating|newest|oldest|series_order`) sowie die Felder `author`, `title`, `series` und `hardcover_list`. Ist ein Feld gesetzt, darf `query` leer sein.
- `sort=popularity` gibt Hardcovers `users_count:desc` weiter und funktioniert live (z. B. Hobbit mit 15 168 Lesern zuerst).
- **Einen Genre-Filter gibt es nicht.** Die Typesense-Suche durchsucht nur Titel, Alternativtitel, Autor, Reihe und ISBN. «Beliebt in Fantasy» heisst deshalb: beliebteste Treffer zum Suchwort «fantasy». Die Treffer stimmen grob, sind aber verrauscht (Marketing-Untertitel wie «…Classic Fantasy Novel»).
- Die Genres eines Buchs sind in Shelfmark kaputt: `GET /api/metadata/book/hardcover/<id>` liefert `genres = ["Tag","Mood","Genre",…]`, also die Schlüssel von `cached_tags` statt der Werte. Treffer lassen sich deshalb nicht nachträglich nach Genre prüfen. Suchtreffer haben gar keine `genres`.
- `series=<Name>&sort=series_order` liefert die Reihe in Reihenfolge, mit `series_position`. `author=<Name>&sort=popularity` liefert die beliebtesten Bücher des Autors, mit vielen Ausgaben desselben Werks (darum braucht es Dubletten-Filter).
- `hardcover_list` zeigt nur die Listen des Hardcover-Kontos des Betreibers. Dogear nutzt das nicht, denn es wären persönliche Daten.
## Weitere Vorschlagsquellen (geprüft am 2026-12-27)

- **Open Library – gewählt.** Ohne Schlüssel, Metadaten CC0. `GET https://openlibrary.org/search.json?subject=<thema>&language=ger&sort=trending&limit=…` filtert live wirklich nach Thema und Sprache. Beispiel: `subject=Kriminalroman&language=ger` → Larsson, Lehane, Nesser «Das grobmaschige Netz», «Der Tote vom Strand». `subject=fantasy&language=ger` liefert dagegen englische Werktitel mit deutscher Ausgabe, oft Kinderbücher. Deutsche Themen-Namen (`Kriminalroman`, `Sachbuch`) treffen besser als englische. Die Seite `trending/weekly.json` gilt nur global, ohne Genre. Open Library bittet um einen erkennbaren `User-Agent`. Dogear sendet `Dogear (self-hosted)`, ohne Kontaktdaten.
- **Shelfmark/Hardcover – gewählt** als Quelle für «Für dich» und als Ausweichquelle für Genres (siehe oben, Wort-Suche statt Genre-Filter).
- **Hardcover direkt – nicht gebaut, später möglich.** Die GraphQL-API (`api.hardcover.app/v1/graphql`) könnte über `taggings` echt nach Genre filtern und nach `users_count` sortieren. Dafür braucht es ein eigenes Token. Das Token in Shelfmarks `/var/lib/shelfmark` ist für Dogear weder lesbar noch darf es kopiert werden. Ein späterer Adapter müsste `HARDCOVER_TOKEN_FILE` aus `/var/lib/medien-geheimnisse` lesen, und die Datei legt der Betreiber an. Laut Shelfmark-Quelltext gelten 60 Anfragen pro Minute und 5000 pro Tag, geteilt mit Shelfmark. Die Hardcover-Doku ist hinter Cloudflare, darum ist der Trending-Endpunkt ungeprüft.
- **Google Books – nicht gebaut.** `volumes?q=subject:…&langRestrict=de` kann nur nach `relevance` oder `newest` sortieren, «beliebt» gibt es nicht. Ohne Schlüssel kam live sofort «Quota exceeded». Ein Schlüssel ist gratis, müsste aber über `GOOGLE_BOOKS_KEY_FILE` kommen. Als «Neu erschienen in <Genre>» wäre es ein späterer Adapter.
- **NYT Books API – nicht gebaut.** Gratis-Schlüssel nötig, es gibt nur englischsprachige US-Bestsellerlisten. Für deutschsprachiges Lesen passt das schlecht. Als optionaler Adapter mit `NYT_KEY_FILE` wäre es möglich.
- **Goodreads, Kindle/Amazon: keine öffentliche API.** Die Goodreads-API wurde 2020 eingestellt. Amazon PA-API verlangt ein Partnerkonto und erlaubt die Nutzung nur für Werbelinks. Ausgelesen wird nicht (Nutzungsbedingungen).

- ABS 2.38: Die Items der Bibliotheksliste tragen `media.metadata.genres`, `authorName` und `seriesName` («Name #3»). `GET /api/me` → `mediaProgress[]` hat `lastUpdate`, `startedAt`, `finishedAt`, `isFinished` und `progress`.

## Global Constraints

- Alles aus Teil 1–5 gilt weiter: ABS ist Quelle der Wahrheit, das Repo ist öffentlich und enthält keine persönlichen Daten, Oberfläche und Kommentare sind deutsch, die Marke heisst Dogear.
- Handy: immer `adb -s <handy-seriennummer>` bzw. `ANDROID_SERIAL`. Geräteprüfungen nur mit «Dogear Debug» (`app.dogear.debug`). Die Release-App `app.dogear` wird nie angefasst. Gerätetests macht der Controller mit dem Betreiber.
- Quellen-Adapter: jede Quelle implementiert `VorschlagQuelle` (Task 3). Welche aktiv sind und in welcher Rangfolge, steht in `VORSCHLAG_QUELLEN` (Vorgabe `openlibrary,shelfmark`). Schlüssel für spätere Quellen kommen nur als Dateipfad aus `/var/lib/medien-geheimnisse`, nie ins Repo.
- Jeder ausgelieferte Vorschlag ist ein Shelfmark-`Fund` (sonst lässt er sich nicht anfordern).
- Vorschläge rufen bei Shelfmark nur `GET /api/metadata/search` auf, nie `/api/releases` und nie einen Download. Alle Tests laufen mit MockEngine. Fixtures stammen aus GET-Antworten der laufenden Instanz und enthalten keine `hardcover_list`-Daten.
- Cache: Vorschläge je Benutzer `VORSCHLAG_MS = 6 * 60 * 60 * 1000`. Ist ein Eintrag älter, liefert der Server ihn sofort aus und rechnet im Hintergrund neu (höchstens eine Berechnung je Benutzer gleichzeitig). Ohne Eintrag rechnet er sofort; jede Abfrage an eine Quelle hat dabei 15 s Zeit, höchstens 4 laufen parallel, Auflösungen in Shelfmark höchstens 2.
- Ausschluss beim Ausliefern, nicht nur beim Berechnen: Bücher in der eigenen ABS-Bibliothek und eigene Anfragen fallen heraus. Verglichen wird über `quelleId` oder über Kerntitel plus Autor. Jeder Fund erscheint auf der Seite nur einmal (die erste Reihe gewinnt).
- Lieblingsgenres gibt es je ABS-Benutzer-ID in `dogear.db` (nicht in ABS). Gewählt wird nur aus dem festen Katalog (Task 3/4).
- Reihen: höchstens 1 «Für dich» (≤15 Funde) und höchstens 4 «Beliebt in …» (je ≤12 Funde). Zuerst kommen die Lieblingsgenres in gewählter Reihenfolge, danach die Top-Genres aus dem Lesen.
- Start offline: Die Vorschläge fehlen, die bestehende Reihe «Heruntergeladen» bleibt. Scheitern nur die Vorschläge, blendet Start die Reihen aus und zeigt keine Fehlermeldung.
- Version am Schluss: App `versionCode 6`, `versionName "0.6.0"`, Server `0.6.0` (`build.gradle.kts`, `nix/server.nix`). Am NixOS-Modul ändert sich nichts. Der Server-Teil wirkt erst, wenn der Betreiber `nix flake update dogear` und `fr` ausführt.

## Review Focus

1. Shelfmark oder Hardcover langsam bzw. weg: «Weiterlesen» erscheint trotzdem sofort. Der Server antwortet mit dem alten Cache oder mit leeren Reihen plus Hinweis, nie mit 502. Test: Task 4 `ohneShelfmarkLeereReihenMitHinweis`, `alterCacheSofortNeuImHintergrund`; Task 6 `vorschlagFehlerVersteecktNurReihen`.
2. Ein Buch wird angefordert, nachdem der Cache gebaut war: Es verschwindet beim nächsten Laden von Start, ohne 6 h zu warten. Test: Task 4 `angefordertesVerschwindetSofort`.
3. Hardcover-Titel mit Marketing-Untertitel («The Hobbit Deluxe: A Special Edition …»), während ABS «Der Hobbit» bzw. «The Hobbit» hat: Der englische Fall wird ausgeschlossen, die Übersetzung bleibt (bekannte Grenze). Test: Task 4 `untertitelZaehltNichtBeimAusschluss`. Ebenso darf ein Open-Library-Treffer, den Shelfmark nicht oder nur mit fremdem Autor findet, nicht erscheinen, sonst käme beim Anfordern ein falsches Buch. Test: Task 3 `fremderAutorWirdVerworfen`, `ohneTrefferNullUndGemerkt`.
4. Zwei Konten: Lieblingsgenres, Cache und Ausschluss gelten je Benutzer. Test: Task 4 `genresUndCacheProBenutzerGetrennt`.
5. Neues Konto ohne Lesestand und ohne Genres: keine leeren Reihen, sondern ein Hinweis mit Weg zur Genre-Auswahl. Unbekannte Genre-Schlüssel beim Speichern ergeben 400. Test: Task 4 `ohneProfilKeineReihen`, `putUnbekanntesGenre400`; Task 6 `ohneVorschlaegeZeigtGenreHinweis`.

---

### Task 1: Server – Shelfmark-Abfragen für Vorschläge

**Files:**
- Modify: `server/src/main/kotlin/app/dogear/server/quelle/ShelfmarkClient.kt`, `…/quelle/ShelfmarkDto.kt` (`SmBuch.search_title`), `shared/src/main/kotlin/app/dogear/shared/Modelle.kt`
- Test: `server/src/test/kotlin/app/dogear/server/quelle/ShelfmarkClientTest.kt`; neue Fixtures `server/src/test/resources/shelfmark/beliebt.json`, `autor.json`, `reihe.json` (gekürzte Live-Antworten auf `query=fantasy&sort=popularity`, `author=Terry Pratchett&sort=popularity`, `series=Discworld&sort=series_order`)

**Interfaces:**
- Produces (shared): `Fund` bekommt `val reihe: String? = null` und `val reihenNummer: Double? = null` (mit Standardwert, damit ältere Clients kompatibel bleiben).
- Produces (server, `ShelfmarkClient`):
  - `suspend fun beliebt(suchwort: String, limit: Int = 30): List<Fund>`: `query=<suchwort>&sort=popularity`.
  - `suspend fun vonAutor(autor: String, limit: Int = 30): List<Fund>`: `query=` (leer), `author=<autor>`, `sort=popularity`.
  - `suspend fun reihe(name: String, limit: Int = 50): List<Fund>`: `query=` (leer), `series=<name>`, `sort=series_order`.
  - Alle drei und `suche` laufen über eine gemeinsame private `metadatenSuche(parameter)`. Die Abbildung auf `Fund` (Cover-Register, `quelleId`) bleibt wie bisher, `reihe`/`reihenNummer` kommen aus `series_name`/`series_position`.

- [ ] **Step 1: Tests schreiben**: `beliebtSchicktSortPopularity` (MockEngine prüft `sort=popularity`, `query=fantasy`), `vonAutorMitLeeremQuery` (`author=Terry Pratchett`, `query=` vorhanden und leer), `reiheLiefertNummern` (Fixture `reihe.json` → erste `reihenNummer == 1.0`, `reihe == "Discworld"`), `keineReleaseAufrufe` (MockEngine wirft bei jedem Pfad ausser `/api/metadata/search`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test --tests '*ShelfmarkClientTest*'` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Shelfmark-Abfragen für Vorschläge (beliebt, Autor, Reihe)"`

### Task 2: Server – Leseprofil und Verlauf aus ABS

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/vorschlag/Leseprofil.kt`
- Modify: `…/abs/AbsDto.kt` (`AbsMetadaten.genres: List<String> = emptyList()`; `AbsFortschritt.startedAt: Long = 0`, `finishedAt: Long? = null`), `…/abs/AbsClient.kt`, `…/Routen.kt`, `shared/…/Modelle.kt`
- Test: `server/src/test/kotlin/app/dogear/server/vorschlag/LeseprofilTest.kt`, `…/RoutenTest.kt`

**Interfaces:**
- Produces (shared): `@Serializable data class VerlaufEintrag(val buch: BuchKurz, val zuletzt: Long, val fertigAm: Long?)`.
- Produces (server):
  - `AbsClient.itemsRoh(token): List<AbsItem>` (dieselbe Abfrage wie `buecher`, das künftig darauf aufbaut) und `AbsClient.meFortschritt(token): List<AbsFortschritt>`.
  - `data class Leseprofil(val autoren: List<String>, val reihen: List<ReihenStand>, val genres: Map<String, Int>)`, `data class ReihenStand(val name: String, val hoechsteNummer: Double?)`.
  - `fun leseprofil(items: List<AbsItem>, fortschritt: List<AbsFortschritt>): Leseprofil`. Zählt nur Items mit `progress > 0`, `ebookProgress > 0` oder `isFinished`. Gewicht: fertig 2, angefangen 1. Ergebnis: höchstens 3 Autoren nach Gewicht (aus `authorName` an «, » getrennt), höchstens 3 Reihen (`seriesName` erste Reihe, `Regex("^(.*?)(?: #([0-9.]+))?$")`, höchste gelesene Nummer) und Genre-Rohtexte mit summiertem Gewicht.
  - `fun verlauf(items: List<AbsItem>, fortschritt: List<AbsFortschritt>): List<VerlaufEintrag>`: alle Items mit Fortschritt oder fertig, `zuletzt = lastUpdate`, `fertigAm = finishedAt` nur bei `isFinished`, nach `zuletzt` absteigend sortiert, höchstens 100. `buch` entsteht über dieselbe Abbildung wie in `buecher`.
  - Route `GET /api/verlauf` (mit Token) → `List<VerlaufEintrag>`.

- [ ] **Step 1: Tests schreiben**: `LeseprofilTest.fertigZaehltDoppelt`, `reiheMitNummerGeparst` (`"Discworld #3"` → `ReihenStand("Discworld", 3.0)`), `ohneFortschrittLeeresProfil`, `mehrereAutorenGetrennt`; `verlaufSortiertUndFertigDatum`; `RoutenTest.verlaufOhneToken401`, `verlaufAusAbs` (MockEngine mit ABS-Fixture inkl. `finishedAt`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "Server: Leseprofil und Verlauf aus ABS"`

### Task 3: Server – Vorschlagsquellen (Adapter, Open Library, Auflösen nach Shelfmark)

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/vorschlag/Genres.kt` (ganzer Genre-Katalog samt `genreAus`; Felder und Inhalt stehen unter Task 4, Interfaces), `…/vorschlag/VorschlagQuelle.kt`, `…/vorschlag/OpenLibraryQuelle.kt`, `…/vorschlag/ShelfmarkQuelle.kt`, `…/vorschlag/Aufloeser.kt`
- Modify: `…/Einstellungen.kt` (`VORSCHLAG_QUELLEN`, Vorgabe `openlibrary,shelfmark`; `OPENLIBRARY_URL`, Vorgabe `https://openlibrary.org`; `VORSCHLAG_SPRACHE`, Vorgabe `ger`), `…/quelle/ShelfmarkClient.kt` (`suspend fun finden(titel: String, autor: String?, limit: Int = 5): List<Fund>` mit `query=` leer, `title=`, `author=`)
- Test: `server/src/test/kotlin/app/dogear/server/vorschlag/GenresTest.kt`, `…/OpenLibraryQuelleTest.kt`, `…/AufloeserTest.kt`; Fixtures `server/src/test/resources/openlibrary/suche-fantasy-ger.json`, `suche-kriminalroman-ger.json` (gekürzte Live-Antworten, CC0-Metadaten)

**Interfaces:**
- Produces:
  - `data class Kandidat(val titel: String, val autoren: List<String>, val jahr: Int?, val quelle: String, val fund: Fund? = null)` (`fund` ist gesetzt, wenn die Quelle schon Shelfmark ist; dann gibt es kein Auflösen)
  - `interface VorschlagQuelle { val name: String; suspend fun beliebtIn(genre: Genre, sprache: String?, limit: Int): List<Kandidat> }`. Neue Quellen sind weitere Implementierungen und werden in `VORSCHLAG_QUELLEN` eingetragen. Die Reihenfolge dort ist die Rangfolge.
  - `OpenLibraryQuelle(basis, http)`: `GET /search.json?subject=<s>&language=<sprache>&sort=trending&limit=<n>&fields=key,title,author_name,first_publish_year` je Eintrag aus `genre.olThemen`. Die Ergebnisse werden reihum gemischt. Zuerst kommt der Lauf mit `language=ger`, aufgefüllt mit einem Lauf ohne `language`. Header `User-Agent: Dogear (self-hosted)`, ohne Kontaktdaten. 15 s Zeitlimit, höchstens 1 Anfrage pro Sekunde (eigener Takt im Client).
  - `ShelfmarkQuelle(shelfmark)`: `beliebtIn` = `shelfmark.beliebt(genre.suchwort)` aus Task 1, als `Kandidat(fund = …)`. Ausweichquelle, wenn Open Library ausfällt oder zu wenig liefert.
  - `interface AufloesungsCache { fun holen(schluessel: String): Pair<Fund?, Long>?; fun merken(schluessel: String, fund: Fund?) }` (Task 4: `VorschlagSpeicher` setzt es um; Tests hier mit einer Map)
  - `Aufloeser(shelfmark, cache: AufloesungsCache, uhr)`: `suspend fun fund(k: Kandidat): Fund?`. Hat `k.fund` einen Wert, wird er genommen. Sonst gilt `shelfmark.finden(k.titel, k.autoren.firstOrNull())`, und der erste Treffer mit gleichem `kernTitel` und passendem Autor zählt (`autorPasst`-Logik). `kernTitel` liegt deshalb schon hier in `Aufloeser.kt` (Task 4 nutzt ihn mit). Ohne Treffer → null (Kandidat fällt weg, denn was Shelfmark nicht kennt, lässt sich nicht anfordern). Ergebnis (auch «kein Treffer») 30 Tage im `AufloesungsCache` (Schlüssel = Kerntitel|Autor normalisiert). Höchstens 2 Auflösungen gleichzeitig (Hardcover-Grenze laut Shelfmark-Quelltext: 60/min, 5000/Tag).
  - `Genre` hat zusätzlich `val olThemen: List<String>`: deutsche und englische Open-Library-Subjects, z. B. krimi → `Kriminalroman`, `mystery`; fantasy → `fantasy`; science-fiction → `science_fiction`; sachbuch → `Sachbuch`, `nonfiction`.

- [ ] **Step 1: Tests schreiben**: `GenresTest.epicFantasyIstFantasy`, `unbekanntesGenreNull`; `OpenLibraryQuelleTest.deutschZuerstDannAufgefuellt` (MockEngine: Lauf mit `language=ger` liefert 2, ohne `language` 10 → die ersten 2 stammen aus dem deutschen Lauf), `schicktSortTrendingUndSubject`, `userAgentOhneKontakt`, `fehlerWirftQuellenFehler`; `AufloeserTest.findetPerTitelUndAutor`, `fremderAutorWirdVerworfen`, `ohneTrefferNullUndGemerkt` (zweiter Aufruf ohne HTTP), `shelfmarkKandidatOhneAufloesen`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: PASS. Live-Probe nur lesend: `OpenLibraryQuelle` gegen openlibrary.org mit `krimi` liefert deutsche Titel (z. B. Nesser), `Aufloeser` findet mindestens einen davon in Shelfmark.
- [ ] **Step 5: Commit**: `git commit -m "Server: Vorschlagsquellen mit Open Library und Auflösen nach Shelfmark"`

### Task 4: Server – Genres, Vorschläge, Cache, Routen

**Files:**
- Create: `server/src/main/kotlin/app/dogear/server/vorschlag/VorschlagSpeicher.kt`, `…/vorschlag/Vorschlaege.kt` (`Genres.kt` legt Task 3 nach der Beschreibung hier an)
- Modify: `…/anfrage/AnfrageDb.kt` (Migration auf `user_version = 3` mit den Tabellen `lieblingsgenre`, `vorschlag_cache` und `aufloesung` aus Task 3; die Verbindung wird für `VorschlagSpeicher` `internal`), `…/Routen.kt`, `…/Main.kt`, `shared/…/Modelle.kt`
- Test: `…/VorschlaegeTest.kt`, `…/VorschlagSpeicherTest.kt`, `…/RoutenTest.kt`, `…/anfrage/AnfrageDbTest.kt` (`migrationAuf3BehaeltAnfragen`)

**Interfaces:**
- Produces (shared):
  - `@Serializable data class VorschlagReihe(val titel: String, val genre: String?, val funde: List<Fund>)` (`genre` = Katalog-Schlüssel, null bei «Für dich»)
  - `@Serializable data class Vorschlaege(val reihen: List<VorschlagReihe>, val erstellt: Long, val hinweis: String?)`
  - `@Serializable data class GenreWahl(val schluessel: String, val name: String, val gewaehlt: Boolean, val ausLesen: Boolean)`
  - `@Serializable data class GenreAuswahl(val schluessel: List<String>)`
- Produces (server):
  - `data class Genre(val schluessel: String, val name: String, val suchwort: String, val synonyme: Set<String>, val olThemen: List<String>)` und `val GENRES: List<Genre>`. Fester Katalog, Name deutsch, Suchwort englisch (Hardcover-Daten sind meist englisch). Synonyme in normalisierter Form (`normalisiert()` aus `anfrage/Abgleich.kt`), deutsch und englisch: `fantasy` Fantasy/fantasy; `science-fiction` Science-Fiction/"science fiction"; `krimi` Krimi/mystery; `thriller` Thriller/thriller; `horror` Horror/horror; `liebesroman` Liebesroman/romance; `historisch` "Historischer Roman"/"historical fiction"; `jugendbuch` Jugendbuch/"young adult"; `klassiker` Klassiker/classics; `sachbuch` Sachbuch/nonfiction; `biografie` Biografie/biography; `humor` Humor/humor; `comic` "Comics & Graphic Novels"/"graphic novel"; `philosophie` Philosophie/philosophy. Dazu `fun genreAus(absGenre: String): Genre?` über die Synonyme (auch Teilwort, z. B. «Epic Fantasy» → fantasy).
  - `VorschlagSpeicher(db: AnfrageDb) : AufloesungsCache`: Tabellen `lieblingsgenre(benutzer TEXT, schluessel TEXT, rang INTEGER, PRIMARY KEY(benutzer, schluessel))`, `vorschlag_cache(benutzer TEXT PRIMARY KEY, json TEXT, erstellt INTEGER)` und `aufloesung(schluessel TEXT PRIMARY KEY, fund_json TEXT, erstellt INTEGER)` (`fund_json` NULL = kein Treffer). Methoden `genres(benutzer): List<String>`, `genresSetzen(benutzer, liste)` (ersetzt und leert den Cache des Benutzers), `cache(benutzer): Pair<Vorschlaege, Long>?`, `cacheSetzen(benutzer, v)`.
  - `fun kernTitel(titel: String): String` (in `Aufloeser.kt`, Task 3): normalisierter Teil vor dem ersten `:`, ` – `, ` - ` oder `(`. `fun schonDa(f: Fund, buecher: List<BuchKurz>, anfragen: List<Anfrage>): Boolean`: wahr bei gleicher `quelleId` einer Anfrage. Sonst wahr, wenn ein Kerntitel gleich ist und `autorPasst` (bestehend) gilt bzw. bei Anfragen die Autoren übereinstimmen. `fun ohneDubletten(funde: List<Fund>): List<Fund>`: Schlüssel ist Kerntitel plus normalisierter erster Autor.
  - `VorschlagDienst(shelfmark, quellen: List<VorschlagQuelle>, aufloeser: Aufloeser, abs, speicher, anfragenDb?, uhr = System::currentTimeMillis)` in `Vorschlaege.kt` (heisst nicht `Vorschlaege`, damit es nicht mit dem Modell kollidiert). `Main.kt` baut `quellen` aus `VORSCHLAG_QUELLEN`; unbekannte Namen werden geloggt und übersprungen.
    - `suspend fun fuer(benutzer: String, token: String): Vorschlaege`: Cache lesen (frisch → nehmen; alt → nehmen und Neuberechnung im eigenen Scope starten; fehlt → `berechnen` abwarten). Danach `ausliefern`.
    - `berechnen`: Leseprofil (Task 2). «Für dich» = je Reihe aus `reihe()` die Funde mit `reihenNummer > hoechsteNummer` (höchstens 2 je Reihe), dann je Autor aus `vonAutor()` höchstens 4. Nach `ohneDubletten` höchstens 15, ohne Treffer keine Reihe. Genre-Reihen: Lieblingsgenres, dann die 2 höchsten Profil-Genres (über `genreAus`), die noch nicht gewählt sind, insgesamt höchstens 4. Je Reihe fragt der Dienst die Quellen in der Reihenfolge von `VORSCHLAG_QUELLEN` (Task 3) mit `beliebtIn(genre, VORSCHLAG_SPRACHE, 30)`. Er löst über den `Aufloeser` auf und füllt mit der nächsten Quelle auf, bis 12 Funde da sind. Der Titel lautet «Beliebt in <name>». Scheitert eine Quelle, kommt die nächste. Scheitern alle für ein Genre, fehlt nur diese Reihe. Scheitern alle Abfragen der Berechnung, gilt `hinweis = "Quellen gerade nicht erreichbar"` und das Ergebnis wird nicht gecacht. Bibliothek und Anfragen werden schon hier herausgefiltert, bevor auf die Höchstzahl gekürzt wird (30 holen, 12 bzw. 15 behalten).
    - `ausliefern`: `abs.buecher(token)` und `anfragenDb.fuerBenutzer(benutzer)` frisch, `schonDa` filtern, über alle Reihen dedupen, leere Reihen weglassen. Ohne Reihen und ohne `hinweis` gilt `hinweis = "Wähle Genres, damit hier Vorschläge erscheinen"`.
  - Routen (mit Token, Benutzer über `IchCache`): `GET /api/vorschlaege` → `Vorschlaege`. `GET /api/genres` → `List<GenreWahl>` (Katalog-Reihenfolge; `ausLesen` = im Profil vorhanden). `PUT /api/genres` (`GenreAuswahl`) → 204: unbekannter Schlüssel oder mehr als 8 → 400. Danach Cache leeren und Neuberechnung anstossen. Ohne DB (`anfragenDb == null`) antworten die Genre-Routen 503, und `GET /api/vorschlaege` rechnet ohne Cache und ohne Lieblingsgenres.

- [ ] **Step 1: Tests schreiben** (MockEngine für ABS und Shelfmark, Fake-`VorschlagQuelle`, temporäre DB): `VorschlagSpeicherTest.genresSetzenLeertCache`, `genresUndCacheProBenutzerGetrennt`; `VorschlaegeTest.fuerDichNaechsteInDerReihe` (gelesen «Discworld #3» → erste Funde Nr. 4 und 5), `dublettenNurEinmal` (5 Ausgaben von «Mort» → 1), `bibliothekAusgeschlossen`, `untertitelZaehltNichtBeimAusschluss`, `angefordertesVerschwindetSofort` (Cache gesetzt, danach Anfrage in der DB → nicht mehr in der Antwort), `lieblingsgenresZuerstDannProfil`, `hoechstensVierGenreReihen`, `naechsteQuelleFuelltAuf` (erste Quelle liefert 5 auflösbare, zweite füllt auf 12), `quelleFaelltAusNaechsteUebernimmt`, `aufloesungImSpeicher30Tage`, `ohneShelfmarkLeereReihenMitHinweis` (nicht gecacht), `alterCacheSofortNeuImHintergrund` (Uhr +7 h: Antwort = alter Cache, danach genau eine neue Berechnung), `ohneProfilKeineReihen`; `RoutenTest.vorschlaegeOhneToken401`, `putUnbekanntesGenre400`, `putGenresDann GetZeigtGewaehlt`, `vorschlaegeRufenNieReleases`; `AnfrageDbTest.migrationAuf3BehaeltAnfragen`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :server:test` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: `./gradlew :shared:test :server:test` → PASS; `nix build .#server` grün. Live-Probe nur lesend: `VorschlagDienst` lokal gegen 127.0.0.1:8084 mit Fake-ABS-Profil (Reihe «Discworld», Genre fantasy) liefert zwei nicht leere Reihen.
- [ ] **Step 5: Commit**: `git commit -m "Server: Vorschläge mit Lieblingsgenres und Cache"`

### Task 5: App – Anfordern herauslösen, Fund-Detail

**Files:**
- Create: `app/src/main/kotlin/app/dogear/app/suche/Anforderer.kt`, `…/suche/FundDetailScreen.kt`
- Modify: `…/suche/SucheViewModel.kt`, `…/suche/SucheScreen.kt` (Tipp auf eine Fund-Zeile öffnet das Fund-Detail, die Knöpfe bleiben), `…/suche/AngeboteBlatt.kt` (nimmt `Anforderer`), `…/daten/ServerApi.kt` (keine neuen Aufrufe hier)
- Test: `app/src/test/kotlin/app/dogear/app/suche/AnfordererTest.kt` (übernimmt die Anforder-/Blatt-/409-Tests aus `SucheViewModelTest`), `SucheViewModelTest.kt` (nur noch Suche)

**Interfaces:**
- Produces:
  - `class Anforderer(api: ServerApi, scope: CoroutineScope)` mit genau dem bisherigen Zustand und den Funktionen aus `SucheViewModel`: `anfordernd`, `meldung`, `blatt`, `schonVorhanden` (StateFlows), `anfordern(fund, art, angebotId = null, trotzdem = false)`, `trotzdemAnfordern()`, `vorhandenSchliessen()`, `meldungGezeigt()`, `blattOeffnen(fund)`, `blattArt(art)`, `blattNochmals()`, `blattSchliessen()`. Dazu neu `val angefordert: StateFlow<Set<String>>` (Schlüssel `quelleId|ART` erfolgreich angeforderter Funde in dieser Sitzung).
  - `SucheViewModel.anforderer: Anforderer` (mit `viewModelScope`); `Blatt`, `SchonVorhanden`, `ANGEFORDERT_MELDUNG` ziehen nach `Anforderer.kt`.
  - `@Composable fun VorhandenDialog(d: SchonVorhanden, onBuch: (String) -> Unit, a: Anforderer)` wird öffentlich (aus `SucheScreen.kt`).
  - `@Composable fun FundDetailScreen(fund: Fund, api: ServerApi, a: Anforderer, onZurueck: () -> Unit, onBuch: (String) -> Unit)`: grosses Cover (`api.quelleCoverUrl`), Titel, Autoren, «<reihe> · Band <n>» (wenn bekannt), Jahr, Beschreibung. Knöpfe «Buch anfordern» und «Hörbuch anfordern» zeigen bei laufender Anforderung einen Ladezustand und danach deaktiviert «Angefordert». Darunter ein Textknopf «Andere Version», der das `AngeboteBlatt` öffnet. Dazu der `VorhandenDialog` und die Snackbar aus `meldung`. Der Inhalt ist der übergebene `Fund`, es gibt keinen Server-Aufruf beim Öffnen.

- [ ] **Step 1: Tests schreiben**: `AnfordererTest.anfordernZeigtBestaetigung`, `konfliktOeffnetVorhandenDialog`, `trotzdemSchicktTrotzdem`, `doppeltippNurEinmal`, `angefordertMerktSchluessel`; die bisherigen Suche-Tests bleiben grün (`entprellt400ms`, `quellenHinweisWirdAngezeigt`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces; das Verhalten der Suche bleibt gleich.
- [ ] **Step 4: Grün prüfen**: `./gradlew :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Commit**: `git commit -m "App: Anfordern als eigener Baustein, Fund-Detail"`

### Task 6: App – Neue Startseite und Lieblingsgenres

**Files:**
- Create: `app/src/main/kotlin/app/dogear/app/start/GenresScreen.kt`, `…/start/GenresViewModel.kt`
- Modify: `…/start/StartViewModel.kt`, `…/start/StartScreen.kt`, `…/daten/ServerApi.kt`, `…/ui/Navigation.kt`
- Test: `app/src/test/kotlin/app/dogear/app/start/StartViewModelTest.kt`, `…/start/GenresViewModelTest.kt`, `…/daten/ServerApiTest.kt`

**Interfaces:**
- Consumes: Routen und Modelle aus Task 4, `Anforderer`/`FundDetailScreen` aus Task 5.
- Produces:
  - `ServerApi`: `suspend fun vorschlaege(): Vorschlaege`, `suspend fun genres(): List<GenreWahl>`, `suspend fun genresSetzen(schluessel: List<String>)`.
  - `StartDaten(val weiter: List<BuchKurz>)`: `neu` und `alle` fallen weg, Start ruft `api.bibliothek` nicht mehr auf. `StartViewModel` lädt die Vorschläge parallel und getrennt: `val vorschlaege: StateFlow<Vorschlaege?>` (null = lädt noch, gescheitert oder offline; dann gibt es keine Reihen und keine Fehlermeldung). Ein Fehler beim Laden der Vorschläge ändert `zustand` nicht. `aktualisieren()` lädt beides still neu.
  - Start online: Suchfeld wie bisher. «Weiterlesen & Weiterhören» als Reihe; ist sie leer, steht dort «Noch nichts angefangen.». Darunter je `VorschlagReihe` eine Reihe mit Fund-Kacheln (Cover, Titel 2 Zeilen, erster Autor). Ein Tipp öffnet das Fund-Detail. Gibt es einen `hinweis`, erscheint eine Karte mit dem Text und dem Knopf «Genres wählen». Am Ende steht der Textknopf «Genres anpassen». Start offline: unverändert `OfflineStart` mit «Heruntergeladen».
  - `GenresViewModel(api)`: `zustand: StateFlow<Laden<List<GenreWahl>>>`, `fun umschalten(schluessel)`, `fun speichern()` (→ `genresSetzen`, danach `gespeichert = true`). `GenresScreen`: Titel «Lieblingsgenres», Text «Wähle, wovon du mehr sehen willst.», `FilterChip` je Genre (bei `ausLesen` ein Zusatz «aus deinem Lesen»), Knopf «Speichern», höchstens 8 wählbar (danach sind die übrigen Chips deaktiviert).
  - `Navigation`: `var fund` als JSON-String in `rememberSaveable` (`DogearJson`, `Fund.serializer()`), `var genresOffen` als Boolean; beide als Vollbild mit `BackHandler` wie `downloadsOffen`. Das Fund-Detail nutzt einen `Anforderer` aus einem eigenen `EigeneViewModels`-ViewModel (`FundDetailViewModel(api)` als dünne Hülle mit `val anforderer`). «Öffnen» im Vorhanden-Dialog setzt `detailId`. Nach dem Speichern der Genres: zurück zu Start und `startVm.aktualisieren()`. Das Konto-Menü bekommt den Eintrag «Lieblingsgenres».

- [ ] **Step 1: Tests schreiben**: `StartViewModelTest.startHoltKeineBibliothekMehr` (MockEngine: `/api/bibliothek` wird nie aufgerufen), `vorschlaegeGeladen`, `vorschlagFehlerVersteecktNurReihen` (Vorschläge 502 → `zustand` Fertig, `vorschlaege` null), `offlineKeineVorschlaege` (bestehender Offline-Test bleibt, `heruntergeladen` gefüllt), `ohneVorschlaegeZeigtGenreHinweis` (Antwort mit `hinweis`, keine Reihen → Hinweis vorhanden); `GenresViewModelTest.umschaltenUndSpeichern` (PUT-Körper `{"schluessel":["fantasy","krimi"]}`), `hoechstensAcht`; `ServerApiTest.vorschlaegeUndGenres`.
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: PASS; `ANDROID_SERIAL=<handy-seriennummer> ./gradlew :app:installDebug` (nur Debug-App).
- [ ] **Step 5: Commit**: `git commit -m "App: Startseite mit Vorschlägen, Lieblingsgenres"`

### Task 7: App – Verlauf-Tab

Befund: Der Tab «Verlauf» zeigt heute nur «Meine Anfragen» (`Navigation.kt`, `Ziel.VERLAUF`). Das Spec-Ziel «zuletzt gelesen/gehört mit Datum und Stand; abgeschlossene Bücher» fehlt.

**Files:**
- Create: `app/src/main/kotlin/app/dogear/app/verlauf/VerlaufScreen.kt`, `…/verlauf/VerlaufViewModel.kt`
- Modify: `…/daten/ServerApi.kt` (`suspend fun verlauf(): List<VerlaufEintrag>`), `…/ui/Navigation.kt`
- Test: `app/src/test/kotlin/app/dogear/app/verlauf/VerlaufViewModelTest.kt`

**Interfaces:**
- Consumes: `GET /api/verlauf` (Task 2), `AnfragenScreen` (bestehend, unverändert).
- Produces:
  - `VerlaufViewModel(api)`: `zustand: StateFlow<Laden<VerlaufDaten>>` mit `data class VerlaufDaten(val zuletzt: List<VerlaufEintrag>, val abgeschlossen: List<VerlaufEintrag>)`. `zuletzt` = `fertigAm == null`, `abgeschlossen` = `fertigAm != null`, nach `fertigAm` absteigend. Dazu `aktualisieren()` beim Zurückkehren.
  - Tab «Verlauf» bekommt oben eine `PrimaryTabRow` mit «Gelesen & gehört» (Standard) und «Meine Anfragen» (der bisherige `AnfragenScreen`). Das Konto-Menü bleibt oben rechts.
  - Zeilen: Cover, Titel, Autor und eine Zeile mit Stand. Bei Büchern «37 % · zuletzt 26.12.2026», bei Hörbüchern «2:14 h übrig · zuletzt 26.12.2026», bei abgeschlossenen «Abgeschlossen am 20.12.2026». Datumsformat `dd.MM.yyyy` in Gerätezeit. Ein Tipp öffnet das Detail. Leer: «Noch nichts gelesen oder gehört». Offline: `FehlerAnzeige` mit «Nochmals» (kein lokaler Verlauf).

- [ ] **Step 1: Tests schreiben**: `VerlaufViewModelTest.trenntZuletztUndAbgeschlossen`, `abgeschlosseneNachDatum`, `fehlerZeigtNochmals`; `datumFormat` (`1766707200000` → Text mit Muster `dd.MM.yyyy`, Zeitzone im Test fest `Europe/Zurich`).
- [ ] **Step 2: Rot prüfen**: `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Umsetzen** wie unter Interfaces.
- [ ] **Step 4: Grün prüfen**: PASS; `ANDROID_SERIAL=<handy-seriennummer> ./gradlew :app:installDebug`.
- [ ] **Step 5: Commit**: `git commit -m "App: Verlauf mit zuletzt gelesen und abgeschlossen"`

### Task 8: Abschluss Teil 5b

- [ ] **Step 1:** `./gradlew :shared:test :server:test :app:testDebugUnitTest` grün; `nix build .#server` grün.
- [ ] **Step 2:** App `versionCode 6`, `versionName "0.6.0"`; Server `0.6.0` in `build.gradle.kts` und `nix/server.nix`; README/README.de: Status «Teil 5b: Startseite mit Vorschlägen». Kurz erklärt werden die Quellen: Open Library (Thema, trending, Deutsch zuerst), dann Shelfmark/Hardcover als Ausweichquelle (Wort-Suche, kein echter Genre-Filter), und alles wird über Shelfmark angefordert. THIRD_PARTY_NOTICES: Open-Library-Daten (CC0), Covers kommen weiter über Shelfmark.
- [ ] **Step 3:** `git commit -m "Teil 5b fertig: Startseite mit Vorschlägen und Verlauf"`.
- [ ] **Step 4 (Controller mit Betreiber, Debug-App, nach `nix flake update dogear` + `fr`):** Auf Start stehen nur «Weiterlesen & Weiterhören» und die Vorschlagsreihen. Die Bibliothek ist unverändert. Lieblingsgenres wählen, danach erscheinen die passenden Reihen. Einen Vorschlag öffnen. Bei einem Buch, das schon in der Bibliothek liegt, kommt der Dialog «Schon in deiner Bibliothek». Ein echtes Anfordern macht nur der Betreiber selbst; danach verschwindet der Fund von Start. Im Flugmodus zeigt Start nur noch «Heruntergeladen». Verlauf: Datum und Stand stimmen mit ABS überein, abgeschlossene Bücher stehen unten. Release-APK erst nach diesem Test.
