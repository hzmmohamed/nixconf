{self, ...}: {
  # Wake-on-LAN for the home machines. Two halves, both from the hosts
  # registry (`mac` in modules/hosts-registry.nix):
  #
  #   target  preferences.wakeOnLan.target = true arms this host's wired NICs
  #           for magic packets (NetworkManager's ethernet.wake-on-lan default,
  #           re-applied whenever the connection comes up, so it holds through
  #           every shutdown). Also needs the firmware side: "Wake on LAN" /
  #           "Power On by PCI-E" on, "ErP/EuP Ready" off.
  #   sender  `wake <host>` on every host that imports this: a magic packet to
  #           the host's MAC as a LAN broadcast, then waits for its sshd over
  #           the tailnet. A powered-off machine has no tailscaled, so the
  #           packet must come from a box on the home LAN. A host that leaves
  #           home sets `preferences.wakeOnLan.relay` (e.g. hazel: butternut):
  #           `wake` then also asks the relay, over the tailnet, to send it, so
  #           the same command works at home and away. The phone (Moss's
  #           device sheet) asks butternut's POST /wake/<host>
  #           (features/data-usage/routes.py), which runs `wake -n`.
  flake.nixosModules.wake-on-lan = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.wakeOnLan;
    wakeable = lib.filterAttrs (_: h: (h.mac or null) != null) self.hosts;

    # The home LAN is a /24 behind the router (flake.networks.home).
    homeBroadcast = let
      o = lib.splitString "." self.networks.home.gateway;
    in "${lib.concatStringsSep "." (lib.take 3 o)}.255";

    hostCase = n: h: ''
      ${n}) mac=${lib.escapeShellArg h.mac}; port=${toString (h.sshPort or 22)} ;;
    '';

    wake = pkgs.writeShellApplication {
      name = "wake";
      runtimeInputs = with pkgs; [wakeonlan coreutils bash openssh];
      text = ''
        usage() {
          echo "usage: wake [-n] <host>   (-n: send only, don't wait for it to come up)" >&2
          echo "hosts: ${lib.concatStringsSep " " (lib.attrNames wakeable)}" >&2
          exit 2
        }
        wait_up=1
        if [ "''${1:-}" = -n ]; then wait_up=0; shift; fi
        host=''${1:-}
        [ -n "$host" ] || usage

        mac="" port=""
        case "$host" in
          ${lib.concatStrings (lib.mapAttrsToList hostCase wakeable)}
          *) ;;
        esac
        if [ -z "$mac" ]; then
          echo "wake: no MAC for '$host' in the hosts registry" >&2
          usage
        fi

        up() { timeout 2 bash -c "</dev/tcp/$host/$port" 2>/dev/null; }

        if up; then echo "$host is already up"; exit 0; fi

        # Both broadcasts: the subnet one leaves through the home-LAN
        # interface whatever the default route; the limited one covers a
        # LAN that is not the /24 we expect.
        wakeonlan -i ${homeBroadcast} "$mac" >/dev/null
        wakeonlan -i 255.255.255.255 "$mac" >/dev/null
        echo ">> magic packet sent to $host ($mac)"
        ${lib.optionalString (cfg.relay != null) ''
          # Away from home the local broadcast goes nowhere; the relay is on
          # the home LAN. Harmless at home (one more packet).
          if ssh -o BatchMode=yes -o ConnectTimeout=5 ${lib.escapeShellArg cfg.relay} wake -n "$host" >/dev/null; then
            echo ">> and via ${cfg.relay}"
          else
            echo "wake: relay ${cfg.relay} unreachable; only the local packet went out" >&2
          fi
        ''}

        [ "$wait_up" = 1 ] || exit 0
        for i in $(seq 1 90); do
          if up; then echo "$host is up after $((i * 2))s"; exit 0; fi
          sleep 2
        done
        echo "wake: $host not reachable after 3 min (not on this LAN? WoL off in its BIOS?)" >&2
        exit 1
      '';
    };
  in {
    options.preferences.wakeOnLan.relay = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      example = "butternut";
      description = "Always-on host on the home LAN that `wake` also asks (over SSH on the tailnet) to send the packet, for hosts that leave home.";
    };

    options.preferences.wakeOnLan.package = lib.mkOption {
      type = lib.types.package;
      default = wake;
      readOnly = true;
      description = "The `wake` command, for services that send the packet on someone's behalf.";
    };

    options.preferences.wakeOnLan.target = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Arm this host's wired NICs for Wake-on-LAN magic packets.";
    };

    config = lib.mkMerge [
      {environment.systemPackages = [wake];}

      (lib.mkIf cfg.target {
        assertions = [
          {
            assertion = config.networking.networkmanager.enable;
            message = "preferences.wakeOnLan.target arms WoL through NetworkManager.";
          }
        ];
        # 64 = NM_SETTING_WIRED_WAKE_ON_LAN_MAGIC; applies to every wired
        # connection that does not set its own value.
        networking.networkmanager.settings.connection."ethernet.wake-on-lan" = 64;
      })
    ];
  };
}
