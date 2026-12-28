{
  description = "Liber: Lese-Server vor Audiobookshelf";

  inputs.nixpkgs.url = "github:nixos/nixpkgs/nixos-unstable";

  outputs = {nixpkgs, ...}: let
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
    };

    # Werkzeuge für das Web (npm nur in web/) und den Readium-Dienst.
    devShells.${system}.default = pkgs.mkShell {
      packages = [pkgs.nodejs_24 pkgs.readium];
    };
  };
}
