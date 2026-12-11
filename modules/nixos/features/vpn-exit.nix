{...}: {
  # VPN exit: a WireGuard server with NAT (wg-quick clients, e.g. butternut's
  # Nixarr torrent namespace) and a Tailscale exit node for everything else.
  # docs/plans/2026-12-11-vpn-exit-design.md.
  #
  # Owns its secret, firewall port and NAT. Server key: secrets/<host>/wireguard.yaml,
  # key `wireguard_private_key` (`wg genkey`); while it is missing, wg0 is left
  # out with a warning so the host still evaluates. Peers' PUBLIC keys live here
  # (committed); a peer with publicKey = null is left out with a warning.
  flake.nixosModules.vpn-exit = {
    config,
    lib,
    ...
  }: let
    cfg = config.preferences.vpn-exit;
    host = config.networking.hostName;
    keyFile = ../../.. + "/secrets/${host}/wireguard.yaml";
    haveKey = builtins.pathExists keyFile;
    peers = lib.filter (p: p.publicKey != null) cfg.peers;
    missing = lib.filter (p: p.publicKey == null) cfg.peers;
  in {
    options.preferences.vpn-exit = {
      externalInterface = lib.mkOption {
        type = lib.types.str;
        default = "enp1s0";
        description = "Public NIC that clients' traffic is masqueraded out of.";
      };
      port = lib.mkOption {
        type = lib.types.port;
        default = 51820;
        description = "WireGuard UDP listen port (the clients' Endpoint port).";
      };
      address4 = lib.mkOption {
        type = lib.types.str;
        default = "10.77.0.1/24";
        description = "Server address on wg0 (IPv4).";
      };
      subnet4 = lib.mkOption {
        type = lib.types.str;
        default = "10.77.0.0/24";
        description = "Tunnel IPv4 subnet, masqueraded on the way out.";
      };
      address6 = lib.mkOption {
        type = lib.types.str;
        default = "fd77::1/64";
        description = "Server address on wg0 (IPv6, ULA).";
      };
      subnet6 = lib.mkOption {
        type = lib.types.str;
        default = "fd77::/64";
        description = "Tunnel IPv6 subnet, masqueraded (NAT66) on the way out.";
      };
      peers = lib.mkOption {
        default = [];
        description = "WireGuard clients.";
        type = lib.types.listOf (lib.types.submodule {
          options = {
            name = lib.mkOption {
              type = lib.types.str;
              description = "Label (wg0 peer name, warnings).";
            };
            publicKey = lib.mkOption {
              type = lib.types.nullOr lib.types.str;
              default = null;
              description = "The client's PUBLIC key (`wg pubkey`); null = not enrolled yet.";
            };
            ip4 = lib.mkOption {
              type = lib.types.str;
              description = "The client's tunnel IPv4 (its `Address`), without prefix.";
            };
            ip6 = lib.mkOption {
              type = lib.types.str;
              description = "The client's tunnel IPv6 (its `Address`), without prefix.";
            };
            forwardPorts = lib.mkOption {
              type = lib.types.listOf lib.types.port;
              default = [];
              example = [51413];
              description = ''
                Public ports DNATed (TCP + UDP, IPv4) to this client, e.g. a
                torrent peer port. Also open them in infra/hetzner (forward_ports).
              '';
            };
          };
        });
      };
      tailscaleExitNode = lib.mkOption {
        type = lib.types.bool;
        default = true;
        description = "Advertise this host as a Tailscale exit node.";
      };
    };

    config = lib.mkMerge [
      {
        warnings =
          lib.optional (!haveKey)
          "vpn-exit: secrets/${host}/wireguard.yaml (key wireguard_private_key) is missing or not git-added; wg0 is left out."
          ++ map (p: "vpn-exit: peer ${p.name} has no publicKey yet; left out.") missing;

        networking.nat = {
          enable = true;
          enableIPv6 = true;
          inherit (cfg) externalInterface;
          internalInterfaces = ["wg0"];
          internalIPs = [cfg.subnet4];
          internalIPv6s = [cfg.subnet6];
          forwardPorts = lib.concatMap (p:
            lib.concatMap (port:
              map (proto: {
                sourcePort = port;
                destination = "${p.ip4}:${toString port}";
                inherit proto;
              }) ["tcp" "udp"])
            p.forwardPorts)
          peers;
        };

        networking.firewall.allowedUDPPorts = [cfg.port];
      }

      (lib.mkIf haveKey {
        sops.secrets."wireguard_private_key".sopsFile = keyFile;

        networking.wireguard.interfaces.wg0 = {
          ips = [cfg.address4 cfg.address6];
          listenPort = cfg.port;
          privateKeyFile = config.sops.secrets."wireguard_private_key".path;
          peers =
            map (p: {
              inherit (p) name publicKey;
              allowedIPs = ["${p.ip4}/32" "${p.ip6}/128"];
            })
            peers;
        };
      })

      (lib.mkIf cfg.tailscaleExitNode {
        # "server" enables forwarding; set flags re-apply on every start.
        services.tailscale.useRoutingFeatures = "server";
        services.tailscale.extraSetFlags = ["--advertise-exit-node"];
      })
    ];
  };
}
