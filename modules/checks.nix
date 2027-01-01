# Eval-only checks: `nix build .#checks.x86_64-linux.<host>-eval` (or
# `nix flake check`) forces evaluation of every nixosConfiguration without
# building it. The drvPath string has its context discarded, so the check
# derivation does not depend on (and never builds) the system closure.
#
# design-contrast: the colour-role contract of docs/plans/2026-11-17-design-
# system.md (extra/theme-palette.py CONTRACT) holds for the static Catppuccin
# palettes and for wallpaper palettes generated (matugen + the same generator
# the hosts run) from both bundled default wallpapers, in light and dark; and
# no themed module hardcodes a hex colour (modules/theme.nix is the one place);
# the chart palette (dataPalette) keeps its contrast, colour-blind separation
# and slot-1 hue rules on both papers (packages/design-data-check.py).
#
# phone-profile: butternut's phone profile (dictation-server, phone.profile)
# has exactly the shape the app parses (data classes of apps/phone/…/
# profile/Profile.kt, walked by dictation/phone-profile-check.py) and the
# values it relies on (version, servers, four hashed Parakeet files).
#
# phone-fleet: apps/phone/core/src/main/assets/fleet.json is a fresh render of
# the hosts registry (modules/packages/phone-fleet.nix).
# phone-design: Grove's generated resources (modules/packages/phone-design.nix:
# palette.xml light/dark, the Plex fonts, their licence) are checked in exactly
# as a fresh render writes them, and the ink keeps its contrast contract.
#
# design-tokens: the web targets' CSS and JSON tokens (modules/packages/
# design-tokens.nix) are checked in under design/tokens exactly as a fresh
# render writes them: no changed, missing or extra file.
#
# attn-wiring: hazel and butternut run attn instead of ActivityWatch (the
# attn feature): daemon + sensor, a shared dir:// sink (group attn-sink,
# synced by Syncthing), agent-net for the metered
# policy, swayidle's extra idle/resume entry, awatcher, the fish cwd hook,
# SWAYSOCK in the user manager, distinct device ids, no ActivityWatch units.
#
# diary-llm-privacy: peacelily's llama-swap keeps no request or response
# bodies; diary:9b (diary text goes through it) has no prompt cache, no
# checkpoints, drafting or /slots, one slot and a short ttl; the embedder has
# no prompt cache or /slots; no entry has a verbose or on-disk option (design
# 2027-01-01 §5.4a).
{
  lib,
  self,
  ...
}: {
  # All hosts are x86_64-linux (the only entry in `systems`).
  perSystem = {
    pkgs,
    self',
    ...
  }: let
    generator = ./nixos/extra/theme-palette.py;
    wallpapers = lib.importJSON ./nixos/features/wallpaper/meta.json;
    image = m:
      pkgs.fetchurl {
        inherit (m) url hash;
        name = m.file;
      };
    paletteJson = mode:
      pkgs.writeText "catppuccin-${mode}.json" (builtins.toJSON (
        lib.filterAttrs (k: v: builtins.isString v || k == "accentName")
        (builtins.removeAttrs self.palettes.catppuccin.${mode} ["noHash"])
      ));
    # Linen (the apps' paper) as-is and with each app's ink applied, light
    # and dark in one file. `ink` marks the palette as inked, so --check also
    # holds accent/accentText/selection to text grade on ground, sheet and
    # control (theme-palette.py INK_CONTRACT).
    jsonPalette = p:
      lib.filterAttrs (k: v: builtins.isString v || k == "accentName")
      (builtins.removeAttrs p ["noHash"]);
    linenJson = name: inked:
      pkgs.writeText "linen-${name}.json" (builtins.toJSON (lib.genAttrs ["light" "dark"] (mode:
            jsonPalette (inked mode) // {ink = name;})));
    linenChecks =
      [(linenJson "palette" (mode: self.palettes.linen.${mode}))]
      ++ lib.mapAttrsToList (app: ink:
        linenJson "ink-${app}" (mode: self.withInk self.palettes.linen.${mode} ink.${mode}))
      self.inks;
    # The chart palette (theme.nix dataPalette) per paper, light and dark in
    # one file each: the surfaces it sits on, and the marks with every app's
    # ink (slot 1 keeps its hue away from them).
    dataChecker = ./packages/design-data-check.py;
    modes = ["light" "dark"];
    dataSurfaces = name:
      pkgs.writeText "data-surfaces-${name}.json" (builtins.toJSON (lib.genAttrs modes (mode: {
        inherit (self.palettes.${name}.${mode}) surface surfaceContainerLow;
      })));
    dataMarks = name:
      pkgs.writeText "data-marks-${name}.json" (builtins.toJSON (lib.genAttrs modes (mode:
        self.dataPalette.${name}.${mode}
        // {inks = lib.unique (lib.mapAttrsToList (_: ink: ink.${mode}.accent) self.inks);})));
    # Themed modules: every .nix file that may read the palette
    # (wrappedPrograms/noctalia/noctalia.nix is the dead v4 config).
    nixOnly = name:
      builtins.path {
        path = ./. + "/${name}";
        name = "themed-${name}";
        filter = path: type:
          type == "directory" || (lib.hasSuffix ".nix" path && baseNameOf path != "noctalia.nix");
      };
    # What phone-design writes, as checked in (only those paths: Kotlin edits
    # don't rebuild the check).
    phoneRoot = ../apps/phone;
    phoneDesigned = lib.fileset.toSource {
      root = phoneRoot;
      fileset = lib.fileset.unions (map lib.fileset.maybeMissing [
        (phoneRoot + "/core/src/main/res/values/palette.xml")
        (phoneRoot + "/core/src/main/res/values-night/palette.xml")
        (phoneRoot + "/core/src/main/res/font")
        (phoneRoot + "/core/src/main/assets/licenses/IBM-Plex-OFL.txt")
        (phoneRoot + "/prune/src/main/res/values/palette_ink.xml")
        (phoneRoot + "/prune/src/main/res/values-night/palette_ink.xml")
      ]);
    };
    mossMain = ../apps/phone/moss/src/main;
    mossDesigned = lib.fileset.toSource {
      root = mossMain;
      fileset = lib.fileset.unions (map lib.fileset.maybeMissing [
        (mossMain + "/res/values/palette.xml")
        (mossMain + "/res/values-night/palette.xml")
      ]);
    };
    # What design-tokens writes, as checked in (every file under the directory,
    # so a stray one is reported too).
    tokensDir = ../design/tokens;
    tokensDesigned = lib.fileset.toSource {
      root = ../design;
      fileset = lib.fileset.maybeMissing tokensDir;
    };
    # butternut serves the phone profile (dictation-server, phone.enable).
    phoneProfile = self.nixosConfigurations.butternut.config.preferences.dictation-server.phone.profile;

    attnHosts = ["hazel" "butternut"];
    attnAsserts = h: let
      c = self.nixosConfigurations.${h}.config;
      hm = c.home-manager.users.${c.preferences.user.name};
      dev = c.services.attn.device;
      sensor = c.services.attn.sensor;
      noCtx = builtins.unsafeDiscardStringContext;
      checks = {
        "daemon and sensor enabled" = dev.enable && sensor.enable;
        "sink is the shared dir" = dev.sink == "dir:///var/lib/attn-sink";
        # The brain's: ssh-to-age of butternut's host key (hosts-registry hostKey).
        "recipients: brain and vault" =
          builtins.length dev.recipients == 2 && lib.elem "age15pkcy0rgfgvujumyd64td34rlg973sdmyl05ukd3x83lpudjng5qxqs3gp" dev.recipients;
        "daemon shares the sink with its group" = dev.sinkGroup == "attn-sink";
        "daemon may write the sink" =
          lib.elem "/var/lib/attn-sink" (lib.toList (c.systemd.services.attn-daemon.serviceConfig.ReadWritePaths or []))
          && lib.elem "attn-sink" (lib.toList (c.systemd.services.attn-daemon.serviceConfig.SupplementaryGroups or []));
        "owner (Syncthing) is in the sink group" = lib.elem "attn-sink" c.users.users.${c.preferences.user.name}.extraGroups;
        "raw/ is group-writable and sticky" = lib.any (lib.hasPrefix "d /var/lib/attn-sink/raw 3770 root attn-sink") c.systemd.tmpfiles.rules;
        "Syncthing skips the daemon's temp files" = lib.elem "(?d).*" (c.services.syncthing.settings.folders.attn-sink.ignorePatterns or []);
        "Syncthing folder is send-receive" = (c.services.syncthing.settings.folders.attn-sink.type or "sendreceive") == "sendreceive";
        # Syncthing chmods directories keeping setgid; the default seccomp
        # filter would refuse that on the setgid sink.
        "Syncthing may keep setgid on sink dirs" = !c.systemd.services.syncthing.serviceConfig.RestrictSUIDSGID;
        "sink dir is setgid 2770 for the group" =
          lib.filterAttrs (n: _: lib.elem n ["mode" "user" "group"])
          (c.systemd.tmpfiles.settings.attn-sink."/var/lib/attn-sink".d or {})
          == {
            mode = "2770";
            user = "root";
            group = "attn-sink";
          };
        "sink is a Syncthing folder" = (c.services.syncthing.settings.folders.attn-sink.path or null) == "/var/lib/attn-sink";
        "agent-net on the daemon's PATH" = lib.any (p: (p.pname or p.name) == "agent-net") c.systemd.services.attn-daemon.path;
        "daemon may open AF_NETLINK" = lib.hasInfix "AF_NETLINK" (noCtx c.systemd.units."attn-daemon.service".text);
        "swayidle keeps lock + screen-off and adds attn" = builtins.length hm.services.swayidle.timeouts == 3;
        "swayidle tells the sensor about idle" =
          lib.any (t: t.timeout == 180 && t.command == sensor.idleCommands.idle && t.resumeCommand == sensor.idleCommands.active)
          hm.services.swayidle.timeouts;
        "awatcher user service" = hm.systemd.user.services ? awatcher;
        # A swayidle restart drops a pending resume: clear the flag on start.
        "swayidle start clears the sensor's idle flag" =
          lib.elem "-${sensor.idleCommands.active}" (lib.toList (hm.systemd.user.services.swayidle.Service.ExecStartPre or []));
        # First deploy: aw-server may still hold 5600 for a moment.
        "daemon restarts slowly enough to outlast a port clash" = (c.systemd.services.attn-daemon.serviceConfig.RestartSec or null) == 5;
        "no ActivityWatch units" =
          !hm.services.activitywatch.enable
          && !(lib.any (lib.hasPrefix "activitywatch") (lib.attrNames hm.systemd.user.services));
        "Clockify extension gone" = !(lib.any (e: e.id == "pmjeegjhjdlccodhacdgbgfagbpmccpe") hm.programs.chromium.extensions);
        "SWAYSOCK imported into the user manager" =
          hm.wayland.windowManager.sway.systemd.enable && lib.elem "SWAYSOCK" hm.wayland.windowManager.sway.systemd.variables;
        "fish cwd hook" = lib.hasInfix "attn-sensor.sock" (noCtx c.programs.fish.interactiveShellInit);
      };
    in
      lib.mapAttrsToList (name: ok: lib.assertMsg ok "attn-wiring: ${h}: ${name}") checks;
    # The brain runs on butternut only.
    brainOn = h: let
      c = self.nixosConfigurations.${h}.config;
      b = c.services.attn.brain;
      ignores = c.services.syncthing.settings.folders.attn-sink.ignorePatterns or [];
    in
      if h == "butternut"
      then [
        (lib.assertMsg b.enable "attn-wiring: butternut: brain enabled")
        (lib.assertMsg (b.source == "dir:///var/lib/attn-sink") "attn-wiring: butternut: brain reads the shared sink")
        (lib.assertMsg (b.keysFromHostKey && b.identityFile == null && b.dbKeyFile == null) "attn-wiring: butternut: brain keys from the host key")
        (lib.assertMsg (b.sinkGroup == "attn-sink") "attn-wiring: butternut: brain in the sink group")
        (lib.assertMsg (b.devicesFile == "/var/lib/attn-brain/devices.json") "attn-wiring: butternut: devices file outside git")
        (lib.assertMsg (b.recipients == c.services.attn.device.recipients) "attn-wiring: butternut: brain encrypts to the same recipients")
        (lib.assertMsg (lib.elem "/raw/${b.deviceId}" ignores) "attn-wiring: butternut: Syncthing ignores the brain's own raw dir")
      ]
      else [(lib.assertMsg (!c.services.attn.brain.enable) "attn-wiring: ${h}: no brain")];
    # Diary text goes through peacelily's llama-swap.
    llmPrivacyAsserts = let
      s = self.nixosConfigurations.peacelily.config.services.llama-swap.settings;
      diary = s.models."diary:9b" or {};
      embedder = s.models."qwen3-embedding:0.6b" or {};
      words = cmd: lib.filter (w: w != "") (lib.splitString " " (lib.replaceStrings ["\n" "\t"] [" " " "] cmd));
      # Prompts in the log, or slots/caches on disk.
      banned = ["-v" "--verbose" "--log-verbose" "-lv" "--verbosity" "--log-verbosity" "--log-prompts-dir" "--slot-save-path" "--cache-disk"];
      leaky = lib.filterAttrs (_: m: lib.intersectLists banned (words m.cmd) != []) s.models;
      # "[flag] [value]" ([value] null: the flag alone) is in [m]'s command,
      # and no other use of the flag (a later one would win): [names] are all
      # of its llama-server spellings, the first the one expected.
      sets = m: names: value: let
        w = words (m.cmd or "");
      in
        lib.hasInfix " ${lib.concatStringsSep " " ([(lib.head names)] ++ lib.optional (value != null) value)} " " ${lib.concatStringsSep " " w} "
        && lib.count (x: lib.elem x names) w == 1;
      has = m: flag: lib.elem flag (words (m.cmd or ""));
      # llama-server reads any flag from LLAMA_ARG_*; the slots debug env
      # puts prompts in /slots.
      badEnv = lib.filter (e: lib.hasPrefix "LLAMA_ARG_" e || lib.hasPrefix "LLAMA_SERVER_SLOTS_DEBUG" e) (diary.env or []);
      checks = {
        "captureBuffer must be 0 (request/response capture off)" = (s.captureBuffer or null) == 0;
        "logRequests must be false" = (s.logRequests or null) == false;
        "diary:9b must exist" = diary ? cmd;
        "diary:9b must run with --cache-ram 0" = sets diary ["--cache-ram" "-cram"] "0";
        "diary:9b must run with --no-cache-prompt" = has diary "--no-cache-prompt";
        "diary:9b must run with --ctx-checkpoints 0" = sets diary ["--ctx-checkpoints" "-ctxcp" "--swa-checkpoints"] "0";
        "diary:9b must run with --parallel 1" = sets diary ["--parallel" "-np"] "1";
        "diary:9b must run without --spec-type (no drafting)" = !(has diary "--spec-type");
        "diary:9b must run with --no-slots" = sets diary ["--no-slots" "--slots"] null;
        "diary:9b must have no LLAMA_ARG_* or LLAMA_SERVER_SLOTS_DEBUG env (${toString badEnv})" = badEnv == [];
        "diary:9b must unload within 300 s idle (0 < ttl <= 300)" = (diary.ttl or 0) > 0 && diary.ttl <= 300;
        "diary:9b must be unlisted" = (diary.unlisted or false) == true;
        "qwen3-embedding:0.6b must run with --cache-ram 0" = sets embedder ["--cache-ram" "-cram"] "0";
        "qwen3-embedding:0.6b must run with --no-slots" = sets embedder ["--no-slots" "--slots"] null;
        "no model may log prompts or write slots/cache to disk (${toString (lib.attrNames leaky)})" = leaky == {};
      };
    in
      lib.mapAttrsToList (name: ok: lib.assertMsg ok "diary-llm-privacy: ${name}") checks;
    attnDeviceIds =
      map (h: self.nixosConfigurations.${h}.config.services.attn.device.deviceId) attnHosts
      ++ [self.nixosConfigurations.butternut.config.services.attn.brain.deviceId];
  in {
    checks =
      lib.mapAttrs' (name: nixos:
        lib.nameValuePair "${name}-eval" (
          pkgs.runCommand "${name}-eval" {} ''
            echo ${builtins.unsafeDiscardStringContext nixos.config.system.build.toplevel.drvPath} > $out
          ''
        ))
      self.nixosConfigurations
      // {
        design-contrast =
          pkgs.runCommand "design-contrast" {
            nativeBuildInputs = [pkgs.python3 pkgs.matugen pkgs.gnugrep];
          } ''
            set -u
            fail=0
            echo "== Catppuccin (modules/theme.nix)"
            python3 ${generator} --check ${paletteJson "light"} --check ${paletteJson "dark"} || fail=1
            echo "== Linen (modules/theme.nix), as-is and with each app's ink"
            python3 ${generator} ${lib.concatMapStringsSep " " (f: "--check ${f}") linenChecks} || fail=1
            ${lib.concatMapStrings (paper: ''
              echo "== chart palette on ${paper} (modules/theme.nix dataPalette)"
              python3 ${dataChecker} ${dataSurfaces paper} ${dataMarks paper} || fail=1
            '') ["catppuccin" "linen"]}

            mkdir -p empty
            for which in light dark; do
              case $which in
                light) img=${image wallpapers.light} ;;
                dark) img=${image wallpapers.dark} ;;
              esac
              for mode in light dark; do
                echo "== wallpaper ${"$"}{which} default, $mode mode"
                matugen image "$img" -m "$mode" --json hex --dry-run -q --source-color-index 0 </dev/null > m.json
                case $mode in
                  light) fb=${paletteJson "light"} ;;
                  dark) fb=${paletteJson "dark"} ;;
                esac
                python3 ${generator} --matugen m.json --mode "$mode" --fallback "$fb" \
                  --templates empty --out "out-$which-$mode" || fail=1
                python3 ${generator} --check "out-$which-$mode/palette.json" || fail=1
              done
            done

            echo "== hardcoded hex colours in themed modules"
            # A `#` right after a word character is a reference, not a colour
            # (nixpkgs#563577, owner/repo#123456).
            if grep -rnE '(^|[^[:alnum:]_])#[0-9a-fA-F]{6}\b' ${nixOnly "nixos"} ${nixOnly "wrappedPrograms"}; then
              echo "colours must come from the palette (modules/theme.nix)"; fail=1
            fi

            [ "$fail" = 0 ] || exit 1
            mkdir -p $out
            cp -r out-*/palette.json $out/ 2>/dev/null || true
            for d in out-*; do cp "$d/palette.json" "$out/$d.json"; done
            echo ok > $out/result
          '';

        phone-profile =
          pkgs.runCommand "phone-profile-check" {
            nativeBuildInputs = [pkgs.python3];
          } ''
            python3 ${./nixos/features/dictation/phone-profile-check.py} \
              ${../apps/phone/app/src/main/java/nixconf/phone/profile/Profile.kt} \
              ${phoneProfile}
            cp ${phoneProfile} $out
          '';

        phone-design = let
          inherit (self'.packages.phone-design) render roles moss;
        in
          pkgs.runCommand "phone-design-check" {
            nativeBuildInputs = [pkgs.python3 pkgs.diffutils];
          } ''
            set -u
            fail=0
            echo "== ink contrast"
            python3 ${./packages/phone-design.py} check ${roles} || fail=1
            echo "== Moss's ink contrast"
            python3 ${./packages/phone-design.py} check ${moss} || fail=1
            echo "== checked-in files vs a fresh render"
            cd ${render}
            for f in $(find moss -type f | sort); do
              if ! cmp -s "$f" "${mossDesigned}/''${f#moss/src/main/}"; then
                echo "differs or missing: apps/phone/$f"; fail=1
              fi
            done
            for f in $(find . -path ./moss -prune -o -type f -print | sort); do
              if ! cmp -s "$f" "${phoneDesigned}/$f"; then
                echo "differs or missing: apps/phone/''${f#./}"; fail=1
              fi
            done
            for f in $(cd ${phoneDesigned} && find core/src/main/res/font -type f 2>/dev/null); do
              [ -e "$f" ] || { echo "not generated: apps/phone/$f"; fail=1; }
            done
            [ "$fail" = 0 ] || { echo "regenerate: nix run .#phone-design"; exit 1; }
            touch $out
          '';

        phone-fleet = let
          inherit (self'.packages.phone-fleet) render;
        in
          pkgs.runCommand "phone-fleet-check" {nativeBuildInputs = [pkgs.diffutils];} ''
            if ! cmp -s ${render}/assets/fleet.json ${../apps/phone/core/src/main/assets/fleet.json}; then
              diff ${render}/assets/fleet.json ${../apps/phone/core/src/main/assets/fleet.json} || true
              echo "regenerate: nix run .#phone-fleet"; exit 1
            fi
            touch $out
          '';

        design-tokens = let
          inherit (self'.packages.design-tokens) render;
        in
          pkgs.runCommand "design-tokens-check" {
            nativeBuildInputs = [pkgs.diffutils pkgs.findutils];
          } ''
            set -u
            fail=0
            echo "== design/tokens vs a fresh render"
            cd ${render}
            for f in $(find . -type f | sort); do
              if ! cmp -s "$f" "${tokensDesigned}/tokens/$f"; then
                echo "differs or missing: design/tokens/''${f#./}"; fail=1
              fi
            done
            if [ -d ${tokensDesigned}/tokens ]; then
              for f in $(cd ${tokensDesigned}/tokens && find . -type f | sort); do
                [ -e "$f" ] || { echo "not generated: design/tokens/''${f#./}"; fail=1; }
              done
            fi
            [ "$fail" = 0 ] || { echo "regenerate: nix run .#design-tokens"; exit 1; }
            touch $out
          '';

        attn-wiring = assert lib.all lib.id (lib.concatMap attnAsserts attnHosts);
        assert lib.all lib.id (lib.concatMap brainOn attnHosts);
        assert lib.assertMsg (lib.unique attnDeviceIds == attnDeviceIds) "attn-wiring: device ids must differ between hosts";
          pkgs.runCommand "attn-wiring" {} "touch $out";

        diary-llm-privacy = assert lib.all lib.id llmPrivacyAsserts;
          pkgs.runCommand "diary-llm-privacy" {} "touch $out";
      };
  };
}
