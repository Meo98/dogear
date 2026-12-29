# Etappe 2 – Abschluss und offene Punkte

Stand: 0.10.0 (Branch etappe2, Fix-Welle 5e713b3). Alle 22 Aufgaben mit Task-Review, dazu Gesamtreview
und eine Fix-Welle. Prüfinstanz `nativ`+`eigen` (temporärer State, Medienordner nur gelesen):
Erst-Admin angelegt, Startscan 7 Titel, Anmelden ok / falsches Passwort 401, Rechte mit allen vier
Fähigkeiten, Teilwortsuche, Fortschritt schreiben und «Weiter», Audio-Spur 206, Abmelden → 401,
0 ABS-Aufrufe, Medienordner vorher/nachher 0 geänderte Dateien.

## Vor dem Ausrollen von 0.10.0 (Pflicht)

- Schema 12 ist eine Einbahnstrasse: Live-DB samt `-wal`/`-shm` sichern.
- Migration v11 → v12 einmal an einer Kopie der Live-DB laufen lassen (Start bricht bei verwaisten
  Verweisen ab, die DB bleibt dann auf v11).
- Der nächste Rescan im Hybrid kann Autoren/Sprecher ohne Handänderung neu zerlegen (E26).

## Voraussetzungen für Etappe 3

- Einmal «alles neu lesen» (Extraktion für alle Bücher, `von_hand` respektiert), damit die neue
  Namenszerlegung überall gilt, bevor der Übernahme-Vergleich läuft.
- Prüfen, welche Client-IP hinter Tailscale Serve ankommt (`X-Forwarded-For`); ohne den Header teilen
  alle Anfragen einen IP-Zähler der Anmeldebremse.
- NixOS: `ReadWritePaths` für die Medienwurzeln (Löschen mit Dateien), `LIBER_KONTEN`,
  `AUDIBLE_REGION`, optional Google-Books-Key-Datei.
- App: Verhalten bei 401 (Offline-Warteschlange, Downloads) vor dem Umschalten nachweisen.
- Gerätetest der neuen App-Bildschirme (Konto, Konten, Ignoriert, Anmelde-429).

## Aufgeschobene Kleinigkeiten (aus den Task-Reviews)

