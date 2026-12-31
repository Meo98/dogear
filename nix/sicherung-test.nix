# Check für liber-sicherung (Entscheid 17): läuft im Sandbox gegen eine
# synthetische liber.db, nie gegen /var/lib/liber.
#   nix build .#checks.x86_64-linux.sicherung
{
  runCommand,
  liber-sicherung,
  sqlite,
  coreutils,
  findutils,
}:
runCommand "liber-sicherung-check" {
  nativeBuildInputs = [liber-sicherung sqlite coreutils findutils];
} ''
  set -euo pipefail
  fehler() { echo "FEHLER: $*" >&2; exit 1; }

  # Testdaten: State mit DB (WAL wie im Dienst), Cover, Cover-Schlüssel und
  # Dingen, die nie in die Sicherung dürfen.
  state=$TMPDIR/state
  mkdir -p "$state/cover/b1" "$state/uebernahme"
  sqlite3 "$state/liber.db" \
    "PRAGMA journal_mode=WAL; CREATE TABLE konto (name TEXT, hash TEXT); INSERT INTO konto VALUES ('leser1', 'x');" >/dev/null
  printf 'jpeg' > "$state/cover/b1/abs.jpg"
  head -c 32 /dev/zero > "$state/cover-schluessel"
  printf 'abs' > "$state/uebernahme/absdatabase.sqlite"
  : > "$state/liber.sperre"

  ziel=$TMPDIR/ziel
  staende() { find "$ziel" -mindepth 1 -maxdepth 1 -name '2*Z' | wc -l; }
  teile() { find "$ziel" -mindepth 1 -maxdepth 1 -name '*.teil' | wc -l; }

  # (a) Ein Lauf ergibt einen Stand mit intakter DB, Zeile und Cover.
  LIBER_SICHERUNG_STEMPEL=20270101T000000Z liber-sicherung "$state" "$ziel"
  stand=$ziel/20270101T000000Z
  [ "$(stat -c %a "$ziel")" = 700 ] || fehler "Ziel nicht 0700"
  [ "$(staende)" = 1 ] || fehler "(a) erwartet 1 Stand"
  [ "$(sqlite3 "$stand/liber.db" 'PRAGMA integrity_check')" = ok ] || fehler "(a) integrity_check"
  [ "$(sqlite3 "$stand/liber.db" "SELECT name FROM konto")" = leser1 ] || fehler "(a) Zeile fehlt"
  [ "$(cat "$stand/cover/b1/abs.jpg")" = jpeg ] || fehler "(a) Cover fehlt"
  cmp -s "$stand/cover-schluessel" "$state/cover-schluessel" || fehler "(a) Cover-Schlüssel fehlt"
  [ ! -e "$stand/uebernahme" ] || fehler "(a) uebernahme/ gesichert"
  [ ! -e "$stand/liber.sperre" ] || fehler "(a) Sperre gesichert"
  [ -z "$(find "$stand" -name 'liber.db-*')" ] || fehler "(a) WAL/SHM gesichert"
  # Die Sicherung enthält Passwort-Hashes: nichts darf für Gruppe/andere lesbar sein.
  [ -z "$(find "$stand" -perm /077)" ] || fehler "(a) Rechte zu offen: $(find "$stand" -perm /077)"
  [ "$(teile)" = 0 ] || fehler "(a) .teil übrig"

  # (b) 16 Läufe, behalten 14: die zwei ältesten fallen weg.
  rm -rf "$ziel"
  for i in $(seq -w 0 15); do
    LIBER_SICHERUNG_STEMPEL=20270101T0000''${i}Z liber-sicherung "$state" "$ziel" 14
  done
  [ "$(staende)" = 14 ] || fehler "(b) erwartet 14 Stände, da sind $(staende)"
  [ ! -e "$ziel/20270101T000000Z" ] || fehler "(b) …00Z noch da"
  [ ! -e "$ziel/20270101T000001Z" ] || fehler "(b) …01Z noch da"
  [ -d "$ziel/20270101T000002Z" ] || fehler "(b) …02Z fehlt"
  [ -d "$ziel/20270101T000015Z" ] || fehler "(b) …15Z fehlt"

  # (c) Rot-Nachweis: kaputte DB bricht ab, ohne neuen Stand und ohne .teil.
  head -c 8192 /dev/urandom > "$state/liber.db"
  rm -f "$state/liber.db-wal" "$state/liber.db-shm"
  if LIBER_SICHERUNG_STEMPEL=20270102T000000Z liber-sicherung "$state" "$ziel" 14; then
    fehler "(c) kaputte DB ergab Exit 0"
  fi
  [ ! -e "$ziel/20270102T000000Z" ] || fehler "(c) neuer Stand trotz Fehler"
  [ "$(teile)" = 0 ] || fehler "(c) .teil übrig"
  [ "$(staende)" = 14 ] || fehler "(c) alte Stände angetastet"

  # (d) Ein Ziel mit 0755 bricht ab.
  offen=$TMPDIR/offen
  install -d -m 0755 "$offen"
  if LIBER_SICHERUNG_STEMPEL=20270103T000000Z liber-sicherung "$state" "$offen"; then
    fehler "(d) Ziel 0755 ergab Exit 0"
  fi
  [ -z "$(ls -A "$offen")" ] || fehler "(d) im offenen Ziel wurde geschrieben"

  echo "liber-sicherung: alle Prüfungen grün"
  touch "$out"
''
