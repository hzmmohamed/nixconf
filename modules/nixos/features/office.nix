# Office/document tools. Xournal++ signs PDFs: right-click a PDF in Thunar →
# "Sign with Xournal++", place the signature (Image tool, or draw it with the
# pen), then File → Export as PDF. With the vault on the host, `sign-pdf`
# first asks for the master password and exports the entry "Signature"'s
# attachment signature.png to $XDG_RUNTIME_DIR (RAM) and copies its path
# (Image tool's dialog: Ctrl+L, Ctrl+V); it is deleted when Xournal++ closes. Obsidian and Element are opt-in per host:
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

    hasVault = options.preferences ? vault && config.preferences.vault.enable;
    # The key file stays outside the synced folder (secrets design): the
    # first .keyx in KeePassXC's data dir, if any.
    signPdf = pkgs.writeShellApplication {
      name = "sign-pdf";
      runtimeInputs = [config.preferences.vault.package pkgs.xournalpp pkgs.zenity pkgs.wl-clipboard pkgs.libnotify pkgs.findutils pkgs.coreutils];
      text = ''
        umask 077
        sig=''${XDG_RUNTIME_DIR:?}/signature.png
        err=$(mktemp -p "$XDG_RUNTIME_DIR")
        trap 'rm -f "$sig" "$err"' EXIT
        args=()
        keyfile=$(find "$HOME/.local/share/keepassxc" -maxdepth 1 -name '*.keyx' 2>/dev/null | head -n1 || true)
        [ -n "$keyfile" ] && args+=(--key-file "$keyfile")
        if pw=$(zenity --password --title "Unlock the vault for your signature"); then
          if printf '%s\n' "$pw" | keepassxc-cli attachment-export -q "''${args[@]}" \
            ${lib.escapeShellArg "${config.preferences.vault.path}/${config.preferences.vault.database}"} \
            Signature signature.png "$sig" 2>"$err"; then
            # Paste into the Image tool's file dialog: Ctrl+L, Ctrl+V.
            wl-copy -n "$sig" || true
            notify-send -a Xournal++ "Signature ready" "Path copied: in the Image tool's dialog press Ctrl+L, Ctrl+V. Deleted when Xournal++ closes."
          else
            notify-send -a Xournal++ -u critical "Couldn't export the signature" "$(head -c 300 "$err")"
          fi
        fi
        unset pw
        xournalpp "$@"
      '';
    };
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
          command = "${lib.getExe (
            if hasVault
            then signPdf
            else pkgs.xournalpp
          )} %f";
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
