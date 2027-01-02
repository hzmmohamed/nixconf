{...}: {
  # System-level Wi-Fi profiles (NetworkManager ensureProfiles, written to
  # /run/NetworkManager/system-connections): available at boot, before any
  # login, with no user secret agent — needed for headless butternut.
  #
  #   profile  priority  trusted*  secret (sops, env-file format)
  #   meadow   30        yes       secrets/shared/wifi.yaml          key wifi_env:
  #            (home; metered: the household quota data-usage tracks)
  #                                  WIFI_HOME_PSK=...  (historical name)
  #   orchard  25        yes       secrets/shared/wifi-orchard.yaml  key wifi_orchard_env:
  #            (the other home; metered, its own quota; its router's SSID is
  #            literally "home")
  #                                  WIFI_ORCHARD_PSK=...
  #   office   20        no        secrets/shared/wifi-office.yaml   key wifi_office_env:
  #                                  WIFI_OFFICE_SSID=...  WIFI_OFFICE_PSK=...
  #   hotspot  10        no        secrets/shared/wifi-hotspot.yaml  key wifi_hotspot_env:
  #                                  WIFI_HOTSPOT_SSID=...  WIFI_HOTSPOT_PSK=...
  #   (* trusted-networks: LAN service ports open on that connection)
  #
  # The two homes are named after plants, never after the real place: the
  # connection id is shown to every agent session (agent-net, "Network:"
  # line), so a neighbourhood name would be location data sent to a
  # commercial model. This is a public repo too.
  #
  # The hotspot is untrusted (friends join it): no LAN service ports, no mDNS.
  # Phone ↔ laptop traffic stays on the tailnet, direct over the hotspot LAN
  # (docs/tailscale-policy.hujson). key-mgmt `wpa-psk` (the default) joins
  # WPA2 and WPA2/WPA3-transition hotspots; a WPA3-only one needs `sae`.
  #
  # NM picks the highest-priority VISIBLE known network, so at home/office the
  # phone's mobile data is never used just because the hotspot is on. orchard,
  # office and hotspot are opt-in per host (`preferences.wifi.<p>.enable`) and also
  # need their secret file: enabled without it → a warning, profile skipped
  # (eval keeps passing). Create with `sops secrets/shared/wifi-hotspot.yaml`,
  # then `git add` it.
  #
  # The module keeps its historical name; it now owns every Wi-Fi profile.
  flake.nixosModules.wifi-home = {
    config,
    lib,
    ...
  }: let
    cfg = config.preferences.wifi;
    secretsDir = ../../../secrets/shared;

    optional = name: file: let
      c = cfg.${name};
      present = builtins.pathExists file;
    in {
      inherit c file;
      on = c.enable && present;
      missing = c.enable && !present;
    };
    orchard = optional "orchard" (secretsDir + "/wifi-orchard.yaml");
    office = optional "office" (secretsDir + "/wifi-office.yaml");
    hotspot = optional "hotspot" (secretsDir + "/wifi-hotspot.yaml");

    keyMgmtOpt = lib.mkOption {
      type = lib.types.enum ["wpa-psk" "sae"];
      default = "wpa-psk";
      description = "`wpa-psk` (WPA2 / WPA2+WPA3 transition) or `sae` (WPA3-only).";
    };

    wifiProfile = {
      id,
      ssid,
      psk,
      priority,
      autoconnect ? true,
      keyMgmt ? "wpa-psk",
      extra ? {},
    }:
      lib.recursiveUpdate {
        connection = {
          inherit id autoconnect;
          type = "wifi";
          autoconnect-priority = priority;
        };
        wifi = {
          inherit ssid;
          mode = "infrastructure";
        };
        wifi-security = {
          key-mgmt = keyMgmt;
          inherit psk;
        };
      }
      extra;
  in {
    options.preferences.wifi = {
      meadow.metered = lib.mkOption {
        type = lib.types.bool;
        default = true;
        description = ''
          Mark the meadow profile metered: the household Wi-Fi has a monthly
          quota, so `agent-net`, `nx` and apps that honour NetworkManager's
          metered flag back off there too.
        '';
      };

      meadow.ssid = lib.mkOption {
        type = lib.types.str;
        default = "WE_93CBE9";
        description = "SSID of the meadow network (PSK: WIFI_HOME_PSK in secrets/shared/wifi.yaml).";
      };

      orchard = {
        enable = lib.mkEnableOption "the `orchard` Wi-Fi profile, the other home (secrets/shared/wifi-orchard.yaml)";
        ssid = lib.mkOption {
          type = lib.types.str;
          default = "home";
          description = "SSID of the orchard network (PSK: WIFI_ORCHARD_PSK in secrets/shared/wifi-orchard.yaml).";
        };
        metered = lib.mkOption {
          type = lib.types.bool;
          default = true;
          description = "Mark the orchard profile metered (it has its own monthly quota).";
        };
        keyMgmt = keyMgmtOpt;
      };

      office = {
        enable = lib.mkEnableOption "the office Wi-Fi profile (secrets/shared/wifi-office.yaml)";
        keyMgmt = keyMgmtOpt;
      };

      hotspot = {
        enable = lib.mkEnableOption "the phone-hotspot Wi-Fi profile (secrets/shared/wifi-hotspot.yaml)";
        autoconnect = lib.mkOption {
          type = lib.types.bool;
          default = true;
          description = "Join the hotspot automatically when no higher-priority network is visible.";
        };
        keyMgmt = keyMgmtOpt;
      };
    };

    config = {
      # Both homes are trusted (LAN service ports open; trusted-networks.nix).
      preferences.trustedNetworks.connections = ["meadow"] ++ lib.optional orchard.on "orchard";

      warnings =
        lib.optional orchard.missing "preferences.wifi.orchard.enable: secrets/shared/wifi-orchard.yaml (key wifi_orchard_env) is missing or not git-added; orchard profile skipped."
        ++ lib.optional office.missing "preferences.wifi.office.enable: secrets/shared/wifi-office.yaml (key wifi_office_env) is missing or not git-added; office profile skipped."
        ++ lib.optional hotspot.missing "preferences.wifi.hotspot.enable: secrets/shared/wifi-hotspot.yaml (key wifi_hotspot_env) is missing or not git-added; hotspot profile skipped.";

      sops.secrets =
        {
          "wifi_env".sopsFile = secretsDir + "/wifi.yaml";
        }
        // lib.optionalAttrs orchard.on {"wifi_orchard_env".sopsFile = orchard.file;}
        // lib.optionalAttrs office.on {"wifi_office_env".sopsFile = office.file;}
        // lib.optionalAttrs hotspot.on {"wifi_hotspot_env".sopsFile = hotspot.file;};

      networking.networkmanager.ensureProfiles = {
        environmentFiles =
          [config.sops.secrets."wifi_env".path]
          ++ lib.optional orchard.on config.sops.secrets."wifi_orchard_env".path
          ++ lib.optional office.on config.sops.secrets."wifi_office_env".path
          ++ lib.optional hotspot.on config.sops.secrets."wifi_hotspot_env".path;

        profiles =
          {
            meadow = wifiProfile {
              id = "meadow";
              inherit (cfg.meadow) ssid;
              psk = "$WIFI_HOME_PSK";
              priority = 30;
              extra = lib.optionalAttrs cfg.meadow.metered {
                connection.metered = 1; # keyfile encoding of "yes"
              };
            };
          }
          // lib.optionalAttrs orchard.on {
            orchard = wifiProfile {
              id = "orchard";
              inherit (cfg.orchard) ssid keyMgmt;
              psk = "$WIFI_ORCHARD_PSK";
              priority = 25;
              extra = lib.optionalAttrs cfg.orchard.metered {
                connection.metered = 1; # keyfile encoding of "yes"
              };
            };
          }
          // lib.optionalAttrs office.on {
            office = wifiProfile {
              id = "office";
              ssid = "$WIFI_OFFICE_SSID";
              psk = "$WIFI_OFFICE_PSK";
              priority = 20;
              inherit (cfg.office) keyMgmt;
            };
          }
          // lib.optionalAttrs hotspot.on {
            hotspot = wifiProfile {
              id = "hotspot";
              ssid = "$WIFI_HOTSPOT_SSID";
              psk = "$WIFI_HOTSPOT_PSK";
              priority = 10;
              inherit (cfg.hotspot) autoconnect keyMgmt;
              extra = {
                # Mobile data: apps that honour it (GNOME, some sync tools) back off.
                connection.metered = 1; # keyfile encoding of "yes"
                # Shows up by name in the phone's hotspot client list: the
                # fallback for finding a headless laptop's IP.
                # An [ipv4] section needs its method, or NetworkManager
                # rejects the whole profile ("ipv4.method: property is missing").
                ipv4.method = "auto";
                ipv4.dhcp-send-hostname = 1; # ternary in keyfiles: 1 = yes
              };
            };
          };
      };
    };
  };
}
