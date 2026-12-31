{
  description = "Liber: Lese-Server vor Audiobookshelf";

  inputs.nixpkgs.url = "github:nixos/nixpkgs/nixos-unstable";

  outputs = {
    self,
    nixpkgs,
    ...
  }: let
    system = "x86_64-linux";
    pkgs = import nixpkgs {
      inherit system;
      # unrar ist unfrei (Lizenz erlaubt Entpacken, nicht Packen).
      config.allowUnfreePredicate = p: nixpkgs.lib.getName p == "unrar";
    };
  in {
    packages.${system} = rec {
      # Hülle: JVM-Server + Web-Oberfläche + Readium (nix/server.nix).
      server = pkgs.callPackage ./nix/server.nix {};
      web = server.web;
      liber-server = server;
      default = server;
      # Tägliche Sicherung von liber.db + Cover (nix/sicherung.nix, Entscheid 17).
      liber-sicherung = pkgs.callPackage ./nix/sicherung.nix {};
    };

    checks.${system} = {
      sicherung = pkgs.callPackage ./nix/sicherung-test.nix {
        inherit (self.packages.${system}) liber-sicherung;
      };
    };

    # Werkzeuge für das Web (npm nur in web/) und den Readium-Dienst.
    devShells.${system}.default = pkgs.mkShell {
      packages = [pkgs.nodejs_24 pkgs.readium];
    };
  };
}
