# kb, the knowledge base (github:hzmmohamed/kb, private): the `kb` CLI,
# `kb-learn`, the Learn page server (127.0.0.1:5175, env PORT) and `kb-web`,
# the main web app on the same data (127.0.0.1:5174; `--demo` for sample
# data). The tutor runs the `claude` on PATH (env KB_CLAUDE overrides); kb's
# package leaves out the Agent SDK's bundled binaries on purpose.
#
# Launcher (desktop hosts): "kb", "kb Learn" and "kb Sync". The two pages
# are user services started on demand by their entry (never at login) and
# left running; the entry waits for the port, then opens the browser. A
# device that isn't enrolled yet fails to start: the entry says so in a
# notification instead of opening an empty tab. Where vicinae is on, its
# "Save to kb" extension (vicinae/extensions/save-to-kb) keeps the link on
# the clipboard: why first, then `kb add Item <name> --url <link> --why -`.
#
# The remote: kb's `dir` remote at ~/kb-remote (`kb remote set dir
# ~/kb-remote`), shared between hosts by Syncthing. It holds only encrypted,
# signed segments; each device writes new files only, so every peer is
# send-receive.
{inputs, ...}: {
  flake.nixosModules.kb = {
    config,
    lib,
    pkgs,
    ...
  }: let
    kb = inputs.kb.packages.${pkgs.stdenv.hostPlatform.system};
    user = config.preferences.user.name;
    home = config.users.users.${user}.home;
    notify = "${pkgs.libnotify}/bin/notify-send -a kb -i accessories-dictionary";

    # A page server as an on-demand user service. PATH reaches the user's
    # profile so kb-learn finds `claude`.
    server = name: port: {
      description = "${name} (127.0.0.1:${toString port})";
      environment = {
        PORT = toString port;
        PATH = lib.mkForce "/etc/profiles/per-user/${user}/bin:/run/current-system/sw/bin";
      };
      serviceConfig = {
        ExecStart = "${kb.${name}}/bin/${name}";
        Restart = "no";
      };
    };

    # Start the service if needed, wait for the port, open the page; on
    # failure, the service's last log line in a notification.
    open = name: port: title:
      pkgs.writeShellScript "${name}-open" ''
        url=http://127.0.0.1:${toString port}/
        up() { ${pkgs.curl}/bin/curl -fs -o /dev/null --max-time 1 "$url"; }
        if ! up; then
          systemctl --user start ${name}.service
          for _ in $(seq 40); do
            up && break
            if ! systemctl --user is-active --quiet ${name}.service; then
              why=$(journalctl --user -u ${name}.service -n 1 -o cat --no-pager)
              ${notify} "${title} didn't start" "''${why:-See journalctl --user -u ${name}}. On a device not yet enrolled, run kb init and kb enrol first."
              exit 0
            fi
            sleep 0.25
          done
        fi
        if up; then
          exec ${pkgs.xdg-utils}/bin/xdg-open "$url"
        fi
        ${notify} "${title} is slow to start" "Still waiting on $url; try again in a moment."
      '';

    syncNow = pkgs.writeShellScript "kb-sync-now" ''
      if out=$(${kb.kb}/bin/kb sync 2>&1); then
        ${notify} "kb synced" "$(printf '%s' "$out" | tail -n 3)"
      else
        ${notify} -u critical "kb sync failed" "$(printf '%s' "$out" | tail -n 3)"
      fi
    '';
  in {
    options.preferences.kb.remoteDevices = lib.mkOption {
      type = lib.types.listOf lib.types.str;
      default = [];
      example = ["hazel" "butternut"];
      description = "Syncthing devices sharing kb's dir remote (~/kb-remote).";
    };

    config = {
      home-manager.users.${user} = {
        home.packages = [kb.kb kb.kb-learn kb.kb-web];

        # "Save to kb", built like the other vicinae extensions, with kb's
        # store path in place of the PATH lookup.
        imports = [
          (hm: {
            programs.vicinae.extensions = lib.mkIf (config.preferences.desktop.enable && hm.config.programs.vicinae.enable) [
              ((hm.config.lib.vicinae.mkExtension {
                  name = "save-to-kb";
                  src = ./vicinae/extensions/save-to-kb;
                }).overrideAttrs {
                  postPatch = ''
                    substituteInPlace src/lib.ts --replace-fail 'KB = "kb"' 'KB = "${kb.kb}/bin/kb"'
                  '';
                })
            ];
          })
        ];

        xdg.desktopEntries = lib.mkIf config.preferences.desktop.enable {
          kb = {
            name = "kb";
            comment = "Your knowledge base: the tray, things and their links";
            exec = "${open "kb-web" 5174 "kb"}";
            icon = "accessories-dictionary";
            categories = ["Office"];
            terminal = false;
          };
          kb-learn = {
            name = "kb Learn";
            comment = "Inquiries, tutor sessions and the canvas";
            exec = "${open "kb-learn" 5175 "kb Learn"}";
            icon = "accessories-dictionary";
            categories = ["Education"];
            terminal = false;
          };
          kb-sync = {
            name = "kb Sync";
            comment = "Sync kb with the shared folder now";
            exec = "${syncNow}";
            icon = "emblem-synchronizing";
            categories = ["Office"];
            terminal = false;
          };
        };
      };

      systemd.user.services = lib.mkIf config.preferences.desktop.enable {
        kb-web = server "kb-web" 5174;
        kb-learn = server "kb-learn" 5175;
      };

      services.syncthing.settings.folders.kb-remote = lib.mkIf (config.preferences.kb.remoteDevices != []) {
        path = "${home}/kb-remote";
        devices = config.preferences.kb.remoteDevices;
        type = "sendreceive";
        # Ciphertext only: permission bits don't need syncing.
        ignorePerms = true;
        # kb writes each segment as a dot-prefixed temp file, then hard-links
        # it into place: keep the temp files out of the sync.
        ignorePatterns = ["(?d).*"];
      };
    };
  };

  # The extension's pure logic and its kb call (a fake kb, never the real one).
  perSystem = {pkgs, ...}: {
    checks.kb-launcher = pkgs.runCommand "kb-launcher-check" {nativeBuildInputs = [pkgs.nodejs];} ''
      cd ${./vicinae/extensions/save-to-kb}
      node --test src/lib.test.ts
      touch $out
    '';
  };
}
