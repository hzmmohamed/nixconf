# Agentic workspace: butternut is a compute target (agent-host) and, with a
# monitor attached, also runs the T3 desktop app against its own server.
{self, ...}: {
  flake.nixosModules.hostButternut = {
    config,
    pkgs,
    ...
  }: let
    home = config.users.users.${config.preferences.user.name}.home;
  in {
    imports = [
      self.nixosModules.agent-common
      self.nixosModules.agent-host
      self.nixosModules.agent-t3code
      self.nixosModules.github
      self.nixosModules.agent-opencode
      self.nixosModules.agent-kiro
      self.nixosModules.secretspec
    ];

    # AWS Identity Center profiles (tfc-admin/-operator/-cloudbox) in
    # ~/.aws/config; `aws-login` (docs/plans/2026-11-17-aws-sso-runbook.md).
    # Agent host: an SSO token in ~/.aws/sso/cache can be exchanged for every
    # permission set of the user (Admin too), so agents here can reach it
    # while it is valid. `aws sso logout` after admin work.
    preferences.aws.sso.enable = true;

    # Reached over SSH without a session (keyring locked): gh keeps its token
    # in ~/.config/gh/hosts.yml (features/github.nix).
    preferences.github.tokenInFile = true;
    # Same for glab (features/agent-common.nix): no session bus, or every
    # token refresh hangs on the locked keyring and kills the login.
    preferences.agents.glabTokenInFile = true;

    # Agents here also run headless (no login → gnome-keyring stays locked),
    # so project dev secrets come from sops files like on fern:
    # preferences.secretspec.fileSecrets."<project>/<profile>/<KEY>" =
    #   {sopsFile = ../../../../secrets/butternut/secretspec.yaml; key = "…";};
    # Human-only profiles keep the keyring (`human` alias).
    preferences.secretspec.team = "file:///run/secrets/secretspec";

    # Kiro, personal + work account, as T3 instances on the owner server
    # (docs/superpowers/specs/2026-12-07-t3-kiro-design.md).
    preferences.agents.kiro.enable = true;

    preferences.agents = {
      tailnetDomain = "tail1a9f7c.ts.net";
      # Registered with T3 Code on start (skipped when not checked out).
      projects = [
        "${home}/work/tfc/repos/routelab-monorepo"
        "${home}/work/tfc/repos/d_abm"
        "${home}/nixconf"
      ];

      # T3 isolation mode (docs/plans/2026-11-29-t3-isolation-cutover.md):
      # the server as `t3`, each project's Claude as agent-<name> in a
      # systemd sandbox, on `t3`'s own clones under /var/lib/t3code/projects.
      # ALONGSIDE: butternut is the only T3 server, so the owner-user
      # service above stays the working setup (port 3773, :443, the "T3
      # Code" app); the isolated server runs next to it (3774, :8443, the
      # "T3 Code (isolated)" launcher entry, `t3-pair-isolated`) for trying
      # it with real work. `alongside = false` is the cut-over.
      t3code.isolation = {
        enable = true;
        alongside = true;
        projects = let
          # Agent commits carry the owner's identity (same as the owner's
          # git today); the Co-Authored-By trailer names the model.
          git = {
            name = "Hazem Fahmi";
            email = "info@transportforcairo.com";
          };
        in {
          nixconf = {
            remote = "https://github.com/hzmmohamed/nixconf.git";
            claudeAccount = "personal";
            broker = {inherit git;};
          };
          routelab-monorepo = {
            remote = "https://gitlab.com/transportforcairo/software/route-lab/routelab-monorepo.git";
            claudeAccount = "work";
            broker = {
              inherit git;
              # Gradle daemons: the sandbox's 40% default is too tight.
              limits.memoryMax = "60%";
            };
          };
          d_abm = {
            remote = "https://github.com/transportforcairo/eg-abm.git";
            claudeAccount = "work";
            broker = {inherit git;};
          };
        };
      };

      # routelab's Android emulator as a T3 device (KVM, headless; T3 boots
      # the AVDs from the repo's .android/avd). The SDK comes from routelab's
      # own mobile shell: `rl-dev-mobile -c t3-android-sdk` once
      # (docs/plans/2026-11-17-t3-devices-routelab.md). In isolation mode
      # the device hub runs as `t3` on `t3`'s clone.
      t3code.devices.android = let
        routelab =
          if config.preferences.agents.t3code.isolation.enable
          then "/var/lib/t3code/projects/routelab-monorepo"
          else "${home}/work/tfc/repos/routelab-monorepo";
      in {
        enable = true;
        avdHome = "${routelab}/.android/avd";
        userHome = "${routelab}/.android";
      };
    };

    # `cloud-box up|down|status`: the on-demand EC2 agent host (fern).
    environment.systemPackages = [self.packages.${pkgs.stdenv.hostPlatform.system}.cloud-box];
  };
}
