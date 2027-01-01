{
  inputs = {
    nixpkgs.url = "github:nixos/nixpkgs/nixos-26.11";
    # llama.cpp 1.2.0 for peacelily only (features/ai-server.nix): a pinned
    # nixos-unstable rev (2026-12), ahead of 26.11's 1.0.0, for Inkling-2-Mini
    # (#32694, 1.1.0) and the Qwen3.5 tool-calls-in-thinking fix (#32271).
    nixpkgs-llama.url = "github:nixos/nixpkgs/0a961f2ba865a8881a7689536f72d7a37a9b0c9b";

    flake-parts.url = "github:hercules-ci/flake-parts";
    import-tree.url = "github:vic/import-tree";

    impermanence.url = "github:nix-community/impermanence";
    persist-retro.url = "github:Geometer1729/persist-retro";
    disko = {
      url = "github:nix-community/disko";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    nix-index-database = {
      url = "github:Mic92/nix-index-database";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    wrappers.url = "github:Lassulus/wrappers";
    wrapper-modules.url = "github:BirdeeHub/nix-wrapper-modules";

    home-manager = {
      url = "github:nix-community/home-manager/release-26.11";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    nix-gaming.url = "github:fufexan/nix-gaming";

    sops-nix = {
      url = "github:Mic92/sops-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    catppuccin.url = "github:catppuccin/nix";

    # Noctalia v5 (native C++ shell). Deliberately NOT following our nixpkgs:
    # upstream builds against nixos-unstable and publishes to noctalia.cachix.org.
    noctalia.url = "github:noctalia-dev/noctalia";

    claude-code.url = "github:sadjow/claude-code-nix";

    # Fresh agent CLIs (t3code, herdr, opencode, ...). Deliberately NOT
    # following our nixpkgs so we hit cache.numtide.com (see features/nix.nix).
    llm-agents.url = "github:numtide/llm-agents.nix";

    # Claude Code skills/plugins, pinned (exposed by features/agent-common.nix).
    anthropic-skills = {
      url = "github:anthropics/skills";
      flake = false;
    };
    superpowers = {
      url = "github:obra/superpowers";
      flake = false;
    };
    # impeccable design skill (agent-common.nix): the skill folder only, not
    # its plugin's per-edit hooks; the engine binary is fetched by Nix.
    impeccable = {
      url = "github:pbakaus/impeccable";
      flake = false;
    };

    reticulum-flake = {
      url = "git+https://codeberg.org/adingbatponder/reticulum_nixos_flake.git";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    firefox-addons = {
      url = "gitlab:rycee/nur-expressions?dir=pkgs/firefox-addons";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    # Media server (features/media-server.nix): Jellyfin + the arr stack,
    # torrent client confined to a WireGuard netns (VPN-Confinement).
    nixarr = {
      url = "github:rasmus-kirk/nixarr";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    devenv.url = "github:cachix/devenv";
    treefmt-nix.url = "github:numtide/treefmt-nix";

    # attn, the attention tracker (features/attn.nix). Private repo: fetched
    # over the owner's GitHub SSH key. Deliberately NOT following our
    # nixpkgs: attn's own package keeps the store path attn's CI builds, so a
    # cache it pushes to can serve deploys.
    attn.url = "git+ssh://git@github.com/hzmmohamed/attn";
    # kb, the knowledge base CLI and its Learn page server (features/kb.nix).
    # Private, fetched like attn over the owner's GitHub SSH key, and for the
    # same reason NOT following our nixpkgs: kb's own store paths stay
    # cacheable.
    kb.url = "git+ssh://git@github.com/hzmmohamed/kb";
  };

  outputs = inputs: inputs.flake-parts.lib.mkFlake {inherit inputs;} (inputs.import-tree ./modules);
}
