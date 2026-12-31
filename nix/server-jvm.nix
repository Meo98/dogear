# Liber-Server (JVM-Teil) als Nix-Paket; nix/server.nix legt die Hülle mit
# Web-Oberfläche und Readium darum.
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
  readium,
  ffmpeg-headless,
  coreutils,
  findutils,
  gnused,
}:
stdenv.mkDerivation (finalAttrs: {
  pname = "liber-server-jvm";
  version = "0.11.0";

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
      # Test-Fixtures, die die Server-Tests mit dem Web teilen (Vertrag, Readium-Manifest).
      ../web/test/vertrag
      ../web/test/fixtures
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

  # Die Comic-Tests rufen unrar auf, die Live-Tests (ReadiumDienstTest,
  # PubProxyTest) das echte readium, die Hörbuch-Tests ffprobe/ffmpeg.
  doCheck = true;
  gradleCheckTask = ":server:test";
  nativeCheckInputs = [unrar readium ffmpeg-headless];
  # Ohne UTF-8-Locale kodiert die JVM Dateinamen als ASCII (InvalidPathException
  # beim Umlaut-Test). Der Dienst setzt dasselbe in liber.nix.
  env = {
    LANG = "C.UTF-8";
    LC_ALL = "C.UTF-8";
    # Ohne READIUM überspringt Gradle die Readium-Live-Tests.
    READIUM = lib.getExe readium;
    FFPROBE = lib.getExe' ffmpeg-headless "ffprobe";
    FFMPEG = lib.getExe' ffmpeg-headless "ffmpeg";
    # Fehlt ein Werkzeug, wird der Test rot statt übersprungen (siehe Voraussetzung.kt).
    LIBER_TESTS_STRENG = "1";
  };

  installPhase = ''
    runHook preInstall
    mkdir -p $out/share $out/bin
    cp -r server/build/install/liber-server $out/share/
    # Startskript aus installDist; Java, unrar, ffprobe/ffmpeg und die Werkzeuge des
    # Skripts fest verdrahten, damit es auch im kargen systemd-PATH läuft.
    makeWrapper $out/share/liber-server/bin/liber-server $out/bin/liber-server \
      --set JAVA_HOME ${jdk17_headless} \
      --set-default UNRAR ${lib.getExe unrar} \
      --set-default FFPROBE ${lib.getExe' ffmpeg-headless "ffprobe"} \
      --set-default FFMPEG ${lib.getExe' ffmpeg-headless "ffmpeg"} \
      --prefix PATH : ${lib.makeBinPath [coreutils findutils gnused]}
    runHook postInstall
  '';

  meta = {
    description = "Liber: Lese-Server mit eigener Bibliothek (Comics, EPUB, PDF, Hörbücher)";
    mainProgram = "liber-server";
    platforms = lib.platforms.linux;
    sourceProvenance = with lib.sourceTypes; [
      fromSource
      binaryBytecode # mitm-cache
    ];
  };
})
