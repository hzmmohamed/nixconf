{
  flake.nixosModules.hostButternut = {
    # mDNS on eno2 only (the cable, or the home LAN). Not on Wi-Fi (wlo1):
    # UDP 5353 is open only on trusted networks (cable, home router, home
    # Wi-Fi), the hotspot and café/office Wi-Fi are not, and avahi would still
    # announce `butternut.local` there (lan-discovery.nix).
    preferences.lan-discovery.interfaces = ["eno2"];

    # Wi-Fi profiles beyond home (secrets: see features/wifi-home.nix). The
    # hotspot autoconnects (untrusted, metered): headless at a café,
    # butternut's agents need it.
    preferences.wifi = {
      orchard.enable = true;
      hotspot.enable = true;
      office.enable = true;
    };

    # The home ISP doesn't route to Cloudflare's 188.114.96.0/22 (connections
    # time out, 2026-12-11), and the arr apps' own servers resolve only there:
    # Radarr's and Lidarr's metadata (adding a movie fails, so Seerr requests fail),
    # Prowlarr's indexer definitions, the *.servarr.com update/notice feeds,
    # TheXEM. Cloudflare serves any proxied site on any of its addresses, so
    # pin these names to two that do route. Drop this when 188.114.96.x is
    # reachable again (curl -m5 --resolve api.radarr.video:443:188.114.96.6
    # https://api.radarr.video/).
    networking.hosts = let
      names = [
        "api.radarr.video"
        "radarr.servarr.com"
        "sonarr.servarr.com"
        "prowlarr.servarr.com"
        "lidarr.servarr.com"
        "api.lidarr.audio" # Lidarr's metadata (adding an artist)
        "indexers.prowlarr.com"
        "thexem.info"
        "movies-api.accel.li" # YTS's API (yts.* mirrors redirect here)
      ];
    in {
      "104.21.77.62" = names;
      "172.67.204.220" = names;
    };
  };
}
