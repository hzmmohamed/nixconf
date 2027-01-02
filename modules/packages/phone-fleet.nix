# phone-fleet: the fleet as the phone apps see it, rendered from the hosts
# registry (modules/hosts-registry.nix) into apps/phone/core/src/main/assets/
# fleet.json, so Gradle and CI stay Nix-free (Moss: hosts, `alwaysOn`, links,
# `wakeable`: has a `mac`, so butternut's POST /wake/<host> can wake it):
#
#   nix run .#phone-fleet    (re)writes the file in the current checkout
#
# checks.phone-fleet (modules/checks.nix) fails when the checked-in file
# differs from a fresh render (`passthru.render`).
{
  lib,
  self,
  ...
}: let
  inherit (self.tailnet) domain;
  url = tailnetName: s: let
    scheme = s.scheme or "http";
    port =
      if scheme == "https" && s.port == 443
      then ""
      else ":${toString s.port}";
  in "${scheme}://${tailnetName}.${domain}${port}${s.path or "/"}";
  host = name: h: let
    tailnetName = h.tailnetName or name;
  in {
    inherit name tailnetName;
    roles = h.roles or [];
    alwaysOn = h.alwaysOn or false;
    wakeable = (h.mac or null) != null;
    services = map (s: {
      inherit (s) name;
      url = url tailnetName s;
    }) (h.services or []);
  };
  fleet = {
    inherit domain;
    sshPort = 7654; # every host (CLAUDE.md); the registry's sshPort agrees
    hosts = lib.mapAttrsToList host self.hosts;
  };
in {
  perSystem = {pkgs, ...}: let
    render = pkgs.runCommand "phone-fleet-render" {nativeBuildInputs = [pkgs.jq];} ''
      mkdir -p $out/assets
      jq --sort-keys . ${pkgs.writeText "fleet.json" (builtins.toJSON fleet)} > $out/assets/fleet.json
    '';
  in {
    packages.phone-fleet = pkgs.writeShellApplication {
      name = "phone-fleet";
      runtimeInputs = with pkgs; [git coreutils];
      passthru = {inherit render;};
      text = ''
        root=$(git rev-parse --show-toplevel)
        install -Dm644 ${render}/assets/fleet.json "$root/apps/phone/core/src/main/assets/fleet.json"
        echo "wrote apps/phone/core/src/main/assets/fleet.json"
      '';
    };
  };
}
