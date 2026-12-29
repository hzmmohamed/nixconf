# Multiple displays: layouts that apply themselves when screens come and go,
# and a GUI to arrange them on the fly.
#
#   shikane         user service: picks the profile matching the connected
#                   screens (by vendor/model/serial, or connector name) and
#                   applies it, on login and on every hotplug.
#   Displays        launcher entry: wdisplays, drag screens around, change
#                   mode/scale/rotation; takes effect at once, not kept.
#   Save display    launcher entry / `display-layout save [name]`: keeps the
#   layout          current arrangement as the profile for this exact set of
#                   screens (default name: their make + model), replacing an
#                   earlier one of the same name.
#   Forget display  `display-layout forget [name]`: drops it again.
#   layout
#
# The config shikane reads (~/.config/shikane/config.toml, a plain file) is
# assembled at service start and after every save from two parts:
#   - declared: the host's `preferences.monitors` as one profile, plus a
#     fallback that turns on any lone screen (so unplugging the external
#     monitor from a layout with the built-in panel off never leaves you
#     with a black screen);
#   - saved: ~/.local/state/shikane/profiles/*.toml, one file per layout.
# Exact matches rank above the fallback's regex, so saved layouts win.
# A set of screens with no profile is left to sway (every screen on, side by
# side, preferred mode, `preferences.monitors` per output).
{...}: {
  flake.nixosModules.displays = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    monitors = config.preferences.monitors;

    mkOutput = name: m:
      {
        search = "n=${name}";
        enable = m.enabled;
      }
      // lib.optionalAttrs m.enabled (
        {
          position = "${toString m.x},${toString m.y}";
          mode =
            if m.width != null && m.height != null
            then "${toString m.width}x${toString m.height}${lib.optionalString (m.refreshRate != null) "@${toString m.refreshRate}Hz"}"
            else "preferred";
        }
        // lib.optionalAttrs (m.scale != null) {inherit (m) scale;}
      );

    declared = (pkgs.formats.toml {}).generate "shikane-declared.toml" {
      profile =
        lib.optional (monitors != {}) {
          name = "declared";
          output = lib.mapAttrsToList mkOutput monitors;
        }
        ++ [
          {
            name = "any single screen";
            output = [
              {
                search = "/.*";
                enable = true;
                position = "0,0";
              }
            ];
          }
        ];
    };

    displayLayout = pkgs.writeShellApplication {
      name = "display-layout";
      runtimeInputs = [pkgs.shikane pkgs.sway pkgs.jq pkgs.libnotify pkgs.coreutils];
      text = ''
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/shikane/profiles"
        config="''${XDG_CONFIG_HOME:-$HOME/.config}/shikane/config.toml"

        usage() {
          echo "usage: display-layout save [name] | forget [name] | list | compose" >&2
          exit 2
        }

        # The connected screens, e.g. "AU Optronics 0x573D + Dell Inc. DELL P2219H".
        current_name() {
          swaymsg -t get_outputs -r \
            | jq -r '[.[] | "\(.make) \(.model)"] | sort | join(" + ")'
        }

        file_for() {
          printf '%s/%s.toml' "$state" "$(printf '%s' "$1" | tr -c 'A-Za-z0-9._-' '_')"
        }

        compose() {
          mkdir -p "$state" "$(dirname "$config")"
          tmp=$(mktemp "$config.XXXXXX")
          cat ${declared} > "$tmp"
          for f in "$state"/*.toml; do
            [ -e "$f" ] || continue
            printf '\n' >> "$tmp"
            cat "$f" >> "$tmp"
          done
          mv -f "$tmp" "$config"
        }

        reload() {
          compose
          shikanectl reload >/dev/null 2>&1 || true
        }

        cmd="''${1:-}"
        [ $# -gt 0 ] && shift
        case "$cmd" in
          save)
            name="''${1:-$(current_name)}"
            file=$(file_for "$name")
            mkdir -p "$state"
            tmp=$(mktemp "$file.XXXXXX")
            if ! shikanectl export "$name" > "$tmp"; then
              rm -f "$tmp"
              notify-send -a Displays "Display layout not saved" "shikane is not running"
              exit 1
            fi
            mv -f "$tmp" "$file"
            reload
            notify-send -a Displays "Display layout saved" "$name"
            ;;
          forget)
            name="''${1:-$(current_name)}"
            file=$(file_for "$name")
            if [ -e "$file" ]; then
              rm -f "$file"
              reload
              notify-send -a Displays "Display layout forgotten" "$name"
            else
              notify-send -a Displays "No saved layout" "$name"
            fi
            ;;
          list)
            mkdir -p "$state"
            for f in "$state"/*.toml; do
              if [ -e "$f" ]; then sed -n 's/^name = "\(.*\)"$/\1/p' "$f"; fi
            done
            ;;
          compose) compose ;;
          *) usage ;;
        esac
      '';
    };
    displayLayoutExe = lib.getExe displayLayout;
  in {
    home-manager.users.${user} = {
      # settings left empty: HM writes no config.toml, display-layout owns it.
      services.shikane.enable = true;
      systemd.user.services.shikane = {
        Unit.X-Restart-Triggers = ["${declared}"];
        Service.ExecStartPre = "${displayLayoutExe} compose";
      };

      home.packages = [pkgs.wdisplays displayLayout];

      xdg.desktopEntries = lib.mapAttrs (_: e:
        {
          icon = "preferences-desktop-display";
          categories = ["Settings" "HardwareSettings"];
          terminal = false;
        }
        // e) {
        displays = {
          name = "Displays";
          genericName = "Arrange screens";
          exec = lib.getExe pkgs.wdisplays;
        };
        display-layout-save = {
          name = "Display layout: save";
          genericName = "Keep this screen arrangement for these screens";
          exec = "${displayLayoutExe} save";
        };
        display-layout-forget = {
          name = "Display layout: forget";
          genericName = "Drop the saved arrangement for these screens";
          exec = "${displayLayoutExe} forget";
        };
      };
    };
  };
}
