"""Waiting time, mic choice, paste keys and the journal."""
import os
import time
import unittest
from pathlib import Path

from support import Engine, focus, load, session, speak

HEADSET = {"id": 1, "type": "PipeWire:Interface:Node", "info": {"props": {
    "media.class": "Audio/Source", "node.name": "bluez_input.11:22", "node.description": "Earbuds"}}}
MIC = {"id": 2, "type": "PipeWire:Interface:Node", "info": {"props": {
    "media.class": "Audio/Source", "node.name": "alsa_input.usb", "node.description": "Desk mic"}}}
DEFAULT = {"id": 3, "type": "PipeWire:Interface:Metadata", "props": {"metadata.name": "default"},
           "metadata": [{"key": "default.audio.source", "value": {"name": "alsa_input.usb"}}]}


class Waiting(unittest.TestCase):
    def test_eta_follows_the_speed_seen(self):
        ds = load()
        local = Engine("x", delay=0.3, unix=ds.CFG["local_socket"])
        self.addCleanup(local.close)
        sess = session(ds)
        self.assertIsNone(sess.eta())
        speak(ds, sess, n=2, sec=1)
        sess.drain()
        with sess.lock:
            sess.waiting_audio += 100 * ds.RATE  # 100 s still to do, ~0.3 s each, 2 at a time
        self.assertGreater(sess.eta(), 5)
        self.assertLess(sess.eta(), 60)


class Mic(unittest.TestCase):
    def test_automatic_can_leave_headsets_out(self):
        objs = [HEADSET, MIC, DEFAULT]
        self.assertEqual(load(auto_headset=True).resolve_input(objs)["label"], "Earbuds")
        ds = load(auto_headset=False)
        self.assertEqual(ds.resolve_input(objs)["label"], "Desk mic")
        self.assertEqual(ds.resolve_input(objs, "bluez_input.11:22")["label"], "Earbuds")

    def test_a_missing_mic_is_told_once_per_disconnect(self):
        ds = load()
        os.makedirs(ds.CFG["journal_dir"])
        gone = ds.resolve_input([MIC, DEFAULT], "bluez_input.11:22")
        here = ds.resolve_input([HEADSET, MIC, DEFAULT], "bluez_input.11:22")
        self.assertTrue(ds.tell_missing(gone))
        self.assertFalse(ds.tell_missing(gone))
        self.assertFalse(ds.tell_missing(here))
        self.assertTrue(ds.tell_missing(gone))

    def test_keys_read_as_printed_on_the_keyboard(self):
        self.assertEqual(load().key_label("Mod4+Mod1+m"), "Super+Alt+M")


class PasteKey(unittest.TestCase):
    def test_editors_with_a_terminal_get_the_key_both_accept(self):
        ds = load()
        focus(ds, 1, app="codium")
        ds.paste_text("hello")
        calls = ds.calls()
        self.assertIn("wtype -M shift -k Insert -m shift", calls)
        self.assertTrue(any("--primary" in c and c.endswith("-- hello") for c in calls), calls)

    def test_others_are_unchanged(self):
        for app, keys in (("firefox", "wtype -M ctrl -k v -m ctrl"),
                          ("kitty", "wtype -M ctrl -M shift -k v -m shift -m ctrl")):
            ds = load()
            focus(ds, 1, app=app)
            ds.paste_text("hello")
            self.assertIn(keys, ds.calls())
            self.assertFalse(any("--primary" in c for c in ds.calls()))


class Journal(unittest.TestCase):
    def test_only_old_day_files_are_removed(self):
        ds = load(journal_keep_days=90)
        d = Path(ds.CFG["journal_dir"])
        d.mkdir()

        def day(n):
            return time.strftime("%Y-%m-%d.md", time.localtime(time.time() - n * 86400))
        for name in (day(200), day(91), day(89), day(0), "notes.md", "mode"):
            (d / name).write_text("x")
        ds.prune()
        self.assertEqual({p.name for p in d.iterdir()}, {day(89), day(0), "notes.md", "mode"})
        ds.CFG["journal_keep_days"] = None
        (d / day(200)).write_text("x")
        ds.prune()
        self.assertTrue((d / day(200)).exists())


if __name__ == "__main__":
    unittest.main()
