#!/usr/bin/env python3
"""agent-svc: parsing and definitions everywhere; the service lifecycle
against the real user systemd when there is one (skipped in the Nix build
sandbox). Units are named t<random>-…, state goes to a temp AGENT_SVC_DIR."""
import json
import os
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))
import agent_svc  # noqa: E402
import agent_guard  # noqa: E402


def user_systemd():
    if os.environ.get("NIX_BUILD_TOP"):
        return False
    try:
        return subprocess.run(["systemctl", "--user", "is-system-running"], capture_output=True,
                              timeout=5).returncode in (0, 1)
    except (OSError, subprocess.TimeoutExpired):
        return False


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Parsing(unittest.TestCase):
    def test_ready_specs(self):
        self.assertEqual(agent_svc.parse_ready(["http://127.0.0.1:5273/", "tcp:5432", "tcp:db:5432"]),
                         [{"http": "http://127.0.0.1:5273/"}, {"tcp": "127.0.0.1:5432"}, {"tcp": "db:5432"}])
        with self.assertRaises(agent_svc.Fail):
            agent_svc.parse_ready(["5432"])

    def test_durations(self):
        self.assertEqual([agent_svc.duration(v, 0) for v in ("90", "90s", "30m", "2h", 45)], [90, 90, 1800, 7200, 45])
        self.assertEqual(agent_svc.duration(None, 1800), 1800)

    def test_services_toml(self):
        with tempfile.TemporaryDirectory() as t:
            (Path(t) / ".git").mkdir()
            (Path(t) / ".agent").mkdir()
            (Path(t) / "apps" / "web").mkdir(parents=True)
            (Path(t) / ".agent" / "services.toml").write_text('''
[services.dev-stack]
command = "pnpm dev:stack"
ready = ["http://127.0.0.1:5273/", "tcp:4000"]
ready_log = "ready in"
timeout = "3m"
heavy = true
env = { ROUTELAB_DEV_SLOT = 2 }

[services.web]
command = ["pnpm", "dev"]
cwd = "apps/web"
ready = "http://127.0.0.1:5173/"
''')
            path, defs = agent_svc.find_defs(str(Path(t) / "apps" / "web"))
            self.assertEqual(sorted(defs), ["dev-stack", "web"])
            s = agent_svc.spec_from_def("dev-stack", path, defs["dev-stack"])
            self.assertEqual(s["command"], ["bash", "-c", "pnpm dev:stack"])
            self.assertEqual(s["ready"], [{"http": "http://127.0.0.1:5273/"}, {"tcp": "127.0.0.1:4000"}, {"log": "ready in"}])
            self.assertEqual((s["timeout_s"], s["idle_s"], s["heavy"], s["env"]), (180, 1800, True, {"ROUTELAB_DEV_SLOT": "2"}))
            w = agent_svc.spec_from_def("web", path, defs["web"])
            self.assertEqual((w["cwd"], w["heavy"]), (os.path.join(t, "apps", "web"), False))
            self.assertNotEqual(agent_svc.config_hash(s), agent_svc.config_hash(w))

    def test_guard_warns_on_background_servers(self):
        def warns(cmd, bg=True):
            return [r for r, _ in agent_guard.check(cmd, bg, None)[1]]
        for cmd in ("ROUTELAB_DEV_SLOT=2 pnpm dev:stack > /tmp/stack.log 2>&1", "pnpm --filter dashboard dev",
                    "npx vite --port 5273", "docker compose up -d db", "python3 -m http.server 8000"):
            self.assertIn("server-bg", warns(cmd), cmd)
        self.assertIn("server-bg", warns("nohup pnpm dev > log 2>&1 &", bg=False))
        for cmd in ("pnpm vite build", "pnpm test", "agent-svc up web -- pnpm dev"):
            self.assertNotIn("server-bg", warns(cmd), cmd)
        self.assertNotIn("server-bg", warns("pnpm dev", bg=False))


