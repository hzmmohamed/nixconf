"""Text goes to the window the dictation started in, or to the clipboard."""
import unittest

from support import Engine, focus, load, session, speak


class Target(unittest.TestCase):
    def start(self, mode):
        self.ds = load()
        local = Engine("hello", unix=self.ds.CFG["local_socket"])
        self.addCleanup(local.close)
        self.sess = session(self.ds, mode, target=self.ds.focused_window()["id"])

    def end(self):
        self.assertEqual(self.ds.finish(self.sess), "done")
        return self.ds.Draft.load(self.sess.draft.path), self.ds.calls()

    def tools(self, calls):
        return [c.split()[0] for c in calls]

    def test_batch_same_window_pastes(self):
        self.start("batch")
        speak(self.ds, self.sess)
        d, calls = self.end()
        self.assertEqual(d.meta["delivered"], "pasted")
        self.assertIn("wtype", self.tools(calls))

    def test_batch_other_window_copies_and_says_so(self):
        self.start("batch")
        speak(self.ds, self.sess)
        focus(self.ds, 2)
        d, calls = self.end()
        self.assertEqual(d.meta["delivered"], "clipboard")
        self.assertNotIn("wtype", self.tools(calls))
        self.assertIn("wl-copy -- hello", calls)
        self.assertTrue(any("moved to another window" in c for c in calls if c.startswith("notify-send")))

    def test_stream_holds_text_while_away_and_types_it_on_return(self):
        self.start("stream")
        focus(self.ds, 2)
        speak(self.ds, self.sess)
        self.sess.drain()
        self.assertNotIn("wtype", self.tools(self.ds.calls()))
        focus(self.ds, 1)
        self.sess.submit((self.ds.RATE, 2 * self.ds.RATE, self.ds.np.zeros(100, self.ds.np.float32)), 0)
        d, calls = self.end()
        self.assertIn("wtype -- hello hello", calls)
        self.assertTrue(all(c["delivered"] for c in d.commits()))

    def test_stream_never_returned_copies_what_was_held(self):
        self.start("stream")
        focus(self.ds, 2)
        speak(self.ds, self.sess, n=2)
        d, calls = self.end()
        self.assertIn("wl-copy -- hello hello", calls)
        self.assertNotIn("wtype", self.tools(calls))
        self.assertTrue(all(c["delivered"] for c in d.commits()))

    def test_no_window_at_start_delivers_where_the_focus_is(self):
        self.start("batch")
        self.sess.target = None
        speak(self.ds, self.sess)
        focus(self.ds, 2)
        self.assertEqual(self.end()[0].meta["delivered"], "pasted")

    def test_an_empty_workspace_is_no_window(self):
        self.start("batch")
        (self.ds.tmp / "tree.json").write_text(
            '{"id": 0, "type": "root", "nodes": [{"id": 9, "type": "workspace", "focused": true}]}')
        self.assertEqual(self.ds.focused_window(), {"id": None, "app": ""})


if __name__ == "__main__":
    unittest.main()
