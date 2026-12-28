#!/usr/bin/env python3
"""Tests for lock_info.py, fixtures only (no real mail, agent or device data):
python3 -m unittest discover -s modules/nixos/features/lock-screen/tests
"""

import json
import os
import re
import stat
import struct
import sys
import tempfile
import time
import unittest
import zlib
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import lock_info as li  # noqa: E402

C = {"fg": "4c4f69", "muted": "56586d", "faint": "7c7f93", "warning": "af4816", "surface": "eff1f5", "border": "bcc0cc"}
T0 = 1_766_930_520.0  # a fixed lock time
ALL = {"sources": ["agents", "builds", "mail", "sync"], "maxRows": 4, "stillWorking": True}


def visible(markup: str) -> str:
    return re.sub(r"<[^>]+>", "", markup).replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")


def agent(state, project, t):
    return {"state": state, "project": project, "t": t}


def png_pixels(data: bytes) -> tuple[int, int, list[bytes]]:
    """Decode our own filter-0 RGBA PNG: (width, height, rows)."""
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    w, h = struct.unpack(">II", data[16:24])
    idat = data.index(b"IDAT")
    (n,) = struct.unpack(">I", data[idat - 4 : idat])
    raw = zlib.decompress(data[idat + 4 : idat + 4 + n])
    stride = 1 + 4 * w
    return w, h, [raw[i * stride + 1 : (i + 1) * stride] for i in range(h)]


def exe(path: Path, body: str) -> Path:
    path.write_text(body)
    path.chmod(path.stat().st_mode | stat.S_IEXEC)
    return path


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

    def test_missing_sources_are_nothing(self):
        self.assertEqual(li.read_agents(self.dir / "nope"), [])
        self.assertFalse(li.trusted(self.dir / "nope"))
        self.assertIsNone(li.read_battery(self.dir / "nope"))
        with mock.patch.dict(os.environ, {"LOCK_INFO_MAIL_CMD": str(self.dir / "absent"), "LOCK_INFO_BUILD_CMD": ""}):
            self.assertEqual(li.run_json("LOCK_INFO_MAIL_CMD"), {})
            self.assertEqual(li.run_json("LOCK_INFO_BUILD_CMD"), {})

    def test_names_modes(self):
        d = self.dir / "trusted"
        d.mkdir()
        with mock.patch.dict(os.environ, {"TRUSTED_NETWORKS_DIR": str(d)}):
            self.assertFalse(li.show_names("trusted"))
            self.assertTrue(li.show_names("always"))
            (d / "wlo1").write_text("home\n")
            self.assertTrue(li.show_names("trusted"))
            self.assertFalse(li.show_names("never"))

    def test_parsers(self):
        self.assertEqual(li.parse_mail({"tooltip": "personal: 3\nwork: 12"}), {"personal": 3, "work": 12})
        self.assertEqual(li.parse_mail({"tooltip": "No counts yet"}), {})
        self.assertEqual(li.parse_builds({"text": "2", "class": "build"}), 2)
        self.assertEqual(li.parse_builds({"text": "1", "class": "busy"}), 0)
        self.assertEqual(li.parse_sync({"class": "syncing", "tooltip": "Syncing: 14 item(s), 3 MiB left"}), 14)
        self.assertEqual(li.parse_sync({"class": "idle"}), 0)
        self.assertIsNone(li.parse_sync({"class": "down"}))

    def test_command_output(self):
        e = exe(self.dir / "fake", '#!/bin/sh\necho \'{"text":"3","class":"build"}\'\n')
        with mock.patch.dict(os.environ, {"LOCK_INFO_BUILD_CMD": str(e)}):
            self.assertEqual(li.parse_builds(li.run_json("LOCK_INFO_BUILD_CMD")), 3)


