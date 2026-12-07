import csv
import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_snapshot_state as ss  # noqa: E402


def row(**kw):
    base = {
        "kind": "library", "site": "s1", "site_url": "https://t.example/sites/alpha",
        "name": "Documents", "folder": "Alpha Site/Documents", "upstream_bytes": 10,
        "files": 2, "bytes": 10, "status": "done", "error_class": "", "auth": "app",
        "last_attempt": "2026-12-07T10:00:00",
    }
    base.update(kw)
    return base


class StateCase(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.dest = Path(self._t.name)
        (self.dest / "_snapshot").mkdir()

    def state(self, rows):
        st = ss.State.load(self.dest)
        for i, r in enumerate(rows):
            st.rows[f"lib:s1:d{i}"] = r
        return st


class TestNames(StateCase):
    def test_exfat_name(self):
        self.assertEqual(ss.exfat_name("a:b?c"), "a：b？c")
        self.assertEqual(ss.exfat_name('x|y"z'), "x｜y＂z")
        self.assertEqual(ss.exfat_name("Report. "), "Report.␠")
        self.assertEqual(ss.exfat_name("End."), "End．")
        self.assertEqual(ss.exfat_name(".."), "．．")
        self.assertEqual(ss.exfat_name("."), "．")
        self.assertEqual(ss.exfat_name(""), "_")
        self.assertEqual(ss.exfat_name("a\tb"), "a␉b")
        self.assertEqual(ss.exfat_name("ok"), "ok")

    def test_folder_dedupe_case_insensitive(self):
        st = ss.State.load(self.dest)
        self.assertEqual(st.folder_for("site:1", "Documents"), "Documents")
        self.assertEqual(st.folder_for("site:2", "documents"), "documents (2)")
        self.assertEqual(st.folder_for("site:3", "DOCUMENTS"), "DOCUMENTS (3)")
        self.assertEqual(st.folder_for("site:1", "Other"), "Documents")

    def test_folder_stable_across_runs(self):
        st = ss.State.load(self.dest)
        self.assertEqual(st.folder_for("site:B", "Beta Site"), "Beta Site")
        st.save()
        st = ss.State.load(self.dest)
        self.assertEqual(st.folder_for("site:A", "Beta Site"), "Beta Site (2)")
        self.assertEqual(st.folder_for("site:B", "Beta Site"), "Beta Site")

    def test_folder_under_parent(self):
        st = ss.State.load(self.dest)
        self.assertEqual(st.folder_for("lib:1", "Documents", "Alpha Site"), "Documents")
        self.assertEqual(st.folder_for("lib:2", "Documents", "Beta Site"), "Documents")
        self.assertEqual(st.folder_for("lib:3", "documents", "Beta Site"), "documents (2)")


class TestState(StateCase):
    def test_upsert_never_downgrades_done(self):
        st = ss.State.load(self.dest)
        r = st.upsert("lib:s1:d1", status="done", name="Documents")
        self.assertEqual(r["status"], "done")
        r = st.upsert("lib:s1:d1", status="pending", name="Docs")
        self.assertEqual(r["status"], "done")
        self.assertEqual(r["name"], "Docs")
        new = st.upsert("lib:s1:d2", name="X")
        self.assertEqual(new["status"], "pending")
        self.assertIs(st.rows["lib:s1:d2"], new)

    def test_next_action(self):
        na = ss.next_action
        self.assertEqual(na(row(auth="user"), "user"), "skip")
        self.assertEqual(na(row(auth="user"), "app"), "run")
        self.assertEqual(na(row(auth="app"), "user"), "skip")
        self.assertEqual(na(row(status="failed"), "app"), "run")
        self.assertEqual(na(row(status="copying"), "app"), "run")

    def test_verdict(self):
        st = self.state([row(), row()])
        self.assertEqual(ss.verdict(st, {"app"}), ("complete", []))
        st = self.state([row(), row(auth="user")])
        self.assertEqual(ss.verdict(st, {"app", "user"}), ("complete-visible", []))
        bad = row(status="not-accessible")
        st = self.state([row(), bad])
        v, rows = ss.verdict(st, {"app"})
        self.assertEqual(v, "incomplete")
        self.assertEqual(rows, [bad])

    def test_save_atomic(self):
        st = ss.State.load(self.dest)
        st.started = "2026-12-07"
        st.runs.append({"started": "a", "ended": "b", "auth": "app", "exit": 0})
        st.save()
        snap = self.dest / "_snapshot"
        self.assertFalse((snap / "state.json.tmp").exists())
        data = json.loads((snap / "state.json").read_text())
        self.assertEqual(data["started"], "2026-12-07")
        self.assertEqual(ss.State.load(self.dest).runs, st.runs)


if __name__ == "__main__":
    unittest.main()
