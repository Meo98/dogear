# Bücherei-Server als Nix-Paket.
# Gradle-Abhängigkeiten kommen aus deps.json (mitm-cache), damit der Bau im
# Sandbox ohne Netz läuft. Neu erzeugen nach jeder Änderung an den
# Abhängigkeiten:  nix build .#server.mitmCache.updateScript && ./result
{
  lib,
  stdenv,
  gradle_8,
  jdk17_headless,
  makeWrapper,
  unrar,
  coreutils,
  findutils,
  gnused,
}:
stdenv.mkDerivation (finalAttrs: {
  pname = "buecherei-server";
  version = "0.1.0";

  # Nur was Gradle für :server braucht; Doku, App und Notizen bleiben draussen.
  src = lib.fileset.toSource {
    root = ../.;
    fileset = lib.fileset.unions [
      ../settings.gradle.kts
      ../build.gradle.kts
      ../gradle.properties
      ../gradle
      ../shared
      ../server
    ];
  };

  nativeBuildInputs = [
    gradle_8
    makeWrapper
  ];

  mitmCache = gradle_8.fetchDeps {
    pkg = finalAttrs.finalPackage;
    data = ./deps.json;
  };

  gradleFlags = [
    "-Dfile.encoding=utf-8"
    # jvmToolchain(17): Gradle selbst auf JDK 17 laufen lassen, dann ist die
    # Toolchain schon da und nichts wird heruntergeladen.
    "-Dorg.gradle.java.home=${jdk17_headless}"
    "-Porg.gradle.java.installations.auto-download=false"
  ];

  gradleBuildTask = ":server:installDist";

  # Die Comic-Tests rufen unrar auf.
  doCheck = true;
  gradleCheckTask = ":server:test";
  nativeCheckInputs = [unrar];
  # Ohne UTF-8-Locale kodiert die JVM Dateinamen als ASCII (InvalidPathException
  # beim Umlaut-Test). Der Dienst setzt dasselbe in buecherei.nix.
  env = {
    LANG = "C.UTF-8";
    LC_ALL = "C.UTF-8";
  };

  installPhase = ''
    runHook preInstall
    mkdir -p $out/share $out/bin
    cp -r server/build/install/buecherei-server $out/share/
    # Startskript aus installDist; Java, unrar und die Werkzeuge des
    # Skripts fest verdrahten, damit es auch im kargen systemd-PATH läuft.
    makeWrapper $out/share/buecherei-server/bin/buecherei-server $out/bin/buecherei-server \
      --set JAVA_HOME ${jdk17_headless} \
      --set-default UNRAR ${lib.getExe unrar} \
      --prefix PATH : ${lib.makeBinPath [coreutils findutils gnused]}
    runHook postInstall
  '';

  meta = {
    description = "Bücherei: Lese-Server vor Audiobookshelf (Comics, EPUB, PDF)";
    mainProgram = "buecherei-server";
    platforms = lib.platforms.linux;
    sourceProvenance = with lib.sourceTypes; [
      fromSource
      binaryBytecode # mitm-cache
    ];
  };
})
