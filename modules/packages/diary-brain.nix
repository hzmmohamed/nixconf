# diary-brain: the voice diary's server. Design: docs/plans/2026-11-28-voice-
# diary-design.md §11; protocol (what Grove implements): docs/plans/2026-11-29-
# diary-brain-protocol.md. The NixOS side is features/diary-brain.nix.
#
#   flake.diaryBrain.package {pkgs, python3Packages}
#                     the application, built against a Python package set: the
#                     CPU one by default, the CUDA one (cudaSupport) on a GPU
#                     host. Its checkPhase runs tests/ (synthetic fixtures, a
#                     fake Whisper), so every build of it is tested.
#   flake.diaryBrain.models pkgs
#                     pinned CTranslate2 Whisper models, so the service never
#                     downloads anything (it has no network).
#   packages.diary-brain, checks.diary-brain   the CPU build.
#
# The PDY1 reader is apps/phone/grove/tools/diary_recover.py and the tests use the
# phone's golden fixture, signing vectors and mood words: all symlinks in the
# source tree, replaced by copies here.
{lib, ...}: let
  source = pkgs:
    pkgs.runCommand "diary-brain-src" {} ''
      cp -r ${./diary-brain} $out
      chmod -R u+w $out
      rm $out/diary_brain/diary_recover.py $out/tests/golden $out/tests/sig-vectors.json $out/tests/MoodWords.kt
      cp ${../../apps/phone/grove/tools/diary_recover.py} $out/diary_brain/diary_recover.py
      cp -r ${../../apps/phone/grove/src/test/resources/diary/golden} $out/tests/golden
      cp ${../../apps/phone/grove/src/test/resources/diary/sig-vectors.json} $out/tests/sig-vectors.json
      cp ${../../apps/phone/grove/src/main/java/nixconf/grove/MoodWords.kt} $out/tests/MoodWords.kt
    '';

  package = {
    pkgs,
    python3Packages ? pkgs.python3Packages,
  }:
    python3Packages.buildPythonApplication {
      pname = "diary-brain";
      version = "0.1.0";
      pyproject = true;
      src = source pkgs;
      build-system = [python3Packages.setuptools];
      dependencies = with python3Packages; [
        cryptography
        sqlcipher3
        numpy
        av
        faster-whisper
      ];
      checkPhase = ''
        runHook preCheck
        python -m unittest discover -s tests -v
        runHook postCheck
      '';
      pythonImportsCheck = ["diary_brain.service"];
      meta = {
        description = "Voice diary server: sealed uploads over the tailnet, open-weight Whisper transcripts";
        mainProgram = "diary-brain";
      };
    };

  # Whisper large-v3-turbo as CTranslate2 (faster-whisper's `large-v3-turbo`
  # alias: mobiuslabsgmbh/faster-whisper-large-v3-turbo, since renamed
  # dropbox-dash/…), pinned to a revision; hashes are Hugging Face's LFS
  # sha256 (model.bin) and nix-prefetch of the small files (2026-11-29).
  hfModel = pkgs: {
    name,
    repo,
    rev,
    files,
  }:
    pkgs.linkFarm name (lib.mapAttrsToList (file: hash: {
        name = file;
        path = pkgs.fetchurl {
          name = "${name}-${file}";
          url = "https://huggingface.co/${repo}/resolve/${rev}/${file}";
          inherit hash;
        };
      })
      files);

  models = pkgs: {
    large-v3-turbo = hfModel pkgs {
      name = "faster-whisper-large-v3-turbo";
      repo = "dropbox-dash/faster-whisper-large-v3-turbo";
      rev = "0a363e9161cbc7ed1431c9597a8ceaf0c4f78fcf";
      files = {
        "model.bin" = "sha256-52Yg+D1fW2nv09h+PcGAwb0h35++us/UM15eHvzAGNo=";
        "config.json" = "sha256-sCU+psDTvqax4Z6RoCrP07U/RGc2Lvy1o+axbJs6m34=";
        "preprocessor_config.json" = "sha256-fMxixvJ2WvHztGwAybWJRCaDWgUCHIucAe7LbftUJxE=";
        "tokenizer.json" = "sha256-KXsTNyrEORYoVkT7loet08xi7ioa22DaPcJcyUwYcf0=";
        "vocabulary.json" = "sha256-xpJg8qsm1lm3w5j5orK0jtDfFsO0fXMmeC/Zy6cWkME=";
      };
    };
  };
in {
  flake.diaryBrain = {inherit package models;};

  perSystem = {pkgs, ...}: let
    cpu = package {inherit pkgs;};
  in {
    packages.diary-brain = cpu;
    checks.diary-brain = cpu;
  };
}
