{
  flake.nixosModules.chromium = {
    config,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;

    # Chromium app windows (`--app=`: t3-open, photos-open) open their links
    # in Chromium, whatever the default browser. This unpacked extension
    # (fixed id from the manifest's `key`) sends links that leave an app
    # window's site to xdg-open through a native-messaging host instead.
    handoffId = "adfjccffiobfgomkomgkhnpepnannbhh";
    handoffHost = pkgs.writers.writePython3 "link-handoff-host" {flakeIgnore = ["E501"];} (
      builtins.replaceStrings ["@xdgOpen@"] ["${pkgs.xdg-utils}/bin/xdg-open"]
      (builtins.readFile ./chromium/link-handoff/host.py)
    );
    handoffExtension = pkgs.runCommand "link-handoff-extension" {} ''
      mkdir $out
      cp ${./chromium/link-handoff/manifest.json} $out/manifest.json
      cp ${./chromium/link-handoff/background.js} $out/background.js
    '';
    handoffNativeHost = pkgs.writeTextDir "etc/chromium/native-messaging-hosts/nixconf.link_handoff.json" (builtins.toJSON {
      name = "nixconf.link_handoff";
      description = "Open a link in the default browser";
      path = "${handoffHost}";
      type = "stdio";
      allowed_origins = ["chrome-extension://${handoffId}/"];
    });
  in {
    home-manager.users.${user}.programs.chromium = {
      enable = true;
      package = pkgs.ungoogled-chromium;
      # Under Sway (XDG_CURRENT_DESKTOP=sway) Chromium has to guess the
      # password store; pin it to the gnome-keyring Secret Service, where the
      # existing "Chromium Safe Storage" key (login collection) lives.
      #
      # No WebGPU: on Linux Chromium only gives it a GPU adapter with the
      # `Vulkan` feature, and under Wayland that breaks <video> (white frames,
      # audio plays; GPU log "ProduceSkia ... incompatible backing:
      # CompoundImageBacking"; checked on butternut, 2026-11-23). The
      # chrome://flags "Unsafe WebGPU" switch is no alternative: SwiftShader
      # (CPU) plus an unsupported-flag banner on every start.
      #
      # `--load-extension` is off by default since Chromium 137; the feature
      # switch turns it back on for the link-handoff extension (above).
      commandLineArgs = [
        "--password-store=gnome-libsecret"
        "--load-extension=${handoffExtension}"
        "--disable-features=DisableLoadExtensionCommandLineSwitch"
      ];
      nativeMessagingHosts = [handoffNativeHost];
      extensions = [
        {id = "chphlpgkkbolifaimnlloiipkdnihall";} # OneTab
        {id = "ekhagklcjbdpajgpjgmbionohlpdbjgc";} # Zotero Connector
        {id = "ghbmnnjooekpmoecnnnilnnbdlolhkhi";} # Google Docs Offline
        {id = "nglaklhklhcoonedhgnpgddginnjdadi";} # Activity Watcher
        {id = "fpnmgdkabkmnadcjpehmlllkndpkmiak";} # Wayback Machine
        {id = "bcjindcccaagfpapjjmafapmmgkkhgoa";} # JSON Formatter
      ];
    };

    persistance.cache.directories = [
      ".config/chromium"
    ];
  };
}
