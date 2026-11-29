#!/usr/bin/env python3
"""Tests for model_governor.py: the parsers, the unload decision, and the
`status`/`unload` commands against a fake llama-swap (http.server) with a
fake /proc and cgroup tree.
"""
import importlib.util
import io
import json
import tempfile
import threading
import unittest
from contextlib import redirect_stdout
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "model_governor.py"
spec = importlib.util.spec_from_file_location("model_governor", SCRIPT)
mg = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mg)

RESIDENT = ["qwen3-embedding:0.6b", "qwen3-reranker:0.6b", "qwen3.5:4b"]
BIG = "qwen3.6:35b-a3b"


def cfg(**over):
    c = dict(mg.DEFAULTS)
    c.update(resident=RESIDENT)
    c.update(over)
    return c


def obs(now, mem=8000, psi=0.0, usage=0, running=None, processing=None):
    if running is None:
        running = {m: "ready" for m in RESIDENT} | {BIG: "ready"}
    return mg.Observation(now, mem, psi, usage, running, processing or {})


class ParserTests(unittest.TestCase):
    def test_meminfo(self):
        text = "MemTotal:       16000000 kB\nMemFree:  100 kB\nMemAvailable:    2097152 kB\n"
        self.assertEqual(mg.parse_meminfo(text), 2048)

    def test_psi(self):
        text = "some avg10=12.50 avg60=3.00 avg300=1.00 total=1\nfull avg10=4.00 avg60=0 avg300=0 total=1\n"
        self.assertEqual(mg.parse_psi_some_avg10(text), 12.5)

    def test_cpu_stat(self):
        self.assertEqual(mg.parse_cpu_usage_usec("usage_usec 123456\nuser_usec 1\n"), 123456)

    def test_running_shapes(self):
        payload = json.dumps({"running": [{"model": BIG, "state": "starting"}, {"model": "qwen3.5:4b", "state": "ready"}]})
        self.assertEqual(mg.parse_running(payload), {BIG: "starting", "qwen3.5:4b": "ready"})
        self.assertEqual(mg.parse_running('{"running": []}'), {})
        self.assertEqual(mg.parse_running(json.dumps([BIG])), {BIG: "ready"})

    def test_metrics(self):
        text = "# HELP x\nllamacpp:prompt_tokens_total 5\nllamacpp:requests_processing 2\n"
        self.assertEqual(mg.parse_requests_processing(text), 2)
        self.assertIsNone(mg.parse_requests_processing("other 1\n"))

    def test_unload_url_keeps_colon(self):
        self.assertEqual(mg.unload_url(cfg(), BIG), "http://127.0.0.1:9292/api/models/unload/qwen3.6:35b-a3b")


class DecisionTests(unittest.TestCase):
    def test_quiet_box_keeps_models(self):
        g = mg.Governor(cfg())
        for t in range(0, 600, 5):
            self.assertEqual(g.observe(obs(t)), [])

    def test_residents_never_unloaded(self):
        g = mg.Governor(cfg())
        running = {m: "ready" for m in RESIDENT}
        self.assertEqual(g.observe(obs(0, mem=100, running=running)), [])

    def test_critical_unloads_even_busy_model(self):
        g = mg.Governor(cfg())
        out = g.observe(obs(0, mem=900, processing={BIG: 1}))
        self.assertEqual([m for m, _ in out], [BIG])
        self.assertIn("critical", out[0][1])

    def test_pressure_waits_for_idle(self):
        g = mg.Governor(cfg(pressureIdleSeconds=20))
        self.assertEqual(g.observe(obs(0, psi=30, processing={BIG: 1})), [])
        self.assertEqual(g.observe(obs(10, psi=30, processing={BIG: 0})), [])
        out = g.observe(obs(30, psi=30, processing={BIG: 0}))
        self.assertEqual([m for m, _ in out], [BIG])
        self.assertIn("memory pressure", out[0][1])

    def test_low_memavailable_is_pressure(self):
        g = mg.Governor(cfg(pressureIdleSeconds=0))
        out = g.observe(obs(0, mem=1500))
        self.assertEqual([m for m, _ in out], [BIG])

    def test_starting_model_counts_as_busy(self):
        g = mg.Governor(cfg(pressureIdleSeconds=20))
        starting = {m: "ready" for m in RESIDENT} | {BIG: "starting"}
        for t in (0, 30, 60):
            self.assertEqual(g.observe(obs(t, psi=30, running=starting)), [])

    def test_agents_busy_unloads_after_idle_seconds(self):
        g = mg.Governor(cfg(busyCores=4, busyWindowSeconds=60, idleSeconds=120))
        out = []
        # 6 CPUs of agent work: 6e6 usec per second.
        for t in range(0, 200, 5):
            got = g.observe(obs(t, usage=t * 6_000_000))
            if got:
                out.append((t, got))
        self.assertEqual(len(out), 1)
        t, got = out[0]
        self.assertEqual(got[0][0], BIG)
        self.assertGreaterEqual(t, 120)
        self.assertIn("agents busy", got[0][1])

    def test_busy_models_limits_the_agents_rule(self):
        small = "qwen3.5:9b"
        running = {m: "ready" for m in RESIDENT} | {BIG: "ready", small: "ready"}
        g = mg.Governor(cfg(busyModels=[BIG], idleSeconds=0, pressureIdleSeconds=0))
        out = []
        for t in range(0, 120, 5):
            got = g.observe(obs(t, usage=t * 8_000_000, running=running))
            out += got
            for m, _ in got:
                running.pop(m)
        self.assertEqual([m for m, _ in out], [BIG])
        # Memory pressure still takes every on-demand model.
        running[BIG] = "ready"
        out = g.observe(obs(300, psi=40, usage=300 * 8_000_000, running=running))
        self.assertEqual(sorted(m for m, _ in out), [small, BIG])

    def test_light_agent_load_keeps_model(self):
        g = mg.Governor(cfg(busyCores=4))
        for t in range(0, 600, 5):
            self.assertEqual(g.observe(obs(t, usage=t * 2_000_000)), [])

    def test_startup_burst_ignored(self):
        g = mg.Governor(cfg(busyCores=4, busyWindowSeconds=60, idleSeconds=0))
        # 14 CPUs for 20 s: under half a window, no verdict yet.
        self.assertEqual(g.observe(obs(0, usage=0)), [])
        self.assertEqual(g.observe(obs(20, usage=20 * 14_000_000)), [])

    def test_chat_in_flight_keeps_model_while_agents_busy(self):
        g = mg.Governor(cfg(busyCores=4, idleSeconds=120))
        for t in range(0, 400, 5):
            got = g.observe(obs(t, usage=t * 8_000_000, processing={BIG: 1 if t % 100 == 0 else 0}))
            self.assertEqual(got, [], f"unloaded at t={t} while chat was active every 100 s")

    def test_cooldown_after_action(self):
        g = mg.Governor(cfg(pressureIdleSeconds=0, cooldownSeconds=30))
        self.assertTrue(g.observe(obs(0, psi=30)))
        # Reloaded by a request right away: no second unload inside the cooldown.
        self.assertEqual(g.observe(obs(10, psi=30)), [])
        self.assertTrue(g.observe(obs(40, psi=30)))


