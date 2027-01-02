import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import routes  # noqa: E402

STATUS = {
    "Self": {"HostName": "butternut", "TailscaleIPs": ["100.105.41.75", "fd7a:115c:a1e0::1"]},
    "Peer": {
        "k1": {"HostName": "hazel", "TailscaleIPs": ["100.64.0.8"], "CurAddr": "192.168.100.8:41641", "Relay": "fra",
               "Active": True, "Online": True},
        "k2": {"HostName": "21081111RG", "TailscaleIPs": ["100.88.1.2"], "CurAddr": "41.234.5.6:3478", "Relay": "fra",
               "Active": True, "Online": True},
        "k3": {"HostName": "peacelily", "TailscaleIPs": ["100.64.0.6"], "CurAddr": "", "Relay": "fra",
               "Active": True, "Online": True},
        "k4": {"HostName": "maple", "TailscaleIPs": ["100.64.0.9"], "CurAddr": "", "Relay": "fra",
               "Active": False, "Online": True},
    },
}


class Route(unittest.TestCase):
    def peer(self, name):
        return next(p for p in STATUS["Peer"].values() if p["HostName"] == name)

    def test_route_lan(self):
        self.assertEqual(routes.route_of(self.peer("hazel")), "lan")

    def test_route_internet(self):
        self.assertEqual(routes.route_of(self.peer("21081111RG")), "internet")

    def test_route_internet_cgnat_carrier(self):
        self.assertEqual(routes.route_of({"CurAddr": "100.70.1.2:5000", "Active": True}), "internet")

    def test_route_ipv6(self):
        self.assertEqual(routes.route_of({"CurAddr": "[2a02:1:2::3]:41641", "Active": True}), "internet")
        self.assertEqual(routes.route_of({"CurAddr": "[fe80::1]:41641", "Active": True}), "lan")

    def test_lan_definition_matches_network_ui(self):
        # Same list as network-ui's jq and battery-alert: 10/8, 172.16/12, 192.168/16, 169.254/16, fe80::/10, fc00::/7
        for a in ("10.1.2.3", "172.20.1.1", "192.168.1.1", "169.254.9.9", "[fe80::1]", "[fd12::1]"):
            self.assertEqual(routes.route_of({"CurAddr": f"{a}:1", "Active": True}), "lan", a)
        for a in ("192.0.0.8", "198.18.0.1", "100.70.1.1", "41.1.1.1"):
            self.assertEqual(routes.route_of({"CurAddr": f"{a}:1", "Active": True}), "internet", a)

    def test_route_relay(self):
        self.assertEqual(routes.route_of(self.peer("peacelily")), "relay")

    def test_route_idle(self):
        self.assertEqual(routes.route_of(self.peer("maple")), "idle")

    def test_routes_you_matches_requester(self):
        body = routes.routes_body(STATUS, {"21081111RG": 900_000_000}, requester="100.88.1.2", figure_clients={"100.88.1.2"})
        self.assertEqual(body["host"], "butternut")
        self.assertEqual(body["you"]["name"], "21081111RG")
        self.assertEqual(body["you"]["route"], "internet")
        self.assertAlmostEqual(body["you"]["gb_today"], 0.9)

    def test_local_requester_gets_no_figures(self):
        for ip in ("127.0.0.1", "100.105.41.75", "::1"):
            body = routes.routes_body(STATUS, {"21081111RG": 900_000_000}, requester=ip)
            self.assertIsNone(body["you"])
            self.assertTrue(all("gb_today" not in p for p in body["peers"]), ip)

    def test_non_tailnet_requester_gets_no_figures(self):
        for ip in ("192.168.1.10", "172.17.0.1", "8.8.8.8"):
            body = routes.routes_body(STATUS, {"21081111RG": 900_000_000}, requester=ip)
            self.assertIsNone(body["you"], ip)
            self.assertTrue(all("gb_today" not in p for p in body["peers"]), ip)

    def test_no_status_gives_no_figures(self):
        body = routes.routes_body({}, {"x": 1}, requester="100.88.1.2")
        self.assertEqual((body["you"], body["peers"]), (None, []))

    def test_other_tailnet_peer_gets_no_figures(self):
        # peacelily is a tailnet peer, but an agent host: not on the allowlist
        body = routes.routes_body(STATUS, {"21081111RG": 900_000_000, "peacelily": 5}, requester="100.64.0.6",
                                  figure_clients={"100.88.1.2"})
        self.assertNotIn("gb_today", body["you"] or {})
        self.assertTrue(all("gb_today" not in p for p in body["peers"]))

    def test_phone_figures_only_in_you(self):
        body = routes.routes_body(STATUS, {"21081111RG": 900_000_000, "hazel": 5}, requester="100.88.1.2",
                                  figure_clients={"100.88.1.2"})
        self.assertTrue(all("gb_today" not in p for p in body["peers"]))
        self.assertAlmostEqual(body["you"]["gb_today"], 0.9)

    def test_status_cached(self):
        calls = []
        cache = routes.StatusCache(lambda: calls.append(1) or {"Peer": {}}, ttl=60)
        cache.get()
        cache.get()
        self.assertEqual(len(calls), 1)

    def test_mapped_requester(self):
        body = routes.routes_body(STATUS, {}, requester="::ffff:100.88.1.2", figure_clients={"100.88.1.2"})
        self.assertEqual(body["you"]["name"], "21081111RG")
        self.assertIsNone(routes.routes_body(STATUS, {}, requester="::ffff:127.0.0.1")["you"])

    def test_cli_has_no_figures(self):
        lines = routes.text_lines(routes.routes_body(STATUS, {}, requester=None))
        self.assertTrue(any(line.startswith("hazel") and "LAN" in line for line in lines))
        self.assertFalse(any("GB" in line for line in lines))


