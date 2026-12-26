# YouTube concerts: Pinchflat (services.pinchflat, the pinchflat-ngx fork) downloads the
# channels/playlists/videos picked in its web UI (BBC Proms, Berliner
# Philharmoniker, …) into <mediaDir>/library/youtube, Jellyfin's "YouTube
# Concerts" library (homevideos: titles and thumbnails from the files, no
# film lookup to mismatch). Part of the media-server feature, own file.
#
#   Pinchflat  8945  tailnet (tailscale0 is trusted), loopback; no LAN, never Funnel
#
# Quota (the home link is metered): every download goes through
# base-config.txt (yt-dlp `--max-filesize`); pick the resolution (1080p or
# 720p) in the media profile, and a download cutoff date on each source so a
# channel's back catalogue isn't fetched. Pinchflat skips YouTube's ads by
# downloading, which is against YouTube's terms; it breaks when YouTube
# changes and nixpkgs' yt-dlp hasn't caught up.
{...}: {
  flake.nixosModules.media-server = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.media-server;
    yt = cfg.youtube;
    stateDir = "/var/lib/pinchflat";
    secretsFile = "/run/pinchflat-secret/env";
    baseConfig = pkgs.writeText "pinchflat-base-config.txt" ''
      # Every Pinchflat download (media-server-youtube.nix): the quota cap.
      --max-filesize ${toString yt.maxFileGB}G
    '';
  in {
    options.preferences.media-server.youtube = {
      enable = lib.mkEnableOption "Pinchflat: YouTube videos into Jellyfin's YouTube Concerts library";
      library = lib.mkOption {
        type = lib.types.str;
        default = "${cfg.mediaDir}/library/youtube";
        description = "Pinchflat's MEDIA_PATH, Jellyfin's YouTube Concerts library.";
      };
      maxFileGB = lib.mkOption {
        type = lib.types.ints.positive;
        default = 4;
        description = "yt-dlp skips any video larger than this (GB), whatever the profile asks for.";
      };
    };

    config = lib.mkIf yt.enable {
      services.pinchflat = {
        enable = true;
        # nixpkgs marks pinchflat insecure (CVEs in its dependencies) and
        # points to this maintained fork.
        package = pkgs.pinchflat-ngx;
        mediaDir = yt.library;
        group = "media";
        # SECRET_KEY_BASE, generated on the host (below).
        inherit secretsFile;
        # One yt-dlp at a time per queue: gentler on YouTube's rate limits.
        extraConfig.YT_DLP_WORKER_CONCURRENCY = 1;
      };

      systemd.services.pinchflat = {
        after = ["pinchflat-secret.service"];
        requires = ["pinchflat-secret.service"];
        # Group-writable files in the setgid library, like the arrs'.
        serviceConfig = {
          UMask = "0002";
          ReadWritePaths = [yt.library];
        };
      };

      # Phoenix's SECRET_KEY_BASE (≥ 64 bytes), made once and kept.
      systemd.services.pinchflat-secret = {
        description = "Generate Pinchflat's SECRET_KEY_BASE";
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          UMask = "0077";
          RuntimeDirectory = "pinchflat-secret";
          RuntimeDirectoryPreserve = true;
          StateDirectory = "pinchflat-secret";
        };
        path = [pkgs.coreutils];
        script = ''
          key=/var/lib/pinchflat-secret/secret-key-base
          [ -s "$key" ] || tr -dc A-Za-z0-9 </dev/urandom | head -c 96 > "$key"
          echo "SECRET_KEY_BASE=$(cat "$key")" > ${secretsFile}
          chown pinchflat ${secretsFile}
        '';
      };

      systemd.tmpfiles.rules = [
        "d ${yt.library} 2775 root media -"
        "d ${stateDir}/extras 0750 pinchflat media -"
        "d ${stateDir}/extras/yt-dlp-configs 0750 pinchflat media -"
        "L+ ${stateDir}/extras/yt-dlp-configs/base-config.txt - - - - ${baseConfig}"
      ];
    };
  };
}
