# liber-sicherung <state-dir> <ziel-dir> [behalten=14]  (Entscheid 17)
#
# Sichert, was eine Liber-Instanz zum Wiederherstellen braucht, in einen neuen
# Stand <ziel>/<stempel>/:
#   liber.db          per VACUUM INTO aus einer Lese-Verbindung (sicher neben
#                     dem laufenden Server, WAL inklusive), danach muss
#                     PRAGMA integrity_check «ok» sein
#   cover/            Cover-Originale (die Vorschauen liegen im Cache)
#   cover-schluessel  Schlüssel des Cover-Registers, falls vorhanden; ohne ihn
#                     bekommen Shelfmark-Cover neue IDs
# Nie gesichert: uebernahme/ (ABS-Kopie mit Hashes und Tokens, vorher-*/
# vor-zurueck-*), liber.sperre, -wal/-shm, Zwischenstände .zurueck-*/.weg-*.
#
# Die Stände enthalten Passwort-Hashes: Ziel 0700, alles darin nur für den
# Besitzer. Ein vorhandenes Ziel mit Gruppen- oder Fremdrechten bricht ab.
# Gebaut wird in <ziel>/.<stempel>.teil und erst am Ende umbenannt; bei
# jedem Fehler räumt der trap den Teil-Ordner weg. Danach bleiben die
# <behalten> jüngsten Stände, ältere werden gelöscht.
# Hängt nicht von der Liber-Version ab (nur sqlite3 und coreutils).
{
  writeShellApplication,
  sqlite,
  coreutils,
  findutils,
}:
writeShellApplication {
  name = "liber-sicherung";
  runtimeInputs = [sqlite coreutils findutils];
  text = ''
    abbruch() { echo "liber-sicherung: $*" >&2; exit 1; }

    if [ $# -lt 2 ] || [ $# -gt 3 ]; then
      echo "Aufruf: liber-sicherung <state-dir> <ziel-dir> [behalten=14]" >&2
      exit 2
    fi
    state=$1
    ziel=$2
    behalten=''${3:-14}
    case $behalten in
      "" | *[!0-9]* | 0*) abbruch "behalten muss eine Zahl ≥ 1 sein: $behalten" ;;
    esac

    # Stempel nur für den Check überschreibbar.
    stempel=''${LIBER_SICHERUNG_STEMPEL:-$(date -u +%Y%m%dT%H%M%SZ)}
    [[ $stempel =~ ^[0-9]{8}T[0-9]{6}Z$ ]] || abbruch "ungültiger Stempel: $stempel"

    [ -f "$state/liber.db" ] || abbruch "keine liber.db in $state"

    # Alles, was hier entsteht, nur für den Besitzer.
    umask 077

    if [ -L "$ziel" ]; then
      abbruch "Ziel ist ein Symlink: $ziel"
    elif [ -e "$ziel" ]; then
      [ -d "$ziel" ] || abbruch "Ziel ist kein Ordner: $ziel"
      rechte=$(stat -c %a "$ziel")
      (( (8#$rechte & 8#077) == 0 )) || abbruch "Ziel hat Gruppen- oder Fremdrechte ($rechte): $ziel"
    else
      install -d -m 0700 "$ziel"
    fi

    stand=$ziel/$stempel
    teil=$ziel/.$stempel.teil
    [ ! -e "$stand" ] || abbruch "Stand gibt es schon: $stand"
    [ ! -e "$teil" ] || abbruch "Teil-Ordner gibt es schon: $teil"

    fertig=0
    aufraeumen() { [ "$fertig" = 1 ] || rm -rf -- "$teil"; }
    trap aufraeumen EXIT

    mkdir -m 0700 -- "$teil"

    # VACUUM INTO über eine Lese-Verbindung; ' im Pfad für SQL verdoppeln. `.timeout` wartet bis 5 s auf eine
    # Sperre des laufenden Servers (Checkpoint), statt sofort mit SQLITE_BUSY abzubrechen.
    dbziel=$teil/liber.db
    q="'"
    sqlziel=''${dbziel//$q/$q$q}
    sqlite3 -readonly -bail -cmd '.timeout 5000' "$state/liber.db" "VACUUM INTO '$sqlziel'" \
      || abbruch "VACUUM INTO fehlgeschlagen"
    pruefung=$(sqlite3 -readonly "$dbziel" "PRAGMA integrity_check") \
      || abbruch "integrity_check nicht lesbar"
    [ "$pruefung" = ok ] || abbruch "integrity_check: $pruefung"

    # Cover-Originale; Symlinks bleiben Symlinks (kein Ziel ausserhalb wird gelesen).
    if [ -d "$state/cover" ]; then
      cp -R --no-preserve=mode -- "$state/cover" "$teil/cover"
    else
      mkdir -m 0700 -- "$teil/cover"
    fi
    if [ -f "$state/cover-schluessel" ]; then
      cp --no-preserve=mode -- "$state/cover-schluessel" "$teil/cover-schluessel"
    fi
    chmod -R go-rwx -- "$teil"

    mv -T -- "$teil" "$stand"
    fertig=1
    echo "liber-sicherung: Stand $stand"

    # Nur die <behalten> jüngsten Stände bleiben (Stempel sortieren lexikalisch).
    find "$ziel" -mindepth 1 -maxdepth 1 -type d -regextype posix-extended \
      -regex '.*/[0-9]{8}T[0-9]{6}Z' -printf '%f\n' \
      | sort -r | tail -n +"$((behalten + 1))" \
      | while read -r alt; do
          rm -rf -- "''${ziel:?}/$alt"
          echo "liber-sicherung: gelöscht $alt"
        done
  '';
}
