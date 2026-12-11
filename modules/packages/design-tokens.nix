# design-tokens: the web targets' tokens (docs/superpowers/specs/2026-12-06-
# design-system-design.md §5.4), rendered from Linen plus each target's ink and
# the non-colour tokens (`self.design`) into design/tokens/<target>/:
#
#   tokens.css    custom properties, light / [data-theme="dark"] / prefers-color-scheme
#   tokens.json   the same values as data
#
#   nix run .#design-tokens    (re)writes those files in the current checkout
#
# checks.design-tokens (modules/checks.nix) fails when design/tokens differs
# from a fresh render (`passthru.render`). The files carry no revision, so the
# check is deterministic and attn/kb can vendor tokens.css by copy.
{
  lib,
  self,
  ...
}: let
  # Colour roles, in file order. The Catppuccin slots and ansi colours are
  # not tokens.
  order = [
    "surface"
    "surfaceContainerLow"
    "surfaceContainer"
    "surfaceContainerHigh"
    "surfaceContainerHighest"
    "onSurface"
    "onSurfaceVariant"
    "fg"
    "fgDim"
    "fgMuted"
    "fgFaint"
    "outline"
    "outlineVariant"
    "hairlineSoft"
    "hairline"
    "hairlineStrong"
    "tint5"
    "tint10"
    "tint16"
    "inverseSurface"
    "onInverseSurface"
    "accent"
    "onAccent"
    "accentText"
    "primary"
    "selection"
    "onSelection"
    "focus"
    "error"
    "onError"
    "warning"
    "onWarning"
    "success"
    "onSuccess"
    "info"
    "onInfo"
  ];
  # The web targets: Linen with the app's ink (`system` is attn's ink;
  # greenhouse is the Jellyfin skin, modules/nixos/features/media-server/branding).
  targets = ["system" "attn" "kb" "greenhouse"];
  design = {
    font = {
      ui = self.design.type.family.ui;
      mono = self.design.type.family.mono;
    };
    inherit (self.design) space;
    radius = {inherit (self.design.radius) control panel;};
    inherit (self.design) motion;
  };
  perMode = target: mode:
    lib.getAttrs order (self.withInk self.palettes.linen.${mode} self.inks.${target}.${mode});
  input = {
    inherit order;
    targets = lib.genAttrs targets (target: {
      light = perMode target "light";
      dark = perMode target "dark";
      data = {
        inherit (self.dataPalette.linen) light dark;
      };
      inherit design;
    });
  };
in {
  perSystem = {pkgs, ...}: let
    inputJson = pkgs.writeText "design-tokens-input.json" (builtins.toJSON input);
    render =
      pkgs.runCommand "design-tokens-render" {
        nativeBuildInputs = [pkgs.python3];
      } ''
        python3 ${./design-tokens.py} render ${inputJson} $out
      '';
  in {
    packages.design-tokens = pkgs.writeShellApplication {
      name = "design-tokens";
      runtimeInputs = with pkgs; [git coreutils findutils];
      passthru = {
        inherit render;
        input = inputJson;
      };
      text = ''
        root=$(git rev-parse --show-toplevel)
        cd ${render}
        find . -type f | while read -r f; do
          install -Dm644 "$f" "$root/design/tokens/$f"
          echo "wrote design/tokens/''${f#./}"
        done
        # A target dropped from the list above.
        for f in $(cd "$root/design/tokens" 2>/dev/null && find . -type f); do
          [ -e "$f" ] || { rm -v "$root/design/tokens/$f"; }
        done
        true
      '';
    };
  };
}
