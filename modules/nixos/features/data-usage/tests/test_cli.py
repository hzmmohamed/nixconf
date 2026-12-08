import contextlib
import io
import json
import sys
import tempfile
import unittest
from datetime import date, datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import cli  # noqa: E402
from store import GB, Consumer, Store  # noqa: E402
from userdb import UserDB  # noqa: E402

TODAY = date(2026, 12, 3)  # Thursday


def at(d, hh=12):
    return int(datetime(d.year, d.month, d.day, hh).timestamp())


class Fixture:
    """Root + user DBs and settings for the mockup's numbers (all made up)."""

    def __init__(self, tmp: Path, reset_day=29):
        self.env = {"DATA_USAGE_DB": str(tmp / "usage.sqlite"), "XDG_STATE_HOME": str(tmp / "state"),
                    "XDG_CONFIG_HOME": str(tmp / "config"), "DATA_USAGE_NOW": str(at(TODAY, 15)), "HOME": str(tmp)}
        self.store = Store(Path(self.env["DATA_USAGE_DB"]))
        self.udb = UserDB(tmp / "state" / "data-usage" / "user.sqlite")
        if reset_day:
            (tmp / "config" / "data-usage").mkdir(parents=True)
            (tmp / "config" / "data-usage" / "settings.json").write_text(json.dumps({"reset_day": reset_day}))
        # 8 weeks: Sun-Thu 10 GB, Fri/Sat 1 GB; the cycle so far 47.8 GB over Nov 29 - Dec 2
        for i in range(1, 57):
            d = TODAY - timedelta(days=i)
            gb = 1 if d.weekday() in (4, 5) else 10
            if date(2026, 11, 29) <= d <= date(2026, 12, 2):
                gb = 47.8 / 4
            self.store.upsert_iface(at(d), "home", "wlo1", 1, 0, int(gb * GB))
        # today: 6.2 GB on the card, of which 5.8 attributed
        self.store.upsert_iface(at(TODAY, 10), "home", "wlo1", 1, int(1.1 * GB), int(5.1 * GB))
        t1 = self.store.consumer_id(Consumer(1, "thread", "claude", thread_id="t1", session_id="s1"), "b")
        t2 = self.store.consumer_id(Consumer(2, "thread", "claude", thread_id="t2", session_id="s2"), "b")
        ci = self.store.consumer_id(Consumer(3, "container", "CI test", ci_job="9", ci_ref="data-usage"), "b")
        nix = self.store.consumer_id(Consumer(4, "unit", "nix-daemon"), "b")
        ts = at(TODAY, 10)
        self.store.upsert_traffic([
            (ts, 1, "home", t1, "claude", "public", "", int(0.5 * GB), int(0.4 * GB)),
            (ts, 1, "home", t2, "claude", "public", "", int(0.2 * GB), int(0.3 * GB)),
            (ts, 1, "home", t1, "nix (via nix-daemon)", "public", "", 0, int(0.3 * GB)),
            (ts, 1, "home", ci, "node", "public", "", int(0.1 * GB), int(2.0 * GB)),
            (ts, 1, "home", nix, "nix-daemon", "public", "", 0, int(0.3 * GB)),
            (ts, 0, "home", t1, "ssh", "tailnet", "phone", int(0.1 * GB), 0),
        ])
        self.udb.db.executemany("INSERT INTO threads (thread_id, title, parent_id, project, branch) VALUES (?,?,?,?,?)", [
            ("t1", "Data usage accounting", None, "p", "data-usage"), ("t2", "mockups", "t1", "p", None)])
        self.udb.db.execute("INSERT INTO tokens (session_id, day, input, cache_read, cache_write, output) "
                            "VALUES ('s1', '2026-12-03', 1000, 30000000, 0, 5000), ('s2', '2026-12-03', 10, 6000000, 0, 50)")
        self.udb.db.commit()

    def close(self):
        self.store.close()
        self.udb.close()

    def run(self, *argv, env=None):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = cli.main(list(argv), {**self.env, **(env or {})})
        return code, out.getvalue(), err.getvalue()


class CliTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.f = Fixture(Path(self.tmp.name))

    def tearDown(self):
        self.f.close()
        self.tmp.cleanup()

    def test_agent_refusal(self):
        for var in ("T3CODE_THREAD_ID", "CLAUDECODE", "AGENT_DEVSHELL"):
            for cmd in (["today"], ["bar"], ["threads"], ["report"], ["limits"], ["refresh"]):
                code, out, err = self.f.run(*cmd, env={var: "1"})
                self.assertEqual((code, out), (3, ""), (var, cmd))
                self.assertEqual(err.strip(), "data-usage: usage data is not shown to agents")

    def test_limits(self):
        code, out, err = self.f.run("limits")
        self.assertEqual((code, out), (0, ""))
        self.assertIn("no five_hour samples", err)
        now, src = at(TODAY, 15), str(Path(self.f.env["HOME"]) / ".claude")
        end = now - now % 3600 + 3600
        self.f.udb.db.executemany("INSERT INTO limit_samples VALUES (?, '.claude', 'five_hour', ?, ?)",
                                  [(end - 18000 + 300 * i, i * 0.5, end) for i in range(60)])
        self.f.udb.db.executemany("INSERT INTO tokens_hourly VALUES (?, ?, 'claude-opus-5-5', 0, 1000000, 0, 0)",
                                  [(src, end - 3600 * h) for h in range(1, 6)])
        self.f.udb.db.commit()
        code, out, _ = self.f.run("limits", "--json")
        rep = json.loads(out)
        self.assertEqual(code, 0)
        self.assertEqual(rep["windows"][0]["cache_read"], 5_000_000)
        code, out, _ = self.f.run("limits", "--with-agents")
        self.assertIn("by weekday (local)", out)

    def test_bar_shape(self):
        code, out, _ = self.f.run("bar")
        bar = json.loads(out)
        self.assertEqual(code, 0)
        self.assertEqual(set(bar), {"text", "tooltip", "class", "alt"})
        self.assertEqual(bar["text"], "6.2G")
        self.assertEqual(bar["class"], ["over_pace"])
        self.assertIn("Over pace", bar["tooltip"])
        self.assertIn("Data usage accounting", bar["tooltip"])  # top thread named (rolled up)
        self.assertIn("Fri–Sat quiet", bar["tooltip"])

    def test_bar_names_this_host(self):
        tip = json.loads(self.f.run("bar", env={"DATA_USAGE_HOST": "maple"})[1])["tooltip"]
        self.assertIn("maple's share", tip)
        self.assertNotIn("butternut", tip)

    def test_no_access_says_relogin(self):
        import os
        locked = Path(self.tmp.name) / "locked"
        locked.mkdir()
        os.chmod(locked, 0)
        env = {"DATA_USAGE_DB": str(locked / "usage.sqlite")}
        try:
            bar = json.loads(self.f.run("bar", env=env)[1])
            code, _, err = self.f.run("refresh", env=env)
        finally:
            os.chmod(locked, 0o700)
        self.assertEqual(bar["class"], ["noaccess"])
        self.assertIn("systemd-tmpfiles --create", bar["tooltip"])
        self.assertEqual(code, 4)
        self.assertIn("systemd-tmpfiles --create", err)

    def office(self):
        """1.5 GB on the office Wi-Fi this morning (not quota), 1.2 of it traced to t1."""
        self.f.store.upsert_iface(at(TODAY, 11), "office", "wlo1", 0, int(0.5 * GB), int(1.0 * GB))
        t1 = self.f.store.consumer_id(Consumer(1, "thread", "claude", thread_id="t1", session_id="s1"), "b")
        self.f.store.upsert_traffic([(at(TODAY, 11), 0, "office", t1, "claude", "public", "", int(0.2 * GB), int(1.0 * GB)),
                                     (at(TODAY, 11), 0, "office", t1, "git", "local", "", 0, int(5 * GB))])

    def test_bar_counts_every_network(self):
        self.office()
        bar = json.loads(self.f.run("bar")[1])
        self.assertEqual(bar["text"], "7.7G")  # 6.2 home + 1.5 office
        self.assertEqual(bar["class"], ["over_pace"])  # the colour still follows the quota
        self.assertIn("every network", bar["tooltip"])
        self.assertRegex(bar["tooltip"], r"home · quota +6\.2 GB +quota")
        self.assertRegex(bar["tooltip"], r"office +1\.5 GB +not quota")
        self.assertIn("Data usage accounting 5.0", bar["tooltip"])  # 3.8 rolled up + 1.2 at the office; LAN not counted

    def test_bar_single_network_has_no_list(self):
        tip = json.loads(self.f.run("bar")[1])["tooltip"]
        self.assertNotIn("not quota", tip)

    def test_threads_network_filter(self):
        self.office()
        rows = {r["thread_id"]: r for r in json.loads(self.f.run("threads", "--today", "--json")[1])}
        self.assertAlmostEqual(rows["t1"]["gb"], 5.0, places=2)
        self.assertAlmostEqual(rows["t1"]["quota_gb"], 3.8, places=2)
        q = {r["thread_id"]: r for r in json.loads(self.f.run("threads", "--today", "--network", "quota", "--json")[1])}
        self.assertAlmostEqual(q["t1"]["gb"], 3.8, places=2)
        o = {r["thread_id"]: r for r in json.loads(self.f.run("threads", "--today", "--network", "office", "--json")[1])}
        self.assertAlmostEqual(o["t1"]["gb"], 1.2, places=2)

    def test_bar_unset_hint(self):
        tmp2 = tempfile.TemporaryDirectory()
        self.addCleanup(tmp2.cleanup)
        f = Fixture(Path(tmp2.name), reset_day=None)
        self.addCleanup(f.close)
        bar = json.loads(f.run("bar")[1])
        self.assertEqual(bar["class"], ["unset"])
        self.assertIn("data-usage set reset-day N", bar["tooltip"])

    def test_bar_escapes_titles(self):
        self.f.udb.db.execute("UPDATE threads SET title = '<b>x & y</b>' WHERE thread_id = 't1'")
        self.f.udb.db.commit()
        self.assertIn("&lt;b&gt;x &amp; y", json.loads(self.f.run("bar")[1])["tooltip"])

    def test_set_and_topup_roundtrip(self):
        self.assertEqual(self.f.run("set", "reset-day", "14")[0], 0)
        self.assertEqual(self.f.run("set", "share", "70")[0], 0)
        self.assertEqual(self.f.run("topup", "100", "--date", "2026-12-20")[0], 0)
        cfg = json.loads((Path(self.f.env["XDG_CONFIG_HOME"]) / "data-usage" / "settings.json").read_text())
        self.assertEqual((cfg["reset_day"], cfg["share_pct"], cfg["topups"]), (14, 70, [{"date": "2026-12-20", "gb": 100.0}]))
        self.assertEqual(self.f.run("set", "reset-day", "40")[0], 2)
        for bad in ("-5", "0", "nan", "inf"):
            self.assertEqual(self.f.run("set", "quota", bad)[0], 2, bad)

    def test_threads_rollup(self):
        code, out, _ = self.f.run("threads", "--today", "--json")
        rows = json.loads(out)
        top = rows[0]
        self.assertEqual((top["thread_id"], top["title"]), ("t1", "Data usage accounting"))
        # t1: 0.9 + nix 0.3 + child t2 0.5 + its CI job (ref data-usage) 2.1
        self.assertAlmostEqual(top["gb"], 3.8, places=2)
        self.assertEqual([c["title"] for c in top["children"]], ["CI jobs it started", "mockups"])
        self.assertEqual(top["tokens"], 1000 + 30000000 + 5000 + 10 + 6000000 + 50)

    def test_thread_without_t3_id(self):
        ts = int(datetime(2026, 12, 3, 10).timestamp())
        cid = self.f.store.consumer_id(Consumer(9, "thread", "claude", thread_id=None, session_id="s9"), "b")
        self.f.store.upsert_traffic([(ts, 1, "home", cid, "claude", "public", "", int(0.2 * GB), 0)])
        self.f.udb.db.execute("INSERT INTO tokens (session_id, day, input, cache_read, cache_write, output) "
                              "VALUES ('s9', '2026-12-03', 0, 0, 0, 77)")
        self.f.udb.db.commit()
        code, out, _ = self.f.run("threads", "--today")
        self.assertEqual(code, 0)
        rows = json.loads(self.f.run("threads", "--today", "--json")[1])
        row = next(r for r in rows if r["thread_id"] == "session s9")
        self.assertEqual((row["tokens"], round(row["gb"], 1)), (77, 0.2))
        self.assertTrue(all(r["title"] for r in rows))

    def test_today_json(self):
        data = json.loads(self.f.run("today", "--json")[1])
        self.assertAlmostEqual(data["today_gb"], 6.2, places=2)
        self.assertAlmostEqual(data["categories"]["untraced"], 6.2 - 4.1, places=2)
        self.assertAlmostEqual(data["tailnet_gb"], 0.1, places=2)

    def test_today_json_networks(self):
        self.office()
        data = json.loads(self.f.run("today", "--json")[1])
        self.assertAlmostEqual(data["today_gb"], 7.7, places=2)
        self.assertAlmostEqual(data["quota_gb"], 6.2, places=2)
        self.assertEqual(list(data["networks"]), ["home · quota", "office"])


if __name__ == "__main__":
    unittest.main()
