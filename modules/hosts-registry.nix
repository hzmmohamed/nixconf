{config, ...}: let
  # User SSH keys (modules/ssh-keys.nix), referenced rather than copied.
  userKeys = config.flake.sshKeys;
in {
  # Single source of truth for the fleet's network identities. Consumed by
  # features/hosts-registry.nix (/etc/hosts, ssh client config, known_hosts),
  # features/syncthing.nix (device IDs + addresses), features/cable-link.nix
  # (cable addresses), features/tailscale.nix (tags) and lan-cache.
  #
  # Privacy (review open question 7): the tailnet domain and the 100.x
  # addresses are committed to this public repo. They are only routable from
  # inside the tailnet (CGNAT range, WireGuard-authenticated), and the names
  # already leak through CT logs once `tailscale cert` issues HTTPS certs. The
  # IPs ARE needed: they are the /etc/hosts fallback that keeps `ssh maple`
  # working while MagicDNS is off (`captive`, accept-dns=false) or broken.
  # Pin them in the admin console (Machines → … → Edit machine IPv4) so a
  # re-registration does not move them; otherwise /etc/hosts goes stale.
  #
  # Fields (all optional except where noted):
  #   tailnetName  MagicDNS label (default: the attribute name)
  #   ts4          tailnet IPv4 from `tailscale status` (read-only snapshot 2026-11-17)
  #   lan          home-LAN address (DHCP reservation on the WE router), null if none;
  #                gives /etc/hosts `<host>-lan` and a lan-cache URL
  #   mac          MAC of the wired NIC on the home LAN: `wake <host>` sends it a
  #                Wake-on-LAN magic packet (features/wake-on-lan.nix)
  #   cable        static address on the direct butternut <-> hazel cable (cable-link)
  #   cableShare   CIDR used by the `<host>-shares` fallback profile (NM shared mode)
  #   sshPort      sshd port; hosts without it get no ssh config (phone)
  #   hostKey      sshd ed25519 HOST key (/etc/ssh/ssh_host_ed25519_key.pub); enables
  #                programs.ssh.knownHosts + StrictHostKeyChecking for that host
  #   userKey      the user's ssh key living on that host (modules/ssh-keys.nix)
  #   syncthingId  Syncthing device ID
  #   roles        free-form, documentation + future generators; `photos` = the Immich
  #                host the Photos launcher opens (features/photos-client.nix); `media` =
  #                the Jellyfin host the Jellyfin launcher opens (features/media-client.nix)
  #   tags         Tailscale ACL tags (docs/tailscale-policy.hujson). Only advertised
  #                when the host logs in with the OAuth client (tailscale.nix)
  #   created      false for a host that does not exist yet: `fleet status` shows
  #                it as "not created" instead of probing it (default true)
  #   buildOnTarget  `deploy` builds on the host itself instead of locally + nix copy
  #                (cloud boxes: only derivations cross the uplink; butternut: hazel
  #                must not fill its small disk with butternut's closure)
  #   builderFor   hosts whose nix-daemon offloads builds to this one (features/
  #                nix-builder.nix): this host serves `nix-ssh` (nix.sshServe, ssh-ng,
  #                forced `nix-daemon --stdio`) for their `builderKey`s, they get it in
  #                nix.buildMachines. `deploy` from such a client builds other hosts'
  #                closures here too. builderMaxJobs / builderSpeedFactor tune it.
  #   builderKey   public half of this host's ROOT builder key (generated at activation
  #                in /root/.ssh/nix-builder_ed25519 when the host is in a `builderFor`;
  #                the switch prints it). null = not authorized yet: no offloading
  #   alwaysOn     the host is meant to be up at all times: the phone launcher (Moss)
  #                says "<host> down" when it is missing from the tailnet (default false;
  #                hosts that power off by design, laptops and cloud boxes stay false)
  #   services     what the phone links to (apps/phone/core/src/main/assets/fleet.json,
  #                `nix run .#phone-fleet`): [{ name; port; scheme ? "http"; path ? "/"; }],
  #                URL = <scheme>://<tailnetName>.<domain>[:port]<path> (443 omitted for https).
  #                Documentation for the phone only: the services' own modules own the ports.
  flake.tailnet.domain = "tail1a9f7c.ts.net";

  # The home LAN (WE router). A wired DHCP connection (cable-link `lan`) is
  # trusted only while its gateway is this IP *and* MAC (trusted-networks):
  # every WE customer has a 192.168.100.1. The MAC is not secret (any LAN
  # client sees it) but it is per device, so it is what identifies home.
  # TODO(user): on the home network (Wi-Fi or wired) run
  #   ip neigh show 192.168.100.1
  # and put the `lladdr` value here; until then `lan` stays untrusted.
  flake.networks.home = {
    gateway = "192.168.100.1";
    gatewayMac = null;
  };
  # The other home's router: butternut is also cabled into it (`lan` on eno2),
  # next to the trusted `orchard` Wi-Fi, so the TV can reach Jellyfin on either.
  flake.networks.orchard = {
    gateway = "192.168.1.1";
    gatewayMac = "9c:69:d1:33:d2:7d";
  };

  flake.hosts = {
    butternut = {
      ts4 = "100.105.41.75";
      lan = null; # TODO(user): reserve a DHCP address on the router, e.g. 192.168.100.3
      cable = "10.42.0.1";
      # butternut-shares keeps today's shared-mode address, so lan-cache and
      # butternut-cable also work in that mode.
      cableShare = "10.42.0.1/24";
      sshPort = 7654;
      hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPF8xUY7XvBEex4yjlcG51O8dhXiRFT+yp0LE393WD+J";
      userKey = userKeys.butternut or null;
      syncthingId = "MRJSBVI-MRVAT7V-WHLSZBC-5LX6KFD-VGCYP4E-W265N3K-B5URBIH-RPUTWQK";
      # media: Jellyfin + arr stack (features/media-server.nix), the server
      # the Jellyfin launcher opens (features/media-client.nix)
      roles = ["desktop" "agent-host" "cache" "builder" "media"];
      tags = [];
      alwaysOn = true;
      services = [
        # features/data-usage.nix routesPort; features/battery-notify.nix serve.port
        {
          name = "routes";
          port = 8193;
          path = "/routes";
        }
        {
          name = "battery";
          port = 7655;
          path = "/battery";
        }
        # features/ntfy.nix: agent "done / needs input" pushes (agent-notify
        # publishes here, hazel and the phone subscribe). Tailnet only.
        {
          name = "ntfy";
          port = 2586;
          path = "/agents";
        }
        # features/media-server.nix tailscaleServe.{jellyfin,seerr}
        {
          name = "jellyfin";
          port = 8446;
          scheme = "https";
        }
        {
          name = "seerr";
          port = 8447;
          scheme = "https";
        }
        # agent-t3code's tailscale serve (https 443 -> 127.0.0.1:3773): Moss
        # opens it from the "waiting" hint, agent-notify's Click header.
        {
          name = "t3";
          port = 443;
          scheme = "https";
        }
        # features/media-server.nix: the arr web UIs and Transmission, plain
        # http on the tailnet (tailscale0 is trusted), Nixarr's default ports.
        {
          name = "sonarr";
          port = 8989;
        }
        {
          name = "radarr";
          port = 7878;
        }
        {
          name = "lidarr";
          port = 8686;
        }
        {
          name = "prowlarr";
          port = 9696;
        }
        {
          name = "bazarr";
          port = 6767;
        }
        {
          name = "transmission";
          port = 9091;
          path = "/transmission/web/";
        }
      ];
      # Home build server: hazel offloads its builds here (nix.buildMachines),
      # and `deploy butternut` from hazel builds on butternut itself.
      builderFor = ["hazel"];
      builderMaxJobs = 8; # i7-12700H, 20 threads; each job may use every core
      builderSpeedFactor = 4;
      buildOnTarget = true;
    };

    hazel = {
      ts4 = "100.126.38.74";
      lan = null;
      cable = "10.42.0.2";
      # A different subnet from the link, so a half-flipped cable never has
      # two hosts claiming the same address.
      cableShare = "10.42.1.1/24";
      sshPort = 7654;
      hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIM3lWxkqUILLcdgkAwo9WIQtY1bC89G4wTryQ/K3JuEG";
      userKey = userKeys.hazel or null;
      syncthingId = "ZOEBYES-RFID2ZK-7CWRNXP-5TTQ5LO-GC6HQK2-H25UYNX-UPYBP7T-KHOI7AV";
      roles = ["desktop" "client" "t3"]; # t3: own T3 Code environment (agent-t3code)
      tags = [];
      # Root's builder key for butternut (features/nix-builder.nix).
      # Public half of hazel's root builder key (/root/.ssh/nix-builder_ed25519),
      # as hazel's switch printed it (2026-11-28).
      builderKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIBvZcfZeq8Otg91weYVPV9KYjW3GPSfnpmjq7UgxOmAx";
    };

    maple = {
      ts4 = "100.111.5.48";
      lan = null;
      sshPort = 7654;
      hostKey = null; # TODO(user): host key once maple is back online
      userKey = userKeys.maple or null;
      syncthingId = "H7H47TV-XI7EQDB-U4RAQWU-BYMDKVT-6HNATQP-EDELRE7-35GLDGH-BKAUBAW";
      roles = ["server" "relay"];
      tags = ["tag:server"];
      alwaysOn = true;
    };

    peacelily = {
      ts4 = "100.127.239.128";
      lan = null;
      mac = "10:ff:e0:6d:0a:dd"; # enp130s0, Realtek r8169
      sshPort = 7654;
      hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHF4faT4eXfR735Hmfzoj699vl1mSuDut2XKNAa8qQWR";
      userKey = userKeys.peacelily or null;
      syncthingId = null;
      roles = ["server" "agent-host" "gpu" "photos"]; # agent-host: T3 environment (hosts/peacelily/agents.nix); photos: Immich (features/immich.nix)
      tags = ["tag:server" "tag:gpu"];
      # Not alwaysOn: idle-stop (preferences.idleStop) powers it off by design.
      # Ports: hosts/peacelily/configuration.nix (tailscale serve), ai-server.nix, monitoring.nix.
      services = [
        {
          name = "t3";
          port = 443;
          scheme = "https";
        }
        {
          name = "immich";
          port = 8444;
          scheme = "https";
        }
        {
          name = "librechat";
          port = 3080;
        }
        {
          name = "grafana";
          port = 3000;
        }
        {
          name = "llama";
          port = 9292;
          path = "/running";
        }
      ];
      # Home, mains, unmetered: `deploy peacelily` from a travelling butternut
      # sends derivations only, and peacelily substitutes (CUDA cache
      # included) over its own link (llama.cpp, Immich ML). DEPLOY_BUILD_ON=local overrides.
      buildOnTarget = true;
    };

    # On-demand EC2 agent host (docs/plans/2026-11-17-aws-agent-host.md).
    # Tagged, not ephemeral: tailscaled state survives stop/start on EBS.
    fern = {
      ts4 = "100.102.4.71"; # fern-ts4: filled in by scripts/fern/enroll.sh after the first boot
      lan = null;
      sshPort = 7654;
      hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJrDpm50cmuIRMJ+vDHb6XVasxuXR/unUXM+w/fWR1Aa"; # fern-hostKey: filled in by scripts/fern/enroll.sh
      userKey = null;
      syncthingId = null;
      roles = ["agent-host" "cloud"];
      tags = ["tag:cloud" "tag:agent-host"];
      created = false; # TODO(user): drop once fern is up (docs/plans/2026-11-17-aws-agent-host.md)
      # `deploy` builds on the box (eval here, substitutes inside AWS): only
      # derivations travel over a café connection, not the closure.
      buildOnTarget = true;
    };

    # Not a NixOS host: /etc/hosts name only (KDE Connect "add device by IP").
    phone = {
      tailnetName = "wildflower";
      ts4 = "100.76.214.123";
      roles = ["phone"];
      tags = [];
    };
  };
}