if __name__ == "__main__":
    unittest.main()


class PhoneExtras(unittest.TestCase):
    """Moss's hints: verdict (figures only), agents waiting and server mode (everyone)."""

    PHONE = "100.88.1.2"

    def setUp(self):
        import tempfile
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, name, text):
        (self.dir / name).write_text(text)

    def test_verdict_only_with_figures(self):
        extras = {"verdict": "over_pace", "waiting": 0, "server_mode": False}
        phone = routes.routes_body(STATUS, {}, requester=self.PHONE, figure_clients={self.PHONE}, extras=extras)
        self.assertEqual(phone["you"]["verdict"], "over_pace")
        other = routes.routes_body(STATUS, {}, requester="100.64.0.8", figure_clients={self.PHONE}, extras=extras)
        self.assertNotIn("verdict", other["you"])
        self.assertNotIn("verdict", other)

    def test_counts_for_every_requester(self):
        extras = {"verdict": "on_track", "waiting": 3, "server_mode": True}
        body = routes.routes_body(STATUS, {}, requester="100.64.0.8", extras=extras)
        self.assertEqual(body["waiting"], 3)
        self.assertIs(body["server_mode"], True)

    def test_no_extras_no_keys(self):
        body = routes.routes_body(STATUS, {}, requester=self.PHONE, figure_clients={self.PHONE})
        self.assertNotIn("waiting", body)
        self.assertNotIn("server_mode", body)
        self.assertNotIn("verdict", body["you"])

    def test_extras_summed(self):
        self.write("alice.json", '{"waiting": 1}')
        self.write("bob.json", '{"waiting": 2, "server_mode": true, "verdict": "used_up"}')
        e = routes.read_extras(self.dir)
        self.assertEqual(e["waiting"], 3)
        self.assertIs(e["server_mode"], True)
        self.assertEqual(e["verdict"], "used_up")

    def test_extras_missing_dir(self):
        self.assertEqual(routes.read_extras(self.dir / "nope"), {})

    def test_extras_malformed_ignored(self):
        self.write("a.json", "not json")
        self.write("b.json", '{"waiting": "lots"}')
        self.write("c.json", '{"waiting": 2}')
        self.write("notes.txt", '{"waiting": 9}')
        self.assertEqual(routes.read_extras(self.dir), {"waiting": 2, "working": 0, "server_mode": False})


class PhoneExtrasAge(unittest.TestCase):
    def test_stale_status_ignored(self):
        import os
        import tempfile
        import time as t
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "status.json"
            f.write_text('{"waiting": 4, "server_mode": true}')
            old = t.time() - 600
            os.utime(f, (old, old))
            self.assertEqual(routes.read_extras(d), {})
            os.utime(f, None)
            self.assertEqual(routes.read_extras(d)["waiting"], 4)


class PhoneExtrasWorking(unittest.TestCase):
    def test_working_summed_and_passed_on(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "a.json").write_text('{"waiting": 1, "working": 2}')
            (Path(d) / "b.json").write_text('{"working": 1, "working_bad": "x"}')
            e = routes.read_extras(d)
            self.assertEqual(e["working"], 3)
            body = routes.routes_body(STATUS, {}, requester="100.64.0.8", extras=e)
            self.assertEqual(body["working"], 3)
            self.assertEqual(body["waiting"], 1)


