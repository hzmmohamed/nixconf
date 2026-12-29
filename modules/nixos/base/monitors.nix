{
  flake.nixosModules.base = {lib, ...}: {
    # Per-output defaults, keyed by connector name (eDP-1, HDMI-A-1, …).
    # Sway applies them whenever the output appears; the `displays` feature
    # also turns the whole set into a shikane profile. Layouts for other
    # combinations of screens are saved from the GUI (see displays.nix).
    options.preferences.monitors = lib.mkOption {
      type = lib.types.attrsOf (lib.types.submodule {
        options = {
          primary = lib.mkOption {
            type = lib.types.bool;
            default = false;
          };
          # Mode; null = the display's preferred mode.
          width = lib.mkOption {
            type = lib.types.nullOr lib.types.int;
            default = null;
            example = 1920;
          };
          height = lib.mkOption {
            type = lib.types.nullOr lib.types.int;
            default = null;
            example = 1080;
          };
          refreshRate = lib.mkOption {
            type = lib.types.nullOr lib.types.float;
            default = null;
            example = 60;
          };
          scale = lib.mkOption {
            type = lib.types.nullOr lib.types.float;
            default = null;
            example = 1.25;
          };
          x = lib.mkOption {
            type = lib.types.int;
            default = 0;
          };
          y = lib.mkOption {
            type = lib.types.int;
            default = 0;
          };
          enabled = lib.mkOption {
            type = lib.types.bool;
            default = true;
          };
        };
      });
      default = {};
    };
  };
}
