# Umschalten von Audiobookshelf auf eigene Konten (Etappe 3)

Ablauf für den Betreiber, von 0.11.0 bis zum Abschalten von Audiobookshelf (ABS). Platzhalter:
`<host>` für jeden NixOS-Host der Config, `<medien>` für den Medienordner (Elternordner von
`BUECHER_DIR` und `HOERBUECHER_DIR`), `<stempel>` für einen Stand der Sicherung.

Grundregeln:

- Die ABS-Kopie enthält Passwort-Hashes und Tokens: nie ins Repo, nie in Syncthing, nach dem
  Umschalten mit `--aufraeumen` löschen. Sie liegt nur am festen Ort
  `/var/lib/liber/uebernahme/` (0700, Besitzer liber); das Werkzeug nimmt keinen Pfad als
  Argument und lehnt Symlinks, andere Rechte, Ordner unter `/home` und Syncthing-Ordner ab.
- ABS wird nie beschrieben (Betreiber 31.12.: `--zurueck` bleibt eine Liste). Das Werkzeug macht
  keine Netzaufrufe; `liber-uebernahme` läuft ohne Netz (`PrivateNetwork=yes`).
- `vorher-*`, `vor-zurueck-*` und `lauf-*` in `uebernahme/` bleiben nach `--aufraeumen` liegen
  (für `--zurueck`). Sie sind gleich schutzwürdig wie `liber.db` und gehen erst beim Abschalten
  von ABS weg.
- `--echt`, `--zurueck`, `--neu-lesen` und `--aufraeumen` laufen nur bei gestopptem Server, sonst
  Exit 3 («Liber-Server läuft – zuerst «systemctl stop liber»»). `--probe`, `--sperre-pruefen`
  (prüft nur die Sperre, ändert nichts) und `--hilfe` laufen auch daneben.
- Bricht ein `--echt` hart ab (kill, Speicher, Strom), bleibt sein `lauf-*.json` als unfertig
  liegen; `--echt` verweigert dann, bis `--zurueck` den Lauf zurückgenommen hat.
- Exit-Codes: 0 ok, 1 Abweichung/Fehler, 2 falscher Aufruf, 3 Server läuft.
- `fr` steht für das Aktivieren der Config (Commit, Push, `nixos-rebuild switch`).

## 1. Vor dem Ausrollen

Gilt für jedes Ausrollen einer neuen Version.

1. - [ ] Live-`liber.db` samt `liber.db-wal` und `liber.db-shm` sichern:
   ```sh
   sudo systemctl stop liber
   sudo cp -a /var/lib/liber/liber.db* /pfad/zur/sicherung/
   sudo systemctl start liber
   ```
2. - [ ] Hebt die neue Version das Schema, die Migration an einer Kopie probieren (v11 → v12 kam
   mit 0.10.0; 0.11.0 bleibt bei Schema 12).
3. - [ ] Reihenfolge einhalten, sonst scheitert `fr`, weil der Patch `nix/sicherung.nix` aus dem
   Flake-Input `liber` braucht:
   1. 0.11.0 liegt auf GitHub `main`.
   2. Im Config-Repo `nix flake update liber`; in `flake.lock` prüfen, dass der neue Rev 0.11.0 ist.
   3. Die eigene NixOS-Konfiguration lokal anpassen (`liber.nix`), wie im Plan zu Etappe 3,
      Task 8, beschrieben; diese Änderung liegt nicht in diesem Repo. Sie steht auf
      `eigen = false`, das ist der Hybrid wie bisher.
   4. Beide Hosts bauen: `nh os build --hostname <host>` je Host.
   5. `fr`.
4. - [ ] Rauchtest der Werkzeuge (prüft, dass `systemd-run --wait` den Exit-Code weitergibt):
   ```sh
   sudo liber-uebernahme --hilfe; echo $?    # Hilfetext, 0
   sudo liber-uebernahme --sperre-pruefen; echo $?   # Server läuft: Meldung oben, 3
   ```
   `--sperre-pruefen` prüft nur die Sperre und ändert nie etwas. Für diesen Rauchtest nie
   `--echt` nehmen: Ist Liber gestoppt, startet `--echt` eine echte Übernahme.
5. - [ ] Ein Lauf von `liber-sicherung` geht durch:
   ```sh
   systemctl list-timers liber-sicherung     # nächster Lauf 04:15
   sudo systemctl start liber-sicherung
   sudo ls -l /var/backup/liber              # ein Stand <stempel>/, Ordner 0700 liber
   ```
