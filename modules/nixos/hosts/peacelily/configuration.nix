{
  inputs,
  self,
  ...
}: {
  flake.nixosConfigurations.peacelily = inputs.nixpkgs.lib.nixosSystem {
    modules = [
      self.nixosModules.hostPeacelily
    ];
  };

  # peacelily: headless GPU AI server at home (RTX 5060 Ti 16 GB):
  # llama-swap, Kokoro TTS (CPU), Qdrant, LibreChat, Prometheus + Grafana,
  # diary-brain, Immich (photos on https://peacelily.<tailnet>:8444).
  # No desktop stack; reach it over SSH (port 7654) or Tailscale SSH.
  # Powers itself off when idle and is woken with `wake peacelily` (below).
  # Bring-up: docs/plans/2026-11-24-peacelily-bring-up.md.
  flake.nixosModules.hostPeacelily = {
    config,
    lib,
    pkgs,
    ...
  }: {
    imports = [
      self.nixosModules.base
      self.nixosModules.general

      self.nixosModules.nvidia
      self.nixosModules.ai-server
      self.nixosModules.monitoring
      self.nixosModules.immich
      self.nixosModules.diary-brain

      self.nixosModules.sops
      # butternut's harmonia cache over the tailnet (direct on the home LAN):
      # a buildOnTarget deploy otherwise fetched every path from the internet.
      self.nixosModules.lan-cache
      self.nixosModules.memory-guard
      self.nixosModules.openssh
      self.nixosModules.wifi-home
      self.nixosModules.tailscale
      self.nixosModules.doas
      self.nixosModules.wake-on-lan
      self.nixosModules.idle-stop

      # disko
      inputs.disko.nixosModules.disko
      self.diskoConfigurations.hostPeacelily
    ];

    boot = {
      loader.systemd-boot.enable = true;
      loader.systemd-boot.configurationLimit = 5;
      loader.systemd-boot.editor = false;
      loader.efi.canTouchEfiVariables = true;

      kernelParams = ["quiet"];
    };

    networking = {
      hostName = "peacelily";
      networkmanager.enable = true;
    };

    # Fallback when meadow is out of sight (router down): the phone hotspot
    # (priority 10, metered; secrets/shared/wifi-hotspot.yaml, features/wifi-home.nix).
    # `trustedNetworks.everywhere` below opens the LAN ports on it too.
    preferences.wifi.hotspot.enable = true;

    # Stationary home server: LAN service ports on every interface (the AI
    # services themselves stay tailscale0-only, ai-server.nix).
    preferences.trustedNetworks.everywhere = true;

    # Tagged login via the OAuth client once secrets/shared/tailscale-oauth.yaml
    # exists (tags from the hosts registry); shared auth key until then.
    preferences.tailscale.oauth.enable = true;

    # Per-host sops key: the SSH host key only (its age recipient is
    # &peacelily in .sops.yaml). The shared master age key never lands here
    # (docs/plans/2026-11-24-peacelily-bring-up.md §3.2).
    sops.age = {
      keyFile = lib.mkForce null;
      sshKeyPaths = ["/etc/ssh/ssh_host_ed25519_key"];
    };

    # 16 GB of RAM: zram + systemd-oomd + a capped nix-daemon (memory-guard),
    # plus a disk swapfile behind zram for nvcc builds next to the services.
    preferences.memoryGuard.swapfileSize = 8 * 1024;

    # Voice diary server (design §11): Grove uploads over the tailnet, Whisper
    # on the GPU. Installed once secrets/peacelily/diary-brain.yaml exists
    # (scripts/diary-brain-key.sh).
    services.diary-brain = {
      enable = true;
      cuda = true;
    };

    # Photo library: phone backup from wildflower, ML (faces, search) on the
    # GPU. A fresh install, not the butternut pilot's data. No off-site
    # backup yet (B2, phase 2 of docs/plans/2026-11-22-photos-immich-plan.md):
    # until then the phone's originals are the only other copy.
    preferences.immich.cuda = true;

    # One `tailscale serve` HTTPS port per service (checks.tailscale-serve-ports):
    # 443 T3 Code, 8443 diary-brain (Grove's default URL and the phone's ACL
    # grant pin it), 8444 Immich (as on the butternut pilot), 8445 OpenCode.
    preferences.immich.tailscaleServePort = 8444;
    preferences.agents.opencode.tailscaleServePort = 8445;

    # CUDA paths from nix-community's Cachix as well (the user approved
    # trusting its key, 2027-01-01): on the home line cache.nixos-cuda.org
    # served peacelily at ~40 KB/s, Cachix (Cloudflare) at ~640 KB/s, the
    # line's speed. It carries the same CUDA builds; its priority (41) wins
    # over the CUDA cache's (50).
    nix.settings = {
      extra-substituters = ["https://nix-community.cachix.org"];
      extra-trusted-public-keys = ["nix-community.cachix.org-1:mB9FSh9qf2dCimDSUo8Zy7bkq5CX+/rkCWyvRCYg3Fs="];
    };

    hardware.cpu.intel.updateMicrocode = true;

    # Compute-only GPU: keep it initialized between jobs (no cold start for
    # the first CUDA call, nvidia-smi answers instantly).
    hardware.nvidia.nvidiaPersistenced = true;

    services.journald.settings.Journal = {
      SystemMaxUse = "1G";
      MaxRetentionSec = "1month";
    };

    # Woken with `wake peacelily` from butternut or maple (same LAN), so it
    # can power itself off when unused. After a power cut the firmware's
    # "Restore on AC Power Loss = Power On" brings it back instead.
    preferences.wakeOnLan.target = true;

    # Power off after 3 h without use. llama-swap unloads a model 1 h after
    # its last request (ttl), so that is ~4 h after the last chat. Poweroff,
    # not suspend: WoL from soft-off is the reliable path. The board
    # does S3 (`deep` in /sys/power/mem_sleep), so suspend is an option once
    # tested with NVIDIA (powerManagement) and the sleep targets re-enabled.
    preferences.idleStop = {
      # TODO(user): true once the BIOS has WoL on / ErP off and `wake
      # peacelily` from butternut has worked once; until then a poweroff
      # needs someone at the power button.
      enable = false;
      idleMinutes = 180;
      t3Port = config.preferences.agents.t3code.port;
      extraInputs = [pkgs.curl pkgs.jq];
      extraChecks = {
        # A chat/coding model stays loaded for `ttl` after its last request.
        # The resident group (embedder, reranker, 4B) never unloads, so it
        # doesn't count as use.
        llama = ''
          n=$(curl -fsS -m 5 http://127.0.0.1:${toString config.services.llama-swap.port}/running 2>/dev/null \
            | jq --argjson resident '${builtins.toJSON config.services.llama-swap.settings.groups.resident.members}' \
              '[.running[]? | select(.state != "stopped" and ((.model) as $m | $resident | index($m) | not))] | length' 2>/dev/null || echo 0)
          [ "''${n:-0}" -gt 0 ] && echo "llama-swap: $n model(s) loaded"
        '';
        # Immich working: the app/web UI open or an upload running
        # (connections from the tailscale serve proxy), or the server/ML
        # using CPU since the last check (thumbnails, transcodes, a backlog).
        immich = ''
          n=$(ss -Htn state established '( sport = :${toString config.services.immich.port} )' 2>/dev/null | wc -l)
          [ "$n" -gt 0 ] && echo "immich: $n connection(s)"
          f=/sys/fs/cgroup/system.slice/system-immich.slice/cpu.stat
          if [ -r "$f" ]; then
            cur=$(awk '$1 == "usage_usec" {print $2}' "$f")
            if [ -r "$state/immich-cpu" ]; then
              read -r prev prev_t <"$state/immich-cpu" || true
              dt=$((now - ''${prev_t:-now}))
              if [ "$dt" -gt 0 ] && [ -n "''${prev:-}" ]; then
                pct=$(((cur - prev) / dt / 10000))
                [ "$pct" -ge 20 ] && echo "immich: $pct% of a core"
              fi
            fi
            echo "$cur $now" >"$state/immich-cpu"
          fi
        '';
        # Anything else on the GPU (Whisper, Kokoro, a CUDA job).
        gpu = ''
          u=$(${config.hardware.nvidia.package.bin}/bin/nvidia-smi --query-gpu=utilization.gpu \
            --format=csv,noheader,nounits 2>/dev/null | head -n1 | tr -dc 0-9)
          [ "''${u:-0}" -ge 10 ] && echo "gpu: ''${u}%"
        '';
      };
    };

    # Never sleep, whatever asks for it.
    systemd.targets = {
      sleep.enable = false;
      suspend.enable = false;
      hibernate.enable = false;
      hybrid-sleep.enable = false;
    };

    time.timeZone = "Africa/Cairo";

    programs.nix-ld.enable = true;

    # For inspecting the box over SSH (JSON from llama-swap, the NIC's link
    # speed, Wi-Fi rate); CLAUDE.md assumes jq and python3 on every host.
    environment.systemPackages = [pkgs.jq pkgs.python3 pkgs.ethtool pkgs.iw];

    system.stateVersion = "24.11";
  };
}