class FakeSwap(BaseHTTPRequestHandler):
    running = {}
    unloaded = []

    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path == "/running":
            body = json.dumps({"running": [{"model": m, "state": s} for m, s in self.running.items()]})
        elif self.path == "/metrics":
            body = "llamacpp:requests_processing 0\n"
        else:
            self.send_response(404)
            self.end_headers()
            return
        self.send_response(200)
        self.end_headers()
        self.wfile.write(body.encode())

    def do_POST(self):
        prefix = "/api/models/unload/"
        if self.path.startswith(prefix):
            FakeSwap.unloaded.append(self.path[len(prefix):])
            self.send_response(200)
        else:
            self.send_response(404)
        self.end_headers()


class CommandTests(unittest.TestCase):
    def setUp(self):
        FakeSwap.running = {m: "ready" for m in RESIDENT} | {BIG: "ready"}
        FakeSwap.unloaded = []
        self.server = HTTPServer(("127.0.0.1", 0), FakeSwap)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        url = f"http://127.0.0.1:{self.server.server_port}"

        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        root = Path(self._tmp.name)
        (root / "proc/pressure").mkdir(parents=True)
        (root / "proc/meminfo").write_text("MemAvailable: 8388608 kB\n")
        (root / "proc/pressure/memory").write_text("some avg10=0.00 avg60=0.00 avg300=0.00 total=0\n")
        (root / "cg/user.slice").mkdir(parents=True)
        (root / "cg/user.slice/cpu.stat").write_text("usage_usec 1000\n")
        self.cfgfile = root / "cfg.json"
        self.cfgfile.write_text(json.dumps({
            "url": url,
            "resident": RESIDENT,
            "proxies": {BIG: url},
            "procRoot": str(root / "proc"),
            "cgroupRoot": str(root / "cg"),
        }))

    def run_cmd(self, *args):
        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = mg.main(["--config", str(self.cfgfile), *args])
        return rc, buf.getvalue()

    def test_unload_only_on_demand(self):
        rc, out = self.run_cmd("unload")
        self.assertEqual(rc, 0)
        self.assertEqual(FakeSwap.unloaded, [BIG])
        self.assertIn("unloaded qwen3.6:35b-a3b", out)

    def test_unload_nothing_loaded(self):
        FakeSwap.running = {m: "ready" for m in RESIDENT}
        rc, out = self.run_cmd("unload")
        self.assertEqual((rc, FakeSwap.unloaded), (0, []))
        self.assertIn("no on-demand model", out)

    def test_status_reports_models(self):
        rc, out = self.run_cmd("status")
        self.assertEqual(rc, 0)
        self.assertIn("MemAvailable   8192 MiB", out)
        self.assertIn(f"{BIG}: ready, on-demand, in flight: 0", out)
        self.assertIn("qwen3.5:4b: ready, resident", out)
        self.assertEqual(FakeSwap.unloaded, [])

    def test_down_llama_swap_is_an_error_not_a_crash(self):
        self.server.shutdown()
        self.server.server_close()
        rc = mg.main(["--config", str(self.cfgfile), "unload"])
        self.assertEqual(rc, 1)


if __name__ == "__main__":
    unittest.main()
