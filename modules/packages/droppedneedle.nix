# DroppedNeedle (github.com/DroppedNeedle/DroppedNeedle, AGPL-3.0; MusicSeerr
# before v3): the upstream release binaries (Rust, glibc-linked) and web UI,
# patched for the store. Upstream builds them in CI; a source build would
# need the Rust workspace and the frontend's npm tree for the same result.
# Bump: version + both hashes (`nix store prefetch-file <url>`; upstream's
# SHA256SUMS lists the same digests in hex). Used by features/droppedneedle.nix.
{...}: {
  perSystem = {
    pkgs,
    lib,
    ...
  }: let
    version = "3.5.0";
    release = "https://github.com/DroppedNeedle/DroppedNeedle/releases/download/v${version}";
    server = pkgs.fetchurl {
      url = "${release}/droppedneedle-v${version}-x86_64-linux.tar.gz";
      hash = "sha256-JYUtwxRocLD2U3xL17G9E8x+BTLvICbYKpkJdqmboQ8=";
    };
    webUi = pkgs.fetchurl {
      url = "${release}/droppedneedle-frontend-v${version}.tar.gz";
      hash = "sha256-7G5H+4j4VXYRLB594Zrw+zSZAgGrkqzpP9pUJadmZjw=";
    };
  in {
    packages.droppedneedle = pkgs.stdenv.mkDerivation {
      pname = "droppedneedle";
      inherit version;
      srcs = [server webUi];
      sourceRoot = ".";
      nativeBuildInputs = [pkgs.autoPatchelfHook];
      buildInputs = [pkgs.stdenv.cc.cc.lib];
      installPhase = ''
        runHook preInstall
        # The server runs droppedneedle-tool from its own folder.
        install -Dm755 -t $out/lib/droppedneedle droppedneedle-v${version}-x86_64-linux/droppedneedle{,-tool}
        mkdir -p $out/bin $out/share/droppedneedle
        ln -s $out/lib/droppedneedle/droppedneedle{,-tool} $out/bin/
        cp -r droppedneedle-frontend-v${version}/static $out/share/droppedneedle/static
        runHook postInstall
      '';
      # For DROPPEDNEEDLE_STATIC_DIR and COMMIT_TAG.
      passthru = {
        staticDir = "share/droppedneedle/static";
        commitTag = "v${version}";
      };
      meta = {
        description = "Self-hosted music request, discovery and playback (MusicBrainz, slskd, Subsonic/Jellyfin APIs)";
        homepage = "https://github.com/DroppedNeedle/DroppedNeedle";
        license = lib.licenses.agpl3Only;
        sourceProvenance = [lib.sourceTypes.binaryNativeCode];
        platforms = ["x86_64-linux"];
        mainProgram = "droppedneedle";
      };
    };
  };
}
