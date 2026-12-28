# Liber-Server als Nix-Paket: Hülle um den JVM-Teil (server-jvm.nix), die
# Web-Oberfläche (web.nix) und das Readium-CLI als Vorgaben mitbringt. Der
# Dienst (liber.nix in nixos-config) braucht dafür nichts zu setzen; eigene
# Werte für LIBER_WEB_DIR/READIUM in der Umgebung gewinnen (--set-default).
# Gradle-Abhängigkeiten neu erzeugen:  nix build .#server.mitmCache.updateScript && ./result
{
  lib,
  callPackage,
  runCommand,
  makeWrapper,
  readium,
}: let
  jvm = callPackage ./server-jvm.nix {};
  web = callPackage ./web.nix {};
in
  runCommand "liber-server-${jvm.version}" {
    nativeBuildInputs = [makeWrapper];
    passthru = {
      inherit jvm web;
      inherit (jvm) mitmCache;
    };
    meta = jvm.meta;
  } ''
    makeWrapper ${lib.getExe jvm} $out/bin/liber-server \
      --set-default LIBER_WEB_DIR ${web} \
      --set-default READIUM ${lib.getExe readium}
  ''
