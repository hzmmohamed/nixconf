"""How a dictation ends: what the panel says, and what its buttons do."""
import argparse
import contextlib
import io
import json
import os
import time
import unittest

from support import Engine, focus, load, panel, session, speak
from test_recover import draft


def labels(e):
    return [b["label"] for b in e.get("buttons", [])]


class Words(unittest.TestCase):
    """ending(): one per outcome."""

    def setUp(self):
        self.ds = load()

    def test_pasted_says_where_and_how_much_and_leaves(self):
        e = self.ds.ending("pasted", app="T3 Code", text="One two three.")
        self.assertEqual((e["title"], e["body"], e["right"]), ("Pasted into T3 Code", "One two three.", "3 words"))
        self.assertEqual((e["dot"], e["ms"], labels(e)), ("done", 3000, []))
        self.assertEqual(self.ds.ending("typed", app="", text="One")["title"], "Typed")
        self.assertEqual(self.ds.ending("typed", app="", text="One")["right"], "1 word")

    def test_a_session_that_stopped_by_itself_says_why_and_stays_longer(self):
        e = self.ds.ending("pasted", app="Kitty", text="One.", stopped="no speech for 180 s")
        self.assertEqual(e["body"], "Stopped by itself: no speech for 180 s.")
        self.assertEqual(e["ms"], 10000)
        e = self.ds.ending("nothing", mic="Earbuds", stopped="no speech for 20 s")
        self.assertEqual((e["title"], e["body"]), ("Nothing heard", "Stopped by itself: no speech for 20 s."))

    def test_trouble_stays_and_carries_its_fix(self):
        e = self.ds.ending("copied", draft="d1")
        self.assertEqual((e["title"], e["body"]), ("Copied, not pasted", "You moved to another window."))
        self.assertEqual(labels(e), ["Paste here", "Close"])
        self.assertEqual(e["buttons"][0]["do"], ["paste", "d1"])
        self.assertNotIn("ms", e)
        e = self.ds.ending("missing", draft="d1", failed=2, total=7, text="some")
        self.assertEqual((e["title"], e["body"]),
                         ("2 of 7 parts are missing", "The recording is safe. Nothing was pasted."))
        self.assertEqual(labels(e), ["Try again", "Paste the rest", "Close"])
        self.assertEqual(self.ds.ending("missing", draft="d1", failed=1, total=1, text="")["title"],
                         "The text is missing")
        self.assertEqual(labels(self.ds.ending("missing", draft="d1", failed=1, total=1, text="")),
                         ["Try again", "Close"])
        self.assertEqual(self.ds.ending("empty", draft="d1")["buttons"][0]["do"], ["again", "d1"])

    def test_a_dead_mic_offers_the_next_one_and_stays(self):
        e = self.ds.ending("nothing", mic="Earbuds", stopped="no sound from Earbuds", dead_mic=True)
        self.assertEqual((e["title"], labels(e)), ("No sound from the mic", ["Next mic", "Close"]))
        self.assertIn("Earbuds", e["body"])
        self.assertNotIn("ms", e)
        e = self.ds.ending("pasted", app="Kitty", text="One.", stopped="no sound from Earbuds", dead_mic=True)
        self.assertEqual(labels(e), ["Next mic", "Close"])

    def test_cancelled_says_how_long_it_is_kept(self):
        self.assertEqual(self.ds.ending("cancelled")["body"], "The recording is kept for 7 days.")


class AppName(unittest.TestCase):
    def test_the_name_from_the_launcher_else_the_id(self):
        ds = load()
        apps = ds.tmp / "share" / "applications"
        apps.mkdir(parents=True)
        (apps / "com.example.Mail.desktop").write_text("[Desktop Entry]\nName=example Mail\nName[ar]=x\n")
        old = os.environ.get("XDG_DATA_DIRS")
        os.environ["XDG_DATA_DIRS"] = str(ds.tmp / "share")
        self.addCleanup(lambda: os.environ.pop("XDG_DATA_DIRS") if old is None else os.environ.update(XDG_DATA_DIRS=old))
        self.assertEqual(ds.app_name("com.example.mail"), "Example Mail")
        self.assertEqual(ds.app_name("org.gnome.nautilus"), "Nautilus")
        self.assertEqual(ds.app_name("foot"), "Foot")
        self.assertEqual(ds.app_name(""), "")


