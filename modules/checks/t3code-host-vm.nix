# VM test of the nixconf layer: the deploy of T3 isolation mode on a host
# that runs the owner-user T3 today (docs/plans/2026-11-28-t3-separate-user-spike.md §9,
# rows 3-5), with the modules butternut composes (base, general, doas,
# agent-common, agent-host, agent-t3code, github).
#
#   nix build --no-link -L .#checks.x86_64-linux.t3code-host
#
# The base configuration is isolation mode; `specialisation.stage0` is
# today's setup. The script boots, switches to stage0 (the owner's user
# service, a registered checkout, a finished thread), then switches to
# isolation mode the way `deploy … switch` would, runs the runbook's
# commands, reboots into isolation mode, and switches back to stage0 to see
# the owner's threads again.
#
# The provider is the fake from t3code-vm.nix, installed as the owner's HM
# `claude` (so stage0's claude-devshell and isolation mode's claude-brokered
# both reach it); the real `claude` binary is only run with --version.
{
  inputs,
  self,
  ...
}: {
  perSystem = {pkgs, ...}: let
    inherit (pkgs) lib;
    system = pkgs.stdenv.hostPlatform.system;
    t3code = inputs.llm-agents.packages.${system}.t3code.override {providerPackages = [];};
    realClaude = inputs.claude-code.packages.${system}.claude-code;

    fakeClaude = pkgs.runCommand "fake-claude-pkg" {meta.mainProgram = "claude";} ''
      mkdir -p $out/bin
      cp ${pkgs.writeShellScript "fake-claude" (builtins.readFile ./t3code-fake-claude.sh)} $out/bin/claude
    '';

    remotes = "/srv/remotes";

    # `t3-cdp`: drives a page over the DevTools protocol (modules/checks/t3code-cdp.py).
    t3cdp = pkgs.writeShellApplication {
      name = "t3-cdp";
      runtimeInputs = [(pkgs.python3.withPackages (ps: [ps.websockets]))];
      text = ''exec python3 ${./t3code-cdp.py} "$@"'';
    };

    node = {
      config,
      lib,
      ...
    }: let
      user = config.preferences.user.name;
      home = config.users.users.${user}.home;
      ownerCheckout = "${home}/projects/alpha";
    in {
      imports = [
        self.nixosModules.base
        self.nixosModules.general
        self.nixosModules.doas
        self.nixosModules.agent-common
        self.nixosModules.agent-host
        self.nixosModules.agent-t3code
        self.nixosModules.agent-opencode
        self.nixosModules.github
        # agent-common declares sops secrets (inert here: no key, nothing enabled).
        inputs.sops-nix.nixosModules.sops
      ];

      networking.hostName = "t3host";
      # agent-opencode's tailnet publication retries for minutes without a
      # tailscaled and holds up multi-user.target: not part of this test.
      systemd.services.opencode-tailscale-serve.wantedBy = lib.mkForce [];
      virtualisation.memorySize = lib.mkDefault 3072;
      virtualisation.diskSize = 8192;
      virtualisation.cores = 2;
      environment.systemPackages = [pkgs.curl pkgs.jq pkgs.git pkgs.util-linux pkgs.acl];

      users.users.${user} = {
        hashedPassword = lib.mkForce null;
        initialPassword = "test";
      };
      # The owner's `claude` is the fake: stage0's claude-devshell and isolation
      # mode's claude-brokered both run it.
      home-manager.users.${user}.programs.claude-code.package = lib.mkForce fakeClaude;
      # Tests: doas without passwords (t3ctl, t3sh, agent-claude).
      services.t3code.operatorsNoPass = true;

      preferences.agents = {
        t3code.package = t3code;
        # Row 10: the device hub as the server user (no emulator in the VM:
        # the environment and groups are what is asserted).
        t3code.devices.android.enable = true;
        # stage0: the owner's checkout, registered on start.
        projects = [ownerCheckout];
        t3code.isolation = {
          enable = true;
          projects.alpha = {
            remote = "${remotes}/alpha.git";
            broker = {
              # The real binary, for the --version run inside the sandbox.
              allowedCommands = ["${realClaude}/bin/claude"];
              limits.memoryMax = "512M";
            };
          };
        };
      };

      specialisation.stage0.configuration = {
        preferences.agents.t3code.isolation.enable = lib.mkForce false;
      };

      # Fixtures: a bare remote, the owner's checkout of it (with an .envrc).
      systemd.services.t3code-test-fixtures = {
        wantedBy = ["multi-user.target"];
        before = ["home-manager-${user}.service" "t3code.service"];
        after = ["systemd-tmpfiles-setup.service"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
        };
        path = [pkgs.git pkgs.coreutils];
        script = ''
          if [ ! -d ${remotes}/alpha.git ]; then
            mkdir -p ${remotes}
            git init -q --bare -b main ${remotes}/alpha.git
            tmp=$(mktemp -d)
            git -C "$tmp" init -q -b main
            git -C "$tmp" config user.name fixture
            git -C "$tmp" config user.email fixture@localhost
            echo "# alpha" > "$tmp/README.md"
            echo 'export ALPHA_SHELL=1' > "$tmp/.envrc"
            git -C "$tmp" add -A
            git -C "$tmp" commit -q -m init
            git -C "$tmp" push -q ${remotes}/alpha.git main
            # Cloned by t3 over a path (a real remote is HTTPS): git's ownership check.
            chown -R t3:t3 ${remotes}
          fi
          if [ ! -d ${ownerCheckout}/.git ]; then
            mkdir -p ${home}/projects
            git -c safe.directory="*" clone -q ${remotes}/alpha.git ${ownerCheckout}
            chown -R ${user}:users ${home}/projects
          fi
        '';
      };
    };

    # A headless Chromium as the owner with the DevTools port open: the web UI
    # exactly as a browser renders it, driven with t3-cdp from the test script.
    browserNode = {config, ...}: let
      user = config.preferences.user.name;
    in {
      virtualisation.memorySize = 4096;
      environment.systemPackages = [t3cdp];
      systemd.services.t3code-test-browser = {
        wantedBy = ["multi-user.target"];
        after = ["t3code.service"];
        serviceConfig = {
          User = user;
          RuntimeDirectory = "t3code-test-browser";
          ExecStart = lib.concatStringsSep " " [
            (lib.getExe pkgs.chromium)
            "--headless=new --remote-debugging-port=9222 --no-sandbox --disable-gpu --disable-dev-shm-usage"
            "--window-size=1400,1000 --user-data-dir=/run/t3code-test-browser/profile about:blank"
          ];
          Restart = "on-failure";
        };
      };
    };

    # The Electron desktop app under cage (a Wayland kiosk), remote-only,
    # launched with the pairing deep link `t3 pair` provides; driven over the
    # same DevTools port as the browser test.
    desktopNode = {config, ...}: let
      user = config.preferences.user.name;
      # Like a desktop login: a session bus and an unlocked keyring (Electron's
      # safeStorage, which the app's connection catalog needs).
      launcher = pkgs.writeShellScript "t3code-desktop-paired" ''
        export PATH=/etc/profiles/per-user/${user}/bin:/run/current-system/sw/bin:$PATH
        # An unencrypted default keyring, so no prompter dialog blocks the app.
        mkdir -p "$HOME/.local/share/keyrings"
        printf 'Default_keyring' > "$HOME/.local/share/keyrings/default"
        printf '[keyring]\ndisplay-name=Default keyring\nctime=0\nmtime=0\nlock-on-idle=false\nlock-after=false\n' \
          > "$HOME/.local/share/keyrings/Default_keyring.keyring"
        eval "$(/run/wrappers/bin/gnome-keyring-daemon --start --components=secrets)"
        export GNOME_KEYRING_CONTROL
        until tok=$(t3ctl pair --label desktop --ttl 10m 2>/dev/null | sed -n 's/^Token: *//p') && [ -n "$tok" ]; do sleep 2; done
        url="http://127.0.0.1:3773/pair#token=$tok"
        enc=$(printf '%s' "$url" | ${pkgs.jq}/bin/jq -sRr @uri)
        exec t3code-desktop --remote-debugging-port=9222 --ozone-platform=wayland --disable-gpu --no-sandbox \
          --password-store=gnome-libsecret "t3code://pair?pairingUrl=$enc"
      '';
    in {
      virtualisation.memorySize = 5120;
      # cage needs a GPU driver other than the default -vga std (nixos/tests/cage.nix).
      virtualisation.qemu.options = ["-vga none -device virtio-gpu-pci"];
      hardware.graphics.enable = true;
      environment.systemPackages = [t3cdp];
      preferences.agents.t3code.desktop.enable = true;
      services.gnome.gnome-keyring.enable = true;
      services.cage = {
        enable = true;
        inherit user;
        program = "${pkgs.dbus}/bin/dbus-run-session -- ${launcher}";
      };
    };
  in {
    checks.t3code-desktop = pkgs.testers.runNixOSTest {
      name = "t3code-desktop";
      node.pkgsReadOnly = false;
      nodes.machine = {
        imports = [node desktopNode];
      };
      testScript = {nodes, ...}: let
        user = nodes.machine.preferences.user.name;
      in ''
        import json

        USER = "${user}"

        def as_user(user, cmd):
            return f"runuser -u {user} -- sh -lc {json.dumps(cmd)}"

        def owner(cmd):
            return as_user(USER, cmd)

        def cdp(*args):
            return machine.succeed(owner("t3-cdp " + " ".join(json.dumps(a) for a in args)))

        def js_wait(expr, timeout=60):
            return cdp("wait", expr, str(timeout))

        machine.wait_for_unit("t3code.service")
        machine.wait_for_unit("agent-broker.socket")
        machine.wait_until_succeeds(owner("t3ctl auth session list"), timeout=120)
        machine.succeed(owner("t3-project-clone alpha 2>&1"))
        machine.wait_for_unit("cage-tty1.service")
        machine.wait_for_open_port(9222, timeout=180)
        # The app's own local environment is off (remote-only); it asks to add our backend.
        machine.succeed(owner("jq -e '.localEnvironmentEnabled == false' ~/.t3/userdata/desktop-settings.json"))
        js_wait("!!document.querySelector('[role=alertdialog]') && document.body.innerText.includes('Add the backend at http://127.0.0.1:3773')", 180)
        machine.screenshot("desktop-1-pair-dialog")
        cdp("click", "[...document.querySelectorAll('[role=alertdialog] button')].find(b => b.textContent.trim() === 'Confirm')")
        js_wait("/Backend added|Could not add backend/.test(document.body.innerText) || document.body.innerText.includes('alpha')", 120)
        machine.screenshot("desktop-2-after-confirm")
        print(cdp("text")[:3000])
        print(machine.succeed("journalctl -u cage-tty1 -u t3code --since -3min --no-pager | grep -iv 'pam_unix' | tail -n 40"))
        js_wait("document.body.innerText.includes('alpha')", 120)
        machine.screenshot("desktop-2-connected")
        # Same flow as the browser: a thread from the composer runs as the project user.
        cdp("click", "[...document.querySelectorAll('a, button')].find(e => e.textContent.trim() === 'alpha')")
        js_wait("!!document.querySelector('[data-testid=\"composer-editor\"]')", 60)
        cdp("click", "document.querySelector('[data-testid=\"composer-editor\"]')")
        cdp("type", "probe from the desktop app")
        cdp("key", "Enter")
        f = machine.wait_until_succeeds(
            as_user("agent-alpha", "grep -l '^pwd=/var/lib/t3code/' /var/lib/agents/alpha/fake-runs/*.log"), timeout=180
        ).split()[0]
        rec = dict(l.partition("=")[::2] for l in machine.succeed(as_user("agent-alpha", f"cat {f}")).splitlines())
        assert rec["user"] == "agent-alpha", rec
        js_wait("document.body.innerText.includes('probe from the desktop app')", 60)
        machine.screenshot("desktop-3-turn")
      '';
    };

    checks.t3code-host = pkgs.testers.runNixOSTest {
      name = "t3code-host";
      # The nix feature sets nixpkgs.config (allowUnfree); the test framework's
      # read-only pkgs would refuse that.
      node.pkgsReadOnly = false;
      nodes.machine = node;
      testScript = {nodes, ...}: let
        user = nodes.machine.preferences.user.name;
        home = nodes.machine.users.users.${user}.home;
      in ''
        import json

        USER = "${user}"
        HOME = "${home}"
        STAGE0 = "/run/booted-system/specialisation/stage0/bin/switch-to-configuration"
        ISO = "/run/booted-system/bin/switch-to-configuration"

        def as_user(user, cmd):
            # A login shell: the owner's per-user profile (t3, t3ctl…) is on PATH.
            return f"runuser -u {user} -- sh -lc {json.dumps(cmd)}"

        def owner(cmd):
            return as_user(USER, cmd)

        def owner_systemctl(args):
            # The owner's user manager (lingering: agent-host).
            return f"systemctl --user -M {USER}@ {args}"

        def kv(text):
            out = {}
            for line in text.splitlines():
                k, _, v = line.partition("=")
                out.setdefault(k, v)
            return out

        def wait_owner_project(path, tries=45):
            # The server answers 503 while it still boots.
            for _ in range(tries):
                status, out = machine.execute(owner(f"T3CODE_HOME={HOME}/.t3 ${t3code}/bin/t3 auth session issue --scope orchestration:read --ttl 2m --token-only"))
                if status == 0:
                    status, out = machine.execute(owner(f"curl -fsS -H 'Authorization: Bearer {out.strip()}' http://127.0.0.1:3773/api/projects"))
                    if status == 0 and path in out:
                        return
                machine.sleep(2)
            raise Exception(f"the owner's project {path} is not listed: {out}")

        def wait_thread_run(home, user, timeout=180):
            f = machine.wait_until_succeeds(
                as_user(user, f"grep -l '^pwd=.*/worktrees/' {home}/fake-runs/*.log"), timeout=timeout
            ).split()[0]
            return machine.succeed(as_user(user, f"cat {f}"))

        machine.wait_for_unit("multi-user.target")
        machine.wait_for_unit("t3code-test-fixtures.service")
        T3UID = machine.succeed("id -u t3").strip()  # the boot config has the user; stage0 does not

        # ---- stage0: today's butternut. The owner's user service, its checkout, a thread.
        machine.succeed(f"{STAGE0} test 2>&1 | tail -n 20")
        machine.wait_until_succeeds(owner_systemctl("is-active t3code.service"), timeout=120)
        machine.wait_for_open_port(3773)
        assert "t3code.service" not in machine.succeed("systemctl list-units --no-legend --all 't3code*.service' || true") or \
            machine.succeed("systemctl is-active t3code.service || true").strip() != "active", "system t3code must be down in stage0"
        machine.wait_until_succeeds(owner_systemctl("is-active t3code-projects.service || " + owner_systemctl("show -p Result --value t3code-projects.service") + " | grep -q success"), timeout=120)
        wait_owner_project(f"{HOME}/projects/alpha")
        machine.succeed(owner(f"T3CODE_HOME={HOME}/.t3 ${t3code}/bin/t3 thread start --provider claudeAgent --model claude-sonnet-5 --worktree main {HOME}/projects/alpha hello"))
        rec = kv(wait_thread_run(HOME, USER))
        assert rec["user"] == USER, rec
        assert rec["pwd"].startswith(f"{HOME}/.t3/worktrees/alpha/"), rec["pwd"]

        # ---- the deploy: switch to isolation mode. (stage0 has no t3 user: its
        # lingering manager is still shutting down, and the next switch's user
        # activation would trip over it.)
        # logind decides UserStopDelaySec (10 s) after t3's last session closes; if
        # linger-users hasn't removed the linger file by then (a slow runner), the
        # manager is kept and nothing re-checks. Stop it ourselves.
        machine.succeed(f"loginctl terminate-user {T3UID} || true")
        machine.wait_until_fails(f"systemctl list-units --no-legend 'user@{T3UID}.service' 'user-runtime-dir@{T3UID}.service' | grep -q .", timeout=60)
        out = machine.succeed(f"{ISO} test 2>&1 | tail -n 40")
        print(out)
        machine.wait_for_unit("t3code.service")
        machine.wait_for_unit("agent-broker.socket")
        machine.wait_for_open_port(3773)
        # The owner's old user service must be gone, or the system one could not bind.
        machine.wait_until_fails(owner_systemctl("is-active t3code.service"), timeout=60)
        assert machine.succeed("systemctl show -p User --value t3code.service").strip() == "t3"
        # Thread terminals go through the broker: both the 0.1.9 and the 0.1.13+ knob.
        env = machine.succeed("systemctl show -p Environment --value t3code.service")
        assert "SHELL=/nix/store/" in env and "T3CODE_TERMINAL_SHELL=/nix/store/" in env and env.count("t3-terminal-shell") >= 2, env
        machine.wait_until_succeeds(owner("t3ctl auth session list"), timeout=120)
        # Registration ran and skipped the not-yet-cloned project.
        machine.wait_until_succeeds("journalctl -u t3code-register-projects.service | grep -q 'not cloned yet'", timeout=60)

        # ---- runbook §2-4 as the owner.
        machine.succeed(owner("t3sh id -un | grep -qx t3"))
        machine.succeed(owner("t3-project-clone alpha 2>&1"))
        assert machine.succeed("stat -c %U:%G /var/lib/t3code/projects/alpha").strip() == "t3:proj-alpha"
        machine.succeed(owner("t3-projects | grep -q /var/lib/t3code/projects/alpha"))
        machine.succeed(owner("t3-project-clone alpha 2>&1 | grep -q 'already a clone'"))
        # Review R1: the owner is NOT in the project group (agent-written content
        # never runs as the owner); the clone is read through the server user.
        machine.fail(owner("id -nG | tr ' ' '\\n' | grep -qx proj-alpha"))
        machine.fail(owner("cat /var/lib/t3code/projects/alpha/README.md"))
        machine.succeed(owner("t3sh cat /var/lib/t3code/projects/alpha/README.md"))
        # Review R2: .git/config is immutable once cloned; neither side can write it.
        machine.wait_for_unit("agent-git-pin-alpha.service")
        assert "i" in machine.succeed("lsattr -d /var/lib/t3code/projects/alpha/.git/config").split()[0]
        machine.fail(as_user("agent-alpha", "git -C /var/lib/t3code/projects/alpha config x.y z"))
        machine.fail(as_user("t3", "git -C /var/lib/t3code/projects/alpha config x.y z"))
        machine.succeed(owner("t3-project-clone alpha 2>&1 | grep -qv WARNING"))
        # agent-claude: the (fake) Claude as the project user, in its config dir.
        out = machine.succeed(owner("agent-claude alpha --version"))
        assert "fake-claude" in out, out
        machine.succeed(owner("agent-claude alpha record >/dev/null"))
        rec = kv(machine.succeed(as_user("agent-alpha", "cat /var/lib/agents/alpha/fake-runs/*.log")))
        assert rec["user"] == "agent-alpha" and rec["CLAUDE_CONFIG_DIR"] == "/var/lib/agents/alpha/claude", rec
        # The real claude binary starts inside the sandbox (libraries, HOME, config dir).
        out = machine.succeed(as_user("t3", "cd /var/lib/t3code/projects/alpha && agent-brokered ${realClaude}/bin/claude --version 2>&1"))
        assert "Claude Code" in out or out.strip()[0].isdigit(), out
        # The project user's Claude gets the owner's hooks, skills and guidelines.
        machine.wait_for_unit("agent-claude-setup-alpha.service")
        machine.succeed(as_user("agent-alpha", "test -f /var/lib/agents/alpha/claude/settings.json && grep -q agent-notify /var/lib/agents/alpha/claude/settings.json"))
        machine.succeed(as_user("agent-alpha", "test -d /var/lib/agents/alpha/claude/skills/ui-mockups && grep -q guidelines.md /var/lib/agents/alpha/claude/CLAUDE.md"))
        # agent-login exists and refuses nonsense (the real login needs a forge).
        status, out = machine.execute(owner("agent-login alpha nope 2>&1"))
        assert status == 2 and "usage" in out, (status, out)
        # Row 10: OpenCode per project, as the project user, password-protected, attached by URL.
        machine.wait_for_unit("agent-alpha-opencode.service")
        assert machine.succeed("systemctl show -p User --value agent-alpha-opencode.service").strip() == "agent-alpha"
        machine.wait_for_open_port(4100, "127.1.0.1")
        pw = machine.succeed(as_user("t3", "cat /var/lib/agents/alpha/opencode-password")).strip()
        assert len(pw) > 16, pw
        machine.succeed(f"curl -fsS -u opencode:{pw} http://127.1.0.1:4100/api/info")
        # OpenCode 1.x checks the password on /api/* only; the legacy API is open to
        # anyone who can reach the address, hence one loopback address per project.
        status, _ = machine.execute("curl -fsS http://127.1.0.1:4100/api/info")
        assert status != 0, "the OpenCode server must refuse an unauthenticated /api/info"
        machine.succeed(as_user("t3", "jq -e '.providerInstances[\"opencode-alpha\"].config.serverUrl == \"http://127.1.0.1:4100\"' /var/lib/t3code/.t3/userdata/settings.json"))
        # Review R4: from inside a sandbox that address is fenced off (packets
        # dropped: a timeout, where the host gets an answer); 127.0.0.1 is not.
        assert machine.succeed(as_user("t3", "cd /var/lib/t3code/projects/alpha && claude-brokered net 127.1.0.1 4100")).strip() == "ETIMEDOUT"
        assert machine.succeed(as_user("t3", "cd /var/lib/t3code/projects/alpha && claude-brokered net 127.0.0.1 3773")).strip() == "ok"
        # Review R3: no device nodes in the sandbox (the VM's disk is /dev/vda).
        machine.succeed(as_user("t3", "cd /var/lib/t3code/projects/alpha && claude-brokered probe | grep -qx dev-disk=fail"))
        # Row 10: the Android device hub runs as the server user.
        env = machine.succeed("systemctl show -p Environment --value t3code.service")
        assert "ANDROID_HOME=/var/lib/t3code/android/sdk" in env, env
        machine.succeed("id -nG t3 | tr ' ' '\n' | grep -qx kvm")
        # The owner fills the SDK dir (t3 group) from the project's dev shell.
        machine.succeed(owner("touch /var/lib/t3code/android/owner-can-write && rm /var/lib/t3code/android/owner-can-write"))
        # Row 9: a dev server the agent starts is reachable by the server user (the preview browser runs as t3).
        machine.succeed("systemd-run --unit=t3-stand-in-serve --uid=t3 --working-directory=/var/lib/t3code/projects/alpha -- claude-brokered serve 8077")
        machine.wait_until_succeeds(as_user("t3", "curl -fsS http://127.0.0.1:8077/ >/dev/null"), timeout=60)
        machine.succeed("pgrep -u agent-alpha -f http.server")
        machine.succeed("systemctl stop t3-stand-in-serve.service")
        machine.wait_until_fails("pgrep -u agent-alpha -f http.server", timeout=30)
        # Pairing code for the desktop app / phone.
        out = machine.succeed(owner("t3-pair test-device 2>&1"))
        assert "Token:" in out or "pair" in out.lower(), out
        # Dev shell: allow the clone's .envrc as the agent user (runbook §4).
        for cmd in ("direnv allow /var/lib/t3code/projects/alpha", "direnv exec /var/lib/t3code/projects/alpha true"):
            machine.succeed(owner(f"doas -u agent-alpha env -i HOME=/var/lib/agents/alpha PATH=/run/current-system/sw/bin DIRENV_CONFIG=/etc/direnv {cmd}"))
        # agent-devshell calls a shell "cached" when nix-direnv left a
        # .direnv/flake-profile-* link in the main checkout; the fixture's
        # .envrc is plain shell, so stand that link in (no nix build in the VM).
        machine.succeed(owner("doas -u agent-alpha env -i PATH=/run/current-system/sw/bin sh -c 'cd /var/lib/t3code/projects/alpha && mkdir -p .direnv && ln -sfn /run/current-system .direnv/flake-profile-test && touch .direnv/flake-profile-test.rc'"))

        # ---- a thread in isolation mode: agent user, dev shell loaded, T3 worktree.
        machine.succeed(owner("t3ctl thread start --provider claude-alpha --model claude-sonnet-5 --worktree main /var/lib/t3code/projects/alpha hello"))
        rec = kv(wait_thread_run("/var/lib/agents/alpha", "agent-alpha"))
        assert rec["user"] == "agent-alpha", rec
        assert rec["pwd"].startswith("/var/lib/t3code/.t3/worktrees/alpha/"), rec["pwd"]
        assert rec["CLAUDE_CONFIG_DIR"] == "/var/lib/agents/alpha/claude", rec
        assert rec.get("AGENT_DEVSHELL") == "loaded" and rec.get("ALPHA_SHELL") == "1", {k: rec.get(k) for k in ("AGENT_DEVSHELL", "ALPHA_SHELL")}
        assert "SSH_AUTH_SOCK" not in rec and "GH_TOKEN" not in rec, rec
        machine.wait_until_fails("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=60)
        # The owner's own T3 state was not touched by the switch.
        machine.succeed(owner(f"test -d {HOME}/.t3/userdata && ls {HOME}/.t3/worktrees/alpha | grep -q ."))

        # Review R5: starting the server pulls the broker socket in (Wants); when the
        # socket cannot start, the server does not (ExecCondition); a socket restart
        # does not take the server down.
        machine.succeed("systemctl stop t3code.service agent-broker.socket")
        # A socket that cannot bind (a directory sits at its path): the server must not come up.
        machine.succeed("rm -f /run/agent-broker/sock && mkdir /run/agent-broker/sock")
        machine.succeed("systemctl start t3code.service || true")
        assert machine.succeed("systemctl is-active agent-broker.socket || true").strip() != "active"
        assert machine.succeed("systemctl is-active t3code.service || true").strip() != "active"
        machine.succeed("rmdir /run/agent-broker/sock && systemctl reset-failed agent-broker.socket && systemctl start t3code.service")
        machine.wait_for_unit("t3code.service")
        assert machine.succeed("systemctl is-active agent-broker.socket").strip() == "active"
        machine.succeed("systemctl restart agent-broker.socket")
        assert machine.succeed("systemctl is-active t3code.service").strip() == "active"
        machine.wait_until_succeeds(owner("t3ctl auth session list"), timeout=120)

        # ---- reboot: isolation mode is the boot default; everything is still there.
        machine.shutdown()
        machine.start()
        machine.wait_for_unit("t3code.service")
        machine.wait_for_unit("agent-broker.socket")
        machine.wait_until_succeeds(owner("t3-projects | grep -q /var/lib/t3code/projects/alpha"), timeout=120)
        machine.succeed("test -d /var/lib/agents/alpha/fake-runs")
        machine.wait_until_fails(owner_systemctl("is-active t3code.service"), timeout=60)

        # ---- rollback: back to stage0, the owner's threads reappear.
        machine.succeed(f"{STAGE0} test 2>&1 | tail -n 20")
        machine.wait_until_fails("systemctl is-active t3code.service", timeout=60)
        machine.wait_until_succeeds(owner_systemctl("is-active t3code.service"), timeout=120)
        wait_owner_project(f"{HOME}/projects/alpha")
      '';
    };

    # Alongside mode: the isolated server next to the owner's user service
    # (its own port, policy, pairing command and desktop profile), the way
    # butternut can try isolation without giving up the working setup.
    checks.t3code-alongside = pkgs.testers.runNixOSTest {
      name = "t3code-alongside";
      node.pkgsReadOnly = false;
      nodes.machine = {
        imports = [node];
        specialisation.alongside.configuration = {
          preferences.agents.t3code.isolation.alongside = true;
          # The launcher entry and the second profile (no window is opened).
          preferences.agents.t3code.desktop.enable = true;
        };
      };
      testScript = {nodes, ...}: let
        user = nodes.machine.preferences.user.name;
        home = nodes.machine.users.users.${user}.home;
      in ''
        import json

        USER = "${user}"
        HOME = "${home}"
        STAGE0 = "/run/booted-system/specialisation/stage0/bin/switch-to-configuration"
        ALONGSIDE = "/run/booted-system/specialisation/alongside/bin/switch-to-configuration"

        def as_user(user, cmd):
            return f"runuser -u {user} -- sh -lc {json.dumps(cmd)}"

        def owner(cmd):
            return as_user(USER, cmd)

        def owner_systemctl(args):
            return f"systemctl --user -M {USER}@ {args}"

        def kv(text):
            out = {}
            for line in text.splitlines():
                k, _, v = line.partition("=")
                out.setdefault(k, v)
            return out

        def wait_thread_run(home, user, timeout=180):
            f = machine.wait_until_succeeds(
                as_user(user, f"grep -l '^pwd=.*/worktrees/' {home}/fake-runs/*.log"), timeout=timeout
            ).split()[0]
            return machine.succeed(as_user(user, f"cat {f}"))

        def wait_owner_project(path, tries=60):
            for _ in range(tries):
                status, out = machine.execute(owner(f"T3CODE_HOME={HOME}/.t3 ${t3code}/bin/t3 auth session issue --scope orchestration:read --ttl 2m --token-only"))
                if status == 0:
                    status, out = machine.execute(owner(f"curl -fsS -H 'Authorization: Bearer {out.strip()}' http://127.0.0.1:3773/api/projects"))
                    if status == 0 and path in out:
                        return
                machine.sleep(2)
            raise Exception(f"the owner's project {path} is not listed: {out}")

        machine.wait_for_unit("multi-user.target")
        machine.wait_for_unit("t3code-test-fixtures.service")
        T3UID = machine.succeed("id -u t3").strip()  # the boot config has the user; stage0 does not

        # ---- stage0: the owner's user service with its checkout.
        machine.succeed(f"{STAGE0} test 2>&1 | tail -n 20")
        machine.wait_until_succeeds(owner_systemctl("is-active t3code.service"), timeout=120)
        machine.wait_for_open_port(3773)

        # ---- the deploy: alongside. Both servers up, each on its port, with its own policy.
        # logind decides UserStopDelaySec (10 s) after t3's last session closes; if
        # linger-users hasn't removed the linger file by then (a slow runner), the
        # manager is kept and nothing re-checks. Stop it ourselves.
        machine.succeed(f"loginctl terminate-user {T3UID} || true")
        machine.wait_until_fails(f"systemctl list-units --no-legend 'user@{T3UID}.service' 'user-runtime-dir@{T3UID}.service' | grep -q .", timeout=60)
        print(machine.succeed(f"{ALONGSIDE} test 2>&1 | tail -n 40"))
        machine.wait_for_unit(f"home-manager-{USER}.service")  # the owner's profile (t3-pair, t3-desktop-isolated)
        machine.wait_for_unit("t3code.service")
        machine.wait_for_unit("agent-broker.socket")
        machine.wait_for_open_port(3774)
        machine.wait_for_open_port(3773)
        assert machine.succeed(owner_systemctl("is-active t3code.service")).strip() == "active"
        assert machine.succeed("systemctl show -p User --value t3code.service").strip() == "t3"
        machine.succeed("grep -q claude-devshell /etc/t3code/policy.json && ! grep -q claude-brokered /etc/t3code/policy.json")
        pid = machine.succeed("systemctl show -p MainPID --value t3code.service").strip()
        machine.succeed(f"nsenter -t {pid} -m cat /etc/t3code/policy.json | grep -q claude-brokered")
        # The isolated server has no device hub (Android stays on the owner's server).
        machine.fail("systemctl show -p Environment --value t3code.service | grep -q ANDROID_HOME")

        # ---- the runbook against the isolated server, while the owner's keeps working.
        machine.wait_until_succeeds(owner("t3ctl auth session list"), timeout=120)
        machine.succeed(owner("t3-project-clone alpha 2>&1"))
        machine.succeed(owner("t3-projects | grep -q /var/lib/t3code/projects/alpha"))
        out = machine.succeed(owner("t3-pair-isolated test-device 2>&1"))
        assert "Token:" in out or "pair" in out.lower(), out
        # The owner's own pairing command stays (HM profile; the VM's login shell does not source it).
        machine.succeed(f"test -x /etc/profiles/per-user/{USER}/bin/t3-pair && test -x /run/current-system/sw/bin/t3-pair-isolated")
        machine.succeed(owner("t3ctl thread start --provider claude-alpha --model claude-sonnet-5 --worktree main /var/lib/t3code/projects/alpha hello"))
        rec = kv(wait_thread_run("/var/lib/agents/alpha", "agent-alpha"))
        assert rec["user"] == "agent-alpha" and rec["pwd"].startswith("/var/lib/t3code/.t3/worktrees/alpha/"), rec
        wait_owner_project(f"{HOME}/projects/alpha")
        machine.succeed(owner(f"T3CODE_HOME={HOME}/.t3 ${t3code}/bin/t3 thread start --provider claudeAgent --model claude-sonnet-5 --worktree main {HOME}/projects/alpha hello"))
        rec = kv(wait_thread_run(HOME, USER))
        assert rec["user"] == USER and rec["pwd"].startswith(f"{HOME}/.t3/worktrees/alpha/"), rec

        # ---- the second desktop profile: launcher entry, wrapper, remote-only settings.
        machine.succeed(f"test -f /etc/profiles/per-user/{USER}/share/applications/t3code-isolated.desktop")
        machine.succeed(f"grep -qE 'Exec=/nix/store/[^ ]+/bin/t3-desktop-isolated( |$)' /etc/profiles/per-user/{USER}/share/applications/t3code-isolated.desktop")
        machine.succeed(f"grep -q 'T3CODE_HOME=.*/.t3-isolated' /etc/profiles/per-user/{USER}/bin/t3-desktop-isolated")
        machine.succeed(owner(f"jq -e '.localEnvironmentEnabled == false' {HOME}/.t3-isolated/userdata/desktop-settings.json"))
        machine.succeed(owner(f"jq -e '.localEnvironmentEnabled == false' {HOME}/.t3/userdata/desktop-settings.json"))

        # ---- back to stage0: the isolated server goes, the owner's stays.
        machine.succeed(f"{STAGE0} test 2>&1 | tail -n 20")
        machine.wait_until_fails("systemctl is-active t3code.service", timeout=60)
        assert machine.succeed(owner_systemctl("is-active t3code.service")).strip() == "active"
      '';
    };

    # Row 7 of the proof table: the web UI in a real browser. Pair with the
    # token `t3-pair` mints, see the project, start a thread from the
    # composer, see it run as the project user, open a thread terminal.
    checks.t3code-ui = pkgs.testers.runNixOSTest {
      name = "t3code-ui";
      node.pkgsReadOnly = false;
      nodes.machine = {
        imports = [node browserNode];
      };
      testScript = {nodes, ...}: let
        user = nodes.machine.preferences.user.name;
      in ''
        import json
        import re

        USER = "${user}"

        def as_user(user, cmd):
            # A login shell: the owner's per-user profile (t3, t3ctl…) is on PATH.
            return f"runuser -u {user} -- sh -lc {json.dumps(cmd)}"

        def owner(cmd):
            return as_user(USER, cmd)

        def cdp(*args):
            return machine.succeed(owner("t3-cdp " + " ".join(json.dumps(a) for a in args)))

        def js_wait(expr, timeout=60):
            return cdp("wait", expr, str(timeout))

        machine.wait_for_unit("t3code.service")
        machine.wait_for_unit("agent-broker.socket")
        machine.wait_for_unit("t3code-test-browser.service")
        machine.wait_for_open_port(3773)
        machine.wait_for_open_port(9222)
        machine.wait_until_succeeds(owner("t3ctl auth session list"), timeout=120)
        machine.succeed(owner("t3-project-clone alpha 2>&1"))

        # Pair the browser with the token the owner would scan/paste.
        out = machine.succeed(owner("t3ctl pair --label browser --ttl 10m 2>&1"))
        m = re.search(r"Token:\s*(\S+)", out)
        assert m, out
        cdp("goto", f"http://127.0.0.1:3773/pair#token={m.group(1)}")
        js_wait("!location.pathname.startsWith('/pair') && document.body.innerText.length > 0", 90)
        cdp("screenshot", "/tmp/ui-1-paired.png")
        js_wait("document.body.innerText.includes('alpha')", 60)
        # The token is gone from the URL; the session is a cookie.
        assert "token=" not in cdp("eval", "location.href")

        # Open the project and start a thread from the composer.
        cdp("click", "[...document.querySelectorAll('a, button')].find(e => e.textContent.trim() === 'alpha')")
        js_wait("!!document.querySelector('[data-testid=\"composer-editor\"]')", 60)
        cdp("click", "document.querySelector('[data-testid=\"composer-editor\"]')")
        cdp("type", "probe from the browser")
        cdp("key", "Enter")
        cdp("screenshot", "/tmp/ui-2-sent.png")
        # The run reached the fake as the project user, in a T3 worktree or the clone.
        f = machine.wait_until_succeeds(
            as_user("agent-alpha", "grep -l '^pwd=/var/lib/t3code/' /var/lib/agents/alpha/fake-runs/*.log"), timeout=180
        ).split()[0]
        rec = dict(l.partition("=")[::2] for l in machine.succeed(as_user("agent-alpha", f"cat {f}")).splitlines())
        assert rec["user"] == "agent-alpha" and rec["CLAUDE_CONFIG_DIR"] == "/var/lib/agents/alpha/claude", rec
        # The UI left the thread view with our prompt in it.
        js_wait("document.body.innerText.includes('probe from the browser')", 60)
        machine.wait_until_fails("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=60)
        cdp("screenshot", "/tmp/ui-3-turn.png")
        print(cdp("text")[:3000])

        # A thread terminal is a shell as the project user: open the drawer, then a new terminal.
        print(cdp("eval", "[...document.querySelectorAll('button,[role=button]')].map(e => (e.getAttribute('aria-label') || e.title || e.textContent).trim()).filter(t => /terminal/i.test(t))"))
        cdp("click", "[...document.querySelectorAll('button,[role=button]')].find(e => /terminal/i.test(e.getAttribute('aria-label') || e.title || e.textContent))")
        machine.sleep(2)
        print(cdp("eval", "[...document.querySelectorAll('button,[role=button]')].map(e => (e.getAttribute('aria-label') || e.title || e.textContent).trim()).filter(t => /terminal/i.test(t))"))
        cdp("screenshot", "/tmp/ui-4-drawer.png")
        machine.copy_from_vm("/tmp/ui-4-drawer.png", "")
        if not machine.execute("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'")[0] == 0:
            cdp("click", "[...document.querySelectorAll('button,[role=button]')].find(e => /new terminal/i.test(e.getAttribute('aria-label') || e.title || e.textContent))")
            machine.sleep(3)
            print(cdp("text")[-1500:])
            print(machine.succeed("journalctl -u t3code -u 'agent-broker@*' --since -20s --no-pager | tail -n 30"))
        machine.wait_until_succeeds("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=60)
        machine.wait_until_succeeds("pgrep -u agent-alpha -x bash", timeout=30)
        cdp("screenshot", "/tmp/ui-4-terminal.png")

        # Row 9: a file pasted into the composer reaches the agent, read-only, under the 0700 state dir.
        machine.succeed(as_user("agent-alpha", "echo attach > /var/lib/agents/alpha/fake-mode"))
        cdp("eval", "(() => { const ed = document.querySelector('[data-testid=\"composer-editor\"]'); ed.focus();"
            " const dt = new DataTransfer(); dt.items.add(new File(['hello from the browser\\n'], 'note.txt', {type: 'text/plain'}));"
            " ed.dispatchEvent(new ClipboardEvent('paste', {clipboardData: dt, bubbles: true, cancelable: true})); return true; })()")
        js_wait("document.body.innerText.includes('note.txt')", 60)
        machine.sleep(3)
        cdp("screenshot", "/tmp/ui-5-attached.png")
        cdp("click", "document.querySelector('[data-testid=\"composer-editor\"]')")
        cdp("type", "read the attachment")
        cdp("key", "Enter")
        # The thread's run (T3's title generation runs the fake too, from the agent's home).
        # (No nested $(…): the driver's root shell would expand it before runuser.)
        # Only the thread's run has a path here; the title generation's attach run records an empty one.
        try:
            f = machine.wait_until_succeeds(
                as_user("agent-alpha", "grep -l '^attachment=/' /var/lib/agents/alpha/fake-runs/*.log"), timeout=180
            ).split()[0]
        except Exception:
            print(machine.succeed(as_user("agent-alpha", "grep -h '^stdin=\\|^attachment\\|^pwd=' /var/lib/agents/alpha/fake-runs/*.log | cut -c1-700")))
            raise
        rec = dict(l.partition("=")[::2] for l in machine.succeed(as_user("agent-alpha", f"cat {f}")).splitlines())
        assert rec["pwd"].startswith("/var/lib/t3code/"), rec["pwd"]
        assert rec["attachment"].startswith("/var/lib/t3code/.t3/userdata/attachments/") and rec["attachment-read"] == "ok", rec
        machine.succeed(as_user("agent-alpha", "rm /var/lib/agents/alpha/fake-mode"))
        # The fake's answer rendered in the thread.
        js_wait("document.body.innerText.includes('fake-claude read the attachment: ok')", 60)
        cdp("screenshot", "/tmp/ui-6-attachment-turn.png")
        for shot in ("ui-1-paired", "ui-2-sent", "ui-3-turn", "ui-4-terminal", "ui-5-attached", "ui-6-attachment-turn"):
            machine.copy_from_vm(f"/tmp/{shot}.png", "")
      '';
    };
  };
}
