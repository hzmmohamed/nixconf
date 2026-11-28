# attn, the attention tracker (github:hzmmohamed/attn, private), replacing
# ActivityWatch on the desks the owner works at:
#
#   attn-daemon   system unit, user `attn`: ingest-only ActivityWatch API on
#                 127.0.0.1:5600, an age-encrypted, signed frame log in
#                 /var/lib/attn, sealed segments written to the sink below.
#                 It holds only public keys: it can write the queue, never
#                 read it back.
#   attn-sensor   user unit (graphical-session.target): media-aware idle,
#                 shell cwd (fish hook, agent shells skipped), git activity.
#   awatcher      user unit: wlroots window + idle watcher (aw-watcher-window
#                 never worked on Wayland). The ActivityWatch Chromium and
#                 VS Code extensions stay and post to attn the same way.
#
# Deferred: the s3:// sink and its AWS keys (the Alchemy stack), the watcher
# token, attn secrets in sops (after the primary key leaves agent hosts) and
# the brain recipient (peacelily's host key via ssh-to-age, once it's up).
# ptrace_scope and agent deny rules belong to the agent-isolation work.
# Hosts set services.attn.device.deviceId.
{
  inputs,
  self,
  ...
}: {
  flake.nixosModules.attn = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    home = config.users.users.${user}.home;
    inherit (config.services.attn.sensor) idleCommands;
    sink = "/var/lib/attn-sink";
  in {
    imports = [inputs.attn.nixosModules.device];

    options.preferences.attn.sinkDevices = lib.mkOption {
      type = lib.types.listOf lib.types.str;
      default = [];
      example = ["hazel" "butternut"];
      description = ''
        Syncthing devices sharing the attn sink (${sink}). Each daemon
        writes only raw/<its device id>/, so every peer is send-receive.
      '';
    };

    config = {
      services.attn.device = {
        enable = true;
        # Age-encrypted, signed segments in a directory Syncthing shares
        # between the desks; the brain (butternut) reads it. No cloud yet.
        sink = "dir://${sink}";
        recipients = [
          # The brain: ssh-to-age of butternut's public SSH host key (the
          # brain derives the matching identity from the private one at boot).
          "age15pkcy0rgfgvujumyd64td34rlg973sdmyl05ukd3x83lpudjng5qxqs3gp"
          # The owner's offline vault key (KeePassXC: "attn vault age key").
          "age1favv7nunf736jmccarlxgc3lqrvpschs6m4xqs733jxdh09z65wqd8xkvk"
        ];
        # Holds bulk uploads on a metered link.
        # Known gap: the daemon (system user, ProtectHome) can't see the
        # user's `agent-net set` override, only NetworkManager's metered flag.
        # Harmless with the dir:// sink; matters once uploads go to S3.
        networkStatusPackage = self.packages.${pkgs.stdenv.hostPlatform.system}.agent-net;
      };

      # On the first deploy ActivityWatch's aw-server (a user unit) may still
      # hold 127.0.0.1:5600 for a moment; the default 100 ms restart delay
      # would hit the start limit and leave the daemon failed.
      systemd.services.attn-daemon.serviceConfig = {
        RestartSec = 5;
        # ProtectSystem=strict: the shared sink is its one writable path
        # outside its StateDirectory.
        ReadWritePaths = [sink];
        SupplementaryGroups = ["attn-sink"];
      };

      # The shared sink: setgid so everything in it stays group attn-sink,
      # whoever writes it (the daemon, or Syncthing as the owner). Holds only
      # ciphertext; 2770 keeps it to the group anyway.
      users.groups.attn-sink = {};
      users.users.attn.extraGroups = ["attn-sink"];
      users.users.${user}.extraGroups = ["attn-sink"];
      systemd.tmpfiles.settings.attn-sink = {
        ${sink}.d = {
          mode = "2770";
          user = "root";
          group = "attn-sink";
        };
        # The daemon writes each segment as a dot-prefixed temp file, then
        # hard-links it into place: keep the temp files out of the sync.
        "${sink}/.stignore".f = {
          mode = "0640";
          user = "root";
          group = "attn-sink";
          argument = "(?d).*";
        };
      };

      services.syncthing.settings.folders.attn-sink = lib.mkIf (config.preferences.attn.sinkDevices != []) {
        path = sink;
        devices = config.preferences.attn.sinkDevices;
      };

      services.attn.sensor = {
        enable = true;
        gitRoots = lib.mkDefault ["${home}/work" "${home}/nixconf"];
      };

      home-manager.users.${user} = {
        # Input idle for the sensor; joins the lock and screen-off timeouts of
        # features/swayidle.nix. 180 s: aw-watcher-afk's default.
        services.swayidle.timeouts = [
          {
            timeout = 180;
            command = idleCommands.idle;
            resumeCommand = idleCommands.active;
          }
        ];

        # A swayidle (re)start (caffeine ending, a switch, a crash) drops any
        # pending resume, which would leave the sensor's idle flag on while
        # the user works. Clear it on start; `-`: never block swayidle on it.
        systemd.user.services.swayidle.Service.ExecStartPre = "-${idleCommands.active}";

        # Bound to sway-session.target, not graphical-session.target's start:
        # it needs WAYLAND_DISPLAY, which sway exports only once it runs (the
        # old ActivityWatch afk watcher hit the same ordering).
        systemd.user.services.awatcher = {
          Unit = {
            Description = "awatcher: window and idle watcher (posts to attn)";
            After = ["sway-session.target"];
            PartOf = ["sway-session.target"];
          };
          Service = {
            ExecStart = lib.getExe pkgs.awatcher;
            Restart = "on-failure";
            RestartSec = 5;
          };
          Install.WantedBy = ["sway-session.target"];
        };
      };
    };
  };
}
