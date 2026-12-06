# phone-design: the phone apps' design resources, rendered from the repo's
# palette and fonts into apps/phone/ (docs/plans/2026-11-29-grove-design-
# system.md §6), so Gradle and CI stay Nix-free:
#
#   res/values{,-night}/palette.xml   one <color name="paper_…"> per role (§2)
#   res/font/plex_*.ttf               IBM Plex Sans Arabic 400/500/600, Plex Mono 400
#   assets/licenses/IBM-Plex-OFL.txt  the fonts' licence, shipped in the APK
#
# all under core/src/main/, plus moss/src/main/res/values{,-night}/
# palette.xml (Moss's ink only) and prune/src/main/res/values{,-night}/
# palette_ink.xml: Prune's own ink (inks.prune.pastel) overriding core's
# paper_accent and paper_on_accent, on the same Catppuccin paper.
#
#   nix run .#phone-design    (re)writes those files in the current checkout
#
# checks.phone-design (modules/checks.nix) fails when the checked-in files
# differ from a fresh render (`passthru.render`) and runs the ink's contrast
# contract (phone-design.py check) on `passthru.roles`.
{
  lib,
  self,
  ...
}: let
  # §2's roles, in file order; M3 needs surfaceContainerHighest too.
  order = [
    "surface"
    "surfaceContainerLow"
    "surfaceContainer"
    "surfaceContainerHigh"
    "surfaceContainerHighest"
    "fg"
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
    "error"
    "onError"
    "warning"
    "info"
  ];
  # Grove's ink is green (D8), the palette's text-grade green: Latte green
  # stepped to text grade in light mode (its `success`), Mocha green in dark;
  # onAccent is the pole, as for every status fill. Pollen keeps lavender.
  grove = p:
    p
    // {
      accent = p.success;
      onAccent = p.onSuccess;
    };
  roles = mode: lib.getAttrs order (grove self.palettes.catppuccin.${mode});
  # Moss's ink is teal (design/moss/decision.md 5A): the palette's text-grade
  # cyan (Latte teal stepped to ansiCyan in light mode, Mocha teal in dark).
  # Moss overrides only the ink in its own module (apps/phone/moss/src/main/res);
  # the rest of the paper comes from :core.
  moss = p:
    p
    // {
      accent = p.ansiCyan;
      onAccent = p.onSuccess;
    };
  mossOrder = ["accent" "onAccent"];
  mossRoles = mode: lib.getAttrs order (moss self.palettes.catppuccin.${mode});
in {
  perSystem = {pkgs, ...}: let
    rolesJson = pkgs.writeText "phone-design-roles.json" (builtins.toJSON {
      inherit order;
      light = roles "light";
      dark = roles "dark";
      # Modules with their own ink on this paper (an app module's resources
      # override core's of the same name).
      inks.prune = {
        inherit (self.inks.prune.pastel) light dark;
      };
    });
    mossJson = pkgs.writeText "phone-design-moss.json" (builtins.toJSON {
      order = mossOrder;
      light = mossRoles "light";
      dark = mossRoles "dark";
    });
    plex = "${pkgs.ibm-plex}/share/fonts/truetype";
    # Android resource names (lowercase, underscores) → nixpkgs file names.
    fonts = {
      plex_sans_arabic_regular = "IBMPlexSansArabic-Regular";
      plex_sans_arabic_medium = "IBMPlexSansArabic-Medium";
      plex_sans_arabic_semibold = "IBMPlexSansArabic-SemiBold";
      plex_mono_regular = "IBMPlexMono-Regular";
    };
    # The release zips carry the OFL text; the font package doesn't install it.
    licence = "${(pkgs.ibm-plex.override {families = ["sans-arabic"];}).src}/LICENSE.txt";

    render =
      pkgs.runCommand "phone-design-render" {
        nativeBuildInputs = [pkgs.python3];
      } ''
        core=$out/core/src/main
        python3 ${./phone-design.py} render ${rolesJson} $core/res
        python3 ${./phone-design.py} render ${mossJson} $out/moss/src/main/res
        python3 ${./phone-design.py} render-ink ${rolesJson} prune $out/prune/src/main/res
        mkdir -p $core/res/font $core/assets/licenses
        ${lib.concatStrings (lib.mapAttrsToList (res: file: ''
            cp ${plex}/${file}.ttf $core/res/font/${res}.ttf
          '')
          fonts)}
        cp ${licence} $core/assets/licenses/IBM-Plex-OFL.txt
      '';
  in {
    packages.phone-design = pkgs.writeShellApplication {
      name = "phone-design";
      runtimeInputs = with pkgs; [git coreutils findutils];
      passthru = {
        inherit render;
        roles = rolesJson;
        moss = mossJson;
      };
      text = ''
        root=$(git rev-parse --show-toplevel)
        phone="$root/apps/phone"
        cd ${render}
        find . -type f | while read -r f; do
          install -Dm644 "$f" "$phone/$f"
          echo "wrote apps/phone/''${f#./}"
        done
        # Fonts dropped from the list above.
        for f in "$phone"/core/src/main/res/font/*.ttf; do
          [ -e "$f" ] && [ ! -e "core/src/main/res/font/$(basename "$f")" ] && rm -v "$f"
        done
        true
      '';
    };
  };
}
