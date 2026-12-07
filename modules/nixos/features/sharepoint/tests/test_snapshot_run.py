import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_snapshot as snap  # noqa: E402
from fakebin import FakeBin  # noqa: E402

FAKE = """#!{py}
import json, os, sys
with open({calls!r}, 'a') as f:
    f.write(json.dumps(sys.argv) + chr(10))
a = sys.argv[1:]
if a[0] == 'copy':
    log = a[a.index('--log-file') + 1]
    body = os.environ.get('FAKE_LOG')
    if body is not None:
        open(log, 'w').write(body)
    sys.exit(int(os.environ.get('FAKE_EXIT', '0')))
if a[0] == 'lsf':
    if os.environ.get('FAKE_LSF_FAIL'):
        sys.exit(1)
    key = 'FAKE_UP' if a[-1].endswith(':') else 'FAKE_LOCAL'
    sys.stdout.write(os.environ.get(key, ''))
"""

SPEC = "acct,drive_id=b!x,drive_type=documentLibrary:"


class SnapshotRunCase(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.tmp = Path(self._t.name)
        self.fb = FakeBin(self.tmp / "fb")
        self.rclone = self.fb.bin_dir / "rclone"
        self.rclone.write_text(FAKE.format(py=sys.executable, calls=str(self.fb.calls_dir / "rclone.jsonl")))
        self.rclone.chmod(0o755)
        self.dir = self.tmp / "Alpha Site" / "Documents"
        self.log = self.tmp / "copy.log"

    def env(self, **kw):
        env = self.fb.env(**kw)
        patcher = mock.patch.dict(os.environ, env, clear=True)
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_copy_args_exact(self):
        self.env()
        snap.copy_library(SPEC, self.dir, self.log)
        argv = self.fb.calls("rclone")[0]
        self.assertEqual(argv[1:], ["copy", SPEC, str(self.dir), *snap.COPY_FLAGS, "--log-file", str(self.log)])
        self.assertNotIn("sync", argv)
        self.assertIn("--ignore-size", snap.COPY_FLAGS)
        self.assertNotIn("--log-file", snap.COPY_FLAGS)
        self.assertIsNone(snap.CURRENT_CHILD)

    def test_copy_parses_stats(self):
        body = json.dumps({"level": "notice", "msg": "x", "stats": {"transfers": 3, "bytes": 1234, "errors": 0}})
        self.env(FAKE_LOG=body + "\n")
        r = snap.copy_library(SPEC, self.dir, self.log)
        self.assertEqual(r, {"exit": 0, "files": 3, "bytes": 1234, "error_class": None, "errors": []})

    def test_copy_signin_class(self):
        body = json.dumps({"level": "error", "msg": "couldn't get token: invalid_grant"})
        self.env(FAKE_LOG=body + "\n", FAKE_EXIT="1")
        r = snap.copy_library(SPEC, self.dir, self.log)
        self.assertEqual(r["exit"], 1)
        self.assertEqual(r["error_class"], "signin")
        self.assertEqual(len(r["errors"]), 1)

    def test_copy_missing_log_and_nonzero_exit(self):
        self.env(FAKE_EXIT="1")
        r = snap.copy_library(SPEC, self.dir, self.log)
        self.assertEqual((r["exit"], r["files"], r["bytes"], r["error_class"]), (1, 0, 0, "other"))

    def test_copy_caps_errors(self):
        body = "\n".join(json.dumps({"level": "error", "msg": f"boom {i}"}) for i in range(30))
        self.env(FAKE_LOG=body + "\ngarbled{\n", FAKE_EXIT="1")
        r = snap.copy_library(SPEC, self.dir, self.log)
        self.assertEqual(len(r["errors"]), 20)

    def test_verify_reports_missing(self):
        self.env(FAKE_UP="a.txt\nsub/b.txt\nc.txt\n", FAKE_LOCAL="a.txt\n")
        self.assertEqual(snap.verify_library(SPEC, self.dir), ["c.txt", "sub/b.txt"])
        up, local = self.fb.calls("rclone")
        self.assertIn("--onedrive-expose-onenote-files", up)
        self.assertEqual(local[local.index("--local-encoding") + 1], snap.LOCAL_ENCODING)

    def test_verify_caps_and_failure(self):
        self.env(FAKE_UP="".join(f"f{i:02d}\n" for i in range(30)))
        self.assertEqual(len(snap.verify_library(SPEC, self.dir)), 20)
        self.env(FAKE_LSF_FAIL="1")
        with self.assertRaises(RuntimeError):
            snap.verify_library(SPEC, self.dir)

    def test_remote_spec(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            self.assertEqual(snap.remote_spec("user", "b!x"), SPEC.replace("acct", "sharepoint-account"))
            self.assertEqual(snap.remote_spec("app", "b!x"), SPEC.replace("acct", "sharepoint-app"))
        with mock.patch.dict(os.environ, {"SHAREPOINT_ACCOUNT_REMOTE": "me", "SHAREPOINT_APP_REMOTE": "ap"}):
            self.assertTrue(snap.remote_spec("user", "d").startswith("me,drive_id=d,"))
            self.assertTrue(snap.remote_spec("app", "d").startswith("ap,drive_id=d,"))



def _site(i, name, parent=None, drives=(), lists=(), access="ok", lists_access="ok"):
    return {"id": i, "name": name, "web_url": f"https://t/{i}", "parent_id": parent, "access": access,
            "lists_access": lists_access,
            "drives": [{"id": d, "name": n, "web_url": "u", "bytes": b} for d, n, b in drives],
            "lists": [{"id": d, "name": n, "web_url": "u"} for d, n in lists]}


class PlanTests(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.dest = Path(self._t.name)
        self.free = 10**12

    def plan(self, sites, only=None):
        usage = mock.Mock(free=self.free)
        with mock.patch.object(snap.discover, "discover", return_value=sites), \
                mock.patch.object(snap.shutil, "disk_usage", return_value=usage):
            return snap.plan(self.dest, "user", None, only)

    def state(self):
        import sp_snapshot_state as st
        return st.State.load(self.dest)

    def sites(self):
        return [_site("A", "Alpha Site", drives=[("D1", "Documents", 100)], lists=[("L1", "Tasks")]),
                _site("S", "Sub", parent="A", drives=[("D2", "Documents", 50)]),
                _site("B", "Beta Site", access="not-accessible", lists_access="not-accessible")]

    def test_plan_writes_plan_and_rows(self):
        out = self.plan(self.sites())
        self.assertEqual((out["sites"], out["libraries"], out["lists"], out["upper_bound_bytes"], out["fits"]),
                         (3, 2, 1, 150, True))
        self.assertEqual(json.loads((self.dest / "_snapshot" / "plan.json").read_text()), out)
        rows = self.state().rows
        self.assertEqual(rows["lib:A:D1"]["folder"], "Alpha Site/Documents")
        self.assertEqual(rows["lib:S:D2"]["folder"], "Alpha Site/_subsites/Sub/Documents")
        self.assertEqual(rows["list:A:L1"]["folder"], "Alpha Site/_lists/Tasks")
        self.assertEqual((rows["lib:A:D1"]["status"], rows["lib:A:D1"]["site"], rows["lib:A:D1"]["upstream_bytes"],
                          rows["lib:A:D1"]["kind"]), ("pending", "Alpha Site", 100, "library"))
        self.assertEqual((rows["site:B"]["kind"], rows["site:B"]["status"], rows["site:B"]["folder"]),
                         ("site", "not-accessible", "Beta Site"))
        self.assertNotIn("lists:B", rows)
        self.assertEqual(self.state().started, "")

    def test_plan_children_before_parents_in_discovery(self):
        out = self.plan(list(reversed(self.sites())))
        self.assertEqual(self.state().rows["lib:S:D2"]["folder"], "Alpha Site/_subsites/Sub/Documents")
        self.assertEqual(out["sites"], 3)

    def test_plan_only_filter(self):
        out = self.plan(self.sites(), only="alpha")
        self.assertEqual((out["sites"], out["libraries"], out["upper_bound_bytes"]), (2, 2, 150))
        self.assertNotIn("site:B", self.state().rows)
        out = self.plan(self.sites(), only="beta")
        self.assertEqual((out["sites"], out["libraries"]), (1, 0))

    def test_plan_fits_false(self):
        self.free = 10
        self.assertFalse(self.plan(self.sites())["fits"])

    def test_plan_fits_counts_done_bytes(self):
        self.plan(self.sites())
        st = self.state()
        st.rows["lib:A:D1"].update(status="done", bytes=100)
        st.save()
        self.free = 60
        out = self.plan(self.sites())
        self.assertEqual((out["already_copied_bytes"], out["fits"]), (100, True))

    def test_plan_preserves_folders_on_rerun(self):
        first = [_site("A", "Same", drives=[("D1", "Documents", 1)]), _site("B", "same", drives=[("D1", "Documents", 1)])]
        self.plan(first)
        before = {k: r["folder"] for k, r in self.state().rows.items()}
        self.assertEqual(len(set(before.values())), 2)
        self.plan([_site("0", "Aaa", drives=[("D1", "Documents", 1)])] + first)
        rows = self.state().rows
        self.assertEqual({k: rows[k]["folder"] for k in before}, before)
        self.assertEqual(rows["lib:0:D1"]["folder"], "Aaa/Documents")

    def test_plan_keeps_status_and_clears_stale_access_rows(self):
        self.plan(self.sites())
        st = self.state()
        st.rows["lib:A:D1"]["status"] = "failed"
        st.rows["lists:A"] = {"status": "not-accessible", "kind": "list"}
        st.save()
        fixed = self.sites()
        fixed[2] = _site("B", "Beta Site", drives=[("D3", "Docs", 5)])
        self.plan(fixed)
        rows = self.state().rows
        self.assertNotIn("site:B", rows)
        self.assertNotIn("lists:A", rows)
        self.assertEqual(rows["lib:A:D1"]["status"], "failed")
        self.assertEqual(rows["lib:B:D3"]["folder"], "Beta Site/Docs")

    def test_plan_lists_not_accessible_row(self):
        self.plan([_site("A", "Alpha Site", lists_access="not-accessible")])
        row = self.state().rows["lists:A"]
        self.assertEqual((row["kind"], row["name"], row["status"], row["folder"], row["site"]),
                         ("list", "(lists)", "not-accessible", "Alpha Site/_lists", "Alpha Site"))

    def test_plan_stale_rows_outside_only_untouched(self):
        self.plan(self.sites())
        self.plan([_site("B", "Beta Site", drives=[("D3", "Docs", 5)])], only="alpha")
        self.assertIn("site:B", self.state().rows)


if __name__ == "__main__":
    unittest.main()
