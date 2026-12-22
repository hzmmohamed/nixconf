#!/usr/bin/env python3
"""agent-guard on sample Claude Code hook JSON: every block, warn and pass
case, run as a subprocess exactly as the hook runs it."""
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
GUARD = HERE / "agent_guard.py"


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        t = Path(self.tmp.name)
        self.env = dict(os.environ, XDG_RUNTIME_DIR=str(t / "run"), XDG_STATE_HOME=str(t / "state"),
                        HEAVY_DIR=str(t / "heavy"), HEAVY_SLOTS="2")
        self.env.pop("CLAUDE_HOOK_JUDGE_MODE", None)
        self.n = 0

    def hook(self, mode, ev, env=None):
        self.n += 1
        ev = dict({"session_id": "sess-1", "tool_use_id": "toolu_%d" % self.n, "cwd": "/tmp"}, **ev)
        p = subprocess.run([sys.executable, str(GUARD), mode], input=json.dumps(ev), text=True,
                           capture_output=True, env=env or self.env, timeout=10)
        ctx = None
        if p.stdout.strip():
            ctx = json.loads(p.stdout)["hookSpecificOutput"]["additionalContext"]
        return p.returncode, p.stderr, ctx

    def bash(self, cmd, bg=False):
        return self.hook("pre", {"hook_event_name": "PreToolUse", "tool_name": "Bash",
                                 "tool_input": {"command": cmd, "run_in_background": bg}})

    def assertBlock(self, cmd, word, bg=False):
        rc, err, _ = self.bash(cmd, bg)
        self.assertEqual(rc, 2, cmd)
        self.assertIn(word, err)

    def assertWarn(self, cmd, word, bg=False):
        rc, err, ctx = self.bash(cmd, bg)
        self.assertEqual(rc, 0, cmd)
        self.assertIsNotNone(ctx, cmd)
        self.assertIn(word, ctx)

    def assertPass(self, cmd, bg=False):
        rc, err, ctx = self.bash(cmd, bg)
        self.assertEqual((rc, ctx), (0, None), cmd)