6. - [ ] Nach einem Neustart von Liber den ersten Aufruf über Tailscale Serve machen (eine
   Anmeldung in App oder Web), nicht direkt über `127.0.0.1`: Die Log-Zeile «IP aus
   X-Forwarded-For» bzw. die Warnung «Loopback ohne X-Forwarded-For: alle Anfragen teilen einen
   IP-Zähler» kommt nur einmal je Prozess, beim ersten Aufruf über Loopback, der die IP braucht
   (Anmeldung; unter `eigen` auch jede Anfrage mit Token). Ein `X-Forwarded-For`-Eintrag, der kein
   reines IP-Literal ist (auch die Form `::ffff:<IPv4>`), zählt nicht; dann gilt die Gegenstelle.
   ```sh
   journalctl -u liber -b | grep -E "X-Forwarded-For"
   ```

## 2. Parallelphase

ABS bleibt die Quelle, live läuft der Hybrid (`eigen = false`).

1. - [ ] Alle Bücher einmal neu lesen (Namenszerlegung aus Etappe 2 überall):
   ```sh
   sudo systemctl stop liber && sudo liber-uebernahme --neu-lesen && sudo systemctl start liber
   ```
2. - [ ] Kopie ziehen und Probelauf (schreibt nichts in `liber.db`, die Cover-Ablage oder die Kopie):
   ```sh
   sudo liber-uebernahme-kopie
   sudo liber-uebernahme --probe            # oder --probe --json
   ```
3. - [ ] Den Bericht lesen und jede Abweichung klären. Exit 1 heisst: blockierende Abweichung oder
   Fehler (Meldung auf stderr).

Hinweis zum Probelauf: Er macht die Wegwerfkopie mit `VACUUM INTO` über eine gewöhnliche (nicht
nur lesende) Verbindung. Hat ein abgestürzter Server ein `-wal` liegen lassen, schreibt der
Probelauf es in `liber.db` zurück: Die Bytes der Datei ändern sich, der Inhalt nicht.

## 3. Prüfinstanz

Eigener Port 8099, eigener State, Medien nur lesend, `LIBER_BACKEND=nativ`, `LIBER_KONTEN=eigen`.
Der Ordner liegt nicht unter `/home` (das Werkzeug lehnt das ab) und nicht unter `/tmp` oder
`/var/tmp` (`PrivateTmp` verdeckt beide).

1. - [ ] Betreiber: Ordner, Startmarke und Server-Paket (im Liber-Repo, Stand 0.11.0):
   ```sh
   P=/var/lib/liber-pruef
   sudo install -d -m 0700 -o liber -g liber $P $P/state $P/cache
   sudo -u liber touch $P/marke
   L=$(nix build --no-link --print-out-paths .#server)/bin/liber-server
   ```
2. - [ ] Betreiber: Kopie von `liber.db` (aus einem Stand der Sicherung) und die ABS-Kopie aus der
   Parallelphase in den State, als liber und 0700:
   ```sh
   sudo systemctl start liber-sicherung
   sudo -u liber cp -a /var/backup/liber/<stempel>/. $P/state/
   sudo -u liber cp -a /var/lib/liber/uebernahme $P/state/     # absdatabase.sqlite + cover/
   sudo ls -ld $P/state/uebernahme                              # drwx------ liber
   ```
3. - [ ] Umgebung wie im Dienst, ausser State, Cache, Port und Backend; `ABS_ADMIN_TOKEN_FILE`
   fällt weg (die Datei gibt es nur im Dienst):
   ```sh
   sudo systemctl show liber -p Environment --value | tr ' ' '\n' \
     | grep -vE '^(STATE_DIR|CACHE_DIR|LIBER_PORT|LIBER_BACKEND|LIBER_KONTEN|ABS_ADMIN_TOKEN_FILE)=' \
     | sudo tee $P/umgebung > /dev/null
   printf '%s\n' STATE_DIR=$P/state CACHE_DIR=$P/cache LIBER_PORT=8099 LIBER_BACKEND=nativ \
     LIBER_KONTEN=eigen | sudo tee -a $P/umgebung > /dev/null
   S="--uid=liber --gid=liber -p ProtectSystem=strict -p ProtectHome=yes -p PrivateTmp=yes
     -p SupplementaryGroups=medien -p ReadWritePaths=$P -p EnvironmentFile=$P/umgebung"
   ```
   Werkzeug (zsh; in bash `$S` statt `${=S}`):
   `sudo systemd-run ${=S} --pipe --wait --collect --quiet $L uebernahme <option>`.
   Instanz: `sudo systemd-run ${=S} --unit=liber-pruef $L`, anhalten mit
   `sudo systemctl stop liber-pruef`. `ProtectSystem=strict` hält `<medien>` nur lesbar.