class PhoneExtrasWaitingSince(unittest.TestCase):
    """Moss's "T3 1 waiting 40m": the oldest wait over every file, only while something waits."""

    def test_oldest_wait_passed_on(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "a.json").write_text('{"waiting": 1, "waiting_since": 1700000600}')
            (Path(d) / "b.json").write_text('{"waiting": 2, "waiting_since": 1700000000}')
            (Path(d) / "c.json").write_text('{"waiting": 0, "waiting_since": 1600000000}')
            (Path(d) / "d.json").write_text('{"waiting": 1, "waiting_since": "soon"}')
            e = routes.read_extras(d)
            self.assertEqual(e["waiting_since"], 1700000000)
            body = routes.routes_body(STATUS, {}, requester="100.64.0.8", extras=e)
            self.assertEqual(body["waiting_since"], 1700000000)

    def test_absent_when_nothing_waits(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "a.json").write_text('{"waiting": 0, "working": 1}')
            e = routes.read_extras(d)
            self.assertNotIn("waiting_since", e)
            self.assertNotIn("waiting_since", routes.routes_body(STATUS, {}, requester="100.64.0.8", extras=e))


class Wake(unittest.TestCase):
    """POST /wake/<host>: the phones only, registry hosts with a mac only."""
    PHONES = {"100.88.1.2"}
    WAKEABLE = {"peacelily"}

    def refusal(self, host, requester):
        return routes.wake_refusal(host, requester, STATUS, self.PHONES, self.WAKEABLE)

    def test_phone_may_wake_a_wakeable_host(self):
        self.assertIsNone(self.refusal("peacelily", "100.88.1.2"))
        self.assertIsNone(self.refusal("peacelily", "::ffff:100.88.1.2"))

    def test_only_the_phones(self):
        for ip in ("100.64.0.8", "127.0.0.1", "::1", "100.105.41.75", "192.168.1.10", None, ""):
            self.assertEqual(self.refusal("peacelily", ip), (403, "not allowed"), ip)

    def test_butternut_itself_is_refused_even_if_listed(self):
        refused = routes.wake_refusal("peacelily", "100.105.41.75", STATUS, {"100.105.41.75"}, self.WAKEABLE)
        self.assertEqual(refused[0], 403)

    def test_only_allowlisted_names_reach_the_command(self):
        for host in ("maple", "", "peacelily;reboot", "-n", "../peacelily", "PEACELILY", "$(id)"):
            self.assertEqual(self.refusal(host, "100.88.1.2"), (404, "not wakeable"), host)

    def test_run_wake_outcomes(self):
        class P:
            def __init__(self, rc, out):
                self.returncode, self.stdout = rc, out
        calls = []

        def fake(rc, out):
            def run(args, **kw):
                calls.append(args)
                return P(rc, out)
            return run
        self.assertEqual(routes.run_wake("/bin/wake", "peacelily", fake(0, ">> magic packet sent to peacelily\n")), "sent")
        self.assertEqual(calls[-1], ["/bin/wake", "-n", "peacelily"])
        self.assertEqual(routes.run_wake("/bin/wake", "peacelily", fake(0, "peacelily is already up\n")), "up")
        self.assertEqual(routes.run_wake("/bin/wake", "peacelily", fake(2, "")), "failed")

        def boom(args, **kw):
            raise OSError("no such file")
        self.assertEqual(routes.run_wake("/nope", "peacelily", boom), "failed")

    def test_server_refuses_local_and_unknown_paths(self):
        import socket
        import threading
        import urllib.error
        import urllib.request
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            port = s.getsockname()[1]
        orig = routes.tailscale_status
        routes.tailscale_status = lambda: STATUS
        try:
            threading.Thread(target=routes.serve, args=(port, Path("/nonexistent.sqlite"), frozenset(self.PHONES), None,
                                                        "/bin/false", frozenset(self.WAKEABLE)), daemon=True).start()
            url = f"http://127.0.0.1:{port}"
            for _ in range(100):
                try:
                    socket.create_connection(("127.0.0.1", port), timeout=0.1).close()
                    break
                except OSError:
                    import time
                    time.sleep(0.02)
            for path, code in (("/wake/peacelily", 403), ("/wake", 404), ("/wake/a/b", 404), ("/routes", 404)):
                with self.assertRaises(urllib.error.HTTPError) as cm:
                    urllib.request.urlopen(urllib.request.Request(url + path, method="POST", data=b""), timeout=3)
                self.assertEqual(cm.exception.code, code, path)
        finally:
            routes.tailscale_status = orig
