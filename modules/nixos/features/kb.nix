# kb, the knowledge base (github:hzmmohamed/kb, private): the `kb` CLI and
# `kb-learn`, the Learn page server (127.0.0.1:5175, env PORT). Install only:
# no unit, the owner starts `kb-learn` by hand when studying. The tutor runs
# the `claude` on PATH (env KB_CLAUDE overrides); kb's package leaves out the
# Agent SDK's bundled binaries on purpose.
#
# No launcher entry: kb-learn is a terminal-started local server, not a GUI
# app; open the printed URL in the browser.
#
# The remote: kb's `dir` remote at ~/kb-remote (`kb remote set dir
# ~/kb-remote`), shared between hosts by Syncthing. It holds only encrypted,
# signed segments; each device writes new files only, so every peer is
# send-receive.
{inputs, ...}: {
  flake.nixosModules.kb = {
    config,
    lib,
    pkgs,
    ...
  }: let
    kb = inputs.kb.packages.${pkgs.stdenv.hostPlatform.system};
    user = config.preferences.user.name;
    home = config.users.users.${user}.home;
  in {
    options.preferences.kb.remoteDevices = lib.mkOption {
      type = lib.types.listOf lib.types.str;
      default = [];
      example = ["hazel" "butternut"];
      description = "Syncthing devices sharing kb's dir remote (~/kb-remote).";
    };

    config = {
      home-manager.users.${user}.home.packages = [kb.kb kb.kb-learn];

      services.syncthing.settings.folders.kb-remote = lib.mkIf (config.preferences.kb.remoteDevices != []) {
        path = "${home}/kb-remote";
        devices = config.preferences.kb.remoteDevices;
        type = "sendreceive";
        # Ciphertext only: permission bits don't need syncing.
        ignorePerms = true;
        # kb writes each segment as a dot-prefixed temp file, then hard-links
        # it into place: keep the temp files out of the sync.
        ignorePatterns = ["(?d).*"];
      };
    };
  };
}
