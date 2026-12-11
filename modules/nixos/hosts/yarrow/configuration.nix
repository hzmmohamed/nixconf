{
  inputs,
  self,
  ...
}: {
  flake.nixosConfigurations.yarrow = inputs.nixpkgs.lib.nixosSystem {
    modules = [
      self.nixosModules.hostYarrow
    ];
  };

  # yarrow: always-on Hetzner Cloud VPS, the VPN exit
  # (docs/plans/2026-12-11-vpn-exit-design.md). WireGuard + NAT for butternut's
  # torrent namespace (Nixarr), Tailscale exit node for the phone and laptops.
  # Internet-facing: only WireGuard (and forwarded peer ports, none by default)
  # are open publicly; sshd (7654) is reachable over the tailnet only, and the
  # tailnet policy (tag:connector) lets it reach nothing at home.
  # Installed with nixos-anywhere, then `just deploy yarrow` (builds on the box).
  flake.nixosModules.hostYarrow = {lib, ...}: {
    imports = [
      self.nixosModules.base
      self.nixosModules.general

      self.nixosModules.sops
      self.nixosModules.openssh
      self.nixosModules.tailscale
      self.nixosModules.doas

      self.nixosModules.vpn-exit

      inputs.disko.nixosModules.disko
      self.diskoConfigurations.hostYarrow
    ];

    networking.hostName = "yarrow";

    boot.loader.grub = {
      enable = true;
      efiSupport = true;
      efiInstallAsRemovable = true;
      configurationLimit = 5;
      # devices: set by disko from the EF02 partition.
    };

    # Hetzner gives IPv4 by DHCP and IPv6 by RA on the public NIC.
    networking.useNetworkd = true;
    networking.useDHCP = lib.mkDefault true;

    # Per-host sops key: the SSH host key only (pre-generated and passed with
    # nixos-anywhere --extra-files; its age recipient is &yarrow in .sops.yaml).
    # The primary age key never lands on this box.
    sops.age = {
      keyFile = lib.mkForce null;
      sshKeyPaths = ["/etc/ssh/ssh_host_ed25519_key"];
    };

    # One-time tag:connector key, placed at install, deleted after the first
    # login. Neither the shared key nor the OAuth client comes near this box.
    preferences.tailscale.authKeyFile = "/var/lib/tailscale-bootstrap/authkey";

    preferences.vpn-exit.peers = [
      {
        # Nixarr's VPN namespace on butternut; its wg-quick .conf is
        # secrets/butternut/media-vpn.yaml (key wg_conf).
        name = "butternut-media";
        publicKey = null; # TODO(user): `wg pubkey` of butternut-media (runbook §9.4)
        ip4 = "10.77.0.2";
        ip6 = "fd77::2";
        # No seeding (media-server design); [51413] = Transmission's peer port.
        forwardPorts = [];
      }
    ];

    nix.gc = {
      automatic = true;
      dates = "weekly";
      options = "--delete-older-than 14d";
    };

    services.journald.settings.Journal = {
      SystemMaxUse = "500M";
      MaxRetentionSec = "1month";
    };

    time.timeZone = "UTC";

    system.stateVersion = "26.11";
  };
}
