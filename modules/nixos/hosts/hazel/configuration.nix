{
  inputs,
  self,
  ...
}: {
  flake.nixosConfigurations.hazel = inputs.nixpkgs.lib.nixosSystem {
    modules = [
      self.nixosModules.hostHazel
    ];
  };

  flake.nixosModules.hostHazel = {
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
      self.nixosModules.swayosd
      self.nixosModules.blueman
      self.nixosModules.vicinae
      self.nixosModules.photos-client
      self.nixosModules.media-client
      self.nixosModules.untrusted-browser
      self.nixosModules.vicinae-wallpapers
      self.nixosModules.mime-defaults
      self.nixosModules.bibata-cursor
      self.nixosModules.qt

      self.nixosModules.discord
      self.nixosModules.telegram
      self.nixosModules.media
      self.nixosModules.obs
      self.nixosModules.office
      self.nixosModules.rbw
      self.nixosModules.vault
      self.nixosModules.attn
      self.nixosModules.kb
      self.nixosModules.kdeconnect
      self.nixosModules.shared-zotero
      self.nixosModules.gimp
      self.nixosModules.email
      self.nixosModules.adb
      self.nixosModules.design
      self.nixosModules.cad
      self.nixosModules.dictation
      self.nixosModules.speak-selection

      self.nixosModules.vscode
      self.nixosModules.docker
      self.nixosModules.nodejs
      self.nixosModules.k8s
      self.nixosModules.aws
      self.nixosModules.atuin
      self.nixosModules.zellij
      self.nixosModules.yazi
      self.nixosModules.gpg
      self.nixosModules.doas
      self.nixosModules.reticulum

      self.nixosModules.tailscale
      self.nixosModules.sops
      self.nixosModules.openssh
      self.nixosModules.lan-discovery
      self.nixosModules.lan-cache
      self.nixosModules.cable-link
      self.nixosModules.remote-deploy
      self.nixosModules.wifi-home
      self.nixosModules.wake-on-lan # `wake peacelily`, at home or away (relay below)
      self.nixosModules.syncthing
      self.nixosModules.sharepoint

      self.nixosModules.powersave
      self.nixosModules.battery-notify
      # Launcher "Server mode": lid closed keeps running (T3 from the phone).
      self.nixosModules.server-mode
      self.nixosModules.memory-guard

      # disko
      inputs.disko.nixosModules.disko
      self.diskoConfigurations.hostHazel
    ];

    # attn device id: an identifier, not a secret.
    services.attn.device.deviceId = "56cc07c4-6dd9-4934-b0bb-2b3e2ce365c4";
    preferences.attn.sinkDevices = ["hazel" "butternut"];
    preferences.kb.remoteDevices = ["hazel" "butternut"];

    # `wake peacelily` away from home: butternut (always on, home LAN) sends it too.
    preferences.wakeOnLan.relay = "butternut";

    boot = {
      kernelPackages = pkgs.linuxPackages_latest;

      loader.systemd-boot.enable = true;
      loader.systemd-boot.configurationLimit = 5;
      loader.systemd-boot.editor = false;
      loader.systemd-boot.consoleMode = "auto";
      loader.efi.canTouchEfiVariables = true;

      kernelParams = ["quiet"];

      # Emergency mode gives a root shell on the console instead of "root
      # account is locked" (2026-11-30: bad RAM corrupted the root fs, fsck
      # stopped boot, and only a live USB could fix it). Stage 1 is only
      # reached by someone at the keyboard, before or after the LUKS prompt.
      initrd.systemd.emergencyAccess = true;
    };

    # Same for stage 2: sulogin opens a shell even though root has no password.
    systemd.services.emergency.environment.SYSTEMD_SULOGIN_FORCE = "1";
    systemd.services.rescue.environment.SYSTEMD_SULOGIN_FORCE = "1";

    boot.plymouth.enable = true;

    time.timeZone = "Africa/Cairo";

    # 14" 1080p built-in panel: slight scale bump for readability.
    preferences.monitors."eDP-1".scale = 1.25;

    preferences.bibata-cursor.enable = true;

    # SharePoint (TfC), same layout as butternut (features/sharepoint.nix).
    # Sign in once here (`sharepoint login`), then `sharepoint add-project
    # <link>`. Scheduled copies pause on metered links (pauseOnMetered).
    preferences.sharepoint.mountDir = "work/tfc/sharepoint";
    preferences.sharepoint.projectsDir = "work/tfc";
    preferences.sharepoint.bookmark = "TfC projects";

    # Swap behind zram; small, the disk is 256 GB.
    preferences.memoryGuard.swapfileSize = 8 * 1024;

    # Watch butternut's battery (café: it runs headless, hazel is the screen).
    preferences.batteryAlert.remotes = ["butternut"];

    # Trial of the wallpaper-reactive palette (matugen, Catppuccin fallback).
    preferences.theme.source = "wallpaper";

    # Opt-in apps (off by default in their feature modules).
    preferences.discord.officialClient.enable = true;
    preferences.office.obsidian.enable = true;
    preferences.office.element.enable = true;
    preferences.media.extraApps.enable = true;
    preferences.design.extraApps.enable = true;

    # DeepFilter records the built-in digital mic, never a Bluetooth
    # headset: on following the default source it latched onto the
    # earbuds' bluez_input and forced them into HFP, which the AX201
    # (8087:0026) can't carry here ("corrupted SCO packet", silence).
    preferences.audio.denoise.source = "alsa_input.pci-0000_00_1f.3-platform-skl_hda_dsp_generic.HiFi__Mic1__source";

    # Dictation (Mod4+d): butternut's GPU server when reachable (cable
    # first, then the tailnet), else Parakeet/Whisper on this CPU/iGPU.
    preferences.dictation.servers = ["http://butternut-cable:8178" "http://butternut:8178"];
    # The AX201's headset profile records only silence.
    preferences.dictation.autoHeadset = false;
    # Training lab: delivered drafts go to butternut's inbox (tailnet).
    preferences.dictation.labUrl = "http://butternut.${self.tailnet.domain}:8181";

    networking = {
      hostName = "hazel";
      networkmanager.enable = true;
    };

    # Onboard ethernet enp4s0 (a discrete PCIe NIC: Realtek RTL8111, driver
    # r8169, on the E14 Gen 2 Intel). A router gives DHCP (`lan`),
    # butternut on the other end gives the static cable link (10.42.0.2, no
    # gateway, internet stays on Wi-Fi). See features/cable-link.nix.
    preferences.cable.interface = "enp4s0";

    # Wi-Fi profiles beyond home (secrets: see features/wifi-home.nix).
    preferences.wifi = {
      orchard.enable = true;
      hotspot.enable = true;
      office.enable = true;
    };

    hardware.cpu.intel.updateMicrocode = true;
    hardware.graphics.enable = true;

    services = {
      flatpak.enable = true;
      udisks2.enable = true;
      printing.enable = true;
    };

    programs.nix-ld.enable = true;

    services.greetd = {
      enable = true;
      settings.default_session = {
        command = "${lib.getExe pkgs.tuigreet} --time --remember-session --sessions /run/current-system/sw/share/wayland-sessions";
        user = "greeter";
      };
    };

    home-manager.users.${config.preferences.user.name} = {
      # SSH client config for the other hosts (port, user, cable preference
      # for `ssh butternut`) comes from the hosts registry (/etc/ssh/ssh_config).

      # Host-specific sway keybindings
      wayland.windowManager.sway.config.keybindings = lib.mkOptionDefault {
        "Mod4+v" = "exec vicinae deeplink 'vicinae://launch/clipboard/history?toggle=true'";
        "Mod4+Shift+t" = "exec ${lib.getExe pkgs.darkman} toggle";
        "Mod4+period" = "exec vicinae deeplink 'vicinae://launch/core/search-emojis?toggle=true'";
      };
    };

    system.stateVersion = "25.05";
  };
}
