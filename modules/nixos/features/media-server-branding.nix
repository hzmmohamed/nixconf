# Greenhouse: the media server's own look and name (design/greenhouse,
# decision.md; packages in modules/packages/greenhouse.nix). Part of the
# media-server feature, kept in its own file:
#
#   - Jellyfin serves the patched web client (title, icons, manifest,
#     banners say Greenhouse): nixarr.jellyfin.package = jellyfin-greenhouse,
#     the stock build with its --webdir re-pointed (no rebuild).
#   - media-branding (oneshot, after Jellyfin's API key unit): server name
#     "Greenhouse", Custom CSS (Night garden, Plex embedded, mark inline) and
#     the login disclaimer through Jellyfin's API (media_setup.py
#     `branding`). Re-runs when any of them changes; never fails a deploy.
#     Needs the admin password (secrets/<host>/media.yaml): without it there
#     is no API key and only the patched client applies.
#   - The TV app is separate: `nix run .#greenhouse-tv-install -- <tv-ip>`
#     after each Jellyfin update (docs/plans/2026-12-11-media-server-design.md).
{self, ...}: {
  flake.nixosModules.media-server = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.media-server;
    hostName = config.networking.hostName;
    greenhouse = self.greenhouse pkgs;
    adminOn = builtins.pathExists (../../../secrets + "/${hostName}/media.yaml");
    setupScript = pkgs.writers.writePython3Bin "media-setup" {
      flakeIgnore = ["E501"];
    } (builtins.readFile ./media-server/media_setup.py);
    brandingConfig = pkgs.writers.writeJSON "media-branding.json" {
      branding = {
        url = "http://127.0.0.1:${toString config.nixarr.jellyfin.port}";
        api_key_file = config.nixarr.jellyfin.api.apiKeyFile;
        server_name = "Greenhouse";
        custom_css_file = "${greenhouse.css}";
        login_disclaimer = "<p>Grown at home on ${hostName}. New here? Ask the gardener for a seat.</p>";
      };
    };
  in {
    options.preferences.media-server.branding = lib.mkOption {
      type = lib.types.bool;
      default = true;
      description = ''
        Greenhouse: Jellyfin serves the rebranded web client and gets the
        Greenhouse name, Custom CSS and login disclaimer (design/greenhouse).
      '';
    };

    config = lib.mkIf cfg.branding {
      nixarr.jellyfin.package = greenhouse.jellyfin;

      systemd.services.media-branding = lib.mkIf adminOn {
        description = "Greenhouse: Jellyfin server name, Custom CSS, login disclaimer";
        after = ["jellyfin-api.service" "media-server-setup.service"];
        wants = ["jellyfin-api.service"];
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript brandingConfig];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          ExecStart = "${lib.getExe setupScript} branding --config ${brandingConfig}";
        };
      };
    };
  };
}
