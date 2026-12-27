# tailscale-serve-ports: eval-only. On every host, the services that publish
# themselves with `tailscale serve --https=<port>` use distinct ports. A second
# `--https=N` silently replaces the first, so the service that starts last
# wins and the other is gone from the tailnet (2026-11-29 on peacelily: Immich
# took T3's 443 and OpenCode took diary-brain's 8443). Fails at eval, naming
# the host, the port and the services.
{
  lib,
  self,
  ...
}: {
  perSystem = {pkgs, ...}: let
    # Name → port for each publisher a host runs. Add new publishers here.
    servePorts = c: let
      s = c.systemd.services;
      t3 = c.preferences.agents.t3code.server or {};
    in
      lib.optionalAttrs ((t3.enable or false) && (t3.tailscaleServe or false)) {t3code = 443;}
      // lib.optionalAttrs (s ? opencode-tailscale-serve) {opencode = c.preferences.agents.opencode.tailscaleServePort;}
      // lib.optionalAttrs (s ? immich-tailscale-serve) {immich = c.preferences.immich.tailscaleServePort;}
      // lib.optionalAttrs (s ? diary-brain-tailscale-serve) {diary-brain = c.services.diary-brain.tailscaleServePort;}
      // lib.optionalAttrs (s ? media-server-tailscale-serve) {
        inherit (c.preferences.media-server.tailscaleServe) jellyfin seerr;
      }
      // lib.optionalAttrs (s ? holyarrs-tailscale-serve) {holyarrs = c.preferences.holyarrs.tailscaleServePort;}
      // lib.optionalAttrs (s ? droppedneedle-tailscale-serve) {droppedneedle = c.preferences.droppedneedle.tailscaleServePort;}
      // lib.optionalAttrs (s ? music-assistant-tailscale-serve) {music-assistant = c.preferences.music-assistant.tailscaleServePort;}
      // lib.optionalAttrs (s ? suggestarr-tailscale-serve) {suggestarr = c.preferences.suggestarr.tailscaleServePort;};

    clashes = host: let
      ports = servePorts self.nixosConfigurations.${host}.config;
      byPort = lib.groupBy (n: toString ports.${n}) (lib.attrNames ports);
    in
      lib.mapAttrsToList (p: ns: "${host}: port ${p} is published by ${lib.concatStringsSep " and " ns}")
      (lib.filterAttrs (_: ns: lib.length ns > 1) byPort);

    # niri-desktop-vm is known broken (justfile eval-all skips it).
    hosts = lib.filter (h: h != "niri-desktop-vm") (lib.attrNames self.nixosConfigurations);
    found = lib.concatMap clashes hosts;
  in {
    checks.tailscale-serve-ports = assert lib.assertMsg (found == []) ("tailscale serve port clash:\n  " + lib.concatStringsSep "\n  " found);
      pkgs.runCommand "tailscale-serve-ports" {} "echo ok > $out";
  };
}
