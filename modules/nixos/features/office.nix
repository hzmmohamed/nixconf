# Office/document tools. Obsidian and Element are opt-in per host:
#   preferences.office.obsidian.enable = true;
#   preferences.office.element.enable = true;
{...}: {
  flake.nixosModules.office = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.office;
    # Electron doesn't use wp_fractional_scale_v1 unless asked: at a fractional
    # Sway scale (hazel: 1.25) it renders at 2x and lets Sway downscale, so the
    # whole window is soft. Chromium itself has it on by default.
    electronArgs = "--enable-features=WaylandFractionalScaleV1";
  in {
    options.preferences.office = {
      obsidian.enable = lib.mkEnableOption "Obsidian";
      element.enable = lib.mkEnableOption "Element (Matrix) desktop client";
    };

    config.environment.systemPackages = with pkgs;
      [
        libreoffice
        typst
        zathura
        pdfgrep
      ]
      ++ lib.optional cfg.obsidian.enable (obsidian.override {commandLineArgs = electronArgs;})
      ++ lib.optional cfg.element.enable (element-desktop.override {commandLineArgs = electronArgs;});
  };
}
