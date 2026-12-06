# Dictation training lab hub (docs/plans/2026-11-25-dictation-training-lab-
# design.md): `dictate-lab serve` as a user service. Every delivered draft
# (Pollen, `dictate` on the laptops) is uploaded here and normalized into
# ~/<dataDir>/drafts/<origin>/<id>/ (meta.json, segments.jsonl, audio.opus);
# later stages (suspects, the correction game, vocabulary and rules) read it.
# `dictate-lab analyse` (hourly) adds heuristic suspects; `dictate-lab mine`
# (the dictation feature, on every host with a labUrl) adds the user's edits
# to dictated agent prompts; `dictate-lab census` prints the counts. The
# correction game (game.html, plan 4) is served at / with the fleet palette:
# light, and dark under prefers-color-scheme (the viewer's mode, not this
# host's).
#
# Reach: the tailnet only. The port is not in preferences.trustedNetworks,
# and the server itself lets in loopback and the user's own untagged
# tailnet devices only (`tailscale whois`; anything else gets 403). Runs as
# the user (the data is the user's): the host needs lingering (butternut's
# agent-host sets it). Retention: full audio is dropped after `audioDays`
# except `keepAudioLanguages`; text and segments are kept.
{self, ...}: {
  flake.nixosModules.dictation-lab = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.dictation-lab;
    user = config.preferences.user.name;
    home = config.users.users.${user}.home;

    lab = self.packages.${pkgs.stdenv.hostPlatform.system}.dictate-lab;
    vocabFile = pkgs.writeText "dictation-vocabulary.json" (builtins.toJSON self.dictationVocabulary);
    # The Whisper prompts the fleet sends today, so the card can tell which
    # hints a draft had from its prompt_sha (desktop drafts also carry the
    # text; the phone's sha matches the fleet prompt).
    promptsFile = pkgs.writeText "dictation-prompts.json" (builtins.toJSON (lib.unique (
      [(lib.concatStringsSep ", " self.dictationVocabulary + ".")]
      ++ lib.optional (config.preferences ? dictation) config.preferences.dictation.prompt
      ++ lib.optional (config.preferences ? dictation-server) config.preferences.dictation-server.phone.prompt
    )));

    path = lib.makeBinPath [config.services.tailscale.package pkgs.opus-tools];

    # The game page's colours: CSS custom properties from both palettes.
    inherit (config.preferences.theme) palette;
    vars = p:
      lib.concatStrings (lib.mapAttrsToList (name: key: "--${name}: ${p.${key}}; ") {
        surface = "surface";
        surface-container-low = "surfaceContainerLow";
        surface-container = "surfaceContainer";
        fg = "fg";
        fg-muted = "fgMuted";
        accent = "accent";
        on-accent = "onAccent";
        outline-variant = "outlineVariant";
        error = "error";
        success = "success";
        warning = "warning";
      });
    labCss = pkgs.writeText "dictation-lab.css" ''
      :root { ${vars palette.light}--font: "${self.design.type.family.ui}"; }
      @media (prefers-color-scheme: dark) { :root { ${vars palette.dark}} }
    '';
    dataDir = "${home}/${cfg.dataDir}";
  in {
    options.preferences.dictation-lab = {
      port = lib.mkOption {
        type = lib.types.port;
        default = 8181;
        description = "Port of the lab's inbox (tailnet only).";
      };

      dataDir = lib.mkOption {
        type = lib.types.str;
        default = ".local/state/dictation/lab";
        description = "Where drafts are kept, relative to the user's home.";
      };

      audioDays = lib.mkOption {
        type = lib.types.ints.positive;
        default = 90;
        description = "Days a draft's full audio is kept (text and segments are kept for good).";
      };

      keepAudioLanguages = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = ["ar"];
        description = "Languages whose audio is never pruned (the likeliest fine-tuning data).";
      };

      url = lib.mkOption {
        type = lib.types.str;
        readOnly = true;
        default = "http://${config.networking.hostName}.${self.tailnet.domain}:${toString cfg.port}";
        defaultText = lib.literalExpression ''"http://''${config.networking.hostName}.''${self.tailnet.domain}:''${toString port}"'';
        description = "The inbox URL clients upload to (MagicDNS FQDN).";
      };
    };

    config = {
      home-manager.users.${user} = {
        home.packages = [lab]; # dictate-lab census
        systemd.user.services.dictation-lab = {
          Unit.Description = "Dictation training lab: inbox for drafts (tailnet only)";
          Service = {
            ExecStart = "${lib.getExe lab} serve --data-dir ${dataDir} --port ${toString cfg.port} --page ${./dictation-lab/game.html} --css ${labCss} --vocab ${vocabFile} --prompts ${promptsFile}";
            Environment = ["PATH=${path}"];
            Restart = "on-failure";
            RestartSec = 10;
            Nice = 5;
          };
          Install.WantedBy = ["default.target"];
        };
        systemd.user.services.dictation-lab-prune = {
          Unit.Description = "Dictation training lab: drop old draft audio";
          Service = {
            Type = "oneshot";
            ExecStart = "${lib.getExe lab} prune --data-dir ${dataDir} --audio-days ${toString cfg.audioDays} --keep-lang ${lib.escapeShellArgs cfg.keepAudioLanguages}";
          };
        };
        # Heuristic suspects of new drafts (no model; plan 3).
        systemd.user.services.dictation-lab-analyse = {
          Unit.Description = "Dictation training lab: find likely transcription mistakes";
          Service = {
            Type = "oneshot";
            Nice = 10;
            ExecStart = "${lib.getExe lab} analyse --data-dir ${dataDir} --vocab ${vocabFile} --hunspell ${pkgs.hunspell}/bin/hunspell --dict ${pkgs.hunspellDicts.en_US}/share/hunspell/en_US";
          };
        };
        systemd.user.timers.dictation-lab-analyse = {
          Unit.Description = "Find likely dictation mistakes hourly";
          Timer = {
            OnCalendar = "hourly";
            Persistent = true;
          };
          Install.WantedBy = ["timers.target"];
        };
        systemd.user.timers.dictation-lab-prune = {
          Unit.Description = "Drop old dictation lab audio daily";
          Timer = {
            OnCalendar = "daily";
            Persistent = true;
            RandomizedDelaySec = "1h";
          };
          Install.WantedBy = ["timers.target"];
        };
      };

      persistance.data.directories = [cfg.dataDir];
    };
  };

  # The package (also used by `dictation` for `mine`), and its tests:
  # dictation-lab/tests, stdlib unittest, with a real hunspell.
  perSystem = {pkgs, ...}: {
    packages.dictate-lab = pkgs.writers.writePython3Bin "dictate-lab" {
      flakeIgnore = ["E501" "W503"];
    } (builtins.readFile ./dictation-lab/dictate-lab.py);

    checks.dictation-lab = pkgs.runCommand "dictation-lab-check" {nativeBuildInputs = [pkgs.python3 pkgs.opus-tools pkgs.hunspell];} ''
      cp -r ${./dictation-lab} dictation-lab
      export HOME=$TMPDIR
      export DICTATE_TEST_HUNSPELL_DICT=${pkgs.hunspellDicts.en_US}/share/hunspell/en_US
      python3 -m unittest discover -s dictation-lab/tests -v
      touch $out
    '';
  };
}