- Task 1: minor (deferred): Schema12Test.kt:222 Assert ohne Ursache (IllegalStateException + «verwaiste Verweise» prüfen)
- Task 1: minor (deferred): BibliothekDb.ignorieren verwirft Pfad ohne Wurzel still (Log bis Task 11)
- Task 1: minor (deferred): ignoriert() GROUP BY relpfad verliert Wurzel (Übergang, KDoc; Task 11 ersetzt)
- Task 1: minor (deferred): Verbindung bleibt bei Migrationsfehler offen (AnfrageDb init)
- Task 1: minor (deferred): Wurzel «/» trimmt zu «» (theoretisch)
- Task 2: minor (deferred): dummyWie ohne Obergrenze für Kosten/Parameter aus gespeichertem Hash (OOM bei riesigem m)
- Task 2: minor (deferred): Tests für $2b$/$2y$ und $argon2i$ fehlen
- Task 2: minor (deferred): passwortFehler zählt UTF-16-Einheiten (dokumentieren)
- Task 3: minor (deferred): Test-Haken nachPruefung im Konstruktor (internal halten)
- Task 3: minor (deferred): KontenDbTest.kt:508-526 tote Rückgabe + irreführender Kommentar
- Task 3: minor (deferred): rollback()-Exception überdeckt Ursache (KontenDb.kt:287)
- Task 4: minor (deferred): return in expression-body (Anmeldebremse.kt:49/57, KT-22786)
- Task 4: minor (deferred): festes Fenster erlaubt ~2× Limit an Fenstergrenze (README-Text passend formulieren)
- Task 4: minor (deferred): XFF-Eintrag nicht als IP validiert
- Task 5a: minor (deferred): Gerätename lässt FORMAT-Zeichen (U+202E/U+200B) durch, take(80) kann Surrogat spalten
- Task 5a: minor (deferred): nameKlein vor Längenprüfung (Rohlänge zuerst)
- Task 5a: minor (deferred): Token-Cache ohne Ausräumen abgelaufener Einträge
- Task 5a: minor (deferred): beiTokenAbfrage-Testhaken im öffentlichen Konstruktor
- Task 5a: minor (deferred): init berührt Passwoerter.Standard statt injizierte Instanz
- Task 5a: minor (deferred): abgebrochene Anmeldung zählt als Fehlschlag (Kommentar)
- Task 5b: minor (deferred): ErsterAdmin trimmt Passwort mit Rand-Leerzeichen still (KDoc)
- Task 5b: minor (deferred): Import-Reihenfolge Routen.kt:8-23
- Task 6: minor (deferred): WebSitzungen.tokensLoeschen löscht Tokens per direktem SQL (Kopplung dokumentieren)
- Task 6: minor (deferred): beimTokenEnde ersetzt still einen früheren Hörer
- Task 6: minor (deferred): /web/abmelden ohne try/finally → bei DB-Fehler bleibt Sitzung
- Task 6: minor (deferred): Test prüft Kaskade (sitzungsZeilen leer) nicht
- Task 7: minor (deferred): konten importiert verwaltung.jsonLesen (in neutrale HTTP-Hilfsdatei verschieben)
- Task 7: minor (deferred): passwortAendern zählt auch Nicht-Rateversuche (Abbruch, NichtAngemeldet) als Fehlschlag
- Task 7: minor (deferred): intern-Aufrufer bekommt «altes Passwort falsch»
- Task 7: minor (deferred): Test Passwortwechsel → PubProxy-Eintrag des anderen Tokens weg fehlt
- Task 7: minor (deferred): geraetAbmelden ohne Transaktion
- Task 8: minor (deferred): kontoAendern – Kommentar zur Reihenfolge aendern→tokensLoeschen
- Task 8: minor (deferred): scanNurAdmin wartet mit Thread.sleep bis 30 s
- Task 8: minor (deferred): 404 unbekannte id nur mit aktiv=true getestet
- Task 9: minor (deferred): bib.zeile(id) ausserhalb des Locks → FK-500 statt 404 bei gleichzeitigem Löschen
- Task 9: minor (deferred): Tautologie-Assert EigeneFortschritteTest.kt:494-496
- Task 9: minor (deferred): eigener transaktion-Helfer in FortschrittDb (evtl. doppelt)
- Task 10: minor (deferred): Namen.kt tote Felder nick/suffix/title; kommas Boolean? Kommentar missverständlich
- Task 11: minor (deferred): ignorieren + buchLoeschen in zwei Commits (ignorierenUndLoeschen in einer Transaktion)
- Task 11: minor (deferred): veralteter Ignorier-Eintrag wird bei halb kopierter Datei sofort gelöscht
- Task 11: minor (deferred): veralteter Kommentar BibliothekDbTest.ignorierListe; runBlocking in suspend-Lambda EintragEntfernenTest
- Task 11: minor (deferred → T15b): NativeDienst eigeneRegeln-Verdrahtung ohne Test
- Task 12: minor (deferred, für Schlussreview wichtig): Gesperrt-Feldnamen kopiert aus Scanner.Feld (Drift → Anti-Ziel) — Feld internal teilen
- Task 12: minor (deferred): zwei Bildtyp-Prüfungen (coverEndung vs CoverAblage.endung)
- Task 12: minor (deferred): metadaten PUT liest Body vor Sichtbarkeitsprüfung
- Task 12: minor (deferred): verwaistes Cover-Original bei Löschen im Fenster; Vorschau-Cache-Rennen
- Task 12: minor (deferred): vorSchreiben-Haken @VisibleForTesting
- Task 13: minor (deferred): Rest-TOCTOU Elternordner→Symlink vor rename (Vollfix: SecureDirectoryStream je Komponente + renameat)
- Task 13: minor (deferred): Löschen vs. Scan Geisterzeile (Scanner-Mutex in loeschen)
- Task 13: minor (deferred): DB-Fehler nach Verschieben → Datei im Papierkorb, Zeile bleibt (zurückverschieben)
- Task 13: minor (deferred): Typprüfung `zugang is AdminZugang`; papierkorbLeeren check-then-open; buchId nicht auf / geprüft; EXDEV-Text «schreibgeschützt»
- Task 13: minor (deferred): scanAnstossen mit KontoZugang ohne Test (403/OK)
- Task 14a: minor (deferred): Cache-Schlüssel ohne Audible-Region
- Task 14a: minor (deferred): Timeout doppelt/irreführend geloggt (AnbieterDienst.kt:72-76)
- Task 14a: minor (deferred): Mutex über ganzen HTTP-Aufruf je Anbieter (Wartezeiten bei mehreren Nutzern)
- Task 14a: minor (deferred): Content-Length-Frühabbruch ungetestet; Temp-DB-Lecks in AnbieterTest
- Task 14b: minor (deferred): Cover-Schreiben (≤5 MB) unter globalem DB-Lock; IllegalArgumentException ohne Mapping; KEINE_VORSCHAU 404 vs 502 inkonsistent; Testfilter AbgleichNativTest doppeldeutig
- Task 15a: minor (deferred): toter Default olHttp (Main.kt:353); OL-/Anbieter-Client eager gebaut; HttpClients im Test nicht geschlossen; starten() ohne Test
- Task 15b: minor (deferred): Web-Sitzungs-Widerruf gegen PubProxy ungetestet; keinAbsAufruf deckt uebersicht/cover/vorschlaege/anfragen nicht ab; ServerTeile.abs unter eigen nicht nullable; scansBeenden/Logtext ohne Test; Abgleich doppelter catch
- Task 16: minor (deferred): nach eigener Admin-Abgabe rechteLaden() nicht aufgerufen; istIch über Name statt ID; Doppelklick eigenes Gerät abmelden; 429 bei Passwort ändern ohne Wartezeit
- Task 17a: minor (deferred): Date-Header 1 s/Latenz-Bias; Kontoschlüssel-Format doppelt (App.kt:80/85); Proxy-Date-Header
- Task 17b: minor (deferred): Abmelden ohne Rückmeldung bis 5 s bei Server weg; Gating-Tests mit 300-ms-delay; datum-Helfer Ort; VerwaltungScreen +350 Zeilen; «Passwort setzen» beim eigenen Konto; _ueberallFrage nicht zurückgesetzt
- Task 18: minor (deferred): README nennt Token-Fenster nicht «gleitend»