4. - [ ] Bei gestoppter Instanz `--probe`, dann `--echt`. Danach die Instanz starten und die
   Server- und Web-Punkte der Prüfliste (unten) über `http://127.0.0.1:8099` abhaken.
5. - [ ] Rückfall nachweisen: Instanz stoppen, `--zurueck`, dann die Instanz als Hybrid starten
   (`sudo sed -i '/^LIBER_KONTEN=/d' $P/umgebung`, gegen das laufende ABS). Betreiber: Anmeldung
   über ABS mit dem eigenen Konto geht (legt in ABS eine Sitzung an, sonst nichts). Ohne
   `ABS_ADMIN_TOKEN_FILE` läuft dabei auch der Admin über ABS; für den vollen Hybrid
   `-p LoadCredential=abs-token:<pfad>` auf der Kommandozeile und
   `ABS_ADMIN_TOKEN_FILE=/run/credentials/liber-pruef.service/abs-token` in `$P/umgebung`.
6. - [ ] Wiederherstellung einer Sicherung einmal proben: einen Stand in einen frischen State
   kopieren (wie Schritt 2, ohne `uebernahme/`, z. B. nach `$P/wieder`, und `STATE_DIR` in
   `$P/umgebung` umstellen), Instanz starten, Bücher und Stände sind da.
7. - [ ] Medienordner unverändert: `sudo find <medien> -newer $P/marke | wc -l` ergibt 0.
8. - [ ] Ergebnisse ohne persönliche Daten in die Abnahme-Notiz
   (`docs/superpowers/notizen/2026-12-31-etappe3-abnahme.md`). Danach Instanz stoppen und
   `sudo rm -rf $P` (enthält Hashes und die ABS-Kopie).

## 4. Umschalten

1. - [ ] ABS und Liber stoppen. `eigen = true` nimmt ABS nur aus den Boot-Zielen, die laufende
   Instanz stoppt es nicht:
   ```sh
   sudo systemctl stop audiobookshelf
   sudo systemctl stop liber
   ```
2. - [ ] Letzter Stand und echter Lauf:
   ```sh
   sudo liber-uebernahme-kopie                 # ohne Warnung «Audiobookshelf läuft noch»
   sudo liber-uebernahme --neu-lesen
   sudo liber-uebernahme --probe               # 0 blockierend (Exit 0)
   sudo liber-uebernahme --echt
   ```
   Den Bericht von `--echt` aufheben (ausserhalb des Repos und von Syncthing).
3. - [ ] In `liber.nix` `eigen = true`, beide Hosts bauen (`nh os build --hostname <host>` je
   Host), `fr`.
4. - [ ] `systemctl is-active liber` ergibt `active` (sonst `sudo systemctl start liber`) und
   `systemctl is-active audiobookshelf` ergibt `inactive`.

## 5. Nach dem Umschalten

Mit dem Betreiber und dem Handy.

1. - [ ] App: Nach dem Neu-Anmelden öffnen ein offline geladenes Buch und ein offline geladenes
   Hörbuch ohne neuen Download an der richtigen Stelle; ein offline gesammelter Stand kommt an.
2. - [ ] Web: Ein EPUB-Absatz trifft von der App ins Web und zurück.
3. - [ ] Gerätetest der Bildschirme Konto, Konten, Ignoriert und Anmelde-429.
4. - [ ] Im Log steht «IP aus X-Forwarded-For» (erste Anmeldung über Tailscale Serve, siehe 1.6);
   sonst Entscheid 19 nachbessern.
5. - [ ] Ein Shelfmark-Download erscheint, die Anfrage wird «fertig».
6. - [ ] Ein entfernter Eintrag bleibt nach einem Rescan weg.
7. - [ ] Löschen mit Dateien geht (`ReadWritePaths`).
8. - [ ] Danach `sudo systemctl stop liber && sudo liber-uebernahme --aufraeumen && sudo systemctl start liber`.

