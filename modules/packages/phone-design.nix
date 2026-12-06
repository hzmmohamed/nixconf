# phone-design: Grove's (and Moss's ink) design resources, rendered from the repo's palette and
# fonts into apps/phone/core/src/main/ (docs/plans/2026-11-29-grove-design-
# system.md §6), so Gradle and CI stay Nix-free:
#
#   res/values{,-night}/palette.xml   one <color name="paper_…"> per role (§2)
#   res/font/plex_*.ttf               IBM Plex Sans Arabic 400/500/600, Plex Mono 400
#   assets/licenses/IBM-Plex-OFL.txt  the fonts' licence, shipped in the APK
#   apps/phone/moss/src/main/res/values{,-night}/palette.xml   Moss's ink only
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
        python3 ${./phone-design.py} render ${rolesJson} $out/res
        python3 ${./phone-design.py} render ${mossJson} $out/moss/res
        mkdir -p $out/res/font $out/assets/licenses
        ${lib.concatStrings (lib.mapAttrsToList (res: file: ''
            cp ${plex}/${file}.ttf $out/res/font/${res}.ttf
          '')
          fonts)}
        cp ${licence} $out/assets/licenses/IBM-Plex-OFL.txt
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
        main="$root/apps/phone/core/src/main"
        cd ${render}
        find moss -type f | while read -r f; do
          install -Dm644 "$f" "$root/apps/phone/moss/src/main/''${f#moss/}"
          echo "wrote apps/phone/moss/src/main/''${f#moss/}"
        done
        find . -path ./moss -prune -o -type f -print | while read -r f; do
          install -Dm644 "$f" "$main/$f"
          echo "wrote apps/phone/core/src/main/''${f#./}"
        done
        # Fonts dropped from the list above.
        for f in "$main"/res/font/*.ttf; do
          [ -e "$f" ] && [ ! -e "res/font/$(basename "$f")" ] && rm -v "$f"
        done
        true
      '';
    };
  };
}
