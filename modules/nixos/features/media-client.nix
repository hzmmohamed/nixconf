{self, ...}: {
  # Jellyfin on a desktop host: jellyfin-mpv-shim (a cast target that plays in
  # mpv; it ships its own launcher entry, "Jellyfin MPV Shim") and a
  # "Jellyfin" launcher entry opening the web UI as a Chromium app window
  # (default browser without Chromium), like photos-client. Browse in the web
  # UI, cast to "<host> (mpv)". Desktop hosts only; no keybinding.
  #
  # The server is the registry host with role `media`
  # (modules/hosts-registry.nix), published by features/media-server.nix on
  # the tailnet; moving the server moves the launcher.
  flake.nixosModules.media-client = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    serverHost =
      lib.findFirst (n: lib.elem "media" (self.hosts.${n}.roles or [])) null
      (lib.attrNames self.hosts);
    serverCfg = self.nixosConfigurations.${serverHost}.config;
    port = serverCfg.preferences.media-server.tailscaleServe.jellyfin;
    url =
      "https://${(self.hosts.${serverHost} or {}).tailnetName or serverHost}.${self.tailnet.domain}"
      + lib.optionalString (port != 443) ":${toString port}";
    hmChromium = config.home-manager.users.${user}.programs.chromium;

    jellyfinOpen = pkgs.writeShellApplication {
      name = "jellyfin-open";
      runtimeInputs = [pkgs.xdg-utils];
      text =
        if hmChromium.enable
        then ''exec ${lib.getExe hmChromium.finalPackage} --app=${lib.escapeShellArg url}''
        else ''exec xdg-open ${lib.escapeShellArg url}'';
    };
  in {
    config = lib.mkIf config.preferences.desktop.enable {
      assertions = [
        {
          assertion = serverHost != null;
          message = "media-client: no host in modules/hosts-registry.nix has the `media` role.";
        }
      ];

      home-manager.users.${user} = {
        home.packages = [pkgs.jellyfin-mpv-shim jellyfinOpen];
        xdg.desktopEntries.jellyfin = {
          name = "Jellyfin";
          genericName = "Films and series (Jellyfin)";
          exec = lib.getExe jellyfinOpen;
          # The shim's icon: Jellyfin's logo, already in the closure.
          icon = "com.github.iwalton3.jellyfin-mpv-shim";
          categories = ["AudioVideo" "Video"];
        };
      };
    };
  };
}