## 6. Rückfall (im Fenster von 14 Tagen)

Der Rückfall ist der Hybrid (`eigen = false`), also der Stand vor dem Umschalten.
`LIBER_BACKEND=abs` bleibt als zweite Stufe möglich.

1. - [ ] `sudo systemctl stop liber`
2. - [ ] `sudo liber-uebernahme --zurueck > /pfad/ausserhalb/zurueck.txt`, die Liste der Stände
   aufheben. `--zurueck` legt zuerst `vor-zurueck-<zeit>.db` an und stellt Konten und Fortschritt
   in `liber.db` auf den Stand vor dem ersten noch nicht zurückgenommenen Lauf zurück.
3. - [ ] In `liber.nix` `eigen = false`, `fr`.
4. - [ ] ABS läuft (`systemctl is-active audiobookshelf`, sonst `sudo systemctl start audiobookshelf`),
   Liber läuft.
5. - [ ] In App und Web neu anmelden.
6. - [ ] Die Stände aus der Liste von Hand in ABS nachtragen. Stände zu Büchern, die ABS nicht
   kennt, landen im Hybrid in `fortschritt_lokal`: über App oder Web nachtragen, nicht in ABS.

Grenzen der Liste: `--zurueck` schreibt nie nach ABS, es listet nur. Die Liste enthält die Stände,
deren `aktualisiert` nach dem Lauf liegt. Dieser Zeitstempel kommt vom Client: Ein Stand, der vor
dem Lauf offline gesammelt und erst danach synchronisiert wurde, fehlt in der Liste.

## 7. Abschalten

- [ ] Erst nach dem Rückfallfenster, wenn die Punkte unter 5 grün sind, `--aufraeumen` gelaufen
  ist und der Betreiber ausdrücklich freigibt: Plan Etappe 3, Tasks 10–12.

## Prüfliste vor dem Umschalten (Spec, wörtlich)

- [ ] Übernahme-Bericht ohne ungeklärte Abweichung; Anzahl Bücher, Benutzer, Fortschritte gleich.
- [ ] Jedes Hörbuch: Spuranzahl, Reihenfolge und Dauern gleich wie ABS.
- [ ] Jedes Buch mit ABS-Cover hat dasselbe Cover in Liber.
- [ ] «Weiterlesen» und Verlauf zeigen dieselben Bücher in derselben Reihenfolge.
- [ ] Anmelden mit dem bestehenden Passwort geht, falsches Passwort scheitert; Hash danach Argon2id.
- [ ] App: ein offline geladenes Buch und ein offline geladenes Hörbuch öffnen nach Neu-Anmeldung
      ohne neuen Download an der richtigen Stelle; ein offline gesammelter Stand kommt an.
- [ ] Web: EPUB-Absatz App → Web und zurück trifft (Abnahme aus dem Haupt-Design).
- [ ] Neue Datei über Shelfmark erscheint ohne ABS; Anfrage wird «fertig» zugeordnet.
- [ ] Entfernter Eintrag bleibt nach Rescan weg; verschobener Ordner behält Fortschritt.
- [ ] Backup-Lauf hat `liber.db` und Cover gesichert, Wiederherstellung einmal probiert.
- [ ] Beide Hosts dry-gebaut.

Ergänzungen aus dem Ablauf oben:

- [ ] Rauchtest `sudo liber-uebernahme --hilfe` und Exit 3 bei laufendem Server (1.4).
- [ ] `--neu-lesen` vor dem letzten Probelauf gelaufen (2.1, 4.2).
- [ ] Prüfinstanz: `--echt`, Rückfall mit `--zurueck` und ABS-Anmeldung, Wiederherstellung (3).
- [ ] Medienordner der Prüfinstanz: 0 geänderte Dateien (3.7).
- [ ] Argon2id nach der Anmeldung, auf der Prüfinstanz bei gestoppter Instanz:
      `sudo -u liber "$(command -v sqlite3)" -readonly $P/state/liber.db "SELECT name, substr(pw_hash, 1, 10) FROM benutzer"`
      zeigt `$argon2id$` (`sqlite3` z. B. aus `nix shell nixpkgs#sqlite`). Als liber, nicht als
      root: sonst entstehen root-eigene `-wal`/`-shm`.
- [ ] ABS gestoppt vor dem letzten Lauf (4.1); Gerätetest, X-Forwarded-For, Löschen mit Dateien
      (5); danach `--aufraeumen` (5.8).