class Live(unittest.TestCase):
    """A session with a panel."""

    def start(self, mode="batch", text="hello"):
        self.ds = load()
        self.engine = Engine(text, unix=self.ds.CFG["local_socket"])
        self.addCleanup(self.engine.close)
        self.sess = session(self.ds, mode, target=1, overlay=True)

    def end(self):
        status = self.ds.finish(self.sess)
        self.msgs = panel(self.ds)
        return status, self.msgs[-1].get("ending")

    def notices(self):
        return [c for c in self.ds.calls() if c.startswith("notify-send")]

    def test_batch_shows_the_words_before_they_are_pasted(self):
        self.start()
        speak(self.ds, self.sess)
        status, e = self.end()
        self.assertEqual((status, e["title"], e["body"]), ("done", "Pasted into Kitty", "hello"))
        self.assertIn(["hello"], [m.get("lines") for m in self.msgs])
        self.assertEqual(self.notices(), [])

    def test_moved_away(self):
        self.start()
        speak(self.ds, self.sess)
        focus(self.ds, 2)
        self.assertEqual(self.end()[1]["title"], "Copied, not pasted")
        self.assertEqual(self.notices(), [])

    def test_lost_parts(self):
        self.start()
        speak(self.ds, self.sess)
        self.sess.drain()
        self.sess.failures = 1
        status, e = self.end()
        self.assertEqual((status, labels(e)), ("pending", ["Try again", "Paste the rest", "Close"]))

    def test_cancelled_and_nothing_heard(self):
        self.start()
        speak(self.ds, self.sess)
        self.sess.drain()
        self.sess.request_cancel()
        self.assertEqual(self.end()[1]["title"], "Cancelled")
        self.start()
        self.assertEqual(self.end()[1]["title"], "Nothing heard")

    def test_without_a_panel_a_notice_says_it_and_names_no_command(self):
        self.start()
        self.ds.PANEL.proc.terminate()
        self.ds.PANEL.proc.wait()
        speak(self.ds, self.sess)
        focus(self.ds, 2)
        self.ds.finish(self.sess)
        self.assertIn("Copied, not pasted", "".join(self.notices()))
        self.assertNotIn("dictate ", "".join(self.notices()))

    def test_a_paste_that_worked_needs_no_notice(self):
        self.ds = load()
        engine = Engine("hello", unix=self.ds.CFG["local_socket"])
        self.addCleanup(engine.close)
        self.sess = session(self.ds)
        speak(self.ds, self.sess)
        self.ds.finish(self.sess)
        self.assertEqual(self.notices(), [])

    def test_a_new_session_takes_the_place_of_an_old_ending(self):
        self.start()
        first = self.ds.PANEL.proc
        second = self.ds.Panel()
        self.assertIsNotNone(first.wait(3))
        second.close()


