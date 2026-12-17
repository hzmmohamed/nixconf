{self, ...}: {
  # Café-safe firewall: LAN-facing service ports (KDE Connect, spotifyd,
  # Syncthing, Reticulum, mDNS, sshd) are NOT opened globally. Features add
  # them to `preferences.trustedNetworks.allowed*` and they are accepted only on
  #
  #   - tailscale0           (already a trusted interface, tailscale.nix)
  #   - `interfaces`         static list, e.g. butternut's cable port eno2
  #   - trusted connections  a NetworkManager connection whose id is in
  #                          `connections` (home, cable, …): an NM
  #                          dispatcher hook marks its interface as trusted
  #                          while it is up
  #   - gateway connections  a connection in `gatewayConnections` (the wired
  #                          `lan` DHCP profile): trusted only while its IPv4
  #                          gateway is one of `gateways` (IP + MAC, i.e. the
  #                          home router), checked on up and on every DHCP
  #                          renewal. NM can't tell wired networks apart, the
  #                          router's MAC can. Unknown gateway → untrusted, and
  #                          the journal says which MAC it saw
  #                          (`journalctl -t trusted-networks`).
  #
  # On any other Wi-Fi (café, office, the phone hotspot, an imperative
  # profile) those ports stay closed. The hotspot is untrusted because friends
  # join it: the phone reaches the laptops' services over the tailnet, which
  # goes direct over the hotspot LAN (docs/tailscale-policy.hujson,
  # docs/plans/2026-11-22-hotspot-mode-design.md). Stationary servers set `everywhere = true` and get plain global
  # ports instead.
  #
  # Mechanism (iptables backend, the repo default): the firewall jumps from
  # `nixos-fw` to our own chain `nixos-fw-trusted`, rebuilt by
  # `trusted-networks-apply` from the state directory /run/trusted-networks
  # (one file per trusted interface, written by the dispatcher). Rebuilt on
  # every firewall (re)start too, so `nixos-rebuild switch` keeps the state.
  # Our chain jumps to ACCEPT directly, never to nixos-fw-accept: a reference
  # to a nixos-fw-* chain would make the firewall's own restart fail.
  #
  # Why not firewalld zones: it fights the NixOS firewall module. Why not an
  # extra nftables table: an `accept` there does not override the drop in
  # nixos-fw (every base chain on a hook is evaluated).
  #
  # Trust is by connection id, not SSID: a declarative profile carries the PSK,
  # so an evil twin without it can't associate. Delete imperative duplicates
  # of trusted networks (e.g. a `WE_93CBE9` profile next to `meadow`): they would
  # come up untrusted.
  #
  # Zones: a middle ground for one feature's ports. `zones.<name>` opens only
  # its own ports on its own `connections` (e.g. KDE Connect on the office
  # Wi-Fi and the phone hotspot, where sshd and Syncthing stay closed), on
  # top of everywhere the trusted ports are open. A zone with `runtime =
  # true` also takes networks the user allows on the spot:
  #
  #   systemctl start trusted-networks-grant@<zone>:allow:<connection uuid>
  #   systemctl start trusted-networks-grant@<zone>:revoke:<connection uuid>
  #
  # (polkit: the primary user, own password for allow, none for revoke).
  # Grants are by NM connection UUID, WPA-protected Wi-Fi only (an open
  # network or a wired one can be anybody's), and persist in
  # /var/lib/trusted-networks/<zone>/<uuid>. Live state per interface:
  # /run/trusted-zones/<zone>/<iface>.
  #
  # Debug: `cat /run/trusted-networks/*; doas iptables -S nixos-fw-trusted`.
  flake.nixosModules.trusted-networks = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.trustedNetworks;
    ipt = config.networking.firewall.package;
    stateDir = "/run/trusted-networks";
    chain = "nixos-fw-trusted";

    portType = lib.types.listOf lib.types.port;
    rangeType = lib.types.listOf (lib.types.submodule {
      options = {
        from = lib.mkOption {type = lib.types.port;};
        to = lib.mkOption {type = lib.types.port;};
      };
    });

    rangeStr = r: "${toString r.from}:${toString r.to}";
    rulesOf = c:
      lib.unique (
        map (p: "-p tcp --dport ${toString p}") c.allowedTCPPorts
        ++ map (r: "-p tcp --dport ${rangeStr r}") c.allowedTCPPortRanges
        ++ map (p: "-p udp --dport ${toString p}") c.allowedUDPPorts
        ++ map (r: "-p udp --dport ${rangeStr r}") c.allowedUDPPortRanges
      );
    rules = rulesOf cfg;

    zonesDir = "/run/trusted-zones";
    grantsDir = "/var/lib/trusted-networks";
    inherit (cfg) zones;
    runtimeZones = lib.attrNames (lib.filterAttrs (_: z: z.runtime) zones);
    # A trusted interface gets every zone's ports too.
    allRules = lib.unique (rules ++ lib.concatMap rulesOf (lib.attrValues zones));
    words = l: lib.concatMapStringsSep " " lib.escapeShellArg l;
    portKeys = ["allowedTCPPorts" "allowedUDPPorts" "allowedTCPPortRanges" "allowedUDPPortRanges"];
    mergePorts = cs: lib.genAttrs portKeys (k: lib.concatMap (c: c.${k}) cs);

    apply = pkgs.writeShellApplication {
      name = "trusted-networks-apply";
      runtimeInputs = [ipt pkgs.util-linux pkgs.coreutils];
      text = ''
        exec 9>${stateDir}.lock
        flock 9
        # Firewall not up yet: its start script calls us once the chain exists.
        iptables -w -n -L ${chain} >/dev/null 2>&1 || exit 0
        for cmd in iptables ip6tables; do
          "$cmd" -w -F ${chain} || continue
          for f in ${stateDir}/*; do
            [ -e "$f" ] || continue
            iface=''${f##*/}
            : "$iface"
            ${lib.concatMapStringsSep "\n" (r: ''"$cmd" -w -A ${chain} -i "$iface" ${r} -j ACCEPT'') allRules}
          done
          ${lib.concatStrings (lib.mapAttrsToList (name: z: ''
            for f in ${zonesDir}/${name}/*; do
              [ -e "$f" ] || continue
              iface=''${f##*/}
              ${lib.concatMapStringsSep "\n" (r: ''"$cmd" -w -A ${chain} -i "$iface" ${r} -j ACCEPT'') (rulesOf z)}
            done
          '')
          zones)}
        done
      '';
    };

    knownGateways = lib.filter (g: g.mac != null) cfg.gateways;
    ip = "${pkgs.iproute2}/bin/ip";

    # Exit 0 when $1's IPv4 gateway is a known one. The neighbour entry may
    # not exist yet right after DHCP: one ping fills it.
    gatewayCheck = pkgs.writeShellScript "trusted-networks-gateway" ''
      iface=$1
      gw=''${IP4_GATEWAY:-$(${ip} -4 route show default dev "$iface" | ${pkgs.gawk}/bin/awk '{ print $3; exit }')}
      [ -n "$gw" ] || exit 1
      mac() {
        ${ip} neigh show "$gw" dev "$iface" \
          | ${pkgs.gawk}/bin/awk '{ for (i = 1; i < NF; i++) if ($i == "lladdr") { print tolower($(i + 1)); exit } }'
      }
      m=$(mac)
      if [ -z "$m" ]; then
        ${pkgs.iputils}/bin/ping -c1 -W1 -I "$iface" "$gw" >/dev/null 2>&1 || true
        m=$(mac)
      fi
      case "$gw $m" in
        ${lib.concatMapStringsSep "|" (g: lib.escapeShellArg "${g.ip} ${lib.toLower g.mac}") knownGateways}${lib.optionalString (knownGateways == []) "\"\""}) echo "$gw $m"; exit 0 ;;
      esac
      ${pkgs.util-linux}/bin/logger -t trusted-networks \
        "$CONNECTION_ID on $iface: gateway $gw (MAC ''${m:-unknown}) is not a trusted gateway; untrusted"
      exit 1
    '';

    dispatcher = pkgs.writeShellScript "trusted-networks-dispatcher" ''
      iface=$1
      action=$2
      [ -n "$iface" ] || exit 0
      ${pkgs.coreutils}/bin/mkdir -p ${stateDir}
      case "$action" in
        up | reapply | dhcp4-change)
          case " ${lib.concatMapStringsSep " " lib.escapeShellArg cfg.connections} " in
            *" $CONNECTION_ID "*) echo "$CONNECTION_ID" > ${stateDir}/"$iface" ;;
            *)
              case " ${lib.concatMapStringsSep " " lib.escapeShellArg cfg.gatewayConnections} " in
                *" $CONNECTION_ID "*)
                  if via=$(${gatewayCheck} "$iface"); then
                    echo "$CONNECTION_ID via $via" > ${stateDir}/"$iface"
                  else
                    ${pkgs.coreutils}/bin/rm -f ${stateDir}/"$iface"
                  fi
                  ;;
                *) ${pkgs.coreutils}/bin/rm -f ${stateDir}/"$iface" ;;
              esac
              ;;
          esac
          ;;
        down | pre-down) ${pkgs.coreutils}/bin/rm -f ${stateDir}/"$iface" ;;
        *) exit 0 ;;
      esac
      ${lib.concatStrings (lib.mapAttrsToList (name: z: ''
          ${pkgs.coreutils}/bin/mkdir -p ${zonesDir}/${name}
          case "$action" in
            up | reapply | dhcp4-change)
              case " ${words z.connections} " in
                *" $CONNECTION_ID "*) echo "$CONNECTION_ID" > ${zonesDir}/${name}/"$iface" ;;
                *)
                  if ${lib.boolToString z.runtime} && [ -n "''${CONNECTION_UUID:-}" ] && [ -e ${grantsDir}/${name}/"$CONNECTION_UUID" ]; then
                    echo "$CONNECTION_ID (allowed here)" > ${zonesDir}/${name}/"$iface"
                  else
                    ${pkgs.coreutils}/bin/rm -f ${zonesDir}/${name}/"$iface"
                  fi
                  ;;
              esac
              ;;
            *) ${pkgs.coreutils}/bin/rm -f ${zonesDir}/${name}/"$iface" ;;
          esac
        '')
        zones)}
      ${lib.getExe apply}
    '';

    # Root half of a runtime grant (trusted-networks-grant@<zone>:<op>:<uuid>).
    # Re-checks everything the user-side command checked: polkit only lets
    # the user start the unit, this decides what it may do.
    grant = pkgs.writeShellApplication {
      name = "trusted-networks-grant";
      runtimeInputs = [config.networking.networkmanager.package pkgs.coreutils pkgs.util-linux];
      text = ''
        IFS=: read -r zone op uuid <<<"$1"
        fail() { logger -t trusted-networks "grant $1 refused: $2"; echo "$2" >&2; exit 1; }
        runtime_zones=" ${words runtimeZones} "
        case "$runtime_zones" in *" $zone "*) ;; *) fail "$1" "zone '$zone' takes no runtime grants" ;; esac
        case "$op" in allow | revoke) ;; *) fail "$1" "unknown operation '$op'" ;; esac
        [[ $uuid =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || fail "$1" "not a connection UUID"
        grant=${grantsDir}/$zone/$uuid
        mkdir -p ${grantsDir}/"$zone"

        if [ "$op" = allow ]; then
          id=$(nmcli -g connection.id connection show uuid "$uuid" 2>/dev/null) || fail "$1" "no such connection"
          [ "$(nmcli -g connection.type connection show uuid "$uuid")" = 802-11-wireless ] \
            || fail "$1" "only Wi-Fi connections can be allowed (a wired profile matches any network)"
          case "$(nmcli -g 802-11-wireless-security.key-mgmt connection show uuid "$uuid")" in
            wpa-psk | sae | wpa-eap | wpa-eap-suite-b-192) ;;
            *) fail "$1" "'$id' is not WPA-protected: anyone could pose as it" ;;
          esac
          printf '%s\n' "$id" >"$grant"
          logger -t trusted-networks "zone $zone: allowed '$id' ($uuid)"
        else
          id=$(cat "$grant" 2>/dev/null || echo "$uuid")
          ${pkgs.coreutils}/bin/rm -f "$grant"
          logger -t trusted-networks "zone $zone: revoked '$id' ($uuid)"
        fi

        # Apply to the interfaces the connection is up on right now: replay
        # the dispatcher for them (it decides from the grant file).
        devs=$(nmcli -g GENERAL.DEVICES connection show uuid "$uuid" 2>/dev/null || true)
        for dev in ''${devs//,/ }; do
          CONNECTION_ID=$(nmcli -g connection.id connection show uuid "$uuid") CONNECTION_UUID=$uuid \
            ${dispatcher} "$dev" reapply
        done
      '';
    };
  in {
    options.preferences.trustedNetworks = {
      everywhere = lib.mkOption {
        type = lib.types.bool;
        default = false;
        description = ''
          Open the trusted ports on every interface (stationary servers that
          never leave home: maple, peacelily). Laptops keep this off.
        '';
      };

      connections = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [];
        description = ''
          NetworkManager connection ids treated as trusted. wifi-home adds
          the homes (`meadow`, `orchard`), cable-link its own profiles. The office and
          hotspot profiles are deliberately NOT trusted (`zones` opens single
          features there, e.g. KDE Connect).
        '';
      };

      interfaces = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [];
        example = ["eno2"];
        description = ''
          Interfaces that are always trusted, whatever they are plugged into.
          Prefer `connections`/`gatewayConnections` for ports that also see
          foreign networks.
        '';
      };

      gatewayConnections = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [];
        example = ["lan"];
        description = ''
          NetworkManager connection ids trusted only while their IPv4 gateway
          is in `gateways` (DHCP profiles that match any wired network).
        '';
      };

      gateways = lib.mkOption {
        type = lib.types.listOf (lib.types.submodule {
          options = {
            ip = lib.mkOption {
              type = lib.types.str;
              description = "Gateway IPv4 address.";
            };
            mac = lib.mkOption {
              type = lib.types.nullOr lib.types.str;
              description = "Gateway MAC (`ip neigh show <ip>`); `null` = not known yet, never trusted.";
            };
          };
        });
        default = [
          {
            ip = self.networks.home.gateway;
            mac = self.networks.home.gatewayMac;
          }
        ];
        defaultText = lib.literalMD "the home router from `self.networks.home` (modules/hosts-registry.nix)";
        description = "Gateways behind which `gatewayConnections` count as trusted.";
      };

      zones = lib.mkOption {
        default = {};
        description = ''
          Per-feature middle ground: each zone opens only its own ports, on
          its own `connections` (and runtime grants), besides everywhere the
          trusted ports are open.
        '';
        type = lib.types.attrsOf (lib.types.submodule {
          options = {
            connections = lib.mkOption {
              type = lib.types.listOf lib.types.str;
              default = [];
              description = "NetworkManager connection ids on which this zone's ports are open.";
            };
            runtime = lib.mkOption {
              type = lib.types.bool;
              default = false;
              description = "Let the primary user allow more Wi-Fi networks at runtime (trusted-networks-grant@).";
            };
            allowedTCPPorts = lib.mkOption {
              type = portType;
              default = [];
            };
            allowedUDPPorts = lib.mkOption {
              type = portType;
              default = [];
            };
            allowedTCPPortRanges = lib.mkOption {
              type = rangeType;
              default = [];
            };
            allowedUDPPortRanges = lib.mkOption {
              type = rangeType;
              default = [];
            };
          };
        });
      };

      allowedTCPPorts = lib.mkOption {
        type = portType;
        default = [];
      };
      allowedUDPPorts = lib.mkOption {
        type = portType;
        default = [];
      };
      allowedTCPPortRanges = lib.mkOption {
        type = rangeType;
        default = [];
      };
      allowedUDPPortRanges = lib.mkOption {
        type = rangeType;
        default = [];
      };
    };

    config = let
      # Servers (`everywhere`) and static interfaces: the zones' ports too.
      ports = mergePorts ([cfg] ++ lib.attrValues zones);
    in
      lib.mkMerge [
        (lib.mkIf cfg.everywhere {networking.firewall = ports;})

        (lib.mkIf (!cfg.everywhere) {
          assertions = [
            {
              assertion = !config.networking.nftables.enable;
              message = "trusted-networks: only the iptables firewall backend is implemented (set preferences.trustedNetworks.everywhere or port it).";
            }
          ];

          networking.firewall.interfaces = lib.genAttrs cfg.interfaces (_: ports);

          networking.firewall.extraCommands = ''
            ip46tables -N ${chain} 2>/dev/null || true
            ip46tables -A nixos-fw -j ${chain}
            ${lib.getExe apply} || echo "trusted-networks-apply failed" >&2
          '';
          networking.firewall.extraStopCommands = ''
            ip46tables -F ${chain} 2>/dev/null || true
          '';

          # Exists from boot, so readers (the bar's watcher) can inotify it.
          systemd.tmpfiles.rules =
            ["d ${stateDir} 0755 root root -"]
            ++ lib.mapAttrsToList (name: _: "d ${zonesDir}/${name} 0755 root root -") zones
            ++ map (name: "d ${grantsDir}/${name} 0755 root root -") runtimeZones;

          systemd.services."trusted-networks-grant@" = lib.mkIf (runtimeZones != []) {
            description = "trusted-networks: runtime grant %i";
            serviceConfig = {
              Type = "oneshot";
              ExecStart = "${lib.getExe grant} %i";
            };
          };

          # The primary user may start grant units: allowing a network asks
          # for their own password, revoking needs nothing.
          security.polkit.extraConfig = lib.mkIf (runtimeZones != []) ''
            polkit.addRule(function(action, subject) {
              if (action.id != "org.freedesktop.systemd1.manage-units" ||
                  subject.user != "${config.preferences.user.name}" ||
                  action.lookup("verb") != "start") return polkit.Result.NOT_HANDLED;
              var m = /^trusted-networks-grant@([a-z0-9-]+):(allow|revoke):[0-9a-f-]{36}\.service$/.exec(action.lookup("unit") || "");
              if (!m) return polkit.Result.NOT_HANDLED;
              return m[2] == "allow" ? polkit.Result.AUTH_SELF_KEEP : polkit.Result.YES;
            });
          '';

          networking.networkmanager.dispatcherScripts = lib.mkIf config.networking.networkmanager.enable [
            {
              type = "basic";
              source = dispatcher;
            }
          ];

          environment.systemPackages = [apply];
        })
      ];
  };
}
