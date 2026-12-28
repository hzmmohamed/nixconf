# Office/document tools. Xournal++ signs PDFs: right-click a PDF in Thunar →
# "Sign with Xournal++", place the signature (Image tool, or draw it with the
# pen), then File → Export as PDF. Obsidian and Element are opt-in per host:
#   preferences.office.obsidian.enable = true;
#   preferences.office.element.enable = true;
{...}: {
  flake.nixosModules.office = {
    config,
    lib,
    options,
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

    config = lib.mkMerge [
      # Thunar right-click (thunar-actions, where the desktop is on).
      (lib.optionalAttrs (options.preferences ? thunar) {
        preferences.thunar.actions.sign-pdf = {
          name = "Sign with Xournal++";
          icon = "com.github.xournalpp.xournalpp";
          description = "Open the PDF in Xournal++ to place a signature";
          command = "${lib.getExe pkgs.xournalpp} %f";
          patterns = "*.pdf;*.PDF";
          directories = false;
        };
      })
      {
        environment.systemPackages = with pkgs;
          [
            libreoffice
            typst
            zathura
            pdfgrep
            xournalpp
          ]
          ++ lib.optional cfg.obsidian.enable (obsidian.override {commandLineArgs = electronArgs;})
          ++ lib.optional cfg.element.enable (element-desktop.override {commandLineArgs = electronArgs;});
      }
    ];
  };
}
