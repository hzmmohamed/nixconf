#!/usr/bin/env python3
"""Tests for lock_info.py, fixtures only (no real mail, agent or device data):
python3 -m unittest discover -s modules/nixos/features/lock-screen/tests
"""

import json
import os
import re
import stat
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import lock_info as li  # noqa: E402

C = {"fg": "4c4f69", "muted": "56586d", "faint": "7c7f93", "warning": "af4816"}
T0 = 1_766_930_520.0  # a fixed lock time


def visible(markup: str) -> str:
    """The text Pango would draw."""
    text = re.sub(r"<[^>]+>", "", markup)
    return text.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")


def lines(markup: str) -> list[str]:
    return visible(markup).split("\n")


def src(agents=(), mail=None, builds=0, sync=0):
    return {"agents": list(agents), "mail": dict(mail or {}), "builds": builds, "sync": sync}


def agent(state, project, t):
    return {"state": state, "project": project, "t": t}


class TempDir(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()


class Sources(TempDir):
    def test_agent_files(self):
        d = self.dir / "agent-status"
        d.mkdir()
        (d / "s1").write_text("input\nalpha\n")
        (d / "s2").write_text("done\n")
        (d / "s3").write_text("bogus\nbeta\n")
        (d / "s4.start").write_text("123\n")
        (d / "s5.tmp").write_text("working\n")
        got = sorted(li.read_agents(d), key=lambda a: a["state"])
        self.assertEqual([(a["state"], a["project"]) for a in got], [("done", ""), ("input", "alpha")])

    def test_missing_dirs_are_empty(self):
        self.assertEqual(li.read_agents(self.dir / "nope"), [])
        self.assertFalse(li.trusted(self.dir / "nope"))
        self.assertIsNone(li.read_battery(self.dir / "nope"))

    def test_trusted(self):
        d = self.dir / "trusted"
        d.mkdir()
        self.assertFalse(li.trusted(d))
        (d / "wlo1").write_text("home\n")
        self.assertTrue(li.trusted(d))

    def test_parsers(self):
        self.assertEqual(li.parse_mail({"tooltip": "personal: 3\nwork: 12"}), {"personal": 3, "work": 12})
        self.assertEqual(li.parse_mail({"tooltip": "No counts yet"}), {})
        self.assertEqual(li.parse_builds({"text": "2", "class": "build"}), 2)
        self.assertEqual(li.parse_builds({"text": "1", "class": "busy"}), 0)
        self.assertEqual(li.parse_sync({"class": "syncing", "tooltip": "Syncing: 14 item(s), 3 MiB left"}), 14)
        self.assertEqual(li.parse_sync({"class": "idle"}), 0)
        self.assertIsNone(li.parse_sync({"class": "down"}))
        self.assertIsNone(li.parse_sync({}))

    def test_missing_command_is_nothing(self):
        with mock.patch.dict(os.environ, {"LOCK_INFO_MAIL_CMD": str(self.dir / "absent")}):
            self.assertEqual(li.run_json("LOCK_INFO_MAIL_CMD"), {})
        with mock.patch.dict(os.environ, {}, clear=False):
            os.environ.pop("LOCK_INFO_BUILD_CMD", None)
            self.assertEqual(li.run_json("LOCK_INFO_BUILD_CMD"), {})

    def test_command_output(self):
        exe = self.dir / "fake-status"
        exe.write_text('#!/bin/sh\necho \'{"text":"3","class":"build"}\'\n')
        exe.chmod(exe.stat().st_mode | stat.S_IEXEC)
        with mock.patch.dict(os.environ, {"LOCK_INFO_BUILD_CMD": str(exe)}):
            self.assertEqual(li.parse_builds(li.run_json("LOCK_INFO_BUILD_CMD")), 3)


class Deltas(unittest.TestCase):
    def test_mail_counts_above_the_lowest(self):
        s = li.new_state(T0, src(mail={"personal": 3, "work": 10}))
        s = li.advance(s, T0 + 60, src(mail={"personal": 5, "work": 10}))
        self.assertEqual(li.mail_new(s), 2)
        self.assertEqual(s["mail_t"], T0 + 60)
        # Read on the phone (count drops), then one more arrives: 1 new.
        s = li.advance(s, T0 + 120, src(mail={"personal": 0, "work": 10}))
        s = li.advance(s, T0 + 180, src(mail={"personal": 1, "work": 10}))
        self.assertEqual(li.mail_new(s), 1)

    def test_builds_finish_on_drop(self):
        s = li.new_state(T0, src(builds=0))
        s = li.advance(s, T0 + 60, src(builds=2))
        s = li.advance(s, T0 + 120, src(builds=1))
        self.assertEqual(s["builds_done"], 1)
        s = li.advance(s, T0 + 420, src(builds=0))
        self.assertEqual(s["builds_done"], 2)
        self.assertEqual(s["builds_t"], T0 + 420)
        self.assertEqual(s["builds_took"], 360)

    def test_sync_spell(self):
        s = li.new_state(T0, src(sync=0))
        s = li.advance(s, T0 + 10, src(sync=14))
        s = li.advance(s, T0 + 20, src(sync=3))
        self.assertEqual(s["sync_done"], 0)
        s = li.advance(s, T0 + 30, src(sync=0))
        self.assertEqual((s["sync_done"], s["sync_t"]), (14, T0 + 30))
        # Syncthing unreachable: nothing changes.
        s2 = li.advance(s, T0 + 40, src(sync=None))
        self.assertEqual(s2["sync_done"], 14)


class Ledger(unittest.TestCase):
    def state(self, **kw):
        s = li.new_state(T0, src())
        s.update(kw)
        return s

    def test_nothing_new(self):
        out = li.render_ledger(self.state(), [], True, T0 + 38 * 60, C)
        ls = lines(out)
        self.assertEqual(len(ls), li.LEDGER_ROWS + 2)
        self.assertIn(f"Since you locked at {li.hhmm(T0)} · 38 min", ls[0])
        self.assertIn("Nothing new", ls[1])
        self.assertNotIn("still working", out)

    def test_needs_first_then_newest(self):
        agents = [
            agent("done", "nixconf", T0 + 2040),
            agent("input", "routelab", T0 + 1740),
            agent("done", "old", T0 - 100),  # before the lock: not news
            agent("working", "a", time.time()),
            agent("working", "b", time.time()),
        ]
        s = self.state(builds_done=1, builds_t=T0 + 1200, builds_took=360, mail_base={"personal": 0}, mail_now={"personal": 2}, mail_t=T0 + 960, sync_done=14, sync_t=T0 + 180)
        out = li.render_ledger(s, agents, True, T0 + 38 * 60, C)
        ls = lines(out)
        self.assertIn("routelab · waiting for you", ls[1])
        self.assertIn("nixconf · finished", ls[2])
        self.assertIn("1 build finished", ls[3])
        self.assertIn("6 min", ls[3])
        self.assertIn("2 new mails · personal", ls[4])
        self.assertIn("14 files synced", ls[5])
        self.assertNotIn("old", out)
        self.assertIn("2 agents still working", ls[-1])
        # The waiting row is in the warning colour.
        first_row = out.split("\n")[1]
        self.assertIn('foreground="#af4816"', first_row)

    def test_counts_only_away_from_home(self):
        agents = [agent("input", "routelab", T0 + 60), agent("done", "nixconf", T0 + 90)]
        s = self.state(mail_base={"personal": 0}, mail_now={"personal": 2}, mail_t=T0 + 30)
        out = li.render_ledger(s, agents, False, T0 + 600, C)
        self.assertNotIn("routelab", out)
        self.assertNotIn("nixconf", out)
        self.assertNotIn("personal", out)
        self.assertIn("1 agent waiting for you", out)
        self.assertIn("1 agent finished", out)
        self.assertIn("2 new mails", out)

    def test_overflow(self):
        agents = [agent("done", f"p{i}", T0 + i) for i in range(1, 10)]
        ls = lines(li.render_ledger(self.state(), agents, True, T0 + 600, C))
        self.assertEqual(len(ls), li.LEDGER_ROWS + 2)
        self.assertIn("and 4 more", ls[li.LEDGER_ROWS])
        self.assertIn("p9 · finished", ls[1])

    def test_markup_is_escaped_and_clipped(self):
        agents = [agent("input", "<b>&evil" + "x" * 80, T0 + 5)]
        out = li.render_ledger(self.state(), agents, True, T0 + 60, C)
        self.assertNotIn("<b>&evil", out)
        self.assertIn("&lt;b&gt;&amp;evil", out)
        self.assertIn("…", out)
        self.assertEqual(out.count("<span"), out.count("</span>"))
        self.assertEqual(out.count("<b>"), out.count("</b>"))

    def test_duration(self):
        self.assertEqual(li.duration(59), "0 min")
        self.assertEqual(li.duration(38 * 60), "38 min")
        self.assertEqual(li.duration(65 * 60), "1 h 5 min")
        self.assertEqual(li.duration(120 * 60), "2 h")


class Corner(TempDir):
    def battery(self, **files):
        b = self.dir / "BAT0"
        b.mkdir(exist_ok=True)
        for k, v in files.items():
            (b / k).write_text(f"{v}\n")
        (self.dir / "AC").mkdir(exist_ok=True)
        return li.read_battery(self.dir)

    def test_battery_discharging(self):
        bat = self.battery(capacity=64, status="Discharging", energy_now=32_000_000, energy_full=50_000_000, power_now=10_000_000)
        self.assertEqual(li.battery_line(bat), "64 % · 3 h 12 left")

    def test_battery_charging_and_full(self):
        bat = self.battery(capacity=50, status="Charging", charge_now=2_000_000, charge_full=4_000_000, current_now=2_000_000)
        self.assertEqual(li.battery_line(bat), "50 % · full in 1 h 00")
        bat = self.battery(capacity=100, status="Full")
        self.assertIsNone(li.battery_line(bat))

    def test_corner_is_fixed_size(self):
        playing = {"title": "Says", "artist": "Nils Frahm", "position": 192, "length": 519}
        out = li.render_corner(None, {"charge": 81, "charging": False}, playing, C)
        ls = lines(out)
        self.assertEqual(len(ls), 3)
        self.assertEqual(set(ls[0]), {li.NBSP})
        self.assertIn("Phone 81 %", ls[1])
        self.assertIn("Says · Nils Frahm", ls[2])
        self.assertIn("3:12 / 8:39", ls[2])
        for ln in ls:
            self.assertEqual(len(ln), li.CORNER_CHARS, repr(ln))

    def test_corner_nothing(self):
        ls = lines(li.render_corner(None, None, None, C))
        self.assertEqual(len(ls), 3)
        self.assertTrue(all(set(ln) == {li.NBSP} for ln in ls))

    def test_long_title_is_cut(self):
        playing = {"title": "T" * 80, "artist": "A", "position": None, "length": None}
        ls = lines(li.render_corner(None, None, playing, C))
        self.assertEqual(len(ls[2]), li.CORNER_CHARS)
        self.assertIn("…", ls[2])

    def test_playerctl_fixture(self):
        exe = self.dir / "playerctl"
        exe.write_text("#!/bin/sh\nprintf 'Playing\\tSays\\tNils Frahm\\t192000000\\t519000000\\n'\n")
        exe.chmod(exe.stat().st_mode | stat.S_IEXEC)
        with mock.patch.dict(os.environ, {"LOCK_INFO_PLAYERCTL": str(exe)}):
            self.assertEqual(li.read_playing(), {"title": "Says", "artist": "Nils Frahm", "position": 192, "length": 519})
        exe.write_text("#!/bin/sh\nprintf 'Paused\\tSays\\tNils\\t1\\t2\\n'\n")
        with mock.patch.dict(os.environ, {"LOCK_INFO_PLAYERCTL": str(exe)}):
            self.assertIsNone(li.read_playing())

    def test_busctl_fixture(self):
        replies = {
            "devices": {"data": [["abc", "laptop1"]]},
            "/modules/kdeconnect/devices/abc": {"data": [{"type": {"data": "phone"}, "isReachable": {"data": True}}]},
            "/modules/kdeconnect/devices/laptop1": {"data": [{"type": {"data": "laptop"}, "isReachable": {"data": True}}]},
            "/modules/kdeconnect/devices/abc/battery": {"data": [{"charge": {"data": 81}, "isCharging": {"data": False}}]},
        }
        (self.dir / "replies.json").write_text(json.dumps(replies))
        exe = self.dir / "busctl"
        exe.write_text(
            f"#!{sys.executable}\nimport json, sys\n"
            f"r = json.load(open({str(self.dir / 'replies.json')!r}))\n"
            "a = sys.argv[1:]\npath = a[4]\n"
            "print(json.dumps(r['devices'] if a[6] == 'devices' else r.get(path, {})))\n"
        )
        exe.chmod(exe.stat().st_mode | stat.S_IEXEC)
        with mock.patch.dict(os.environ, {"LOCK_INFO_BUSCTL": str(exe)}):
            self.assertEqual(li.read_phone(), {"charge": 81, "charging": False})


class Commands(TempDir):
    def test_snapshot_then_ledger(self):
        env = {
            "LOCK_INFO_STATE": str(self.dir / "state.json"),
            "AGENT_STATUS_DIR": str(self.dir / "agents"),
            "TRUSTED_NETWORKS_DIR": str(self.dir / "trusted"),
            "LOCK_INFO_MAIL_CMD": "",
            "LOCK_INFO_BUILD_CMD": "",
            "LOCK_INFO_SYNC_CMD": "",
        }
        with mock.patch.dict(os.environ, env):
            self.assertEqual(li.main(["lock-info", "snapshot"]), 0)
            self.assertIn("locked_at", json.loads((self.dir / "state.json").read_text()))
            with mock.patch("sys.stdout") as out:
                self.assertEqual(li.main(["lock-info", "ledger", "warning=af4816", "faint=#bad"]), 0)
            printed = "".join(c.args[0] for c in out.write.call_args_list)
            self.assertIn("Nothing new", printed)
            with mock.patch("sys.stderr"):
                self.assertEqual(li.main(["lock-info", "bogus"]), 2)

    def test_colours_reject_junk(self):
        self.assertEqual(li.colours(["fg=4c4f69", "x=red", "y=#123456", "z"]), {"fg": "4c4f69"})


if __name__ == "__main__":
    unittest.main()
