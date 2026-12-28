# Read the selected text aloud, anywhere (Sway): select, press the key.
#
#   Mod4+t       speak the primary selection (the clipboard if it is
#                empty); press again to stop
#   Mod4+Ctrl+t  pause / resume
#   launcher     "Speak selection" (the primary selection survives the
#                launcher taking focus)
#
# Works in T3 Code and every other app: selecting text sets the Wayland
# primary selection, so nothing is copied.
#
# Voice: Kokoro v1.0 `af_river`, the one voice every device uses
# (self.ttsModels, modules/tts-models.nix), synthesized locally on the CPU
# (sherpa-onnx), so it works offline and costs no traffic. The text is
# cleaned (speak-selection/textprep.py: markdown markers dropped, links
# read as their domain, code blocks as a short cue) and streamed sentence
# by sentence into pw-cat; the first chunk is the first clause, so speech
# starts in about 2 s. Nothing stays loaded between uses.
#
# Design: docs/plans/2026-12-06-speak-selection-design.md.
{self, ...}: {
  flake.nixosModules.speak-selection = {
    config,
    lib,
    options,
    pkgs,
    ...
  }: let
    cfg = config.preferences.speak-selection;
    user = config.preferences.user.name;
    tts = self.ttsModels pkgs;
    pauseKey = "Mod4+Ctrl+${lib.last (lib.splitString "+" cfg.key)}";

    python = pkgs.python3.withPackages (ps: [ps.sherpa-onnx]);
    speakSelection =
      pkgs.runCommand "speak-selection" {
        nativeBuildInputs = [pkgs.makeWrapper];
        meta.mainProgram = "speak-selection";
      } ''
        mkdir -p $out/share/speak-selection $out/bin
        cp ${./speak-selection/speak-selection.py} $out/share/speak-selection/speak-selection.py
        cp ${./speak-selection/textprep.py} $out/share/speak-selection/textprep.py
        makeWrapper ${python}/bin/python3 $out/bin/speak-selection \
          --add-flags "-I $out/share/speak-selection/speak-selection.py" \
          --prefix PATH : ${lib.makeBinPath [pkgs.wl-clipboard pkgs.libnotify pkgs.glib pkgs.pipewire pkgs.poppler-utils pkgs.ffmpeg-headless]} \
          --set SPEAK_MODEL ${tts.kokoro} \
          --set SPEAK_SPEAKER ${toString tts.voice.speaker} \
          --set SPEAK_SPEED ${toString cfg.speed} \
          --set SPEAK_THREADS ${toString cfg.threads} \
          --set SPEAK_KEY ${lib.escapeShellArg cfg.key}
      '';
    exe = lib.getExe speakSelection;
  in {
    options.preferences.speak-selection = {
      key = lib.mkOption {
        type = lib.types.str;
        default = "Mod4+t";
        description = "Speak / stop key; Mod4+Ctrl+<same key> pauses.";
      };
      speed = lib.mkOption {
        type = lib.types.numbers.positive;
        default = 1.0;
        description = "Speech rate (1.0 = the voice's own pace).";
      };
      threads = lib.mkOption {
        type = lib.types.ints.positive;
        default = 4;
        description = "CPU threads for synthesis.";
      };
    };

    # Thunar right-click (thunar-actions, where the desktop is on): read a
    # file aloud now, or render it to <name>.opus next to it.
    config.preferences = lib.optionalAttrs (options.preferences ? thunar) {
      thunar.actions = let
        readable = {
          patterns = "*.txt;*.md;*.markdown;*.pdf;*.TXT;*.MD;*.PDF";
          directories = false;
        };
      in {
        read-aloud =
          readable
          // {
            name = "Read aloud";
            icon = "audio-speakers";
            description = "Read this file aloud (${cfg.key} stops, ${pauseKey} pauses)";
            command = "${exe} file %f";
          };
        make-audio-file =
          readable
          // {
            name = "Make audio file";
            icon = "audio-x-generic";
            description = "Write this file as speech to an .opus file next to it";
            command = "${exe} render %f";
          };
      };
    };

    config.home-manager.users.${user} = {
      home.packages = [speakSelection];

      xdg.desktopEntries.speak-selection = {
        name = "Speak selection";
        genericName = "Read selected text aloud";
        comment = "Read the selected text aloud (again to stop)";
        exec = exe;
        icon = "audio-speakers";
        categories = ["Utility" "Accessibility"];
        settings.Keywords = "speak;read;aloud;tts;text to speech;voice;selection;";
      };

      # mkOptionDefault: merge with HM's defaults and the other features'.
      wayland.windowManager.sway.config.keybindings = lib.mkOptionDefault {
        ${cfg.key} = "exec ${exe}";
        ${pauseKey} = "exec ${exe} pause";
      };
    };
  };

  # Text preparation and the controls (toggle, pause, stop), without the
  # model: speak-selection/tests, stdlib unittest.
  perSystem = {pkgs, ...}: {
    checks.speak-selection =
      pkgs.runCommand "speak-selection-check" {
        nativeBuildInputs = [pkgs.python3 pkgs.coreutils];
      } ''
        cp -r ${./speak-selection} speak-selection
        python3 -m unittest discover -s speak-selection/tests -v
        touch $out
      '';
  };
}
