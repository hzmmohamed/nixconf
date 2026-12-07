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

    def test_folder_reserved_names(self):
        st = ss.State.load(self.dest)
        self.assertEqual(st.folder_for("site:1", "_snapshot"), "_snapshot (2)")
        self.assertEqual(st.folder_for("site:2", "readme.TXT"), "readme.TXT (2)")
        self.assertEqual(st.folder_for("site:3", "_lists"), "_lists")  # only reserved under a site
        lib = st.folder_for("lib:3:a", "_Lists", parent="Alpha", reserved=ss.SITE_RESERVED)
        self.assertEqual(lib, "_Lists (2)")
        self.assertEqual(st.folder_for("lib:3:b", "_subsites", parent="Alpha", reserved=ss.SITE_RESERVED),
                         "_subsites (2)")
        self.assertEqual(st.folder_for("lib:3:c", "_snapshot", parent="Alpha", reserved=ss.SITE_RESERVED),
                         "_snapshot")
        st.folders["site:9"] = "_snapshot"  # assigned before names were reserved: never changed
        self.assertEqual(st.folder_for("site:9", "_snapshot"), "_snapshot")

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

    def test_verdict_empty_is_incomplete(self):
        st = self.state([])
        self.assertEqual(ss.verdict(st, set()), ("incomplete", []))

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


class TestReport(StateCase):
    def readme(self, st):
        return ss.render_readme(st)

    def test_manifest_columns_and_order(self):
        st = self.state([
            row(folder="Beta Site/Docs", name="Docs"),
            row(folder="Alpha Site/Docs", name="Docs"),
        ])
        st.rows["site:s9"] = {"kind": "site", "site": "s9", "site_url": "u", "name": "Gamma",
                              "folder": "Gamma", "status": "not-accessible",
                              "error_class": "forbidden", "auth": "app"}
        ss.write_manifest(self.dest, st)
        p = self.dest / "_snapshot" / "manifest.csv"
        with p.open(newline="", encoding="utf-8") as f:
            rows = list(csv.reader(f))
        self.assertEqual(",".join(rows[0]), "site,site_url,kind,name,folder,upstream_bytes,"
                         "files_or_items,bytes,attachments,status,error_class,auth,last_attempt")
        self.assertEqual([r[4] for r in rows[1:]], ["Alpha Site/Docs", "Beta Site/Docs", "Gamma"])
        self.assertEqual(rows[3][6], "")
        self.assertEqual(rows[1][8], "")  # a library has no attachments column value
        self.assertFalse(list(p.parent.glob("*.tmp")))

    def test_manifest_list_attachments(self):
        st = self.state([])
        st.rows["list:s1:a"] = row(kind="list", folder="Alpha Site/_lists/A", attachments=True)
        st.rows["list:s1:b"] = row(kind="list", folder="Alpha Site/_lists/B", attachments=False)
        st.rows["list:s1:c"] = row(kind="list", folder="Alpha Site/_lists/C", status="pending")
        ss.write_manifest(self.dest, st)
        with (self.dest / "_snapshot" / "manifest.csv").open(newline="", encoding="utf-8") as f:
            rows = list(csv.DictReader(f))
        self.assertEqual([r["attachments"] for r in rows], ["true", "false", ""])

    def test_readme_incomplete_first_line(self):
        st = self.state([row(), row(), row(status="failed", error_class="net", folder="Alpha Site/Bad")])
        text = self.readme(st)
        self.assertTrue(text.startswith(
            "INCOMPLETE: 1 of 3 items were not copied (see the list below and _snapshot/manifest.csv)."))
        self.assertIn("Alpha Site/Bad — failed — net", text)

    def test_readme_empty_state_is_incomplete(self):
        text = self.readme(self.state([]))
        first = text.split("\r\n", 1)[0]
        self.assertTrue(first.startswith("INCOMPLETE:"))
        self.assertIn("nothing was discovered or copied", first)
        self.assertNotIn("Complete", text)

    def test_readme_complete_app(self):
        text = self.readme(self.state([row()]))
        self.assertTrue(text.startswith("Complete: every site in the tenant, as seen by the backup app."))

    def test_readme_visible_never_says_complete_tenant(self):
        text = self.readme(self.state([row(auth="user")]))
        self.assertIn("Complete for what the account used could see (1 site).", text)
        self.assertNotIn("every site in the tenant", text)

    def test_readme_counts_sites_by_id(self):
        st = self.state([])
        st.rows["lib:s1:d"] = row(site="Alpha Site", site_url="https://t.example/sites/a1", auth="user")
        st.rows["lib:s2:d"] = row(site="Alpha Site", site_url="https://t.example/sites/a2", auth="user")
        st.rows["list:s2:l"] = row(kind="list", site="Alpha Site", site_url="https://t.example/sites/a2", auth="user")
        text = self.readme(st)
        self.assertIn("(2 sites)", text)
        self.assertIn("Sites: 2,", text)

    def test_readme_lists_exclusions(self):
        text = self.readme(self.state([row()]))
        for s in ["Not included:", "older file versions", "site pages as pages",
                  "Teams chat and channel messages", "OneDrives", "list item attachments",
                  "permissions and sharing", "Preservation Hold Library",
                  "full-width look-alikes (：？＊＂＜＞｜＼)", "This drive is not encrypted.",
                  "older versions and the recycle bin"]:
            self.assertIn(s, text)

    def test_readme_crlf(self):
        st = self.state([row()])
        ss.write_readme(self.dest, st)
        raw = (self.dest / "README.txt").read_bytes()
        self.assertIn(b"\r\n", raw)
        self.assertNotIn(b"\n", raw.replace(b"\r\n", b""))


if __name__ == "__main__":
    unittest.main()
