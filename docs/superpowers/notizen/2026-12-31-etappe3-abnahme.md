# Etappe 3 – Abnahme an der Prüfinstanz (Task 9)

Gerüst, noch nicht gelaufen: alle Werte «offen». Ablauf: [Umschalten von ABS](../../umschalten-von-abs.md),
Abschnitt 3 «Prüfinstanz».

Prüfinstanz auf Port 8099, eigener temporärer State mit einer Kopie von `liber.db`, ABS-Kopie vom Betreiber
in `<temp>/uebernahme/` (0700), `LIBER_BACKEND=nativ`, `LIBER_KONTEN=eigen`, Medienordner nur gelesen.
Stand: 0.11.0 (Commit offen).

## Probelauf und echter Lauf

| Grösse | Probelauf | Echter Lauf |
|---|---|---|
| Bücher ABS / Liber | offen | offen |
| zugeordnet | offen | offen |
| umgeschlüsselt | offen | offen |
| Benutzer übernommen | offen | offen |
| Fortschritte übernommen | offen | offen |
| «Weiter» gleich | offen | offen |
| Abweichungen gesamt | offen | offen |
| davon blockiert / übernommen / behalten / Hinweis | offen | offen |
| Exit-Code | offen | offen |

## Abweichungen

offen (je Abweichung: Art, Feld, Einordnung, Fix oder Begründung).

## Prüfliste (Server und Web)

| Punkt | Ergebnis |
|---|---|
| Hörbücher: Spuranzahl, Reihenfolge, Dauern gleich wie ABS | offen |
| Cover gleich wie ABS | offen |
| «Weiterlesen» und Verlauf gleich | offen |
| Anmelden mit bestehendem Passwort / falsches Passwort | offen |
| Hash danach Argon2id | offen |
| Entfernter Eintrag bleibt nach Rescan weg | offen |
| Verschobener Ordner behält Fortschritt | offen |

## Rückfall

| Schritt | Ergebnis |
|---|---|
| `--zurueck` (Exit-Code, Zahl der gelisteten Stände) | offen |
| Instanz als Hybrid gestartet | offen |
| Betreiber: Anmeldung über ABS | offen |

## Wiederherstellung einer Sicherung

| Schritt | Ergebnis |
|---|---|
| Stand in frischen State kopiert | offen |
| Instanz startet | offen |
| Bücher und Stände da | offen |

## Medienordner und ABS

| Grösse | Wert |
|---|---|
| Dateien neuer als die Startmarke, vorher | offen |
| Dateien neuer als die Startmarke, nachher | offen |
| ABS-Aufrufe ausser lesend (Werkzeug und Instanz unter `eigen`) | offen |

## Offen

offen
