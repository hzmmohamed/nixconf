# Text-to-speech model pin: flake-level data, read as `self.ttsModels pkgs`
# by every device that speaks, so the laptops (speak-selection feature) and
# the phone engine use the same file and the same voice
# (docs/plans/2026-12-06-speak-selection-design.md).
#
#   kokoroArchive  upstream tarball ({url; hash;}); the release tag is
#                  mutable, the hash pins the content
#   kokoro         Kokoro v1.0 int8 (sherpa-onnx export, 54 voices): a
#                  directory with model.int8.onnx, voices.bin, tokens.txt,
#                  espeak-ng-data/, lexicon-us-en.txt, dict/ (~175 MB)
#   voice          the one voice every device uses: speaker id 8 is
#                  `af_river` (id→name table in the model's ONNX metadata)
{...}: {
  flake.ttsModels = pkgs: rec {
    kokoroArchive = {
      url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2";
      hash = "sha256-csNHIwEH74oxCY7E1GimBSRL7vXx7QDbl++hNRiABlM=";
    };

    kokoro = pkgs.stdenvNoCC.mkDerivation {
      pname = "sherpa-onnx-kokoro-int8-multi-lang";
      version = "1.0";
      src = pkgs.fetchurl kokoroArchive;
      dontConfigure = true;
      dontBuild = true;
      installPhase = ''
        mkdir -p $out
        cp -r model.int8.onnx voices.bin tokens.txt espeak-ng-data lexicon-us-en.txt dict $out/
      '';
    };

    voice = {
      speaker = 8;
      name = "af_river";
    };
  };
}