class Deltas(unittest.TestCase):
    def test_mail_counts_above_the_lowest(self):
        st = {}
        li.mail_fold(st, T0, {"personal": 3, "work": 10})
        self.assertEqual(li.mail_new(st), 0)
        li.mail_fold(st, T0 + 60, {"personal": 5, "work": 10})
        self.assertEqual((li.mail_new(st), st["t"]), (2, T0 + 60))
        li.mail_fold(st, T0 + 120, {"personal": 0, "work": 10})  # read on the phone
        li.mail_fold(st, T0 + 180, {"personal": 1, "work": 10})
        self.assertEqual(li.mail_new(st), 1)

    def test_builds_finish_on_drop(self):
        st = {}
        li.builds_fold(st, T0, 0)
        li.builds_fold(st, T0 + 60, 2)
        li.builds_fold(st, T0 + 120, 1)
        self.assertEqual(st["done"], 1)
        li.builds_fold(st, T0 + 420, 0)
        self.assertEqual((st["done"], st["t"], st["took"]), (2, T0 + 420, 360))

    def test_sync_spell(self):
        st = {}
        for t, n in ((T0, 0), (T0 + 10, 14), (T0 + 20, 3)):
            li.sync_fold(st, t, n)
        self.assertNotIn("done", st)
        li.sync_fold(st, T0 + 30, 0)
        self.assertEqual((st["done"], st["t"]), (14, T0 + 30))
        li.sync_fold(st, T0 + 40, None)  # Syncthing unreachable: nothing changes
        self.assertEqual(st["done"], 14)


