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
# 720p) with `youtube.resolution` (the Concerts media profile), and a download cutoff date on each source so a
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
    setupScript = pkgs.writers.writePython3Bin "media-setup" {
      flakeIgnore = ["E501"];
    } (builtins.readFile ./media-server/media_setup.py);
    # Media profiles (media_setup.py `pinchflat`): these fields are Nix's
    # (put back on every deploy), the rest is the UI's. One per resolution;
    # each video/source picks one. Audio is always the best stream (yt-dlp
    # takes it apart from the video), so 720p keeps the same sound. The codec
    # (av01 video, opus audio: the smallest) is a global Pinchflat setting
    # with no API (Settings > Codec Options).
    profile = name: resolution: {
      inherit name;
      preferred_resolution = resolution;
      media_container = "mp4";
      # Moonfin's picture and the title/description.
      download_thumbnail = true;
      embed_thumbnail = true;
      download_metadata = true;
      embed_metadata = true;
      shorts_behaviour = "exclude";
      # Many concerts are recorded livestreams.
      livestream_behaviour = "include";
      output_path_template = "/{{ source_custom_name }}/{{ title }}.{{ ext }}";
    };
    pinchflatConfig = pkgs.writers.writeJSON "media-pinchflat.json" {
      pinchflat = {
        url = "http://127.0.0.1:${toString config.services.pinchflat.port}";
        profiles = [
          (profile "Concerts" yt.resolution)
          (profile "Concerts 720p" "720p")
        ];
      };
    };
    # Re-encodes what the TV can't play as is (VP9) to H.264, once, right
    # after Pinchflat's download (its lifecycle hook); also run by hand on
    # any file: `media-tv-compat FILE...` (media-server/tv_compat.py).
    tvCompatPy = pkgs.writers.writePython3Bin "media-tv-compat-py" {
      flakeIgnore = ["E501"];
    } (builtins.readFile ./media-server/tv_compat.py);
    tvCompat = pkgs.writeShellScriptBin "media-tv-compat" ''
      export TV_COMPAT_FFMPEG=${pkgs.jellyfin-ffmpeg}/bin/ffmpeg
      export TV_COMPAT_FFPROBE=${pkgs.jellyfin-ffmpeg}/bin/ffprobe
      export TV_COMPAT_NVENC=${
        if cfg.nvenc
        then "1"
        else "0"
      }
      exec ${lib.getExe tvCompatPy} "$@"
    '';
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
      resolution = lib.mkOption {
        type = lib.types.enum ["2160p" "1440p" "1080p" "720p" "480p"];
        default = "1080p";
        description = "The Concerts profile's resolution (\"Concerts 720p\" is the smaller one). YouTube's AV1 at 1080p: ~0.3-1 GB an hour for a concert.";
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

      environment.systemPackages = [tvCompat];

      systemd.services.pinchflat = {
        after = ["pinchflat-secret.service"];
        requires = ["pinchflat-secret.service"];
        # Group-writable files in the setgid library, like the arrs'.
        serviceConfig = {
          UMask = "0002";
          ReadWritePaths = [yt.library];
        };
      };

      # The media profiles through Pinchflat's API (open on loopback:
      # no Basic Auth is set, the tailnet is the boundary). Never fails.
      systemd.services.media-pinchflat-profile = {
        description = "Pinchflat: the Concerts media profiles";
        after = ["pinchflat.service"];
        wants = ["pinchflat.service"];
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript pinchflatConfig];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          ExecStart = "${lib.getExe setupScript} pinchflat --config ${pinchflatConfig}";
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
        # Pinchflat runs this after each event (args: event, media JSON).
        "d ${stateDir}/extras/user-scripts 0750 pinchflat media -"
        "L+ ${stateDir}/extras/user-scripts/lifecycle - - - - ${lib.getExe tvCompat}"
      ];
    };
  };
}