@unittest.skipUnless(user_systemd(), "needs a user systemd instance")
class Lifecycle(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name) / "svc"
        self.env = dict(os.environ, AGENT_SVC_DIR=str(self.dir), XDG_STATE_HOME=str(Path(self.tmp.name) / "state"),
                        AGENT_SVC_SESSION="sess-a", AGENT_SVC_OWNER_PID=str(os.getpid()))
        self.p = "t%s" % secrets.token_hex(3)
        self.names = []
        self.addCleanup(self.cleanup)

    def cleanup(self):
        for n in self.names:
            subprocess.run(["systemctl", "--user", "stop", agent_svc.unit_of(n)], capture_output=True)

    def svc(self, *args, env=None, cwd=None):
        return subprocess.run([sys.executable, str(HERE / "agent_svc.py"), *args], env=env or self.env, cwd=cwd,
                              capture_output=True, text=True, timeout=60)

    def web(self, name, port, *extra, env=None):
        self.names.append(name)
        return self.svc("up", name, "--ready", "http://127.0.0.1:%d/" % port, *extra, "--",
                        sys.executable, "-m", "http.server", str(port), "--bind", "127.0.0.1", env=env)

    def state(self, name):
        return json.loads((self.dir / "services" / (name + ".json")).read_text())

    def active(self, name):
        return subprocess.run(["systemctl", "--user", "is-active", agent_svc.unit_of(name)],
                              capture_output=True, text=True).stdout.strip() in ("active", "activating")

    def test_up_reuse_conflict_with_down(self):
        n, port = self.p + "-web", free_port()
        r = self.web(n, port)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("ready", r.stdout)
        self.assertIn(str(port), r.stdout)
        self.assertIn("reused", self.web(n, port).stdout)
        c = self.svc("up", n, "--ready", "tcp:%d" % port, "--", "true")
        self.assertEqual(c.returncode, 3)
        self.assertIn("different command", c.stderr)
        j = self.svc("with", n, "--", "bash", "-c", 'curl -sf "$AGENT_SVC_URL" >/dev/null && exit 7')
        self.assertEqual(j.returncode, 7)
        self.assertEqual(list((self.dir / "leases" / n).iterdir()), [])
        ls = json.loads(self.svc("ls", "--json").stdout)
        row = next(s for s in ls["services"] if s["name"] == n)
        self.assertEqual((row["state"], row["ports"], row["owner"]["session"]), ("ready", [port], "sess-a"))
        self.assertEqual(self.svc("down", n).returncode, 0)
        self.assertFalse(self.active(n))
        self.assertEqual(self.state(n)["state"], "stopped")
        events = [json.loads(l)["event"] for l in (self.dir / "events.jsonl").read_text().splitlines()]
        self.assertEqual(events, ["up", "ready", "lease", "release", "job", "down"])

    def test_failure_prints_logs(self):
        n = self.p + "-bad"
        self.names.append(n)
        r = self.svc("up", n, "--timeout", "2", "--ready", "tcp:%d" % free_port(), "--",
                     "bash", "-c", "echo booting-now; exec sleep 60")
        self.assertEqual(r.returncode, 4)
        self.assertIn("not ready within 2 s", r.stderr)
        self.assertIn("booting-now", r.stderr)
        self.assertFalse(self.active(n))

    def test_exit_before_ready(self):
        n = self.p + "-exit"
        self.names.append(n)
        t0 = time.monotonic()
        r = self.svc("up", n, "--timeout", "30", "--ready", "tcp:%d" % free_port(), "--", "bash", "-c", "echo bye; exit 3")
        self.assertEqual(r.returncode, 4)
        self.assertIn("exited before it was ready", r.stderr)
        self.assertLess(time.monotonic() - t0, 10)

    def test_ready_on_log_line(self):
        n, port = self.p + "-log", free_port()
        self.names.append(n)
        r = self.svc("up", n, "--ready-log", "Serving HTTP", "--", sys.executable, "-u", "-m", "http.server", str(port), "--bind", "127.0.0.1")
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_session_end_and_leases(self):
        n, port = self.p + "-sess", free_port()
        self.assertEqual(self.web(n, port).returncode, 0)
        b = dict(self.env, AGENT_SVC_SESSION="sess-b")
        self.assertEqual(self.svc("lease", n, env=b).returncode, 0)

        def end(sid):
            return subprocess.run([sys.executable, str(HERE / "agent_svc.py"), "hook", "session-end"],
                                  input=json.dumps({"session_id": sid}), env=self.env, text=True, timeout=30)
        end("sess-a")
        self.assertTrue(self.active(n), "another session still leases it")
        self.assertEqual(self.svc("release", n, env=b).returncode, 0)
        end("sess-a")
        self.assertFalse(self.active(n))

    def test_reaper_idle_and_orphans(self):
        os.environ["AGENT_SVC_DIR"] = str(self.dir)
        self.addCleanup(os.environ.pop, "AGENT_SVC_DIR")
        idle, orphan = self.p + "-idle", self.p + "-orph"
        self.assertEqual(self.web(idle, free_port(), "--idle", "60").returncode, 0)
        gone = subprocess.Popen(["true"])
        gone.wait()
        self.assertEqual(self.web(orphan, free_port(), env=dict(self.env, AGENT_SVC_OWNER_PID=str(gone.pid))).returncode, 0)
        self.assertEqual(agent_svc.reap(), [orphan])
        self.assertTrue(self.active(idle))
        self.assertEqual(agent_svc.reap(now=time.time() + 61), [idle])
        self.assertFalse(self.active(idle))

    def test_heavy_cap_and_defined_with(self):
        repo = Path(self.tmp.name) / "repo"
        (repo / ".agent").mkdir(parents=True)
        (repo / ".git").mkdir()
        p1, p2 = free_port(), free_port()
        a, b = self.p + "-h1", self.p + "-h2"
        self.names += [a, b]
        (repo / ".agent" / "services.toml").write_text('''
[services.%s]
command = "exec %s -m http.server %d --bind 127.0.0.1"
ready = "http://127.0.0.1:%d/"
heavy = true

[services.%s]
command = "exec %s -m http.server %d --bind 127.0.0.1"
ready = "tcp:%d"
heavy = true
''' % (a, sys.executable, p1, p1, b, sys.executable, p2, p2))
        env = dict(self.env, AGENT_SVC_HEAVY_CAP="1")
        j = self.svc("with", a, "--", "true", env=env, cwd=repo)
        self.assertEqual(j.returncode, 0, j.stderr)
        self.assertTrue(self.active(a))
        r = self.svc("up", b, env=env, cwd=repo)
        self.assertEqual(r.returncode, 3)
        self.assertIn(a, r.stderr)
        self.assertEqual(self.svc("up", b, env=dict(env, AGENT_SVC_HEAVY_CAP="2"), cwd=repo).returncode, 0)


if __name__ == "__main__":
    unittest.main()