class Ledger(unittest.TestCase):
    def lines(self, st, names=True, opts=ALL, now=T0 + 600):
        with mock.patch.object(li, "ledger_state", return_value=st), mock.patch.object(li, "write_if_changed"):
            return li.ledger_lines(opts, {"now": now, "palette": C, "names": names})

    def test_quiet_when_nothing_new(self):
        # Working agents alone don't make a plate.
        st = {"locked_at": T0, "agents": {"sessions": [agent("working", "a", time.time())]}}
        self.assertEqual(self.lines(st), [])

    def test_needs_first_then_newest(self):
        st = {
            "locked_at": T0,
            "agents": {"sessions": [agent("done", "nixconf", T0 + 2040), agent("input", "routelab", T0 + 1740), agent("done", "old", T0 - 100), agent("working", "a", time.time()), agent("working", "b", time.time())]},
            "builds": {"done": 1, "t": T0 + 1200, "took": 360},
            "mail": {"base": {"personal": 0}, "now": {"personal": 2}, "t": T0 + 960},
            "sync": {"done": 14, "t": T0 + 180},
        }
        opts = dict(ALL, maxRows=6)
        ls = [visible(x) for x in self.lines(st, opts=opts, now=T0 + 38 * 60)]
        self.assertIn(f"Since you locked at {li.hhmm(T0)} · 38 min", ls[0])
        self.assertIn("routelab · waiting for you", ls[1])
        self.assertIn("nixconf · finished", ls[2])
        self.assertIn("1 build finished", ls[3])
        self.assertIn("6 min", ls[3])
        self.assertIn("personal · 2 new mails", ls[4])
        self.assertIn("14 files synced", ls[5])
        self.assertIn("2 agents still working", ls[6])
        self.assertFalse(any("old" in x for x in ls))
        raw = self.lines(st, opts=opts)
        self.assertIn('foreground="#af4816"', raw[1])  # the waiting row: warning

    def test_counts_only_without_names(self):
        st = {
            "locked_at": T0,
            "agents": {"sessions": [agent("input", "routelab", T0 + 60), agent("done", "nixconf", T0 + 90)]},
            "mail": {"base": {"personal": 0}, "now": {"personal": 2}, "t": T0 + 30},
        }
        out = "\n".join(self.lines(st, names=False))
        for secret in ("routelab", "nixconf", "personal"):
            self.assertNotIn(secret, out)
        for text in ("1 agent waiting for you", "1 agent finished", "2 new mails"):
            self.assertIn(text, out)

    def test_max_rows_and_toggles(self):
        st = {"locked_at": T0, "agents": {"sessions": [agent("done", f"p{i}", T0 + i) for i in range(1, 10)]}, "sync": {"done": 3, "t": T0}}
        ls = [visible(x) for x in self.lines(st)]
        self.assertEqual(len(ls), 1 + 4)  # header + maxRows, no footer (nothing working)
        self.assertIn("p9 · finished", ls[1])
        self.assertIn("and 7 more", ls[4])
        agents_only = dict(ALL, sources=["agents"], maxRows=20)
        self.assertFalse(any("synced" in visible(x) for x in self.lines(st, opts=agents_only)))

    def test_markup_is_escaped_and_clipped(self):
        st = {"locked_at": T0, "agents": {"sessions": [agent("input", "<b>&evil" + "x" * 80, T0 + 5)]}}
        out = "\n".join(self.lines(st))
        self.assertNotIn("<b>&evil", out)
        self.assertIn("&lt;b&gt;&amp;evil", out)
        self.assertIn("…", out)
        self.assertEqual(out.count("<span"), out.count("</span>"))

    def test_state_round_trip(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.dict(os.environ, {"LOCK_INFO_DIR": d, "AGENT_STATUS_DIR": d + "/none", "LOCK_INFO_MAIL_CMD": ""}):
            st = li.ledger_state({"sources": ["agents", "mail"]}, T0, fresh=True)
            self.assertEqual(st["locked_at"], T0)
            li.write_if_changed(li.state_path(), json.dumps(st).encode())
            self.assertEqual(li.ledger_state({"sources": ["agents"]}, T0 + 60)["locked_at"], T0)

    def test_duration(self):
        self.assertEqual([li.duration(s) for s in (59, 38 * 60, 65 * 60, 7200)], ["0 min", "38 min", "1 h 5 min", "2 h"])


class Corner(TempDir):
    def battery(self, **files):
        b = self.dir / "BAT0"
        b.mkdir(exist_ok=True)
        for old in b.iterdir():
            old.unlink()
        for k, v in files.items():
            (b / k).write_text(f"{v}\n")
        return li.read_battery(self.dir)

    def test_battery(self):
        bat = self.battery(capacity=64, status="Discharging", energy_now=32_000_000, energy_full=50_000_000, power_now=10_000_000)
        self.assertEqual(li.battery_text(bat), ("64 %", "3 h 12 left"))
        bat = self.battery(capacity=50, status="Charging", charge_now=2_000_000, charge_full=4_000_000, current_now=2_000_000)
        self.assertEqual(li.battery_text(bat), ("50 %", "full 1 h 00"))
        self.assertIsNone(li.battery_text(self.battery(capacity=100, status="Full")))

    def corner(self, lines=("battery", "phone", "nowPlaying"), **reads):
        table = {k: (g, reads.get(k, lambda: None)) for k, (g, _) in li.CORNER_LINES.items()}
        with mock.patch.dict(li.CORNER_LINES, table):
            return li.corner_lines({"lines": list(lines)}, {"palette": C})

    def test_quiet_when_empty(self):
        self.assertEqual(self.corner(), [])

    def test_lines_fixed_width_and_toggles(self):
        ls = self.corner(phone=lambda: ("Phone 81 %", ""), nowPlaying=lambda: ("T" * 80, "3:12"))
        self.assertEqual(len(ls), 2)
        for x in ls:
            self.assertEqual(len(visible(x)), li.CORNER_CHARS, repr(visible(x)))
        self.assertIn("…", visible(ls[1]))
        self.assertEqual(len(self.corner(lines=["phone"], phone=lambda: ("Phone 81 %", ""), nowPlaying=lambda: ("x", ""))), 1)

    def test_playerctl_fixture(self):
        e = exe(self.dir / "playerctl", "#!/bin/sh\nprintf 'Playing\\tSays\\tNils Frahm\\t192000000\\n'\n")
        with mock.patch.dict(os.environ, {"LOCK_INFO_PLAYERCTL": str(e)}):
            self.assertEqual(li.playing_text(li.read_playing()), ("Says · Nils Frahm", "3:12"))
        exe(e, "#!/bin/sh\nprintf 'Paused\\tSays\\tNils\\t1\\n'\n")
        with mock.patch.dict(os.environ, {"LOCK_INFO_PLAYERCTL": str(e)}):
            self.assertIsNone(li.read_playing())

    def test_busctl_fixture(self):
        replies = {
            "devices": {"data": [["abc", "laptop1"]]},
            "/modules/kdeconnect/devices/abc": {"data": [{"type": {"data": "phone"}, "isReachable": {"data": True}}]},
            "/modules/kdeconnect/devices/laptop1": {"data": [{"type": {"data": "laptop"}, "isReachable": {"data": True}}]},
            "/modules/kdeconnect/devices/abc/battery": {"data": [{"charge": {"data": 81}, "isCharging": {"data": False}}]},
        }
        (self.dir / "replies.json").write_text(json.dumps(replies))
        e = exe(
            self.dir / "busctl",
            f"#!{sys.executable}\nimport json, sys\nr = json.load(open({str(self.dir / 'replies.json')!r}))\n"
            "a = sys.argv[1:]\nprint(json.dumps(r['devices'] if a[6] == 'devices' else r.get(a[4], {})))\n",
        )
        with mock.patch.dict(os.environ, {"LOCK_INFO_BUSCTL": str(e)}):
            self.assertEqual(li.read_phone(), {"charge": 81, "charging": False})


class Png(unittest.TestCase):
    def test_empty_plate_is_transparent(self):
        w, h, rows = png_pixels(li.plate_png(280, 0, (1, 2, 3), (4, 5, 6)))
        self.assertEqual((w, h), (280, 280))
        self.assertTrue(all(set(r) == {0} for r in rows))

    def test_plate_at_the_bottom(self):
        fill, border = (239, 241, 245), (188, 192, 204)
        w, h, rows = png_pixels(li.plate_png(100, 44, fill, border))
        self.assertEqual((w, h), (100, 100))
        self.assertTrue(all(set(r) == {0} for r in rows[:56]))
        mid = rows[56 + 22]
        px = [mid[i : i + 4] for i in range(0, len(mid), 4)]
        self.assertEqual(px[0], bytes((*border, 255)))
        self.assertEqual(px[50], bytes((*fill, 255)))
        self.assertEqual(px[-1], bytes((*border, 255)))
        top = rows[56]
        self.assertEqual(top[4 * 50 : 4 * 51], bytes((*border, 255)))  # top edge
        self.assertEqual(top[3], 0)  # rounded corner: clear
        self.assertEqual(rows[-1][3], 0)
        self.assertEqual(rows[-1][-1], 0)


class Commands(TempDir):
    def test_snapshot_and_render(self):
        cfg = {"names": "trusted", "plates": {"ledger": dict(ALL, width=420), "corner": {"width": 280, "lines": []}}}
        (self.dir / "cfg.json").write_text(json.dumps(cfg))
        (self.dir / "palette.json").write_text(json.dumps(C))
        env = {
            "LOCK_INFO_CONFIG": str(self.dir / "cfg.json"),
            "LOCK_INFO_PALETTE": str(self.dir / "palette.json"),
            "LOCK_INFO_DIR": str(self.dir / "out"),
            "AGENT_STATUS_DIR": str(self.dir / "agents"),
            "TRUSTED_NETWORKS_DIR": str(self.dir / "trusted"),
            "LOCK_INFO_MAIL_CMD": "",
            "LOCK_INFO_BUILD_CMD": "",
            "LOCK_INFO_SYNC_CMD": "",
        }
        with mock.patch.dict(os.environ, env):
            self.assertEqual(li.main(["lock-info", "snapshot"]), 0)
            out = self.dir / "out"
            w, _, rows = png_pixels((out / "ledger.png").read_bytes())
            self.assertEqual(w, 420)
            self.assertTrue(all(set(r) == {0} for r in rows))  # nothing new: no plate
            (self.dir / "agents").mkdir()
            (self.dir / "agents" / "s1").write_text("input\nalpha\n")
            mtime = (out / "ledger.png").stat().st_mtime_ns
            with mock.patch("builtins.print") as p:
                self.assertEqual(li.main(["lock-info", "render", "ledger"]), 0)
            self.assertIn("1 agent waiting for you", visible(p.call_args.args[0]))
            self.assertNotEqual((out / "ledger.png").stat().st_mtime_ns, mtime)
            with mock.patch("sys.stderr"):
                self.assertEqual(li.main(["lock-info", "render", "nope"]), 2)

    def test_palette_rejects_junk(self):
        (self.dir / "p.json").write_text(json.dumps({"fg": "4c4f69", "x": "red", "y": "#123456"}))
        with mock.patch.dict(os.environ, {"LOCK_INFO_PALETTE": str(self.dir / "p.json")}):
            self.assertEqual(li.palette(), {"fg": "4c4f69"})


if __name__ == "__main__":
    unittest.main()