class Guard(Base):
    # --- blocks
    def test_block_long_sleep(self):
        self.assertBlock("sleep 30 && curl -s localhost:3000", "sleep")
        self.assertBlock("sleep 1m", "sleep")
        self.assertBlock("pnpm dev & sleep 10; curl localhost", "sleep")

    def test_block_self_matching_pgrep_loop(self):
        self.assertBlock('until ! pgrep -f "round.sh r7in"; do sleep 5; done', "pgrep")
        self.assertBlock('while pgrep -af vitest >/dev/null; do sleep 2; done', "pgrep")
        # in the background too: it still never ends
        self.assertBlock('until ! pgrep -f "x"; do sleep 1; done; echo done', "pgrep", bg=True)

    def test_block_ci_watch(self):
        self.assertBlock("gh pr checks 163 --watch", "CI")
        self.assertBlock("sleep 2; timeout 590 gh pr checks 163 --watch --interval 30", "CI")
        self.assertBlock("gh run watch 12345 --exit-status", "CI")
        self.assertBlock("gh run watch", "CI", bg=True)
        self.assertBlock("glab ci status --live", "CI")
        self.assertBlock('until glab ci get | grep -q success; do sleep 30; done', "CI")
        self.assertBlock('while true; do glab api "projects/1/pipelines/9" | jq .status; sleep 20; done', "CI")

    # --- warns
    def test_warn_polling_loop(self):
        self.assertWarn('until grep -q "^EXIT" out.log; do sleep 2; done', "polling loop")

    def test_bounded_port_wait_passes(self):
        self.assertPass("timeout 30 bash -c 'until nc -z localhost 5432; do sleep 0.5; done'")

    def test_warn_full_suite_rerun_without_edit(self):
        self.assertPass("pnpm test")
        self.assertWarn("pnpm test", "full test command ran")

    def test_full_suite_rerun_after_edit_passes(self):
        self.assertPass("pnpm test")
        rc, _, ctx = self.hook("post", {"hook_event_name": "PostToolUse", "tool_name": "Edit",
                                        "tool_input": {"file_path": "/x/src/a.ts", "old_string": "a", "new_string": "b"}})
        self.assertEqual((rc, ctx), (0, None))
        self.assertPass("pnpm test")

    def test_targeted_test_rerun_passes(self):
        self.assertPass("pnpm vitest run src/a.test.ts -t parses")
        self.assertPass("pnpm vitest run src/a.test.ts -t parses")

    def test_warn_build_then_test(self):
        self.assertWarn("pnpm build && pnpm vitest run src/a.test.ts", "builds before it tests")

    def test_warn_old_flock(self):
        self.assertWarn("flock /tmp/claude-1000/heavy.lock pnpm typecheck", "heavy <cmd>")

    def test_warn_heavy_when_slots_busy(self):
        import fcntl
        d = Path(self.env["HEAVY_DIR"])
        d.mkdir(parents=True)
        fd = os.open(d / "slot-0", os.O_RDONLY | os.O_CREAT, 0o666)
        fcntl.flock(fd, fcntl.LOCK_EX)
        try:
            self.assertWarn("pnpm --filter x typecheck", "1 of 2 heavy slots")
            self.assertPass("heavy pnpm --filter x typecheck")
        finally:
            os.close(fd)
        self.assertPass("pnpm --filter x typecheck")

    def test_warn_hand_enumerated_paths(self):
        dirs = ("domain patterns patterns/review patterns/forms layout layout/grid data data/table nav "
                "nav/tabs feedback overlays overlays/dialog charts maps maps/legend media inputs inputs/date "
                "status network-space network-space/routes")
        self.assertEqual(len(dirs.split()), 22)
        self.assertWarn("for d in %s; do ls src/components/$d/i18n.ts 2>/dev/null; done" % dirs, "Search instead")
        self.assertWarn("for f in a b c d e f g h; do [ -f \"$f/README.md\" ] && echo $f; done", "Search instead")

    def test_short_or_computed_lists_pass(self):
        self.assertPass("for d in domain patterns layout; do ls src/components/$d/i18n.ts 2>/dev/null; done")
        self.assertPass("for f in $(find src -name i18n.ts); do ls -la $f; done")
        self.assertPass("for f in a b c d e f g h i; do echo $f >> list.txt; done")

    # --- passes
    def test_short_sleep_passes(self):
        self.assertPass("sleep 2")
        self.assertPass("sleep 5 && ls")

    def test_background_sleep_passes(self):
        self.assertPass("sleep 60; echo done", bg=True)

    def test_text_is_not_code(self):
        self.assertPass('git commit -m "guard: block sleep 30 and gh run watch"')
        self.assertPass('gh pr create --title "no sleep 30" --body="until ! pgrep -f x; do sleep 9; done"')
        self.assertPass("rg 'sleep 30' docs/")
        self.assertPass("cat > x.sh <<'EOF'\nsleep 30\nuntil ! pgrep -f a; do sleep 1; done\nEOF\nchmod +x x.sh")

    def test_heredoc_into_a_shell_is_code(self):
        self.assertBlock("bash <<'EOF'\nsleep 30\nEOF", "sleep")

    def test_while_read_passes(self):
        self.assertPass("git ls-files | while read f; do wc -l \"$f\"; done")

    def test_other_tools_and_bad_input_pass(self):
        rc, _, ctx = self.hook("pre", {"tool_name": "Read", "tool_input": {"file_path": "/x"}})
        self.assertEqual((rc, ctx), (0, None))
        p = subprocess.run([sys.executable, str(GUARD), "pre"], input="not json", text=True,
                           capture_output=True, env=self.env)
        self.assertEqual((p.returncode, p.stdout), (0, ""))
        # an unwritable runtime dir must not fail the call
        env = dict(self.env, XDG_RUNTIME_DIR="/proc/nope", XDG_STATE_HOME="/proc/nope")
        rc, err, _ = self.hook("pre", {"tool_name": "Bash", "tool_input": {"command": "ls"}}, env=env)
        self.assertEqual(rc, 0)
        rc, err, _ = self.hook("pre", {"tool_name": "Bash", "tool_input": {"command": "sleep 30"}}, env=env)
        self.assertEqual(rc, 2)

    def test_events_logged_without_command_text(self):
        self.bash("sleep 30")
        self.bash('until grep -q x f; do sleep 2; done')
        log = Path(self.env["XDG_STATE_HOME"]) / "agent-time" / "hooks.jsonl"
        rows = [json.loads(l) for l in log.read_text().splitlines()]
        self.assertEqual([(r["kind"], r["rule"]) for r in rows], [("block", "sleep"), ("warn", "poll-loop")])
        self.assertNotIn("grep", log.read_text())


