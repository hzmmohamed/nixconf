#!/usr/bin/env python3
"""heavy (slot semaphore, queue logging) and agent-time (scan, usual, line
protocol) on synthetic data."""
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))


class Heavy(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        t = Path(self.tmp.name)
        self.state = t / "state"
        self.env = dict(os.environ, XDG_STATE_HOME=str(self.state), HEAVY_DIR=str(t / "heavy"), HEAVY_SLOTS="1")

    def run_heavy(self, *args, env=None):
        p = subprocess.Popen([sys.executable, str(HERE / "heavy.py"), *args], env=env or self.env,
                             stderr=subprocess.PIPE, text=True)
        self.addCleanup(p.stderr.close)
        return p

    def test_exit_code_and_log(self):
        p = self.run_heavy("-c", "exit 3")
        self.assertEqual(p.wait(timeout=10), 3)
        row = json.loads((self.state / "agent-time" / "heavy.jsonl").read_text())
        self.assertEqual((row["exit"], row["slots"], row["norm"]), (3, 1, "exit N"))

    def test_second_command_queues_for_the_one_slot(self):
        f = Path(self.tmp.name) / "held"
        g = Path(self.tmp.name) / "release"
        a = self.run_heavy("-c", "touch %s; while [ ! -e %s ]; do sleep 0.05; done" % (f, g))  # holds the slot until g exists
        # wait for `a` to hold the slot: the file appears once its command runs
        for _ in range(200):
            if f.exists():
                break
            time.sleep(0.02)
        self.assertTrue(f.exists())
        b = self.run_heavy("true")
        time.sleep(1.2)
        self.assertIsNone(b.poll(), "b must queue while a holds the only slot")
        g.touch()
        self.assertEqual(a.wait(timeout=10), 0)
        self.assertEqual(b.wait(timeout=10), 0)
        self.assertIn("waited", b.stderr.read())
        rows = [json.loads(l) for l in (self.state / "agent-time" / "heavy.jsonl").read_text().splitlines()]
        self.assertGreaterEqual(rows[-1]["queue_s"], 1.0)

    def test_two_slots_run_side_by_side(self):
        env = dict(self.env, HEAVY_SLOTS="2")
        t0 = time.monotonic()
        ps = [self.run_heavy("sleep", "1", env=env) for _ in range(2)]
        for p in ps:
            self.assertEqual(p.wait(timeout=10), 0)
        self.assertLess(time.monotonic() - t0, 1.9)


def transcript(path, cmds):
    """A minimal Claude transcript: one Bash tool_use/result pair per command."""
    t = time.time() - 3600
    lines = []
    for i, (cmd, d) in enumerate(cmds):
        iso = lambda x: time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(x)) + ".000Z"
        lines.append({"type": "assistant", "timestamp": iso(t), "message": {"content": [
            {"type": "tool_use", "id": "tu%d" % i, "name": "Bash", "input": {"command": cmd}}]}})
        lines.append({"type": "user", "timestamp": iso(t + d), "message": {"content": [
            {"type": "tool_result", "tool_use_id": "tu%d" % i, "content": "ok"}]}})
        t += d + 5
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(json.dumps(l) + "\n" for l in lines))


class AgentTime(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = Path(self.tmp.name)
        self.env = dict(os.environ, HOME=str(self.home), XDG_STATE_HOME=str(self.home / "state"))
        self.env.pop("AGENT_TIME_GREPTIME_URL", None)

    def at(self, *args, env=None):
        return subprocess.run([sys.executable, str(HERE / "agent_time.py"), *args], env=env or self.env,
                              capture_output=True, text=True, timeout=60)

    def test_scan_report_usual(self):
        cmds = [("pnpm test", 40), ("pnpm test", 42), ("pnpm test", 44), ("pnpm test", 300), ("sleep 30", 30)]
        transcript(self.home / ".claude" / "projects" / "-p-demo" / "aaaa1111.jsonl", cmds)
        p = self.at("scan", "2")
        self.assertEqual(p.returncode, 0, p.stderr)
        st = self.home / "state" / "agent-time"
        self.assertEqual(oct(os.stat(st / "sessions.jsonl").st_mode & 0o777), "0o600")
        u = self.at("usual", "cd /x && pnpm test 2>&1 | tail -20")
        self.assertEqual(u.returncode, 0, u.stdout)
        self.assertIn("median 43 s", u.stdout)
        self.assertEqual(self.at("usual", "nothing like it").returncode, 1)
        rows = [json.loads(l) for l in (st / "daily.jsonl").read_text().splitlines()]
        pats = {r["pattern"]: r for r in rows if r["kind"] == "pattern"}
        self.assertAlmostEqual(pats["full-suite rerun"]["avoidable_s"], 0.7 * (44 + 300), delta=2)
        self.assertEqual(pats["fixed sleep"]["count"], 1)
        self.assertNotIn("pnpm", (st / "daily.jsonl").read_text())
        r = self.at("report")
        self.assertIn("full-suite rerun", r.stdout)
        self.assertIn("pnpm test", self.at("report", "--detail", "aaaa1111").stdout)

    def test_push_skips_quietly_when_down(self):
        transcript(self.home / ".claude" / "projects" / "-p-demo" / "b.jsonl", [("sleep 9", 9)])
        env = dict(self.env, AGENT_TIME_GREPTIME_URL="http://127.0.0.1:9")
        p = self.at("scan", "1", env=env)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertNotIn("pushed", p.stderr)

    def test_line_protocol(self):
        import agent_time
        lp = agent_time.line_protocol([
            {"date": "2026-12-22", "kind": "pattern", "pattern": "polling loop: own job/log", "avoidable_s": 60, "blocked_s": 90, "count": 2},
            {"date": "2026-12-22", "kind": "hook", "event": "block", "rule": "sleep", "count": 3}])
        self.assertIn(r"agent_time_avoidable_seconds,pattern=polling\ loop:\ own\ job/log value=60.0 ", lp)
        self.assertIn("agent_time_hook_events,kind=block,rule=sleep value=3.0 ", lp)


if __name__ == "__main__":
    unittest.main()
