# Greenhouse: butternut's Jellyfin, re-dressed (design/greenhouse/decision.md:
# 1B Night garden, 2C Leaf-play, 3C CSS + patched web + rebuilt TV app,
# Chlorophyll ink). Colours from design/tokens/greenhouse (theme.nix
# inks.greenhouse via `nix run .#design-tokens`); the helper is
# greenhouse/greenhouse.py.
#
#   greenhouse-art         the mark as SVG + PNGs (resvg), favicon.ico
#   greenhouse-css         the server's Custom CSS (IBM Plex Sans Arabic
#                          subset embedded: Latin + Arabic, 400/600)
#   greenhouse-web         jellyfin-web with title, manifest, icons, banners
#                          replaced (a copy of the built dist, no npm rebuild)
#   jellyfin-greenhouse    pkgs.jellyfin serving greenhouse-web (its wrapper
#                          re-pointed; no dotnet rebuild)
#   greenhouse-tizen       the jellyfin-tizen app tree from greenhouse-web,
#                          named Greenhouse (unsigned: signing needs the
#                          Tizen CLI, see greenhouse-tv-install)
#   greenhouse-tv-install  sign + package + install it on the Samsung TV
#                          (Tizen CLI in a pinned container; author
#                          certificate kept in ~/.local/share/greenhouse-tv)
#
# A jellyfin / jellyfin-web / jellyfin-tizen release that moves a patch
# target fails these builds (greenhouse.py checks every one).
#
# `self.greenhouse pkgs` builds the set from a host's own pkgs (the
# media-server module uses it, so the server's jellyfin is the host's);
# the flake packages are the same from the flake's nixpkgs.
_: let
  mkGreenhouse = pkgs: let
    helper = ./greenhouse/greenhouse.py;
    tokens = ../../design/tokens/greenhouse/tokens.json;
    plex = "${pkgs.ibm-plex}/share/fonts/truetype";
    py = "${pkgs.python3}/bin/python3";

    art =
      pkgs.runCommand "greenhouse-art" {
        nativeBuildInputs = [pkgs.resvg];
      } ''
        mkdir -p $out
        ${py} ${helper} svg ${tokens} $out
        render() { resvg --skip-system-fonts --use-fonts-dir ${plex} "$@"; }
        render -w 1302 $out/banner-light.svg $out/banner-light.png
        render -w 1302 $out/banner-dark.svg $out/banner-dark.png
        for s in 440 536; do render -w $s -h $s $out/mark.svg $out/mark-$s.png; done
        for s in 16 32 72 114 144 180 512; do render -w $s -h $s $out/tile.svg $out/tile-$s.png; done
        ${py} ${helper} ico $out/favicon.ico $out/tile-16.png $out/tile-32.png
      '';

    # Plex Sans Arabic carries Plex Sans's Latin: one family for both scripts.
    fonts =
      pkgs.runCommand "greenhouse-fonts" {
        nativeBuildInputs = [(pkgs.python3.withPackages (p: [p.fonttools p.brotli]))];
      } ''
        mkdir -p $out
        for w in Regular SemiBold; do
          pyftsubset ${plex}/IBMPlexSansArabic-$w.ttf \
            --unicodes="U+0000-00FF,U+0131,U+0152-0153,U+02C6,U+02DA,U+02DC,U+2000-206F,U+20AC,U+2122,U+2190-2193,U+2212,U+FEFF,U+FFFD,U+0600-06FF,U+0750-077F,U+FB50-FDFF,U+FE70-FEFC" \
            --layout-features='*' --flavor=woff2 --output-file=$out/$w.woff2
        done
      '';

    css = pkgs.runCommand "greenhouse.css" {} ''
      ${py} ${helper} css ${tokens} ${art} ${fonts}/Regular.woff2 ${fonts}/SemiBold.woff2 $out
    '';

    web = pkgs.runCommand "greenhouse-web-${pkgs.jellyfin-web.version}" {} ''
      mkdir -p $out/share
      # Real files: Jellyfin serves a symlink as its target path, not its content.
      cp -r --no-preserve=mode ${pkgs.jellyfin-web}/share/jellyfin-web $out/share/jellyfin-web
      ${py} ${helper} patch-web $out/share/jellyfin-web ${art} ${tokens}
    '';

    # pkgs.jellyfin's wrapper passes --webdir=<jellyfin-web>; point it at
    # greenhouse-web. Everything else is the stock build, symlinked.
    jellyfin =
      pkgs.runCommand "jellyfin-greenhouse-${pkgs.jellyfin.version}" {
        inherit (pkgs.jellyfin) version meta;
        passthru = {inherit (pkgs.jellyfin) version;};
      } ''
        mkdir -p $out/bin
        for e in ${pkgs.jellyfin}/*; do
          [ "$(basename "$e")" = bin ] || ln -s "$e" $out/
        done
        old=${pkgs.jellyfin-web}/share/jellyfin-web
        grep -q -- "--webdir=$old" ${pkgs.jellyfin}/bin/jellyfin \
          || { echo "jellyfin wrapper no longer passes --webdir=$old" >&2; exit 1; }
        sed "s|--webdir=$old|--webdir=${web}/share/jellyfin-web|" ${pkgs.jellyfin}/bin/jellyfin > $out/bin/jellyfin
        chmod +x $out/bin/jellyfin
      '';

    tizenSrc = pkgs.fetchFromGitHub {
      owner = "jellyfin";
      repo = "jellyfin-tizen";
      rev = "31408c121e34e73c9f50c4e201c05e95140675df"; # master, 2025-10-24
      hash = "sha256-2GiJirR9hAS1vuDuTZK2cem8Ulziryzs1xWvd5QHjEo=";
    };
    tizen = pkgs.runCommand "greenhouse-tizen-${pkgs.jellyfin-web.version}" {} ''
      ${py} ${helper} tizen ${web}/share/jellyfin-web ${tizenSrc} ${art} $out
    '';

    # The Tizen CLI (tizen, sdb) is not in nixpkgs: vitalets/tizen-webos-sdk,
    # pinned by digest (the image install-jellyfin-tizen builds on, ~1.1 GB).
    sdkImage = "docker.io/vitalets/tizen-webos-sdk:3.0@sha256:c3856acbc93a2019434941c6f1a535cb0a801d77d3a2308136c2985d99356b29";
    tvInstall = pkgs.writeShellApplication {
      name = "greenhouse-tv-install";
      runtimeInputs = [pkgs.coreutils pkgs.docker-client pkgs.openssl];
      text = ''
        usage() {
          cat <<EOF
        usage: greenhouse-tv-install <tv-ip> [--wgt-only]

        Signs the Greenhouse TV app (jellyfin-tizen + the patched web client,
        ${tizen}) with your Tizen author certificate and installs it on the
        Samsung TV over sdb (port 26101). The TV must be in Developer Mode with
        this machine's IP as the host IP. --wgt-only: just write Greenhouse.wgt
        to the current directory.

        The author certificate is created on the first run and kept in
        ''${GREENHOUSE_TV_STATE:-~/.local/share/greenhouse-tv} (author.p12 +
        password). Keep it: the TV only accepts an update signed by the same
        author; with a new one, uninstall Greenhouse on the TV first.
        EOF
        }
        [ $# -ge 1 ] || { usage; exit 2; }
        case "$1" in -h | --help) usage; exit 0 ;; esac
        tv=$1
        wgt_only=''${2:-}
        state=''${GREENHOUSE_TV_STATE:-$HOME/.local/share/greenhouse-tv}
        mkdir -p "$state"
        chmod 700 "$state"
        if [ ! -s "$state/password" ]; then
          (umask 077; openssl rand -hex 16 > "$state/password")
        fi
        out=$PWD
        docker run --rm -i \
          -e TV="$tv" -e WGT_ONLY="$wgt_only" -e HOST_UID="$(id -u)" \
          -v ${tizen}:/app:ro \
          -v "$state":/state \
          -v "$out":/out \
          --network host \
          --entrypoint /bin/bash \
          ${sdkImage} -s <<'EOS'
        set -euo pipefail
        export PATH=$PATH:/home/developer/tizen-studio/tools:/home/developer/tizen-studio/tools/ide/bin
        pw=$(cat /state/password)
        if [ ! -s /state/author.p12 ]; then
          echo "greenhouse: creating the Tizen author certificate (first run)"
          tizen certificate -a greenhouse -p "$pw" -c EG -n Greenhouse -f greenhouse
          cp ~/tizen-studio-data/keystore/author/greenhouse.p12 /state/author.p12
        fi
        tizen security-profiles add -n greenhouse -a /state/author.p12 -p "$pw" >/dev/null
        work=$(mktemp -d)
        cp -r /app/. "$work/app"
        chmod -R u+w "$work/app"
        tizen build-web -- "$work/app" >/dev/null
        tizen package -t wgt -s greenhouse -o "$work" -- "$work/app/.buildResult"
        wgt=$(ls "$work"/*.wgt)
        cp "$wgt" /out/Greenhouse.wgt
        chown "$HOST_UID" /out/Greenhouse.wgt 2>/dev/null || true
        echo "greenhouse: wrote Greenhouse.wgt"
        [ "$WGT_ONLY" = --wgt-only ] && exit 0
        sdb connect "$TV:26101"
        name=$(sdb devices | awk -v ip="$TV" 'index($1, ip) == 1 {print $3}')
        [ -n "$name" ] || { echo "greenhouse: TV $TV not listed by sdb (Developer Mode on, host IP set?)" >&2; exit 1; }
        tizen install -n /out/Greenhouse.wgt -t "$name"
        echo "greenhouse: installed on $name"
        EOS
      '';
    };
  in {
    inherit art css web jellyfin tizen tvInstall;
  };
in {
  flake.greenhouse = mkGreenhouse;
  perSystem = {pkgs, ...}: let
    g = mkGreenhouse pkgs;
  in {
    packages = {
      greenhouse-art = g.art;
      greenhouse-css = g.css;
      greenhouse-web = g.web;
      jellyfin-greenhouse = g.jellyfin;
      greenhouse-tizen = g.tizen;
      greenhouse-tv-install = g.tvInstall;
    };
  };
}
