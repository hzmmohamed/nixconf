# VM tests for services.t3code and services.agent-broker
# (docs/plans/2026-11-28-t3-separate-user-spike.md §2.3 and §3.5). Both run
# the real `t3 serve` as `t3` with a fake provider pinned by policy.
#
#   nix build --no-link -L .#checks.x86_64-linux.t3code-user
#   nix build --no-link -L .#checks.x86_64-linux.t3code-broker
#
# t3code-user: stage 1. The server runs as `t3`, listens on loopback only,
# keeps its state 0700, an operator drives it through `t3ctl` and a thread
# started from the CLI reaches the provider as `t3` in a T3-made worktree.
#
# t3code-broker: stage 2. The same server, the provider behind the broker:
# runs as `agent-alpha` in its sandbox (identity, env scrub, filesystem
# fences, group-shared worktree + git both ways, exit codes, lifetime,
# caps, network, refusals, PTY terminal), then end to end from a T3 thread.
{
  inputs,
  self,
  ...
}: {
  perSystem = {pkgs, ...}: let
    t3code = inputs.llm-agents.packages.${pkgs.stdenv.hostPlatform.system}.t3code;

    # Stands in for `claude`: records who ran it, then does what the verb says.
    fakeProvider = pkgs.writeShellScript "fake-claude" (builtins.readFile ./t3code-fake-claude.sh);

    # Row 11: the root `tailscale serve` oneshot, with a tailscale that only logs.
    fakeTailscale = pkgs.writeShellScriptBin "tailscale" ''
      echo "$*" >> /var/log/fake-tailscale.log
    '';

    policy = binaryPath: {
      schemaVersion = 1;
      organization = "t3code-vm test";
      settings = {
        enableProviderUpdateChecks = {
          value = false;
          locked = false;
        };
        automaticGitFetchInterval = {
          value = 0;
          locked = false;
        };
      };
      limits = {
        connect = false;
        webhookTasks = false;
        telemetry = false;
        browserCookieImport = false;
        updates = {
          mode = "off";
          allowNightly = false;
        };
        providers = {
          allowedDrivers = ["claudeAgent"];
          instances.claudeAgent = {
            locked = true;
            inherit binaryPath;
          };
        };
      };
    };

    common = {
      virtualisation.memorySize = 2048;
      virtualisation.diskSize = 4096;
      environment.systemPackages = [pkgs.curl pkgs.jq pkgs.git pkgs.util-linux pkgs.acl];
      users.users.op = {
        isNormalUser = true;
        # Something only the owner may read.
        initialPassword = "op";
      };
      services.t3code = {
        enable = true;
        package = t3code;
        operators = ["op"];
        operatorsNoPass = true;
        path = [pkgs.systemd];
        settings.providerInstances.claudeAgent = {
          driver = "claudeAgent";
          enabled = true;
        };
      };
      # A repo the test's threads can use: owned by t3 like a bootstrap clone.
      systemd.services.t3code-test-repo = {
        wantedBy = ["multi-user.target"];
        before = ["t3code.service"];
        after = ["systemd-tmpfiles-setup.service"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          User = "t3";
          UMask = "0002";
        };
        path = [pkgs.git pkgs.coreutils];
        script = ''
          for p in alpha beta; do
            d=/var/lib/t3code/projects/$p
            r=/var/lib/t3code/remotes/$p.git
            mkdir -p "$d"
            [ -d "$d/.git" ] && continue
            # A bare "origin" the agent may push to (stands in for the forge).
            mkdir -p "$r"
            git -C "$r" init -q --bare -b main --shared=group
            [ "$p" = alpha ] && chgrp -R proj-alpha "$r" && chmod -R g+w "$r"
            git -C "$d" init -q -b main
            git -C "$d" config user.name t3
            git -C "$d" config user.email t3@localhost
            git -C "$d" config core.sharedRepository group
            echo "# $p" > "$d/README.md"
            git -C "$d" add README.md
            git -C "$d" commit -q -m init
            git -C "$d" remote add origin "$r"
            git -C "$d" push -q origin main
          done
        '';
      };
    };

    # Python helpers shared by both scripts.
    pyCommon = ''
      import json

      def as_user(user, cmd):
          return f"runuser -u {user} -- sh -c {json.dumps(cmd)}"

      def kv(text):
          out = {}
          for line in text.splitlines():
              k, _, v = line.partition("=")
              out.setdefault(k, v)
          return out

      def latest_run(home, user):
          return machine.succeed(as_user(user, f"cat \"$(ls -t {home}/fake-runs/*.log | head -1)\""))

      def wait_thread_run(home, user, timeout=120):
          """The run T3 started for a thread: the one whose cwd is a worktree."""
          f = machine.wait_until_succeeds(
              as_user(user, f"grep -l '^pwd=/var/lib/t3code/.t3/worktrees/' {home}/fake-runs/*.log"), timeout=timeout
          ).split()[0]
          return machine.succeed(as_user(user, f"cat {f}"))

      def server_up():
          machine.wait_for_unit("t3code.service")
          machine.wait_for_open_port(3773)
          machine.wait_until_succeeds(as_user("op", "t3ctl auth session list"), timeout=120)
    '';
  in {
    checks.t3code-user = pkgs.testers.runNixOSTest {
      name = "t3code-user";
      nodes.machine = {
        imports = [self.nixosModules.t3code common];
        services.t3code.policy = policy "${fakeProvider}";
        services.t3code.tailscaleServe.enable = true;
        services.tailscale.package = fakeTailscale;
      };
      testScript = ''
        ${pyCommon}
        server_up()

        # Identity, exposure, state permissions.
        assert machine.succeed("systemctl show -p User --value t3code.service").strip() == "t3"
        machine.succeed("ss -ltn | grep -q '127.0.0.1:3773 '")
        machine.fail("ss -ltn | grep -q '0.0.0.0:3773 '")
        assert machine.succeed("stat -c %a:%U /var/lib/t3code/.t3/userdata").strip() == "700:t3"
        assert machine.succeed("stat -c %a /var/lib/t3code").strip() == "711"
        machine.fail(as_user("op", "cat /var/lib/t3code/.t3/userdata/statev2.sqlite"))
        machine.fail(as_user("op", "${t3code}/bin/t3 --base-dir /var/lib/t3code/.t3 auth session list"))
        machine.fail(as_user("t3", "cat /home/op/.bash_history || cat /home/op/.profile || ls /home/op/"))
        # No way up from t3 (no doas rule, no wheel).
        machine.fail(as_user("t3", "doas -n -u root true"))

        # The user manager exists for T3's agent scopes (PAMName=login).
        pid = machine.succeed("systemctl show -p MainPID --value t3code.service").strip()
        machine.succeed(f"tr '\\0' '\\n' < /proc/{pid}/environ | grep -q '^XDG_RUNTIME_DIR=/run/user/'")
        machine.fail("journalctl -u t3code.service | grep -q 'Agent scopes are off'")

        # Row 11: the tailnet publication runs as root with the loopback port.
        machine.wait_for_unit("t3code-tailscale-serve.service")
        assert "serve --bg --https=443 http://127.0.0.1:3773" in machine.succeed("cat /var/log/fake-tailscale.log")

        # The CLI through t3ctl (doas → t3) works; the same token works over HTTP from op's shell.
        tok = machine.succeed(as_user("op", "t3ctl auth session issue --scope orchestration:read --ttl 5m --token-only")).strip()
        assert len(tok) > 20, tok
        code = machine.succeed(as_user("op", f"curl -s -o /dev/null -w '%{{http_code}}' -H 'Authorization: Bearer {tok}' http://127.0.0.1:3773/api/projects")).strip()
        assert code in ("200", "204"), code
        code = machine.succeed(as_user("op", "curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:3773/api/projects")).strip()
        assert code in ("401", "403"), code

        # A thread from the CLI reaches the provider as t3, in a T3-made worktree.
        machine.succeed(as_user("op", "t3ctl project add /var/lib/t3code/projects/alpha"))
        machine.succeed(as_user("op", "t3ctl thread start --provider claudeAgent --model claude-sonnet-5 --worktree main /var/lib/t3code/projects/alpha hello"))
        rec = kv(wait_thread_run("/var/lib/t3code", "t3"))
        assert rec["user"] == "t3", rec
        assert rec["pwd"].startswith("/var/lib/t3code/.t3/worktrees/alpha/"), rec["pwd"]
        assert "SSH_AUTH_SOCK" not in rec, rec
        machine.succeed(as_user("t3", f"git -C {rec['pwd']} status --porcelain=2"))
      '';
    };

    checks.t3code-broker = pkgs.testers.runNixOSTest {
      name = "t3code-broker";
      nodes.machine = {
        config,
        lib,
        ...
      }: {
        imports = [self.nixosModules.t3code self.nixosModules.agent-broker common];
        services.t3code = {
          policy = policy "${config.services.agent-broker.wrapperPackage}/bin/fake-brokered";
          settings.providerInstances.claudeAgent.config.homePath = "/var/lib/agents/alpha/claude";
          environment.T3CODE_TERMINAL_SHELL = "${config.services.agent-broker.wrapperPackage}/bin/t3-terminal-shell";
        };
        # The hog probe trips a cgroup OOM on purpose; the test VM's default
        # (panic on any OOM, to fail fast) would reboot the machine instead.
        boot.kernel.sysctl."vm.panic_on_oom" = lib.mkForce 0;
        services.agent-broker = {
          enable = true;
          commands.fake = "${fakeProvider}";
          packages = [pkgs.coreutils pkgs.git pkgs.bashInteractive pkgs.curl pkgs.python3];
          projects.alpha = {
            path = "/var/lib/t3code/projects/alpha";
            limits.memoryMax = "512M";
            # What isolation mode gives every project: the internet, not the
            # LAN/tailnet/other loopback addresses (beta: loopback only).
            network.internet = true;
            # The test's "forge" is a local bare repo: visible and trusted in
            # the sandbox (a real remote is HTTPS with the agent's own login).
            extraBinds = ["/var/lib/t3code/remotes/alpha.git"];
            git.extraConfig = "[safe]\n\tdirectory = /var/lib/t3code/remotes/alpha.git";
          };
          projects.beta = {
            path = "/var/lib/t3code/projects/beta";
            claudeConfigDir = null;
            # Row 6: a run that outlives its broker is cut short by systemd
            # (long enough for the probe's four 3 s network timeouts).
            runtimeMax = "40s";
          };
        };
        # One listener per address class, on lo: the sandbox's address fence
        # is proved by what answers (not by the VM having no route).
        systemd.services.t3code-test-listeners = {
          wantedBy = ["multi-user.target"];
          path = [pkgs.iproute2 pkgs.python3];
          script = ''
            for a in 1.1.1.1 10.99.0.1 100.100.100.100; do ip addr add "$a/32" dev lo 2>/dev/null || true; done
            exec python3 - <<'PY'
            import selectors, socket
            sel = selectors.DefaultSelector()
            for addr, port in [("10.99.0.1", 8081), ("100.100.100.100", 8082), ("127.1.0.1", 8083), ("1.1.1.1", 8084)]:
                s = socket.socket()
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                s.bind((addr, port))
                s.listen()
                sel.register(s, selectors.EVENT_READ)
            while True:
                for key, _ in sel.select():
                    conn, _ = key.fileobj.accept()
                    conn.close()
            PY
          '';
        };
        # An attachment T3 would have stored, and an owner-only file next to it.
        systemd.services.t3code-test-attachment = {
          wantedBy = ["multi-user.target"];
          after = ["t3code.service"];
          serviceConfig = {
            Type = "oneshot";
            RemainAfterExit = true;
            User = "t3";
            UMask = "0002";
          };
          script = ''
            # T3 makes attachments/ with its umask (0002) and secrets/ 0700.
            install -d -m 775 /var/lib/t3code/.t3/userdata/attachments
            install -d -m 700 /var/lib/t3code/.t3/userdata/secrets
            echo hi > /var/lib/t3code/.t3/userdata/attachments/x.txt
          '';
        };
      };
      testScript = ''
        ${pyCommon}
        server_up()
        machine.wait_for_unit("t3code-test-attachment.service")
        machine.wait_for_unit("agent-broker.socket")

        wt = "/var/lib/t3code/.t3/worktrees/alpha/wt-1"
        machine.succeed(as_user("t3", f"git -C /var/lib/t3code/projects/alpha worktree add -q {wt} -b wt-1"))
        assert machine.succeed(f"stat -c %G:%a {wt}").strip().startswith("proj-alpha:277"), machine.succeed(f"stat -c %G:%a {wt}")

        def brokered(cmd, user="t3", cwd=wt):
            return as_user(user, f"cd {cwd} && {cmd}")

        # 1-4, 7, 8: identity, env scrub, filesystem fences, caps, network, in one run.
        out = kv(machine.succeed(brokered("fake-brokered probe")))
        rec = kv(latest_run("/var/lib/agents/alpha", "agent-alpha"))
        assert rec["user"] == "agent-alpha" and rec["home"] == "/var/lib/agents/alpha" and rec["pwd"] == wt, rec
        assert "SSH_AUTH_SOCK" not in rec and "GH_TOKEN" not in rec, rec
        assert out["config-dir"] == "/var/lib/agents/alpha/claude", out
        expect = dict(
            write_worktree="ok", git_commit="ok", read_attachment="ok", write_attachment="fail",
            read_db="fail", read_secrets="fail", read_beta="fail", read_op_home="fail",
            write_etc="fail", write_store="fail", read_nix_socket="ok", loopback="ok", outside_net="fail",
        )
        got = {k.replace("-", "_"): v for k, v in out.items()}
        bad = {k: (got.get(k), v) for k, v in expect.items() if got.get(k) != v}
        assert not bad, f"probes: {bad}\n{out}"
        assert "/agents-alpha.slice/agent-alpha-" in out["cgroup"], out["cgroup"]
        assert out["memory-max"] == str(512 * 1024 * 1024), out["memory-max"]
        # Network (review R4): the listeners on lo all answer the host, but from
        # the sandbox only the public address does; the LAN, the tailnet range and
        # another project's loopback address are dropped (a timeout). Devices
        # (R3): a private /dev without the VM's disk.
        machine.wait_for_unit("t3code-test-listeners.service")
        for a, port in (("10.99.0.1", 8081), ("100.100.100.100", 8082), ("127.1.0.1", 8083), ("1.1.1.1", 8084)):
            assert machine.succeed(f"HOME=/root PATH=${pkgs.python3}/bin:$PATH ${fakeProvider} net {a} {port}").strip() == "ok", (a, port)
        assert out["net-public"] == "ok", out
        assert out["net-private"] == "ETIMEDOUT" and out["net-tailnet"] == "ETIMEDOUT" and out["net-other-loopback"] == "ETIMEDOUT", out
        machine.succeed("test -e /dev/vda")
        assert out["dev-disk"] == "fail", out

        # 2: stdio passthrough across the UID switch, and exit codes.
        assert machine.succeed(brokered("echo ping | fake-brokered cat")).strip() == "ping"
        status, _ = machine.execute(brokered("fake-brokered exit 7"))
        assert status == 7, status

        # 5: git both ways. The agent committed in probe; t3 reads and writes the same worktree.
        machine.succeed(as_user("t3", f"git -C {wt} log -1 --format=%s | grep -q 'agent commit'"))
        machine.succeed(as_user("t3", f"git -C {wt} status --porcelain=2 && echo t3 > {wt}/t3-file && git -C {wt} add -A && git -C {wt} commit -q -m t3"))
        machine.succeed(brokered("fake-brokered probe >/dev/null && git log -1 --format=%s | grep -q '^agent commit$'"))
        # Files t3 wrote are writable by the agent; files the agent wrote are removable by t3.
        machine.succeed(as_user("agent-alpha", f"test -w {wt}/t3-file"))
        machine.succeed(as_user("t3", f"rm {wt}/agent-file"))
        # The agent's git did not need safe.directory from the system: its own gitconfig has it.
        machine.succeed(as_user("agent-alpha", "grep -q 'directory = /var/lib/t3code/projects/alpha' ~/.gitconfig"))

        # 6: lifetime. Killing the wrapper's process group as t3 stops the unit.
        # The wrapper runs where T3 would run it: as t3, in its own cgroup (a stand-in for T3's scope).
        machine.succeed(f"systemd-run --unit=t3-stand-in --uid=t3 --working-directory={wt} -- fake-brokered sleep 300")
        machine.wait_until_succeeds("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=30)
        machine.succeed("pgrep -u agent-alpha -x sleep")
        machine.succeed("systemctl kill -s KILL t3-stand-in.service")
        machine.wait_until_fails("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=30)
        machine.wait_until_fails("pgrep -u agent-alpha -x sleep", timeout=30)

        # 9: refusals.
        status, err = machine.execute(brokered("fake-brokered exit 0 2>&1", cwd="/tmp"))
        assert status == 125 and "no registered project" in err, (status, err)
        status, err = machine.execute(brokered("CLAUDE_CONFIG_DIR=/var/lib/agents/beta/claude fake-brokered exit 0 2>&1"))
        assert status == 125 and "CLAUDE_CONFIG_DIR" in err, (status, err)
        # On the agent's PATH but not an allowed command (/bin/sh would be: it is the terminal shell).
        status, err = machine.execute(brokered("agent-brokered /run/current-system/sw/bin/true 2>&1"))
        assert status == 125 and "not allowed" in err, (status, err)
        # op is not in the socket group (and could not even enter the worktree).
        status, err = machine.execute(brokered("fake-brokered exit 0 2>&1", user="op", cwd="/tmp"))
        assert status == 126 and "cannot reach the broker" in err, (status, err)
        # beta has no Claude: a run there must not get a config dir.
        out = kv(machine.succeed(brokered("fake-brokered probe", cwd="/var/lib/t3code/projects/beta")))
        assert out["config-dir"] == "unset", out
        assert out["net-public"] == "ETIMEDOUT", out  # beta: loopback only
        rec = kv(latest_run("/var/lib/agents/beta", "agent-beta"))
        assert rec["user"] == "agent-beta", rec

        # Row 12: the agent pushes its branch to the project's remote from the sandbox.
        assert "pushed" in machine.succeed(brokered("fake-brokered push one")), "push"
        machine.succeed(as_user("t3", "git -C /var/lib/t3code/remotes/alpha.git log -1 --format=%s agent-one | grep -q 'agent push'"))

        # Row 6: reliability.
        # A run that outlives its wrapper/broker ends at RuntimeMaxSec (beta: 15s).
        machine.succeed("systemd-run --unit=t3-stand-in-beta --uid=t3 --working-directory=/var/lib/t3code/projects/beta -- fake-brokered sleep 300")
        machine.wait_until_succeeds("systemctl list-units --no-legend 'agent-beta-*' | grep -Eq 'agent-beta-[0-9a-f]{8}\\.service'", timeout=30)
        machine.wait_until_fails("systemctl list-units --no-legend 'agent-beta-*' | grep -Eq 'agent-beta-[0-9a-f]{8}\\.service'", timeout=60)
        machine.wait_until_fails("systemctl is-active t3-stand-in-beta.service", timeout=30)
        # A memory hog past the slice's cap is killed; the server and the broker are untouched.
        status, _ = machine.execute(brokered("fake-brokered hog 800M"))
        assert status != 0, status
        assert machine.succeed("systemctl is-active t3code.service").strip() == "active"
        assert machine.succeed("systemctl is-active agent-broker.socket").strip() == "active"
        # The broker socket can be restarted under a running server; the next run works.
        machine.succeed("systemctl restart agent-broker.socket")
        assert machine.succeed(brokered("echo again | fake-brokered cat")).strip() == "again"

        # 10: a T3 terminal is a shell as the project's user.
        out = machine.succeed(brokered("script -qec 't3-terminal-shell -c \"id -un; tty\"' /dev/null"))
        assert "agent-alpha" in out and "/dev/pts/" in out, out
        # Review R5: without the broker the terminal shell fails closed (no t3 shell).
        machine.succeed("systemctl stop agent-broker.socket")
        status, out = machine.execute(brokered("t3-terminal-shell -c 'id -un' 2>&1"))
        assert status == 126 and "cannot reach the broker" in out and "agent-broker.socket" in out, (status, out)
        assert "\nt3\n" not in out and not out.strip().endswith("t3"), out
        machine.succeed("systemctl start agent-broker.socket")

        # Review F2: a hook the agent plants in the shared clone never runs as t3.
        # The server's git (t3sh = the service environment) has core.hooksPath
        # pinned at command level, above the repository's own config.
        clone = "/var/lib/t3code/projects/alpha"
        hook = f"{clone}/.git/hooks/post-checkout"
        # The hook records who ran it (no `$(...)`: the driver's root shell would expand it here).
        machine.succeed(as_user("agent-alpha", f"echo '#!/bin/sh' > {hook} && echo 'id -un >> {clone}/hook-ran-as' >> {hook} && chmod +x {hook}"))
        machine.succeed(as_user("agent-alpha", f"git -C {clone} config core.hooksPath {clone}/.git/hooks"))
        assert machine.succeed(as_user("op", f"t3sh git -C {clone} config core.hooksPath")).strip() == "/var/empty"
        machine.succeed(as_user("op", f"t3sh git -C {clone} worktree add -q /var/lib/t3code/.t3/worktrees/alpha/wt-hook -b wt-hook"))
        machine.fail(f"test -e {clone}/hook-ran-as")
        # The hook itself still works for its author (the agent's own checkout).
        machine.succeed(as_user("agent-alpha", f"git -C {clone} worktree add -q /var/lib/t3code/.t3/worktrees/alpha/wt-hook2 -b wt-hook2"))
        assert machine.succeed(f"cat {clone}/hook-ran-as").split() == ["agent-alpha"]

        # End to end: a T3 thread (CLI → server → wrapper as t3 → broker → unit).
        machine.succeed(as_user("op", "t3ctl project add /var/lib/t3code/projects/alpha"))
        machine.succeed(as_user("op", "t3ctl thread start --provider claudeAgent --model claude-sonnet-5 --worktree main /var/lib/t3code/projects/alpha hello"))
        rec = kv(wait_thread_run("/var/lib/agents/alpha", "agent-alpha"))
        assert rec["user"] == "agent-alpha", rec
        assert rec["pwd"].startswith("/var/lib/t3code/.t3/worktrees/alpha/"), rec["pwd"]
        assert rec["CLAUDE_CONFIG_DIR"] == "/var/lib/agents/alpha/claude", rec
        assert "SSH_AUTH_SOCK" not in rec, rec
        # T3's own worktree inherited the project group, so both sides can work in it.
        assert machine.succeed(f"stat -c %G {rec['pwd']}").strip() == "proj-alpha"
        machine.succeed(as_user("t3", f"git -C {rec['pwd']} status --porcelain=2"))
        machine.wait_until_fails("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=60)

        # Row 6: restarting the server while a T3-started run is live cleans the run
        # (T3's kill reaches the wrapper, the broker sees the EOF and stops the unit).
        machine.succeed(as_user("agent-alpha", "echo 'sleep 300' > /var/lib/agents/alpha/fake-mode"))
        machine.succeed(as_user("op", "t3ctl thread start --provider claudeAgent --model claude-sonnet-5 /var/lib/t3code/projects/alpha 'long run'"))
        machine.wait_until_succeeds("pgrep -u agent-alpha -x sleep", timeout=120)
        machine.succeed("systemctl restart t3code.service")
        machine.wait_until_fails("pgrep -u agent-alpha -x sleep", timeout=90)
        machine.wait_until_fails("systemctl list-units --no-legend 'agent-alpha-*' | grep -Eq 'agent-alpha-[0-9a-f]{8}\\.service'", timeout=60)
        machine.succeed(as_user("agent-alpha", "rm /var/lib/agents/alpha/fake-mode"))
        server_up()
      '';
    };
  };
}
