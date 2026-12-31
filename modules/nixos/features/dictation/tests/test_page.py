"""What the launcher's Dictation page reads and runs."""
import argparse
import contextlib
import io
import json
import os
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

from support import HERE, load, script
from test_recover import draft


class Rows(unittest.TestCase):
    def rows(self, ds):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            ds.cmd_drafts(argparse.Namespace(json=True))
        return json.loads(out.getvalue())

    def test_full_text_and_the_facts_beside_it(self):
        ds = load()
        text = "A sentence that is a good deal longer than the sixty characters a list shows."
        d = draft(ds, text, app="org.gnome.nautilus", tier="work", delivered="pasted")
        row = self.rows(ds)[0]
        self.assertEqual((row["text"], row["app"], row["tier"], row["delivered"]),
                         (text, "Nautilus", "work", "pasted"))
        self.assertAlmostEqual(row["kept_until"], os.path.getmtime(d.file("meta.json")) + 7 * 86400, delta=2)

    def test_what_is_not_pasted_is_kept_and_says_what_is_missing(self):
        ds = load()
        d = draft(ds, None, "pending")
        d.set_commits([ds.commit_entry(0, 0, 100, True, "one", False, None),
                       ds.commit_entry(1, 100, 200, False, "", False, None)])
        row = self.rows(ds)[0]
        self.assertEqual((row["missing"], row["parts"], row["kept_until"]), (1, 2, None))


class WhereItWent(unittest.TestCase):
    def row(self, ds):
        return Rows.rows(self, ds)[0]

    def test_a_later_copy_does_not_hide_where_it_was_pasted(self):
        ds = load()
        d = draft(ds, "text", app="foot", delivered="pasted")
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            ds.recover_draft(d, "copy", scope_all=True)
        self.assertEqual(self.row(ds)["delivered"], "pasted")

    def test_pasted_again_elsewhere_names_that_window(self):
        ds = load()  # the focused window is kitty
        d = draft(ds, "text", app="foot", delivered="clipboard")
        ds.act("paste", d, None, None)
        self.assertEqual((self.row(ds)["delivered"], self.row(ds)["app"]), ("pasted", "Kitty"))


class Play(unittest.TestCase):
    def test_a_second_time_stops_it(self):
        ds = load()
        script(ds.tmp / "bin" / "pw-play", f'echo "pw-play $*" >> {ds.tmp}/calls.log; read -t 5 <> <(:)')
        ds.CFG["bin"]["pw-play"] = str(ds.tmp / "bin" / "pw-play")
        d = draft(ds, "text")
        said = []

        def play():
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                ds.cmd_play(argparse.Namespace(id=d.id))
            said.append(out.getvalue().strip())
        play()
        t = time.monotonic()
        while not any(c.startswith("pw-play") for c in ds.calls()) and time.monotonic() < t + 3:
            time.sleep(0.05)
        play()
        self.assertEqual(said, ["Playing", "Stopped"])
        self.assertEqual(len([c for c in ds.calls() if c.startswith("pw-play")]), 1)


class Shell(unittest.TestCase):
    def dictate(self, *args, **env):
        self.tmp = Path(tempfile.mkdtemp())
        for name in ("notify-send", "vicinae"):
            script(self.tmp / name, f'echo "{name} $*" >> {self.tmp}/log')
        script(self.tmp / "stream", f"""echo "stream $*" >> {self.tmp}/log
[ "$1" != input ] || echo '{{"preferred":null,"current":{{"label":"Built-in"}},"inputs":[]}}'""")
        pre = (f"set -euo pipefail; cfg_servers= cfg_local_socket= cfg_stream={self.tmp}/stream cfg_page=vicinae://x "
               f"cfg_mode=batch cfg_mode_file={self.tmp}/mode cfg_lang_file={self.tmp}/lang cfg_waybar_signal=8 cfg_overlay=1; "
               'layout_lang() { echo en; }; . "$0"')
        r = subprocess.run(["bash", "-c", pre, str(HERE / "dictate.sh"), *args], capture_output=True, text=True, timeout=20,
                           env=dict(os.environ, XDG_RUNTIME_DIR=str(self.tmp), HOME=str(self.tmp), DICTATE_LANG="",
                                    PATH=f"{self.tmp}:{os.environ['PATH']}") | env)
        self.assertEqual(r.returncode, 0, r.stderr)
        log = self.tmp / "log"
        return r.stdout, log.read_text() if log.exists() else ""

    def test_last_and_the_page(self):
        self.assertIn("stream act last --show --delay 0.5", self.dictate("last")[1])
        self.assertIn("vicinae deeplink vicinae://x", self.dictate("menu")[1])
        self.assertIn("stream act paste x --show", self.dictate("act", "paste", "x", "--show")[1])

    def test_settings_in_one_read(self):
        got = json.loads(self.dictate("settings")[0])
        self.assertEqual({k: got[k] for k in ("lang", "now", "mode", "tier")},
                         {"lang": "keyboard", "now": "en", "mode": "batch", "tier": "auto"})
        self.assertEqual(got["mic"]["current"]["label"], "Built-in")

    def test_the_page_says_it_itself(self):
        self.assertIn("notify-send", self.dictate("lang", "ar")[1])
        self.assertNotIn("notify-send", self.dictate("lang", "ar", DICTATE_QUIET="1")[1])

    def test_the_bar_names_the_mic_and_the_computer(self):
        pre = self.dictate("mode")  # a state dir
        self.assertTrue(pre)
        state = self.tmp / "dictate"
        for k, v in {"state": "recording", "pid": str(os.getpid()), "t0": "0", "lang": "ar", "mode": "batch",
                     "input": "Earbuds", "backend": "butternut"}.items():
            (state / k).write_text(v)
        r = subprocess.run(["bash", "-c", "set -euo pipefail; cfg_servers= cfg_local_socket= cfg_stream=false cfg_long_sec=9 "
                            "cfg_caption_px=11 cfg_key=Super+D cfg_cancel_key=Super+Ctrl+D cfg_waybar_signal=8; "
                            '. "$0"', str(HERE / "dictate.sh"), "status"], capture_output=True, text=True, timeout=20,
                           env=dict(os.environ, XDG_RUNTIME_DIR=str(self.tmp)))
        tip = json.loads(r.stdout)["tooltip"]
        for part in ("Arabic", "Earbuds", "butternut", "Super+D", "Super+Ctrl+D"):
            self.assertIn(part, tip)


if __name__ == "__main__":
    unittest.main()