class Post(Base):
    def post_bash(self, cmd, duration_ms=None, bg=False, tuid=None):
        ev = {"hook_event_name": "PostToolUse", "tool_name": "Bash",
              "tool_input": {"command": cmd, "run_in_background": bg}, "tool_response": {}}
        if duration_ms is not None:
            ev["duration_ms"] = duration_ms
        if tuid:
            ev["tool_use_id"] = tuid
        return self.hook("post", ev)

    def write_usual(self, cmds):
        d = Path(self.env["XDG_STATE_HOME"]) / "agent-time"
        d.mkdir(parents=True, exist_ok=True)
        (d / "usual-durations.json").write_text(json.dumps({"commands": cmds}))

    def test_slow_against_usual(self):
        self.write_usual({"tmp\tpnpm test": {"median": 40, "p75": 50, "n": 12},
                          "*\tpnpm test": {"median": 400, "p75": 500, "n": 30}})
        rc, _, ctx = self.post_bash("pnpm test", duration_ms=142000)
        self.assertIn("This took 142 s (usual 40 s over 12 runs)", ctx)
        rc, _, ctx = self.post_bash("cd /r && pnpm test 2>&1 | tail -40", duration_ms=142000)
        self.assertIn("usual 40 s", ctx)
        rc, _, ctx = self.post_bash("pnpm test", duration_ms=60000)
        self.assertIsNone(ctx)

    def test_slow_falls_back_to_other_repos(self):
        self.write_usual({"*\tpnpm build": {"median": 20, "p75": 25, "n": 9}})
        rc, _, ctx = self.post_bash("pnpm build", duration_ms=90000)
        self.assertIn("usual 20 s over 9 runs", ctx)

    def test_slow_unknown(self):
        rc, _, ctx = self.post_bash("make everything", duration_ms=75000)
        self.assertIn("no usual time on record", ctx)
        rc, _, ctx = self.post_bash("make everything", duration_ms=30000)
        self.assertIsNone(ctx)

    def test_background_is_not_slow(self):
        rc, _, ctx = self.post_bash("pnpm test", duration_ms=900000, bg=True)
        self.assertIsNone(ctx)

    def test_duration_from_pre_timestamp(self):
        d = Path(self.env["XDG_RUNTIME_DIR"]) / "agent-guard" / "start"
        d.mkdir(parents=True)
        (d / "toolu_x").write_text("%.3f" % (time.time() - 90))
        rc, _, ctx = self.post_bash("make everything", tuid="toolu_x")
        self.assertIn("This took 9", ctx)
        self.assertFalse((d / "toolu_x").exists())

    def edit(self, path, text, tool="Write"):
        Path(path).parent.mkdir(parents=True, exist_ok=True)
        Path(path).write_text(text)
        key = "content" if tool == "Write" else "new_string"
        return self.hook("post", {"hook_event_name": "PostToolUse", "tool_name": tool,
                                  "tool_input": {"file_path": path, key: text}})

    def test_fixed_waits_in_harness(self):
        p = os.path.join(self.tmp.name, "harness", "measure.mjs")
        rc, _, ctx = self.edit(p, "await page.goto(u)\nawait page.waitForLoadState('networkidle').catch(() => {})\n"
                                  "await page.waitForTimeout(2500)\nawait new Promise(r => setTimeout(r, 1500))\n")
        self.assertEqual(rc, 0)
        self.assertIn("measure.mjs:2 uses `networkidle`", ctx)
        self.assertIn("measure.mjs:3 uses `waitForTimeout`", ctx)
        self.assertIn("measure.mjs:4 uses `setTimeout`", ctx)

    def test_time_sleep_in_script(self):
        p = os.path.join(self.tmp.name, "scripts", "poll.py")
        rc, _, ctx = self.edit(p, "import time\ntime.sleep(10)\n")
        self.assertIn("poll.py:2 uses `time.sleep`", ctx)

    def test_app_code_debounce_passes(self):
        p = os.path.join(self.tmp.name, "src", "search.ts")
        rc, _, ctx = self.edit(p, "const t = setTimeout(run, 1500)\n", tool="Edit")
        self.assertIsNone(ctx)
        p = os.path.join(self.tmp.name, "scripts", "x.mjs")
        rc, _, ctx = self.edit(p, "setTimeout(r, 200)\n")
        self.assertIsNone(ctx)


class Latency(Base):
    def test_hook_latency(self):
        """Each call, interpreter start included, stays well under 50 ms."""
        evs = [("pre", {"tool_name": "Bash", "tool_input": {"command": "pnpm test"}}),
               ("pre", {"tool_name": "Bash", "tool_input": {"command": "sleep 30"}}),
               ("post", {"tool_name": "Bash", "tool_input": {"command": "ls"}, "duration_ms": 80000}),
               ("post", {"tool_name": "Write", "tool_input": {"file_path": "/nonexistent/a.mjs", "content": "x"}})]
        worst = 0.0
        for mode, ev in evs:
            ts = []
            for _ in range(10):
                t0 = time.perf_counter()
                self.hook(mode, ev)
                ts.append(time.perf_counter() - t0)
            ts.sort()
            worst = max(worst, ts[len(ts) // 2])
        print("\nagent-guard median latency, worst case: %.1f ms" % (worst * 1000), file=sys.stderr)
        self.assertLess(worst, 0.05 if not os.environ.get("NIX_BUILD_TOP") else 0.5)


if __name__ == "__main__":
    unittest.main()