class Act(unittest.TestCase):
    """`act`: the buttons, and the launcher's actions."""

    def setUp(self):
        self.ds = load()
        self.engine = Engine("again", unix=self.ds.CFG["local_socket"])
        self.addCleanup(self.engine.close)

    def act(self, what, ident=None, **kw):
        out = io.StringIO()
        args = {"what": what, "id": ident, "show": False, "delay": 0.0, "lang": None} | kw
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            self.ds.cmd_act(argparse.Namespace(**args))
        self.said = [json.loads(x)["ending"] for x in out.getvalue().splitlines()]
        return self.said[-1]

    def load(self, d):
        return self.ds.Draft.load(d.path)

    def parts(self, *parts, **meta):
        """A draft with (text or None, delivered) parts."""
        d = draft(self.ds, None, "pending")
        d.set_commits([self.ds.commit_entry(i, i * 100, (i + 1) * 100, t is not None, t or "", done, None)
                       for i, (t, done) in enumerate(parts)])
        d.save(complete=True, **meta)
        return d

    def pasted(self):
        return [c.split(" -- ")[1] for c in self.ds.calls() if c.startswith("wl-copy --type") and " -- " in c]

    def test_paste_here_after_moving_away(self):
        d = draft(self.ds, "whole text")
        self.assertEqual(self.act("paste", d.id)["title"], "Pasted into Kitty")
        self.assertEqual(self.pasted(), ["whole text"])

    def test_paste_here_gives_only_what_was_held(self):
        d = self.parts(("typed", True), ("held", True), held=[1])
        self.act("paste", d.id)
        self.assertEqual(self.pasted(), ["held"])
        self.assertFalse(self.load(d).meta.get("held"))

    def test_paste_the_rest_settles_the_draft(self):
        d = self.parts(("first", False), (None, False), ("third", False))
        self.assertEqual(self.act("paste", d.id)["right"], "2 words")
        self.assertEqual(self.pasted(), ["first third"])
        self.assertEqual(self.load(d).status, "done")

    def test_try_again_fills_the_gap_and_pastes_everything(self):
        d = self.parts(("first", False), (None, False), ("third", False))
        self.assertEqual(self.act("retry", d.id)["title"], "Pasted into Kitty")
        self.assertTrue(self.said[0]["busy"])
        self.assertEqual(self.pasted(), ["first again third"])

    def test_try_again_that_fails_again_says_so(self):
        d = self.parts(("first", False), (None, False))
        self.engine.close()
        os.unlink(self.ds.CFG["local_socket"])
        e = self.act("retry", d.id)
        self.assertEqual((e["title"], e["buttons"][0]["label"]), ("1 of 2 parts are missing", "Try again"))
        self.assertEqual(self.pasted(), [])

    def test_the_window_may_change_while_it_tries_again(self):
        d = self.parts((None, False))
        self.engine.delay = 0.5
        real = self.ds.recover_draft

        def moving(*a, **kw):
            focus(self.ds, 2)
            return real(*a, **kw)
        self.ds.recover_draft = moving
        self.assertEqual(self.act("retry", d.id)["title"], "Copied, not pasted")
        self.assertEqual(self.pasted(), [])

    def test_transcribe_again_in_another_language(self):
        d = draft(self.ds, "wrong")
        self.ds.segment_all = lambda s, offset=0: [(0, len(s), s)]
        server = Engine("صح", delay=0)
        self.addCleanup(server.close)
        self.ds.CFG["servers"] = [server.url]
        e = self.act("again", d.id, lang="ar")
        self.assertEqual(e["title"], "Transcribed again")
        self.assertEqual(self.load(d).transcript(), "صح")
        self.assertEqual(self.load(d).meta["lang"], "ar")
        self.assertEqual(self.pasted(), [])
        self.assertEqual(labels(e), ["Paste here", "Close"])

    def test_transcribing_again_never_loses_the_text_there_was(self):
        d = draft(self.ds, "the old text")
        for segments, broken in (([], False), ([(0, 100)], True)):
            self.ds.segment_all = lambda s, offset=0, segs=segments: [(a, b, s[a:b]) for a, b in segs]
            if broken:
                self.engine.close()
                os.unlink(self.ds.CFG["local_socket"])
            e = self.act("again", d.id, lang="ar")
            self.assertEqual((e["title"], e["body"]), ("Nothing new recognised", "The text is as it was."))
            after = self.load(d)
            self.assertEqual((after.transcript(), after.status, after.meta["lang"]), ("the old text", "done", "en"))

    def test_last_pastes_the_whole_newest_text(self):
        draft(self.ds, "older", age=60)
        draft(self.ds, "newest", age=30)
        draft(self.ds, "thrown away", "cancelled")
        self.act("last")
        self.assertEqual(self.pasted(), ["newest"])

    def test_nothing_to_paste(self):
        self.assertEqual(self.act("last")["title"], "Nothing to paste")
        self.assertEqual(self.act("paste", draft(self.ds, "").id)["title"], "No words recognised")

    def test_a_running_draft_is_left_alone(self):
        d = draft(self.ds, "so far", "transcribing", pid=os.getpid())
        self.ds.alive = lambda pid: True
        self.assertEqual(self.act("paste", d.id)["title"], "Still being transcribed")
        self.assertEqual(self.pasted(), [])

    def test_from_the_launcher_it_shows_the_panel(self):
        d = draft(self.ds, "whole text")
        self.ds.CFG["overlay"]["enable"] = True
        self.ds.cmd_act(argparse.Namespace(what="paste", id=d.id, show=True, delay=0.0, lang=None))
        self.assertEqual(panel(self.ds)[-1]["ending"]["title"], "Pasted into Kitty")


class StopSound(unittest.TestCase):
    def test_only_when_configured(self):
        for sound, want in (("bye.oga", 1), ("", 0)):
            ds = load(stop_sound=sound)
            ds.CFG["bin"]["pw-play"] = ds.CFG["bin"]["notify-send"]
            ds.stop_sound()
            time.sleep(0.3)
            self.assertEqual(len([c for c in ds.calls() if c.endswith("bye.oga")]), want)


if __name__ == "__main__":
    unittest.main()
