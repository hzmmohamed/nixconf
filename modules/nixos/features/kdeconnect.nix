{self, ...}: {
  flake.nixosModules.kdeconnect = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    kdeconnect = config.home-manager.users.${user}.services.kdeconnect.package;

    # kdeconnectd announces itself (broadcast + `customDevices`, i.e. the
    # phone's tailnet IP, see `seedCustomDevices`) only at start and on a
    # network change. When the
    # phone's Tailscale idles out and comes back, or the TCP link dies, nobody
    # reconnects until a manual refresh. Re-announce while a paired device is
    # unreachable: a few UDP packets, and nothing at all once it's connected.
    reconnect = pkgs.writeShellApplication {
      name = "kdeconnect-reconnect";
      runtimeInputs = [kdeconnect pkgs.coreutils];
      text = ''
        paired=$(kdeconnect-cli --list-devices --id-only 2>/dev/null | sort)
        reachable=$(kdeconnect-cli --list-available --id-only 2>/dev/null | sort)
        if [ -n "$(comm -23 <(echo "$paired") <(echo "$reachable"))" ]; then
          kdeconnect-cli --refresh
        fi
      '';
    };

    # Phones and tablets in the hosts registry: their tailnet addresses.
    phoneAddrs =
      lib.filter (a: a != null) (map (h: h.ts4 or null)
        (lib.filter (h: lib.elem "phone" (h.roles or [])) (lib.attrValues self.hosts)));

    # Announce to the phones' tailnet addresses as well as by broadcast
    # ("add device by IP" in the KDE Connect settings, done declaratively).
    # The broadcast's reply is a TCP connection to this host's LAN address,
    # which the firewall drops on any Wi-Fi that isn't a trusted connection
    # (a new router, an imperative `home 1` duplicate, the hotspot). An
    # identity packet sent to the phone's tailnet IP makes it connect back
    # over tailscale0, which is trusted everywhere. kdeconnectd owns the
    # rest of the file (QSettings): set only this key, before it starts.
    seedCustomDevices = pkgs.writeShellApplication {
      name = "kdeconnect-seed-custom-devices";
      runtimeInputs = [pkgs.coreutils pkgs.gnused pkgs.gnugrep];
      text = ''
        f=''${XDG_CONFIG_HOME:-$HOME/.config}/kdeconnect/config
        line=${lib.escapeShellArg "customDevices=${lib.concatStringsSep ", " phoneAddrs}"}
        mkdir -p "$(dirname "$f")"
        [ -e "$f" ] || printf '[General]\n' >"$f"
        grep -q '^\[General\]' "$f" || printf '\n[General]\n' >>"$f"
        sed -i -e '/^customDevices=/d' -e "/^\[General\]/a $line" "$f"
      '';
    };

    # The phone's name in the hosts registry (its tailnet name), for labels.
    phoneName =
      (lib.findFirst (h: lib.elem "phone" (h.roles or [])) {} (lib.attrValues self.hosts)).tailnetName or "phone";
    hasVicinae = config.home-manager.users.${user}.programs.vicinae.enable or false;

    # send-to-phone — push text or an image to the first reachable paired
    # phone. KDE Connect for Android copies shared text to the phone's
    # clipboard; images land in its downloads.
    #   send-to-phone           the current clipboard (text, else an image)
    #   send-to-phone --pick    pick a text entry from vicinae's clipboard history
    #   SEND_TO_PHONE_LAUNCHER  dmenu command for --pick
    #                           default: vicinae dmenu -p "Send to <phone>"
    # --pick reads vicinae 0.23's store read-only: clipboard.db for the list,
    # clipboard-data/<offer id> for the full text (unencrypted entries only).
    sendToPhone = pkgs.writeShellApplication {
      name = "send-to-phone";
      runtimeInputs = [kdeconnect pkgs.systemd pkgs.wl-clipboard pkgs.libnotify pkgs.sqlite pkgs.coreutils pkgs.findutils pkgs.gnugrep pkgs.gawk];
      text = ''
        label=${lib.escapeShellArg phoneName}
        tmp=''${XDG_RUNTIME_DIR:-/tmp}/send-to-phone
        mkdir -p "$tmp"
        # Shares are sent asynchronously: keep temp files for a while.
        find "$tmp" -type f -mmin +60 -delete 2>/dev/null || true

        notify() { notify-send -a "KDE Connect" -i kdeconnect "$@" || true; }

        phone() {
          local id
          for id in $(kdeconnect-cli --list-available --id-only 2>/dev/null); do
            if [ "$(busctl --user get-property org.kde.kdeconnect "/modules/kdeconnect/devices/$id" \
              org.kde.kdeconnect.device type 2>/dev/null)" = 's "phone"' ]; then
              echo "$id"
              return 0
            fi
          done
          return 1
        }

        device=$(phone) || {
          kdeconnect-cli --refresh >/dev/null 2>&1 || true
          sleep 3
          device=$(phone) || {
            notify "$label isn't reachable" "Nothing was sent. Is KDE Connect running on the phone?"
            exit 1
          }
        }

        # Text over ~128 KiB doesn't fit in one argv string: send it as a file.
        send_text() {
          if [ "$(printf %s "$1" | wc -c)" -gt 100000 ]; then
            local f
            f=$(mktemp "$tmp/clipboard-XXXXXX.txt")
            printf %s "$1" >"$f"
            send_file "$f" "Text file ($(wc -c <"$f") bytes)"
            return
          fi
          kdeconnect-cli --device "$device" --share-text="$1" >/dev/null
          notify "Sent to $label" "$(printf %s "$1" | head -c 120)"
        }

        send_file() {
          kdeconnect-cli --device "$device" --share="$1" >/dev/null
          notify "Sent to $label" "$2"
        }

        if [ "''${1:-}" = "--pick" ]; then
          if [ -n "''${SEND_TO_PHONE_LAUNCHER:-}" ]; then
            read -ra launcher <<<"$SEND_TO_PHONE_LAUNCHER"
          else
            launcher=(vicinae dmenu -p "Send to $label")
          fi
          store=''${XDG_DATA_HOME:-$HOME/.local/share}/vicinae
          # offer id <TAB> one-line preview, newest first (vicinae's order).
          rows=$(sqlite3 -readonly -separator $'\t' "$store/clipboard.db" "
            SELECT o.id, trim(replace(replace(replace(substr(o.text_preview, 1, 160),
                     char(10), ' '), char(13), ' '), char(9), ' '))
            FROM selection s
            JOIN data_offer o ON o.selection_id = s.id AND o.mime_type = s.preferred_mime_type
            WHERE o.mime_type LIKE 'text/%' AND o.encryption_type = 0
              AND trim(coalesce(o.text_preview, ''')) != '''
            ORDER BY s.pinned_at DESC, s.updated_at DESC
            LIMIT 200") || { notify "Can't read the clipboard history" "$store/clipboard.db"; exit 1; }
          [ -n "$rows" ] || { notify "Clipboard history is empty"; exit 0; }
          # No --no-quick-look: with it vicinae 0.23 makes every row a file drag
          # source that swallows mouse clicks (only the keyboard works).
          choice=$(cut -f2- <<<"$rows" | "''${launcher[@]}") || exit 0
          [ -n "$choice" ] || exit 0
          offer=$(awk -F'\t' -v c="$choice" '$2 == c { print $1; exit }' <<<"$rows")
          if [ -z "$offer" ] || [ ! -f "$store/clipboard-data/$offer" ]; then
            notify "Couldn't find that clipboard entry"
            exit 1
          fi
          send_text "$(cat "$store/clipboard-data/$offer")"
          exit 0
        fi

        types=$(wl-paste --list-types 2>/dev/null) || { notify "The clipboard is empty"; exit 1; }
        if grep -qE '^(text/plain|UTF8_STRING|STRING|TEXT)' <<<"$types"; then
          send_text "$(wl-paste --no-newline --type text)"
        elif image=$(grep -m1 '^image/' <<<"$types"); then
          f=$(mktemp "$tmp/clipboard-XXXXXX.''${image#image/}")
          wl-paste --type "$image" >"$f"
          send_file "$f" "Image ($image)"
        else
          notify "Nothing to send" "The clipboard holds neither text nor an image."
          exit 1
        fi
      '';
    };

    # Bar widget (waybar shell): one phone glyph for the paired phones/tablets.
    # Accent while one is connected, faint while none is reachable, warning
    # with the percent under it when a connected one is at or below 20 % and
    # not charging; hidden with nothing paired. The tooltip says how each is
    # connected: LAN or Tailscale (all its addresses in 100.64.0.0/10).
    # Event-driven: re-renders on any kdeconnectd D-Bus signal (bursts
    # coalesced), 60 s heartbeat; outlives daemon restarts.
    # kdeconnect-network status|allow|revoke — KDE Connect's LAN ports on
    # the network this laptop is on right now. They are open on the trusted
    # networks (meadow, orchard, cable), on the `kdeconnect` zone's own list
    # (office, hotspot) and on Wi-Fi networks allowed here, at runtime. Only
    # 1714-1764: sshd, Syncthing and the rest stay closed there. The phone
    # always reaches the laptop over Tailscale anyway (customDevices).
    zoneDir = "/run/trusted-zones/kdeconnect";
    grantDir = "/var/lib/trusted-networks/kdeconnect";
    netCmd = pkgs.writeShellApplication {
      name = "kdeconnect-network";
      runtimeInputs = [config.networking.networkmanager.package kdeconnect pkgs.iproute2 pkgs.gawk pkgs.systemd pkgs.libnotify pkgs.coreutils];
      text = ''
        notify() { notify-send -a "KDE Connect" -i kdeconnect "$@" || true; }
        dev=$(ip -4 route show default | awk '{ for (i = 1; i < NF; i++) if ($i == "dev") { print $(i + 1); exit } }')
        id="" uuid=""
        if [ -n "$dev" ]; then
          id=$(nmcli -g GENERAL.CONNECTION device show "$dev" 2>/dev/null || true)
          uuid=$(nmcli -g GENERAL.CON-UUID device show "$dev" 2>/dev/null || true)
        fi
        # trusted | zone | granted | closed | none
        state() {
          if [ -z "$uuid" ]; then echo none
          elif [ -e /run/trusted-networks/"$dev" ]; then echo trusted
          elif [ -e ${grantDir}/"$uuid" ]; then echo granted
          elif [ -e ${zoneDir}/"$dev" ]; then echo zone
          else echo closed; fi
        }

        case "''${1:-status}" in
          status)
            case $(state) in
              none) ;;
              trusted) echo "On $id: trusted network, LAN open" ;;
              zone) echo "On $id: LAN open for KDE Connect only" ;;
              granted) echo "On $id: LAN open for KDE Connect only (allowed here)" ;;
              closed) echo "On $id: LAN closed, Tailscale only · right-click to allow" ;;
            esac
            ;;
          allow)
            case $(state) in
              none) notify "Not on a network"; exit 1 ;;
              trusted | zone | granted) notify "KDE Connect is already open on $id"; exit 0 ;;
            esac
            if [ "$(nmcli -g connection.type connection show uuid "$uuid")" != 802-11-wireless ]; then
              notify "Can't allow $id" "Only Wi-Fi networks can be allowed: a wired profile matches any network."
              exit 1
            fi
            case "$(nmcli -g 802-11-wireless-security.key-mgmt connection show uuid "$uuid")" in
              wpa-psk | sae | wpa-eap | wpa-eap-suite-b-192) ;;
              *)
                notify "Can't allow $id" "It has no WPA password, so anyone could pose as it. The phone still connects over Tailscale."
                exit 1
                ;;
            esac
            if ! systemctl start "trusted-networks-grant@kdeconnect:allow:$uuid.service"; then
              notify "$id was not allowed" "Cancelled, or the grant failed (journalctl -t trusted-networks)."
              exit 1
            fi
            kdeconnect-cli --refresh >/dev/null 2>&1 || true
            notify "KDE Connect allowed on $id" "Only KDE Connect's ports are open here; sshd, Syncthing and the rest stay closed."
            ;;
          revoke)
            case $(state) in
              granted) ;;
              trusted | zone)
                notify "$id is on the built-in list" "Change it in the NixOS config (kdeconnect.nix / wifi-home.nix)."
                exit 1
                ;;
              *) notify "KDE Connect isn't open on ''${id:-this network}"; exit 0 ;;
            esac
            systemctl start "trusted-networks-grant@kdeconnect:revoke:$uuid.service" || {
              notify "Couldn't close KDE Connect on $id" "journalctl -t trusted-networks"
              exit 1
            }
            notify "KDE Connect closed on $id" "The phone still connects over Tailscale."
            ;;
          *)
            echo "usage: kdeconnect-network status|allow|revoke" >&2
            exit 2
            ;;
        esac
      '';
    };

    # Right-click menu of the bar cell (waybar GtkBuilder menu).
    menu = pkgs.writeText "kdeconnect-menu.xml" ''
      <?xml version="1.0" encoding="UTF-8"?>
      <interface>
        <object class="GtkMenu" id="menu">
          <child><object class="GtkMenuItem" id="reconnect"><property name="label">Reconnect now</property></object></child>
          <child><object class="GtkSeparatorMenuItem" id="sep"/></child>
          <child><object class="GtkMenuItem" id="allow"><property name="label">Allow KDE Connect on this network</property></object></child>
          <child><object class="GtkMenuItem" id="revoke"><property name="label">Stop allowing it on this network</property></object></child>
        </object>
      </interface>
    '';

    d = self.design;
    px = n: "${toString n}px";
    status = pkgs.writeShellApplication {
      name = "kdeconnect-status";
      runtimeInputs = [pkgs.systemd pkgs.jq pkgs.glib.bin];
      text = ''
        set +e
        call() { busctl --user -j call org.kde.kdeconnect "$@" 2>/dev/null; }
        props() { call "$1" org.freedesktop.DBus.Properties GetAll s "$2" | jq -c '.data[0] | map_values(.data)'; }
        emit() {
          ids=$(call /modules/kdeconnect org.kde.kdeconnect.daemon devices bb false true | jq -r '.data[0][]?')
          devs=$(for id in $ids; do
            dev=$(props "/modules/kdeconnect/devices/$id" org.kde.kdeconnect.device)
            bat=$(props "/modules/kdeconnect/devices/$id/battery" org.kde.kdeconnect.device.battery)
            [ -n "$dev" ] && jq -cn --argjson d "$dev" --argjson b "''${bat:-null}" '$d + {battery: $b}'
          done | jq -sc 'map(select(.type == "phone" or .type == "tablet"))')
          net=$(${lib.getExe netCmd} status 2>/dev/null)
          jq -cn --unbuffered --argjson devs "''${devs:-[]}" --arg net "$net" '
            def tailnet: test("^100\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.");
            def addrs: .reachableAddresses // [];
            def via: if (addrs | length) > 0 and (addrs | all(tailnet)) then "Tailscale" else "LAN" end;
            def low: .isReachable and .battery != null and (.battery.isCharging | not)
              and .battery.charge >= 0 and .battery.charge <= 20;
            def line: .name + "\n" + (
              if .isReachable
              then "Connected over \(via)" + (if (addrs | length) > 0 then " · " + (addrs | join(", ")) else "" end)
                + (if .battery != null and .battery.charge >= 0
                   then "\nBattery \(.battery.charge)%" + (if .battery.isCharging then " · charging" else "" end)
                   else "" end)
              else "Not reachable · right-click to reconnect" end);
            def withnet: if $net == "" then . else . + "\n\n" + $net end;
            if $devs == [] then {text: ""}
            else ($devs | map(select(low)) | first) as $low
              | {text: ("󰄜" + (if $low then "\n<span size=\u0027${toString (d.type.size.caption * 768)}\u0027>\($low.battery.charge)</span>" else "" end)),
                 class: (if $low then "low" elif ($devs | any(.isReachable)) then "connected" else "away" end),
                 tooltip: ($devs | map(line) | join("\n\n") | withnet)}
            end'
        }
        while true; do
          emit
          while true; do
            read -r -t 60 _
            rc=$?
            if [ "$rc" -eq 0 ]; then
              n=0
              while [ "$n" -lt 200 ] && read -r -t 0.3 _; do n=$((n + 1)); done
            elif [ "$rc" -le 128 ]; then
              break
            fi
            emit
          done < <(gdbus monitor --session --dest org.kde.kdeconnect 2>/dev/null)
          sleep 5
        done
      '';
    };
  in {
    # KDEConnect uses UDP 1716 for discovery and TCP 1714-1764 for data.
    # Its own trusted-networks zone, the middle ground: open on the trusted
    # networks (meadow, orchard, cable, tailscale0), plus the office Wi-Fi,
    # the phone hotspot and Wi-Fi networks allowed at runtime from the bar
    # (kdeconnect-network), where ONLY these ports open. Elsewhere the phone
    # connects over Tailscale (customDevices).
    preferences.trustedNetworks.zones.kdeconnect = {
      connections = ["office" "hotspot"];
      runtime = true;
      allowedTCPPortRanges = [
        {
          from = 1714;
          to = 1764;
        }
      ];
      allowedUDPPortRanges = [
        {
          from = 1714;
          to = 1764;
        }
      ];
    };

    home-manager.users.${user} = {
      services.kdeconnect = {
        enable = true;
        indicator = true;
      };

      home.packages = [sendToPhone netCmd];

      # Launcher entries; the history picker needs vicinae's clipboard store.
      xdg.desktopEntries =
        {
          send-clipboard-to-phone = {
            name = "Send Clipboard to ${phoneName}";
            genericName = "KDE Connect";
            comment = "Copy the current clipboard (text or image) to the phone";
            exec = "${lib.getExe sendToPhone}";
            icon = "kdeconnect";
            categories = ["Utility"];
            terminal = false;
          };
        }
        // lib.optionalAttrs hasVicinae {
          send-history-to-phone = {
            name = "Send from Clipboard History to ${phoneName}";
            genericName = "KDE Connect";
            comment = "Pick an earlier clipboard entry and copy it to the phone";
            exec = "${lib.getExe sendToPhone} --pick";
            icon = "kdeconnect";
            categories = ["Utility"];
            terminal = false;
          };
        };

      # KDE Connect needs WAYLAND_DISPLAY which is only available after sway
      # imports the environment. Wait for sway-session.target.
      systemd.user.services.kdeconnect = {
        Unit = {
          After = ["sway-session.target"];
          PartOf = ["graphical-session.target"];
          Requisite = ["sway-session.target"];
        };
        Service.ExecStartPre = lib.mkIf (phoneAddrs != []) [(lib.getExe seedCustomDevices)];
      };
      systemd.user.services.kdeconnect-indicator = {
        Unit = {
          After = ["sway-session.target"];
          PartOf = ["graphical-session.target"];
          Requisite = ["sway-session.target"];
        };
      };

      systemd.user.services.kdeconnect-reconnect = {
        Unit = {
          Description = "Re-announce KDE Connect while a paired device is unreachable";
          After = ["kdeconnect.service"];
          Requisite = ["sway-session.target"];
        };
        Service = {
          Type = "oneshot";
          ExecStart = lib.getExe reconnect;
        };
      };
      systemd.user.timers.kdeconnect-reconnect = {
        Unit.PartOf = ["sway-session.target"];
        Timer = {
          OnActiveSec = "1min";
          OnUnitActiveSec = "1min";
        };
        Install.WantedBy = ["sway-session.target"];
      };

      # Placed next to bluetooth by waybar.nix. Left: KDE Connect window.
      # Right: menu (reconnect now; allow / stop allowing KDE Connect on the
      # current network).
      programs.waybar = lib.mkIf (config.preferences.desktopShell == "waybar") {
        settings.mainBar."custom/kdeconnect" = {
          exec = lib.getExe status;
          return-type = "json";
          justify = "center";
          hide-empty-text = true;
          on-click = "${kdeconnect}/bin/kdeconnect-app";
          menu = "on-click-right";
          menu-file = "${menu}";
          menu-actions = {
            reconnect = "${kdeconnect}/bin/kdeconnect-cli --refresh";
            allow = "${lib.getExe netCmd} allow";
            revoke = "${lib.getExe netCmd} revoke";
          };
        };
        style = lib.mkAfter ''
          #custom-kdeconnect {
            padding: ${px d.bar.itemPaddingY} 0;
            margin: ${px d.bar.itemMarginY} ${px d.bar.itemMarginX};
            border-radius: ${px d.bar.radius};
            color: @fg-faint;
          }
          #custom-kdeconnect:hover { background: @tint; }
          #custom-kdeconnect:active { background: @tint-pressed; }
          #custom-kdeconnect.connected { color: @accent; }
          #custom-kdeconnect.low { color: @warning; }
        '';
      };
    };
  };
}
