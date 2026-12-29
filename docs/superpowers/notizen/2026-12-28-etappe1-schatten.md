# Etappe 1 – Abnahme Schattenbetrieb (Task 21)

Prüfinstanz auf eigenem Port, Verwaltung nur lesend, eigener temporärer State, Medienordner nur gelesen.
Lesekonto für den ID-Abgleich: ABS-Benutzer vom Typ «User», nicht Admin.

## Lauf 1 (Stand 9a74fa6, `LIBER_BACKEND=abs`, `LIBER_SCHATTEN=1`)

| Grösse | Wert |
|---|---|
| Titel in ABS | 5 |
| Titel nativ | 5 |
| gleich | 4 |
| Abweichungen | 1 (Feld `autor`, als «erwartet» eingestuft) |
| nur ABS / nur nativ | 0 / 0 |
| ABS-ID übernommen | 5 (Wurzel Bücher 2, Hörbücher 3) |
| neue eigene ID | 0 |
| zurückgestellt (kein ABS-Gegenstück) | 2 |
| Startscan | rund 20 s (nach 30 s Startverzug) |

Einordnung der Abweichung: echter Scannerfehler, kein erwarteter Unterschied. Liber las den Autor aus
`album_artist` vor `artist`; ABS nimmt bei Büchern `artist` und nur ersatzweise `album_artist`
(`album_artist` vor `artist` gilt in ABS nur für Podcasts). Im Testbestand stand in `album_artist` der Sprecher.
Der Schattenbericht hatte das mit der pauschalen Regel «Tag-Vorrang bei Hörbüchern» versteckt.

Fix f0a94a9: Rangfolge wie ABS (Autor, Reihe/Teil), «Tag-Vorrang» nur noch beim Sprecher und nur,
wenn die erste Spur einen `narrator`-Tag hat, der vom `composer` abweicht. Rote Tests vorher: 5.

Die 2 zurückgestellten Titel liegen in einem Ordner, den ABS nie eingelesen hat. Sie warten wie
vorgesehen bis zu 24 h auf ein ABS-Gegenstück.

## Lauf 2 (Stand f0a94a9, frischer State)

| Grösse | Wert |
|---|---|
| neu / übernommen / zurückgestellt | 5 / 5 / 2 |
| Autoren und Sprecher gleich wie ABS | 5 von 5 |

## Probebetrieb `LIBER_BACKEND=nativ` (Hybrid, Admin-Konto)

Geprüft von Hand im Browser: Cover, Suche (Umlaut und Wortteil), Comic, Hörbuch mit Vorspulen,
Fortschritt nach Neuladen erhalten. Ergebnis: ohne Befund. Ein Hörbuch ohne Cover hat auch in ABS
keins (kein Bild im Ordner, keins eingebettet).

## Medienordner

Dateien neuer als die Startmarke: vorher 0, nachher 0.

## Offen (nicht Etappe 1)

- Namen zerlegen wie ABS `parseNameString` (Komma, « and », keine Trennung an `/`).
- Cover aus dem Netz für Hörbücher ohne eigenes Bild.
