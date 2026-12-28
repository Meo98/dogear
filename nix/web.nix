# Liber-Web (Svelte) als Nix-Paket: statische Dateien für LIBER_WEB_DIR.
# npm-Abhängigkeiten kommen über importNpmLock direkt aus package-lock.json
# (je Paket ein fetchurl mit der Integrity aus dem Lock), kein Hash zum Pflegen.
{
  lib,
  buildNpmPackage,
  importNpmLock,
  nodejs_24,
}: let
  paket = lib.importJSON ../web/package.json;
in
  buildNpmPackage {
    pname = "liber-web";
    inherit (paket) version;

    # web/ ohne lokale Bauprodukte und Abhängigkeiten.
    src = lib.fileset.toSource {
      root = ../web;
      fileset = lib.fileset.difference ../web (lib.fileset.unions [
        (lib.fileset.maybeMissing ../web/node_modules)
        (lib.fileset.maybeMissing ../web/dist)
      ]);
    };

    npmDeps = importNpmLock {npmRoot = ../web;};
    npmConfigHook = importNpmLock.npmConfigHook;
    nodejs = nodejs_24;

    env.CI = "true";

    # Typprüfung (svelte-check) und Vitest laufen im Bau mit, damit die CI
    # Typfehler und rote Tests fängt.
    doCheck = true;
    checkPhase = ''
      runHook preCheck
      npm run check
      npx vitest run
      runHook postCheck
    '';

    installPhase = ''
      runHook preInstall
      # Keine Sourcemaps und keine versteckten Dateien ausliefern.
      if find dist \( -name '*.map' -o -name '.*' \) | grep -q .; then
        echo "dist enthält Sourcemaps oder Punktdateien:" >&2
        find dist \( -name '*.map' -o -name '.*' \) >&2
        exit 1
      fi
      cp -r dist $out
      runHook postInstall
    '';

    meta = {
      description = "Liber: Web-Oberfläche (Svelte), ausgeliefert vom Liber-Server";
      license = lib.licenses.mit;
      platforms = lib.platforms.all;
    };
  }
