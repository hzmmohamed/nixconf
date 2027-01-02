# Agentic workspace: peacelily is the always-on agent host at home (mains,
# unmetered link) next to butternut, the one that travels. Headless like
# fern: T3 Code server + OpenCode + herdr, no desktop app or agent browser.
# Only ~/nixconf is registered (routelab/d_abm stay on butternut); work
# crosses machines as branches and PRs, never shared checkouts.
# Design: docs/plans/2026-11-29-peacelily-agent-host.md.
{self, ...}: {
  flake.nixosModules.hostPeacelily = {config, ...}: let
    home = config.users.users.${config.preferences.user.name}.home;
  in {
    imports = [
      self.nixosModules.agent-common
      self.nixosModules.agent-host
      self.nixosModules.agent-t3code
      self.nixosModules.github
      self.nixosModules.agent-opencode
      self.nixosModules.agent-scheduling
    ];

    preferences.agents = {
      tailnetDomain = self.tailnet.domain;
      projects = ["${home}/nixconf"];
      # Personal subscription only: the work account is for the TfC repos,
      # which live on butternut.
      claudeAccounts.personal = {
        configDir = ".claude";
        instanceId = "claudeAgent";
        displayName = "Claude (personal)";
      };
      # OpenCode's `peacelily` provider: the models are on this box.
      llamaSwapUrl = "http://127.0.0.1:9292/v1";
    };

    # Agents first, models second (features/agent-scheduling.nix). Kokoro is
    # LibreChat's read-aloud: it yields with the models.
    preferences.agentScheduling = {
      modelServices = ["llama-swap" "kokoro-tts"];
      # 14 cores (6P + 8E, no SMT), 16 GB: 4 jobs x 4 cores ~ the core count,
      # and few enough parallel compilers that nix-daemon's MemoryMax
      # (memory-guard, 75%) rarely trips.
      nix = {
        maxJobs = 4;
        cores = 4;
      };
      # The MoEs put experts in RAM and run 12 CPU threads; the 9B variants
      # sit on the GPU (1 thread) and stay until memory runs short. diary:9b is
      # background analysis: the governor unloads it once idle while agents are
      # busy. Not loading it mid-task is diary-brain's own turn-taking (it waits
      # for /running to show no other chat model), not the governor's.
      governor.busyModels = ["qwen3.6:35b-a3b" "qwen3.6:35b-a3b-dflash2" "inkling-2-mini" "qwen4:35b-a3b" "diary:9b"];
    };
  };
}
