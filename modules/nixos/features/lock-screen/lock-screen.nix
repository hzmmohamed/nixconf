# The lock screen (part of the `swayidle` feature): hyprlock on Sway
# (ext-session-lock), design/lock-screen (picks 1A 2B 3 4A, calm by default).
#
#   lock-screen   the command (Mod4+Escape, swayidle's idle lock and
#                 before-sleep): one instance; the current wallpaper (palette
#                 `surface` when there is none); returns once hyprlock has
#                 locked, so suspend waits for it
#   disc          opaque `surface` circle, outline ring, clock + date; dots
#                 under the date while typing; ring accent while verifying,
#                 error when wrong, warning with caps lock
#   plates        `plates` below: one hyprlock image (the plate, drawn by
#                 lock-info as a PNG sized to its lines) + one label (its
#                 text) each. A plate with nothing to say is not drawn.
#                 No blur, fade, shadow or alpha.
#
# Options (preferences.lockScreen):
#   refreshSeconds        how often the plates refresh (default 5)
#   names                 "trusted" (default): agent projects and mail
#                         accounts only while a trusted network is up
#                         (/run/trusted-networks), counts elsewhere;
#                         "always" | "never"
#   ledger.enable         bottom-left plate: what happened since the lock
#   ledger.sources        any of agents, builds, mail, sync (sync only where
#                         Syncthing runs); waiting agents first, then newest
#   ledger.maxRows        rows before "and N more" (default 4)
#   ledger.stillWorking   a faint "N agents still working" under the rows
#   corner.battery        bottom-right plate lines: battery (while on battery
#   corner.phone            or charging), the phone via KDE Connect, now
#   corner.nowPlaying       playing (playerctl); the plate goes with the last
#
# A new idea = one entry in lock_info.py's PLATES (its lines) + one entry in
# `plates` here (its place and options) + its toggle.
{self, ...}: {
  flake.nixosModules.swayidle = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.lockScreen;
    d = self.design;
    selfpkgs = self.packages.${pkgs.stdenv.hostPlatform.system};
    pt = px: px * 3 / 4; # hyprlock font_size is in points at 96 dpi

    edge = 48; # plates' distance from the screen edges
    pad = d.space.lg; # lock_info.py PAD
    disc = 2 * d.lock.ringRadius; # outer diameter, ring included
    ring = d.lock.ringThickness;

    cornerLines = lib.filter (l: cfg.corner.${l}) ["battery" "phone" "nowPlaying"];

    # The plates: lock_info.py PLATES entries, where they sit and their options.
    plates = lib.filterAttrs (_: p: p.enable) {
      ledger = {
        inherit (cfg.ledger) enable;
        width = 420;
        halign = "left";
        font = d.type.family.ui;
        options = {inherit (cfg.ledger) sources maxRows stillWorking;};
      };
      corner = {
        enable = cornerLines != [];
        width = 280;
        halign = "right";
        font = d.type.family.mono; # its lines are padded to a fixed width
        options.lines = cornerLines;
      };
    };

    infoConfig = pkgs.writeText "lock-info.json" (builtins.toJSON {
      inherit (cfg) names;
      plates = lib.mapAttrs (_: p: {inherit (p) width;} // p.options) plates;
    });

    lockInfo =
      pkgs.runCommand "lock-info" {
        nativeBuildInputs = [pkgs.makeWrapper pkgs.python3];
        meta.mainProgram = "lock-info";
      } ''
        cp -r ${./.} src
        chmod -R u+w src
        (cd src && python3 -m unittest discover -s tests)
        install -Dm644 src/lock_info.py $out/share/lock-info/lock_info.py
        makeWrapper ${pkgs.python3}/bin/python3 $out/bin/lock-info \
          --add-flags $out/share/lock-info/lock_info.py \
          --set LOCK_INFO_CONFIG ${infoConfig} \
          --set LOCK_INFO_MAIL_CMD ${lib.getExe selfpkgs.mail-unread-status} \
          --set LOCK_INFO_BUILD_CMD ${lib.getExe selfpkgs.nix-build-status} \
          --set LOCK_INFO_SYNC_CMD ${lib.getExe selfpkgs.sync-status} \
          --set LOCK_INFO_PLAYERCTL ${lib.getExe pkgs.playerctl} \
          --set LOCK_INFO_BUSCTL ${pkgs.systemd}/bin/busctl \
          --set LOCK_INFO_MONO_FONT ${lib.escapeShellArg d.type.family.mono} \
          --set LOCK_INFO_GLYPH_FONT ${lib.escapeShellArg d.type.family.glyph}
      '';
    lockInfoExe = lib.getExe lockInfo;

    # One plate: the image (its PNG is a width x width canvas, the plate in
    # its bottom rows, so size = width keeps it 1:1) and the label, which
    # also redraws the PNG. $lockdir comes from lock-screen's runtime file.
    mkPlate = name: p: let
      sign = lib.optionalString (p.halign == "right") "-";
    in ''
      image {
        monitor =
        path = $lockdir/${name}.png
        size = ${toString p.width}
        rounding = 0
        border_size = 0
        reload_time = 1
        position = ${sign}${toString edge}, ${toString edge}
        halign = ${p.halign}
        valign = bottom
        zindex = 1
      }
      label {
        monitor =
        text = cmd[update:${toString (cfg.refreshSeconds * 1000)}] ${lockInfoExe} render ${name}
        font_family = ${p.font}
        font_size = ${toString (pt d.type.size.body)}
        color = $fg
        position = ${sign}${toString (edge + pad)}, ${toString (edge + pad)}
        halign = ${p.halign}
        valign = bottom
        zindex = 2
      }
    '';

    # hyprlock's config, rendered per mode (~/.config/hypr/hyprlock.conf
    # links to the current one); lock-screen sources it.
    mkHyprlockConfig = p: let
      rgb = name: "rgb(${p.noHash.${name}})";
    in ''
      $fg = ${rgb "fg"}

      general {
        hide_cursor = true
        ignore_empty_input = true
        text_trim = false
      }

      animations {
        enabled = false
      }

      # Under the wallpaper lock-screen adds.
      background {
        monitor =
        color = ${rgb "surface"}
        blur_passes = 0
        zindex = -2
      }

      # The disc. Its own dots are drawn in surface (invisible): the small
      # field below shows them.
      input-field {
        monitor =
        size = ${toString (disc - 2 * ring)}, ${toString (disc - 2 * ring)}
        position = 0, 0
        halign = center
        valign = center
        rounding = -1
        outline_thickness = ${toString ring}
        inner_color = ${rgb "surface"}
        outer_color = ${rgb "outline"}
        check_color = ${rgb "accent"}
        fail_color = ${rgb "error"}
        capslock_color = ${rgb "warning"}
        font_color = ${rgb "surface"}
        fade_on_empty = false
        placeholder_text =
        fail_text =
        zindex = 2
      }

      # Dots under the date (8 px, 4 px apart), only while typing.
      input-field {
        monitor =
        size = 160, 16
        position = 0, -46
        halign = center
        valign = center
        rounding = 0
        outline_thickness = 0
        inner_color = ${rgb "surface"}
        font_color = $fg
        check_color = ${rgb "accent"}
        fail_color = ${rgb "error"}
        capslock_color = ${rgb "warning"}
        swap_font_color = true
        dots_size = 0.5
        dots_spacing = 0.5
        dots_center = true
        fade_on_empty = true
        fade_timeout = 0
        placeholder_text =
        fail_text =
        zindex = 3
      }

      label {
        monitor =
        text = $TIME
        font_family = ${d.type.family.ui}
        font_size = ${toString (pt d.type.size.display)}
        color = $fg
        position = 0, 22
        halign = center
        valign = center
        zindex = 3
      }

      label {
        monitor =
        text = cmd[update:60000] ${pkgs.coreutils}/bin/date +'%A, %d %B'
        font_family = ${d.type.family.ui}
        font_size = ${toString (pt (d.lock.ringRadius / 6))}
        color = $fg
        position = 0, -14
        halign = center
        valign = center
        zindex = 3
      }

      ${lib.concatStrings (lib.mapAttrsToList mkPlate plates)}
    '';

    # lock-info's colours, per mode (the plate PNGs and the row markup).
    mkInfoPalette = p: let
      c = p.noHash;
    in
      builtins.toJSON {
        inherit (c) fg warning surface;
        muted = c.fgMuted;
        faint = c.fgFaint;
        border = c.outlineVariant;
      };

    lockScreen = pkgs.writeShellApplication {
      name = "lock-screen";
      runtimeInputs = [pkgs.hyprlock pkgs.procps pkgs.jq pkgs.coreutils pkgs.gnugrep];
      text = ''
        # lock + before-sleep (or a keybind) may fire together: lock once.
        if pgrep -u "$(id -u)" -x hyprlock >/dev/null; then exit 0; fi
        dir="''${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/lock-screen"
        mkdir -p "$dir"

        # The runtime config: where the plates live, the per-mode config, and
        # the current wallpaper (set-wallpaper's state) over its surface.
        conf="$dir/hyprlock.conf"
        {
          echo "\$lockdir = $dir"
          echo "source = $HOME/.config/hypr/hyprlock.conf"
          wallpaper_state="''${XDG_STATE_HOME:-$HOME/.local/state}/wallpaper/current.json"
          img="$(jq -r '.file // empty' "$wallpaper_state" 2>/dev/null || true)"
          if [ -n "$img" ] && [ -r "$img" ] && [[ $img != *$'\n'* ]]; then
            printf 'background {\n  monitor =\n  path = %s\n  blur_passes = 0\n  zindex = -1\n}\n' "''${img//#/##}"
          fi
        } >"$conf"

        # "Since you locked": the lock time and baselines; first plates.
        ${lockInfoExe} snapshot || true

        # hyprlock doesn't fork: run it in the background and return once the
        # session is locked (swayidle -w waits for us before sleeping), or it
        # has exited.
        log="$dir/hyprlock.log"
        hyprlock --config "$conf" "$@" >"$log" 2>&1 &
        pid=$!
        exec 3< <(tail -n +1 -F --pid="$pid" "$log" 2>/dev/null)
        tail_pid=$!
        timeout 10 grep -q -m1 -F onLockLocked <&3 || true
        kill "$tail_pid" 2>/dev/null || true
      '';
    };
  in {
    options.preferences.lockScreen = {
      refreshSeconds = lib.mkOption {
        type = lib.types.ints.positive;
        default = 5;
        description = "How often the plates refresh while locked.";
      };
      names = lib.mkOption {
        type = lib.types.enum ["trusted" "always" "never"];
        default = "trusted";
        description = "When plates show names (agent projects, mail accounts) instead of counts: while a trusted network is up, always, or never.";
      };
      ledger = {
        enable = lib.mkEnableOption "the ledger plate (what happened since the lock)" // {default = true;};
        sources = lib.mkOption {
          type = lib.types.listOf (lib.types.enum ["agents" "builds" "mail" "sync"]);
          default = ["agents" "builds" "mail"] ++ lib.optional config.services.syncthing.enable "sync";
          description = "What the ledger reports.";
        };
        maxRows = lib.mkOption {
          type = lib.types.ints.positive;
          default = 4;
          description = "Rows before the ledger folds the rest into \"and N more\".";
        };
        stillWorking = lib.mkEnableOption "the faint \"N agents still working\" line under the ledger's rows" // {default = true;};
      };
      corner = {
        battery = lib.mkEnableOption "the battery line (while on battery or charging)" // {default = true;};
        phone = lib.mkEnableOption "the phone's battery (KDE Connect)" // {default = config.home-manager.users.${config.preferences.user.name}.services.kdeconnect.enable;};
        nowPlaying = lib.mkEnableOption "what is playing (playerctl)" // {default = true;};
      };
    };

    options.preferences.idle.lockCommand = lib.mkOption {
      type = lib.types.str;
      readOnly = true;
      default = lib.getExe lockScreen;
      description = "The `lock-screen` command.";
    };

    config = {
      environment.systemPackages = [pkgs.hyprlock lockScreen];

      # hyprlock authenticates through its own PAM service (email.nix adds
      # the keyring re-unlock). Not programs.hyprlock: that pulls in hypridle.
      security.pam.services.hyprlock = {};

      preferences.theme = {
        files."hyprlock.conf" = mkHyprlockConfig;
        files."lock-info.json" = mkInfoPalette;
        links.".config/hypr/hyprlock.conf" = "hyprlock.conf";
        links.".config/lock-info/palette.json" = "lock-info.json";
      };
    };
  };
}
