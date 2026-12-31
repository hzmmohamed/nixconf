{
  inputs,
  self,
  ...
}: {
  flake.nixosConfigurations.butternut = inputs.nixpkgs.lib.nixosSystem {
    modules = [
      self.nixosModules.hostButternut
    ];
  };

  flake.nixosModules.hostButternut = {
    config,
    pkgs,
    lib,
    ...
  }: {
    imports = [
      self.nixosModules.base
      self.nixosModules.general
      self.nixosModules.desktop

      self.nixosModules.sway
      self.nixosModules.swayidle
      self.nixosModules.displays
      self.nixosModules.gammastep
      self.nixosModules.waybar
      self.nixosModules.darkman
      self.nixosModules.btop
      self.nixosModules.swaync
      self.nixosModules.noctalia
      self.nixosModules.blueman
      self.nixosModules.vicinae
      self.nixosModules.photos-client
      self.nixosModules.media-client
      self.nixosModules.vicinae-wallpapers
      self.nixosModules.swayosd
      self.nixosModules.mime-defaults
      self.nixosModules.bibata-cursor
      self.nixosModules.qt

      self.nixosModules.discord
      self.nixosModules.gimp

      self.nixosModules.email
      self.nixosModules.rbw
      self.nixosModules.vault
      self.nixosModules.office
      self.nixosModules.docker
      self.nixosModules.gitlab-runner # RouteLab CI (needs docker)
      self.nixosModules.media
      self.nixosModules.adb
      self.nixosModules.tailscale
      self.nixosModules.wake-on-lan # `wake peacelily` (home LAN)
      self.nixosModules.vscode
      self.nixosModules.k8s
      self.nixosModules.aws
      self.nixosModules.atuin
      self.nixosModules.zellij
      self.nixosModules.yazi
      self.nixosModules.design
      self.nixosModules.shared-zotero
      self.nixosModules.gpg
      self.nixosModules.nodejs
      self.nixosModules.ai
      self.nixosModules.music
      self.nixosModules.doas
      self.nixosModules.reticulum
      self.nixosModules.kdeconnect
      # On AC always, but a laptop: alerts during a power cut.
      self.nixosModules.battery-notify
      self.nixosModules.memory-guard
      self.nixosModules.dictation
      self.nixosModules.speak-selection
      self.nixosModules.dictation-server
      self.nixosModules.dictation-lab
      self.nixosModules.openrgb
      self.nixosModules.attn
      self.nixosModules.kb
      self.nixosModules.spotify
      self.nixosModules.gis
      self.nixosModules.gaming

      self.nixosModules.sops
      self.nixosModules.openssh
      self.nixosModules.nix-serve
      self.nixosModules.cable-link
      self.nixosModules.lan-discovery
      self.nixosModules.remote-deploy
      self.nixosModules.wifi-home
      self.nixosModules.syncthing
      self.nixosModules.sharepoint
      # Who used the household quota: per program, CI job and T3 thread;
      # waybar cell + report (features/data-usage.nix). Private settings:
      # `data-usage set reset-day N` (never in this repo).
      self.nixosModules.data-usage
      # Counts for the phone launcher's hints, passed on by /routes (features/phone-status.nix).
      self.nixosModules.phone-status
      # Tailnet push server for agent "done / needs input" (features/ntfy.nix).
      self.nixosModules.ntfy
      # Jellyfin + arr stack, Transmission VPN-confined once
      # secrets/butternut/media-vpn.yaml exists (features/media-server.nix).
      self.nixosModules.media-server
      # HolyArrs trial next to Nixarr (features/holyarrs.nix); off = removed.
      self.nixosModules.holyarrs
      # DroppedNeedle trial: music search + requests + player (features/droppedneedle.nix).
      self.nixosModules.droppedneedle
      # Music Assistant: library + free streaming sources on the house's players (features/music-assistant.nix).
      self.nixosModules.music-assistant
      # SuggestArr: watch-history suggestions into Seerr, approved first (features/suggestarr.nix).
      self.nixosModules.suggestarr

      self.nixosModules.powersave

      # disko
      inputs.disko.nixosModules.disko
      self.diskoConfigurations.hostButternut
    ];

    # attn device id: an identifier, not a secret.
    services.attn.device.deviceId = "793382ed-6717-438c-a445-71ae704742c1";
    preferences.attn.sinkDevices = ["hazel" "butternut"];
    preferences.kb.remoteDevices = ["hazel" "butternut"];
    # The test-week brain (attn device id, not a secret).
    preferences.attn.brain.enable = true;
    services.attn.brain.deviceId = "29717d11-d79a-4c83-8266-e34f58f37979";

    boot = {
      # LTS kernel: NVIDIA 595 does not build against 7.3 (strncpy removal).
      kernelPackages = pkgs.linuxPackages;

      loader.systemd-boot.enable = true;
      loader.systemd-boot.configurationLimit = 5;
      loader.systemd-boot.editor = false;
      loader.systemd-boot.consoleMode = "auto";
      loader.efi.canTouchEfiVariables = true;

      kernelParams = ["quiet" "i915.force_probe=46a6"];
      kernelModules = ["kvm-intel"];
    };

    boot.plymouth.enable = true;

    time.timeZone = "Africa/Cairo";

    preferences.bibata-cursor.enable = true;

    # SharePoint (TfC): read-only rclone mounts and synced
    # copies under ~/data/sharepoint for agents (features/sharepoint.nix).
    # Sign in once (`sharepoint login`), connect a site with `sharepoint
    # add-project <link>` (or one library with `sharepoint add`).
    # One folder per site in ~/work/tfc/<project> (its libraries, offline/
    # links to the copies in ~/data, drafts/, AGENTS.md); never an existing
    # entry there (repos/, ...). Libraries connected before: `sharepoint
    # migrate-projects`; their old ~/work/tfc/sharepoint/<library> paths
    # become links.
    preferences.sharepoint.mountDir = "work/tfc/sharepoint";
    preferences.sharepoint.projectsDir = "work/tfc";
    preferences.sharepoint.bookmark = "TfC projects";
    # preferences.sharepoint.libraries.<remote> = {};
    # preferences.sharepoint.syncs.<name> = {remote = "<remote>"; path = "<folder>";};
    # preferences.sharepoint.backups.<name> = {remote = "<remote>"; budget = "400G";};

    # Swap behind zram, for big builds on top of agents.
    preferences.memoryGuard.swapfileSize = 16 * 1024;

    # Music production stack (Ardour, plugins, yabridge, plugin paths).
    preferences.music.enable = true;

    # HolyArrs trial (docs/plans/2026-12-11-holyarrs-trial.md): https://<tailnet>:8448.
    preferences.holyarrs.enable = true;

    # DroppedNeedle trial (docs/plans/2026-12-25-droppedneedle-trial.md): https://<tailnet>:8449.
    preferences.droppedneedle.enable = true;

    # Music Assistant: https://<tailnet>:8450; the TV plays over DLNA.
    preferences.music-assistant.enable = true;

    # SuggestArr: https://<tailnet>:8451; suggestions wait for approval there.
    preferences.suggestarr.enable = true;

    # Public Jellyfin for a friend (Tailscale Funnel, :10000), fail-closed:
    # stays shut until the tailnet policy allows funnel and the sops key
    # jellyfin_guest_password exists (design doc, "Public Jellyfin").
    preferences.media-server.funnel.enable = true;

    # YouTube concerts into Jellyfin through Pinchflat (http://butternut:8945,
    # tailnet; features/media-server-youtube.nix).
    preferences.media-server.youtube.enable = true;

    # Bandwidth is scarcer than disk here: smaller 1080p episodes (≈1.3 GB an
    # hour), and Transmission keeps running down to 40 GiB free.
    preferences.media-server.sizeCap.episodeGB = 1.0;
    preferences.media-server.minFreeGiB = 40;

    # OpenRGB: no polling server; apply this profile at boot/resume.
    preferences.openrgb.profile = "night-time-coding";

    # Gaming: Steam games auto-offload to the RTX 3050; the gamescope greeter
    # session composites on the Intel iGPU (it drives the display).
    preferences.gaming.gamescopeVkDevice = "8086:46a6";

    # Desktop shell: "waybar" (waybar + swaync) or "noctalia" (Noctalia v5).
    preferences.desktopShell = "waybar";

    # Vault history here too (staggered Syncthing versions, a year): maple,
    # the other keeper, had been offline since 2026-11-17 when a conflicting
    # save had to be traced (2026-12-15), so no old copy existed anywhere.
    # butternut is always on and syncs without a session, so it keeps one.
    preferences.vault.keepVersions = true;

    # Battery status for hazel's watcher (café: headless, unplugged).
    preferences.batteryAlert.serve.enable = true;

    # Dictation (Mod4+d): Whisper large-v3-turbo on the RTX 3050 (Vulkan,
    # loaded on demand, unloaded after 15 min), also serving hazel over the
    # cable/tailnet; Parakeet on the CPU if the server is down.
    preferences.dictation.servers = ["http://127.0.0.1:8178"];
    preferences.dictation.labUrl = "http://127.0.0.1:${toString config.preferences.dictation-lab.port}";
    preferences.dictation-server.vulkanDriverFiles = "/run/opengl-driver/share/vulkan/icd.d/nvidia_icd.json";
    # The phone's profile, Parakeet files and APKs (Nixconf app, apps/phone/).
    preferences.dictation-server.phone.enable = true;
    preferences.dictation-server.phone.lab = config.preferences.dictation-lab.url;

    # Auto-place apps on fixed workspaces (2 files/office, 3 audio, 4 browser,
    # 5 editor, 6 QGIS) — see modules/nixos/features/sway-workspaces.nix.
    preferences.sway.workspaceAssignments = true;

    # eno2: the home router (DHCP `lan`) or a direct cable to hazel (static
    # 10.42.0.1, hosts registry; `cable-mode` flips to a shared mode), picked
    # automatically (features/cable-link.nix). Binary cache served on eno2
    # (both cases) and the tailnet. `deploy hazel` pushes over the cable.
    preferences.cable.interface = "eno2";
    # Mark hazel-shares as metered: hazel is on a phone hotspot.
    preferences.cable.peerSharesMetered = true;
    preferences.nix-serve.firewallInterfaces = ["eno2"];

    networking = {
      hostName = "butternut";
      networkmanager.enable = true;
    };

    hardware.cpu.intel.updateMicrocode = true;

    services = {
      flatpak.enable = true;
      udisks2.enable = true;
      printing.enable = true;

      asusd.enable = true;
      vnstat.enable = true;
    };

    programs.nix-ld.enable = true;
    programs.wayvnc.enable = true;

    # Host-specific sway keybindings
    home-manager.users.${config.preferences.user.name}.wayland.windowManager.sway.config.keybindings = lib.mkOptionDefault {
      "Mod4+v" = "exec vicinae deeplink 'vicinae://launch/clipboard/history?toggle=true'";
      "Mod4+Shift+t" = "exec ${lib.getExe pkgs.darkman} toggle";
      "Mod4+period" = "exec vicinae deeplink 'vicinae://launch/core/search-emojis?toggle=true'";
      "Mod4+n" = "exec dnd-toggle";
    };

    hardware.graphics.enable = true;

    services.greetd = {
      enable = true;
      settings.default_session = {
        command = "${lib.getExe pkgs.tuigreet} --time --remember-session --sessions /run/current-system/sw/share/wayland-sessions";
        user = "greeter";
      };
    };

    system.stateVersion = "23.05";
  };
}
