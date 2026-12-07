import contextlib
import errno
import fcntl
import io
import json
import os
import signal
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_graph  # noqa: E402
import sp_snapshot as snap  # noqa: E402
import sp_snapshot_state as st  # noqa: E402
from fakebin import FakeBin  # noqa: E402
from fakegraph import FakeGraph  # noqa: E402

FAKE = """#!{py}
import json, os, sys
with open({calls!r}, 'a') as f:
    f.write(json.dumps(sys.argv) + chr(10))
a = sys.argv[1:]
if a[0] == 'copy':
    log = a[a.index('--log-file') + 1]
    did = a[1].split('drive_id=')[1].split(',')[0] if 'drive_id=' in a[1] else ''
    body = os.environ.get('FAKE_LOG_' + did, os.environ.get('FAKE_LOG'))
    if body is not None:
        open(log, 'w').write(body)
    sys.exit(int(os.environ.get('FAKE_EXIT_' + did, os.environ.get('FAKE_EXIT', '0'))))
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

    def test_progress_line(self):
        stat = lambda **k: {"level": "notice", "msg": "x", "stats": k}  # noqa: E731
        self.assertIsNone(snap.progress_line([{"level": "error", "msg": "x"}]))
        self.assertEqual(snap.progress_line([stat(transfers=1, bytes=0),
                                             stat(transfers=12, bytes=3 * 2**20, totalBytes=10 * 2**20)]),
                         "12 files, 3.0 MiB of 10.0 MiB so far")
        self.assertEqual(snap.progress_line([stat(transfers=2, bytes=2**20, totalBytes=2**20)]),
                         "2 files, 1.0 MiB so far")

    def test_copy_prints_progress_while_waiting(self):
        import subprocess
        stats = {"level": "notice", "msg": "x", "stats": {"transfers": 5, "bytes": 2**20}}
        self.log.write_text(json.dumps(stats) + "\n")
        child = mock.Mock()
        child.wait.side_effect = [subprocess.TimeoutExpired("rclone", 60), subprocess.TimeoutExpired("rclone", 60), 0]
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            r = snap.copy_library(SPEC, self.dir, self.log, popen=lambda *a, **k: child)
        self.assertEqual(out.getvalue(), "    5 files, 1.0 MiB so far\n")  # unchanged stats print once
        self.assertEqual(r["exit"], 0)
        child.wait.assert_called_with(timeout=snap.PROGRESS_EVERY)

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



def _site(i, name, parent=None, drives=(), lists=(), access="ok", lists_access="ok", subsites_access="ok",
          error_class=None):
    return {"id": i, "name": name, "web_url": f"https://t/{i}", "parent_id": parent, "access": access,
            "lists_access": lists_access, "subsites_access": subsites_access, "error_class": error_class,
            "drives": [{"id": d, "name": n, "web_url": "u", "bytes": b} for d, n, b in drives],
            "lists": [{"id": d, "name": n, "web_url": "u"} for d, n in lists]}


class PlanTests(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.dest = Path(self._t.name)
        self.free = 10**12

    def plan(self, sites, only=None, auth="user"):
        usage = mock.Mock(free=self.free)
        with mock.patch.object(snap.discover, "discover", return_value=sites), \
                mock.patch.object(snap.shutil, "disk_usage", return_value=usage):
            return snap.plan(self.dest, auth, None, only)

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
                         (3, 2, 1, 100, True))
        self.assertEqual(json.loads((self.dest / "_snapshot" / "plan.json").read_text()), out)
        rows = self.state().rows
        self.assertEqual(rows["lib:A:D1"]["folder"], "Alpha Site/Documents")
        self.assertEqual(rows["lib:S:D2"]["folder"], "Alpha Site/_subsites/Sub/Documents")
        self.assertEqual(rows["list:A:L1"]["folder"], "Alpha Site/_lists/Tasks")
        self.assertEqual((rows["lib:A:D1"]["status"], rows["lib:A:D1"]["site"], rows["lib:A:D1"]["upstream_bytes"],
                          rows["lib:A:D1"]["kind"]), ("pending", "Alpha Site", None, "library"))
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
        self.assertEqual((out["sites"], out["libraries"], out["upper_bound_bytes"]), (2, 2, 100))
        rows = self.state().rows  # every discovered site is planned; `only` limits counts and runs
        self.assertEqual(rows["site:B"]["status"], "not-accessible")
        self.assertEqual(rows["lib:A:D1"]["status"], "pending")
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

    def test_plan_bound_counts_a_site_once(self):
        # quota.used is the site's storage: the same on every library of the site
        out = self.plan([_site("A", "Alpha Site", drives=[("D1", "Documents", 100), ("D2", "Wiki", 100)])])
        self.assertEqual(out["upper_bound_bytes"], 100)

    def test_plan_bound_subsite_shares_its_collection(self):
        out = self.plan([_site("A", "Alpha Site", drives=[("D1", "Documents", 100)]),
                         _site("S", "Sub", parent="A", drives=[("D2", "Documents", 100)]),
                         _site("T", "Subsub", parent="S", drives=[("D3", "Documents", 100)]),
                         _site("B", "Beta Site", drives=[("D4", "Documents", 30)])])
        self.assertEqual(out["upper_bound_bytes"], 130)
        self.assertEqual(out["site_collections"], [
            {"root": "A", "folder": "Alpha Site", "upper_bound_bytes": 100, "copied_bytes": 0},
            {"root": "B", "folder": "Beta Site", "upper_bound_bytes": 30, "copied_bytes": 0}])

    def test_plan_fits_per_collection(self):
        self.plan([_site("A", "Alpha Site", drives=[("D1", "Documents", 100)]),
                   _site("B", "Beta Site", drives=[("D2", "Documents", 100)])])
        st = self.state()
        st.rows["lib:A:D1"].update(status="done", bytes=150)  # more than A's bound: no credit for B
        st.save()
        self.free = 60
        out = self.plan([_site("A", "Alpha Site", drives=[("D1", "Documents", 100)]),
                         _site("B", "Beta Site", drives=[("D2", "Documents", 100)])])
        self.assertEqual((out["already_copied_bytes"], out["to_copy_bytes"], out["fits"]), (150, 100, False))

    def test_plan_reserved_folder_names(self):
        self.plan([_site("A", "_snapshot", drives=[("D1", "_lists", 1)]), _site("B", "README.txt")])
        folders = self.state().folders
        self.assertEqual((folders["site:A"], folders["lib:A:D1"], folders["site:B"]),
                         ("_snapshot (2)", "_snapshot (2)/_lists (2)", "README.txt (2)"))

    def test_log_names_stay_short_and_unique(self):
        folder = "Ä" * 150 + "/" + "B" * 150
        a, b = snap._log_name("lib:A:D1", folder), snap._log_name("lib:A:D2", folder)
        self.assertNotEqual(a, b)
        for n in (a, b):
            self.assertLessEqual(len(n.encode()), 210)
            self.assertTrue(n.endswith(".jsonl"))
            n.encode().decode()  # whole characters only
        self.assertEqual(snap._log_name("lib:A:D1", "Alpha Site/Documents"), "Alpha Site--Documents.jsonl")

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

    def test_plan_drops_marker_of_site_no_longer_listed(self):
        self.plan(self.sites())
        self.assertEqual(self.state().rows["site:B"]["status"], "not-accessible")
        self.plan(self.sites()[:2])  # e.g. a Loop workspace, now filtered out by discovery
        rows = self.state().rows
        self.assertNotIn("site:B", rows)
        self.assertIn("lib:A:D1", rows)

    def test_gib_small_sizes_in_mib(self):
        self.assertEqual(snap._gib(30964436), "29.5 MiB")
        self.assertEqual(snap._gib(3 * 2**30), "3.0 GiB")

    def test_plan_lists_not_accessible_row(self):
        self.plan([_site("A", "Alpha Site", lists_access="not-accessible")])
        row = self.state().rows["lists:A"]
        self.assertEqual((row["kind"], row["name"], row["status"], row["folder"], row["site"]),
                         ("list", "(lists)", "not-accessible", "Alpha Site/_lists", "Alpha Site"))

    def test_plan_failed_site_row_until_it_discovers(self):
        self.plan(self.sites())
        st = self.state()
        st.rows["lib:B:D3"] = {"status": "done", "folder": "Beta Site/Docs", "kind": "library"}
        st.save()
        failing = self.sites()
        failing[2] = _site("B", "Beta Site", access="failed", error_class="network")
        self.plan(failing)
        rows = self.state().rows
        self.assertEqual((rows["site:B"]["kind"], rows["site:B"]["status"], rows["site:B"]["error_class"],
                          rows["site:B"]["folder"]), ("site", "failed", "network", "Beta Site"))
        self.assertEqual(rows["lib:B:D3"]["status"], "done")
        fixed = self.sites()
        fixed[2] = _site("B", "Beta Site", drives=[("D3", "Docs", 5)])
        self.plan(fixed)
        self.assertNotIn("site:B", self.state().rows)

    def test_plan_subsites_marker_under_app(self):
        denied = [_site("A", "Alpha Site", drives=[("D1", "Documents", 1)], subsites_access="not-accessible")]
        self.plan(denied, auth="user")
        self.assertNotIn("subsites:A", self.state().rows)
        self.plan(denied, auth="app")
        row = self.state().rows["subsites:A"]
        self.assertEqual((row["kind"], row["status"], row["folder"]), ("site", "not-accessible", "Alpha Site/_subsites"))
        self.plan([_site("A", "Alpha Site", drives=[("D1", "Documents", 1)])], auth="app")
        self.assertNotIn("subsites:A", self.state().rows)

    def test_plan_stale_markers_cleaned_outside_only(self):
        self.plan(self.sites())
        out = self.plan([_site("B", "Beta Site", drives=[("D3", "Docs", 5)])], only="alpha")
        rows = self.state().rows
        self.assertNotIn("site:B", rows)
        self.assertEqual((rows["lib:B:D3"]["status"], rows["lib:B:D3"]["folder"]), ("pending", "Beta Site/Docs"))
        self.assertEqual((out["sites"], out["libraries"]), (0, 0))


ITEMS = "/sites/A/lists/L1/items?$expand=fields"
SIGNIN_LOG = json.dumps({"level": "error", "msg": "couldn't get token: invalid_grant"}) + "\n"


class StubGraph:
    """Graph.get stand-in for export_list: canned (status, headers, body) per path."""

    def __init__(self, routes=None):
        self.kind = "read"
        self.routes = routes if routes is not None else {
            ITEMS: (200, {}, {"value": [{"id": "1", "fields": {"Title": "One"}}]})}

    def get(self, path):
        r = self.routes.get(path, (404, {}, {"error": {"code": "itemNotFound"}}))
        if isinstance(r, Exception):
            raise r
        return r


class RunTests(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.tmp = Path(self._t.name)
        self.dest = self.tmp / "drive"
        self.dest.mkdir()
        self.fb = FakeBin(self.tmp / "fb")
        rclone = self.fb.bin_dir / "rclone"
        rclone.write_text(FAKE.format(py=sys.executable, calls=str(self.fb.calls_dir / "rclone.jsonl")))
        rclone.chmod(0o755)
        self.env()
        self.enterContext(mock.patch.object(snap.discover, "_sleep"))  # retries never wait in tests
        self.sites = [_site("A", "Alpha Site", drives=[("D1", "Documents", 100), ("D2", "Wiki", 50)],
                            lists=[("L1", "Tasks")])]
        self.g = StubGraph()

    def env(self, **kw):
        self.enterContext(mock.patch.dict(os.environ, self.fb.env(SHAREPOINT_ACCOUNT_REMOTE="acct", **kw),
                                          clear=True))

    def run_snap(self, auth="user", only=None, force_space=False, allow_not_mount=True, discover=None):
        out = io.StringIO()
        disc = mock.patch.object(snap.discover, "discover",
                                 **({"side_effect": discover} if discover else {"return_value": self.sites}))
        with disc, contextlib.redirect_stdout(out):
            code = snap.run(self.dest, auth, only, force_space, allow_not_mount, g=self.g)
        self.out = out.getvalue()
        return code

    def copies(self):
        return [c for c in self.fb.calls("rclone") if c[1] == "copy"]

    def rows(self):
        return st.State.load(self.dest).rows

    def readme(self):
        return (self.dest / "README.txt").read_text(encoding="utf-8")

    def test_run_happy_path(self):
        self.assertEqual(self.run_snap(), 0)
        rows = self.rows()
        self.assertEqual({k: r["status"] for k, r in rows.items()},
                         {"lib:A:D1": "done", "lib:A:D2": "done", "list:A:L1": "done"})
        self.assertEqual(len(self.copies()), 2)
        self.assertTrue(self.readme().startswith("Complete for what the account used could see"))
        lst = rows["list:A:L1"]
        self.assertEqual((lst["files"], lst["attachments"], lst["auth"]), (1, False, "user"))
        self.assertTrue((self.dest / "Alpha Site" / "_lists" / "Tasks.json").exists())
        self.assertTrue((self.dest / "Alpha Site" / "Wiki").is_dir())
        log = self.copies()[0][self.copies()[0].index("--log-file") + 1]
        self.assertEqual(log, str(self.dest / "_snapshot" / "logs" / "Alpha Site--Documents.jsonl"))
        state = st.State.load(self.dest)
        self.assertTrue(state.started)
        self.assertEqual([(r["auth"], r["exit"]) for r in state.runs], [("user", 0)])
        self.assertTrue((self.dest / "_snapshot" / "manifest.csv").exists())
        self.assertIn("Alpha Site/Documents", self.out)

    def test_run_done_counts_the_local_copy(self):
        target = self.dest / "Alpha Site" / "Documents"
        (target / "sub").mkdir(parents=True)
        (target / "a.txt").write_bytes(b"abc")  # copied by an earlier, interrupted attempt
        (target / "sub" / "b.txt").write_bytes(b"defg")
        (target / "c.txt.1a2b.partial").write_bytes(b"x" * 50)
        body = json.dumps({"level": "notice", "msg": "x", "stats": {"transfers": 0, "bytes": 0, "errors": 0}})
        self.env(FAKE_LOG_D1=body + "\n")
        self.assertEqual(self.run_snap(), 0)
        row = self.rows()["lib:A:D1"]
        self.assertEqual((row["files"], row["bytes"]), (2, 7))

    def test_run_starts_each_attempt_with_a_fresh_log(self):
        logs = self.dest / "_snapshot" / "logs"
        logs.mkdir(parents=True)
        (logs / "Alpha Site--Documents.jsonl").write_text(SIGNIN_LOG)  # left over from a failed attempt
        self.assertEqual(self.run_snap(), 0)
        self.assertEqual(self.rows()["lib:A:D1"]["status"], "done")

    def test_run_resume_skips_done(self):
        self.assertEqual(self.run_snap(), 0)
        self.assertTrue(self.out.splitlines()[-1].startswith("Exit 0"), self.out)
        n = len(self.copies())
        self.assertEqual(self.run_snap(), 0)
        self.assertEqual(len(self.copies()), n)
        self.assertIn("Nothing to copy: 3 rows done, 0 not selected.", self.out)
        last = self.out.splitlines()[-1]
        self.assertTrue(last.startswith("Exit 0"), last)
        self.assertIn("3 done", last)
        self.assertEqual(len(st.State.load(self.dest).runs), 2)

    def test_run_app_reruns_user_done(self):
        self.assertEqual(self.run_snap(), 0)
        self.assertEqual(self.run_snap(auth="app"), 0)
        app = [c for c in self.copies() if c[2].startswith("sharepoint-app,")]
        self.assertEqual(len(app), 2)
        self.assertTrue(all(r["auth"] == "app" for r in self.rows().values()))
        self.assertTrue(self.readme().startswith("Complete: every site"))
        self.assertEqual(self.run_snap(auth="app"), 0)
        self.assertEqual(len(self.copies()), 4)

    def test_run_signin_stops(self):
        self.env(FAKE_LOG_D1=SIGNIN_LOG, FAKE_EXIT_D1="1")
        self.assertEqual(self.run_snap(), 6)
        rows = self.rows()
        self.assertEqual((rows["lib:A:D1"]["status"], rows["lib:A:D1"]["error_class"]), ("failed", "signin"))
        self.assertEqual(rows["lib:A:D2"]["status"], "pending")
        self.assertEqual(rows["list:A:L1"]["status"], "pending")
        self.assertEqual(len(self.copies()), 1)
        self.assertTrue(self.readme().startswith("INCOMPLETE"))
        self.assertTrue((self.dest / "_snapshot" / "manifest.csv").exists())
        self.assertIn("sharepoint login", self.out)
        self.assertEqual(st.State.load(self.dest).runs[-1]["exit"], 6)

    def test_run_disk_full_stops(self):
        self.env(FAKE_LOG_D1=json.dumps({"level": "error", "msg": "Failed to copy: write /d/x.partial: "
                                         "no space left on device"}) + "\n", FAKE_EXIT_D1="1")
        self.assertEqual(self.run_snap(), 3)
        rows = self.rows()
        self.assertEqual((rows["lib:A:D1"]["status"], rows["lib:A:D1"]["error_class"]), ("failed", "space"))
        self.assertEqual(rows["lib:A:D2"]["status"], "pending")
        self.assertEqual(len(self.copies()), 1)
        self.assertTrue((self.dest / "_snapshot" / "manifest.csv").exists())
        self.assertTrue(self.readme().startswith("INCOMPLETE"))
        self.assertIn("full", self.out)
        self.assertTrue(self.out.splitlines()[-1].startswith("Exit 3"))

    def test_run_disk_full_on_list_export(self):
        self.sites[0]["drives"] = []
        boom = OSError(errno.ENOSPC, "No space left on device")
        with mock.patch.object(snap.discover, "export_list", side_effect=boom):
            self.assertEqual(self.run_snap(), 3)
        row = self.rows()["list:A:L1"]
        self.assertEqual((row["status"], row["error_class"]), ("failed", "space"))

    def test_run_dest_gone(self):
        self.env(FAKE_EXIT_D1="1")
        mounted = lambda p: not self.copies()  # noqa: E731 - the drive vanishes during the first copy
        with mock.patch("os.path.ismount", side_effect=mounted):
            self.assertEqual(self.run_snap(allow_not_mount=False), 4)
        rows = self.rows()
        self.assertEqual(rows["lib:A:D1"]["status"], "copying")
        self.assertEqual(rows["lib:A:D2"]["status"], "pending")
        self.assertEqual(len(self.copies()), 1)
        self.assertNotIn("Traceback", self.out)

    def test_run_dest_oserror_eio(self):
        def boom(*a, **kw):
            raise OSError(errno.EIO, "Input/output error", str(self.dest / "Alpha Site" / "Documents"))
        with mock.patch.object(snap, "copy_library", side_effect=boom):
            self.assertEqual(self.run_snap(), 4)
        self.assertEqual(self.rows()["lib:A:D1"]["status"], "copying")

    def test_run_not_a_mount_point(self):
        with mock.patch("os.path.ismount", return_value=False):
            self.assertEqual(self.run_snap(allow_not_mount=False), 4)
        self.assertFalse((self.dest / "_snapshot").exists())
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(snap.run(self.tmp / "nope", "user", None, False, True, g=self.g), 4)

    def test_run_already_running(self):
        self.assertEqual(self.run_snap(), 0)
        state = self.dest / "_snapshot" / "state.json"
        before = (state.stat().st_mtime_ns, state.read_bytes(), (self.dest / "README.txt").read_bytes())
        with open(self.dest / "_snapshot" / "lock", "a+") as held:
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
            held.write("pid 4242 started 2026-12-07T00:00:00+00:00\n")
            held.flush()
            self.assertEqual(self.run_snap(), 5)
        self.assertEqual((state.stat().st_mtime_ns, state.read_bytes(), (self.dest / "README.txt").read_bytes()),
                         before)
        self.assertIn("4242", self.out)
        self.assertEqual(len(self.copies()), 2)

    def test_run_refuses_when_not_fitting(self):
        with mock.patch.object(snap.shutil, "disk_usage", return_value=mock.Mock(free=10)):
            self.assertEqual(self.run_snap(), 3)
        self.assertEqual(self.copies(), [])
        with mock.patch.object(snap.shutil, "disk_usage", return_value=mock.Mock(free=10)):
            self.assertEqual(self.run_snap(force_space=True), 0)
        self.assertEqual(len(self.copies()), 2)

    def test_run_verify_missing_marks_failed(self):
        self.env(FAKE_UP="a.txt\nb.txt\n", FAKE_LOCAL="a.txt\n")
        self.assertEqual(self.run_snap(), 1)
        row = self.rows()["lib:A:D1"]
        self.assertEqual((row["status"], row["error_class"]), ("failed", "missing"))
        self.assertIn("b.txt", " ".join(row["errors"]))
        self.assertEqual(self.rows()["list:A:L1"]["status"], "done")
        self.assertTrue(self.readme().startswith("INCOMPLETE"))

    def test_run_copy_errors_fail_and_continue(self):
        self.env(FAKE_LOG_D1="".join(json.dumps({"level": "error", "msg": f"boom {i}"}) + "\n" for i in range(30)),
                 FAKE_EXIT_D1="1")
        self.assertEqual(self.run_snap(), 1)
        rows = self.rows()
        self.assertEqual((rows["lib:A:D1"]["status"], rows["lib:A:D1"]["error_class"]), ("failed", "other"))
        self.assertEqual(len(rows["lib:A:D1"]["errors"]), 20)
        self.assertEqual(rows["lib:A:D2"]["status"], "done")

    def test_run_library_access_denied(self):
        self.env(FAKE_LOG_D1=json.dumps({"level": "error", "msg": "couldn't list files: accessDenied: 403 Forbidden"})
                 + "\n", FAKE_EXIT_D1="1")
        self.assertEqual(self.run_snap(), 1)
        rows = self.rows()
        self.assertEqual(rows["lib:A:D1"]["status"], "not-accessible")
        self.assertEqual(rows["lib:A:D2"]["status"], "done")

    def test_run_graph_error_in_plan(self):
        self.assertEqual(self.run_snap(), 0)
        before = self.rows()
        self.assertEqual(self.run_snap(discover=sp_graph.GraphError("GET /sites: no such host")), 1)
        self.assertEqual(self.rows(), before)
        self.assertEqual(st.State.load(self.dest).runs[-1]["exit"], 1)
        self.assertTrue((self.dest / "_snapshot" / "manifest.csv").exists())

    def test_run_signin_in_plan(self):
        self.assertEqual(self.run_snap(discover=sp_graph.SignInError("read")), 6)
        self.assertIn("sharepoint login", self.out)
        self.assertTrue(self.readme().startswith("INCOMPLETE"))

    def test_run_list_403_not_accessible(self):
        self.g = StubGraph({ITEMS: (403, {}, {"error": {"code": "accessDenied"}})})
        self.assertEqual(self.run_snap(), 1)
        self.assertEqual(self.rows()["list:A:L1"]["status"], "not-accessible")

    def test_run_list_network_error_fails_row(self):
        self.g = StubGraph({ITEMS: sp_graph.GraphError("GET items: no such host")})
        self.assertEqual(self.run_snap(), 1)
        row = self.rows()["list:A:L1"]
        self.assertEqual((row["status"], row["error_class"]), ("failed", "network"))
        self.assertEqual(self.rows()["lib:A:D1"]["status"], "done")

    def test_run_list_signin_stops(self):
        self.g = StubGraph({ITEMS: sp_graph.SignInError("read")})
        self.sites[0]["drives"] = []
        self.assertEqual(self.run_snap(), 6)
        row = self.rows()["list:A:L1"]
        self.assertEqual((row["status"], row["error_class"]), ("failed", "signin"))

    def test_run_renews_expired_user_token(self):
        fg = self.enterContext(FakeGraph())
        self.env(SHAREPOINT_GRAPH_URL=fg.url)
        fg.route_seq("GET", ITEMS, [(401, {}), (200, {"value": [{"id": "1", "fields": {"Title": "One"}}]})])
        self.sites[0]["drives"] = []
        self.g = sp_graph.Graph("read")
        with mock.patch.object(sp_graph, "token", side_effect=["T1", "T2"]):
            self.assertEqual(self.run_snap(), 0)
        self.assertEqual(self.rows()["list:A:L1"]["status"], "done")
        self.assertEqual([c[2]["Authorization"] for c in fg.calls], ["Bearer T1", "Bearer T2"])

    def test_run_only_first_run_is_incomplete(self):
        self.sites.append(_site("B", "Beta Site", drives=[("D3", "Documents", 5)]))
        self.assertEqual(self.run_snap(only="beta"), 1)
        self.assertEqual([c[2] for c in self.copies()], ["acct,drive_id=D3,drive_type=documentLibrary:"])
        rows = self.rows()
        self.assertEqual(rows["lib:B:D3"]["status"], "done")
        self.assertEqual({rows[k]["status"] for k in ("lib:A:D1", "lib:A:D2", "list:A:L1")}, {"pending"})
        self.assertTrue(self.readme().startswith("INCOMPLETE"))

    def test_run_second_signal_while_stopping(self):
        child = mock.Mock()
        child.wait.side_effect = lambda **kw: signal.getsignal(signal.SIGINT)(signal.SIGINT, None)

        def copy(*a, **kw):
            snap.CURRENT_CHILD = child
            signal.getsignal(signal.SIGTERM)(signal.SIGTERM, None)

        with mock.patch.object(snap, "copy_library", side_effect=copy):
            self.assertEqual(self.run_snap(), 143)
        snap.CURRENT_CHILD = None
        child.terminate.assert_called_once()
        self.assertEqual(st.State.load(self.dest).runs[-1]["exit"], 143)

    def test_run_oserror_on_sibling_path_is_not_drive_gone(self):
        sibling = self.dest.parent / (self.dest.name + "-old") / "x"

        def boom(*a, **kw):
            raise FileNotFoundError(errno.ENOENT, "No such file or directory", str(sibling))

        with mock.patch.object(snap, "copy_library", side_effect=boom), self.assertRaises(FileNotFoundError):
            self.run_snap()

    def test_run_sigterm_leaves_row_copying(self):
        child = mock.Mock()
        before = signal.getsignal(signal.SIGTERM)

        def copy(*a, **kw):
            snap.CURRENT_CHILD = child
            signal.getsignal(signal.SIGTERM)(signal.SIGTERM, None)

        with mock.patch.object(snap, "copy_library", side_effect=copy):
            self.assertEqual(self.run_snap(), 143)
        child.terminate.assert_called_once()
        child.wait.assert_called()
        self.assertEqual(self.rows()["lib:A:D1"]["status"], "copying")
        self.assertEqual(self.rows()["lib:A:D2"]["status"], "pending")
        self.assertTrue((self.dest / "_snapshot" / "manifest.csv").exists())
        self.assertEqual(signal.getsignal(signal.SIGTERM), before)
        snap.CURRENT_CHILD = None

    def test_run_sigint_exit_130(self):
        def copy(*a, **kw):
            signal.getsignal(signal.SIGINT)(signal.SIGINT, None)

        with mock.patch.object(snap, "copy_library", side_effect=copy):
            self.assertEqual(self.run_snap(), 130)
        self.assertEqual(st.State.load(self.dest).runs[-1]["exit"], 130)


class SnapshotCliCase(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.tmp = Path(self._t.name)
        self.fb = FakeBin(self.tmp / "fb")
        self.dest = self.tmp / "drive"
        self.dest.mkdir()
        self.fb.add("systemd-run")
        self.env_patch = mock.patch.dict(os.environ, self.fb.env(SHAREPOINT_ACCOUNT_REMOTE="acct"), clear=True)
        self.env_patch.start()
        self.addCleanup(self.env_patch.stop)

    def cli(self, *argv):
        import sharepoint_core as core
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = core.main(list(argv))
        return code, out.getvalue(), err.getvalue()

    def test_cli_detaches_via_systemd_run(self):
        self.fb.add("systemctl", stdout="inactive\n", exit=3)
        code, out, _ = self.cli("snapshot", str(self.dest), "--allow-not-mount", "--only", "Alpha")
        self.assertEqual(code, 0)
        argv = self.fb.calls("systemd-run")[0][1:]
        self.assertEqual(argv[:3], ["--user", "--unit", "sharepoint-snapshot"])
        self.assertEqual(argv[-1], "--foreground")
        self.assertIn("--property=KillMode=mixed", argv)
        self.assertIn("--setenv=SHAREPOINT_ACCOUNT_REMOTE=acct", argv)
        self.assertTrue(any(a.startswith("--setenv=PATH=") for a in argv))
        i = argv.index("snapshot")
        self.assertEqual(argv[i + 1], str(self.dest))
        self.assertIn("--allow-not-mount", argv)
        self.assertEqual(argv[argv.index("--only") + 1], "Alpha")
        self.assertIn("snapshot-status", out)
        self.assertIn("journalctl --user -u sharepoint-snapshot -f", out)

    def test_cli_refuses_when_unit_active(self):
        self.fb.add("systemctl", stdout="active\n")
        code, out, _ = self.cli("snapshot", str(self.dest), "--allow-not-mount")
        self.assertEqual(code, 5)
        self.assertEqual(self.fb.calls("systemd-run"), [])

    def test_cli_foreground_runs(self):
        with mock.patch.object(snap, "run", return_value=1) as run:
            code, _, _ = self.cli("snapshot", str(self.dest), "--foreground", "--allow-not-mount", "--auth", "app")
        self.assertEqual(code, 1)
        self.assertEqual(run.call_args.args[:5], (str(self.dest), "app", None, False, True))
        self.assertEqual(self.fb.calls("systemd-run"), [])

    def test_cli_foreground_oserror_one_line(self):
        with mock.patch.object(snap, "run", side_effect=OSError(errno.ENOSPC, "No space left on device")):
            code, _, err = self.cli("snapshot", str(self.dest), "--foreground", "--allow-not-mount")
        self.assertEqual(code, 1)
        self.assertEqual(len(err.strip().splitlines()), 1)
        self.assertNotIn("Traceback", err)

    def test_cli_plan_output_and_exit(self):
        out = {"sites": 3, "libraries": 5, "lists": 7, "upper_bound_bytes": 3 * 2**30,
               "already_copied_bytes": 0, "to_copy_bytes": 3 * 2**30, "free_bytes": 10 * 2**30, "fits": True}
        with mock.patch.object(snap.discover, "graph_for", return_value=object()), \
                mock.patch.object(snap, "plan", return_value=out):
            code, text, _ = self.cli("snapshot", str(self.dest), "--plan", "--allow-not-mount")
            self.assertEqual(code, 0)
            for word in ("3 sites", "5 libraries", "7 lists", "3.0 GiB", "10.0 GiB", "fits"):
                self.assertIn(word, text)
            out.update(fits=False, free_bytes=2**30)
            code, text, _ = self.cli("snapshot", str(self.dest), "--plan", "--allow-not-mount")
            self.assertEqual(code, 3)
            self.assertIn("does not fit", text)
        self.assertEqual(self.fb.calls("systemd-run"), [])

    def hold_lock(self):
        (self.dest / "_snapshot").mkdir(exist_ok=True)
        held = open(self.dest / "_snapshot" / "lock", "a+")
        self.addCleanup(held.close)
        fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
        held.write("pid 4242 started 2026-12-07T00:00:00+00:00\n")
        held.flush()

    def test_cli_plan_refuses_while_running(self):
        self.hold_lock()
        with mock.patch.object(snap.discover, "graph_for", return_value=object()), \
                mock.patch.object(snap, "plan") as plan:
            code, out, _ = self.cli("snapshot", str(self.dest), "--plan", "--allow-not-mount")
        self.assertEqual(code, 5)
        plan.assert_not_called()
        self.assertIn("4242", out)

    def test_cli_detach_refuses_while_foreground_runs(self):
        self.fb.add("systemctl", stdout="inactive\n", exit=3)
        self.hold_lock()
        code, _, err = self.cli("snapshot", str(self.dest), "--allow-not-mount")
        self.assertEqual(code, 5)
        self.assertIn("4242", err)
        self.assertEqual(self.fb.calls("systemd-run"), [])
        self.assertIn("pid 4242", (self.dest / "_snapshot" / "lock").read_text())

    def test_cli_plan_not_mount_and_signin(self):
        code, _, _ = self.cli("snapshot", str(self.dest), "--plan")
        self.assertEqual(code, 4)
        with mock.patch.object(snap.discover, "graph_for", return_value=object()), \
                mock.patch.object(snap, "plan", side_effect=sp_graph.SignInError("read")):
            code, text, err = self.cli("snapshot", str(self.dest), "--plan", "--allow-not-mount")
        self.assertEqual(code, 6)
        with mock.patch.object(snap.discover, "graph_for", return_value=object()), \
                mock.patch.object(snap, "plan", side_effect=sp_graph.GraphError("down")):
            code, _, _ = self.cli("snapshot", str(self.dest), "--plan", "--allow-not-mount")
        self.assertEqual(code, 1)

    def test_status_json_counts(self):
        self.fb.add("systemctl", stdout="active\n")
        state = st.State(self.dest)
        state.rows = {
            "lib:A:1": {"status": "done", "bytes": 100, "folder": "A/One"},
            "lib:A:2": {"status": "copying", "folder": "A/Two"},
            "lib:A:3": {"status": "pending", "folder": "A/Three"},
            **{f"lib:B:{i}": {"status": "failed", "folder": f"B/F{i}", "error_class": "network",
                              "last_attempt": f"2026-12-0{i}T00:00:00+00:00"} for i in range(1, 7)}}
        state.save()
        (self.dest / "_snapshot" / "plan.json").write_text(json.dumps({"upper_bound_bytes": 999}))
        code, out, _ = self.cli("snapshot-status", str(self.dest), "--json")
        self.assertEqual(code, 0)
        j = json.loads(out)
        self.assertEqual(j["counts"], {"done": 1, "copying": 1, "pending": 1, "failed": 6})
        self.assertEqual(j["bytes_copied"], 100)
        self.assertEqual(j["upper_bound_bytes"], 999)
        self.assertEqual(j["copying"], "A/Two")
        self.assertEqual(len(j["failures"]), 5)
        self.assertEqual(j["failures"][0]["folder"], "B/F6")
        self.assertEqual(set(j["failures"][0]), {"folder", "status", "error_class", "last_attempt"})
        self.assertTrue(j["unit_active"])
        code, out, _ = self.cli("snapshot-status", str(self.dest))
        self.assertEqual(code, 0)
        self.assertIn("failed", out)

    def test_status_without_state(self):
        self.fb.add("systemctl", stdout="inactive\n", exit=3)
        code, out, _ = self.cli("snapshot-status", str(self.dest), "--json")
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(out)["counts"], {})
        self.assertFalse(json.loads(out)["unit_active"])

    def app_setup(self, tty=True, token_error=None):
        script = self.fb.bin_dir / "rclone"
        script.write_text(f"#!{sys.executable}\n"
                          "import json, sys\n"
                          f"open({str(self.fb.calls_dir / 'rclone.jsonl')!r}, 'a').write(json.dumps(sys.argv + [sys.stdin.read() if sys.argv[1] == 'obscure' else '']) + chr(10))\n"
                          "if sys.argv[1] == 'obscure': print('OBSCURED123')\n")
        script.chmod(0o755)

        class G:
            def ensure_token(self, *a, **k):
                if token_error:
                    raise token_error

            def get(self, path):
                G.path = path
                return 200, {}, {"value": [{"id": "x"}]}

        answers = iter(["contoso.example", "11111111-2222"])
        with mock.patch.object(snap.discover, "AppGraph", G), \
                mock.patch("sys.stdin.isatty", return_value=tty), \
                mock.patch("getpass.getpass", return_value="PLAINSECRET"), \
                mock.patch("builtins.input", lambda *_: next(answers)):
            return self.cli("snapshot-app-setup"), G

    def test_app_setup_never_puts_secret_on_argv(self):
        (code, out, _), G = self.app_setup()
        self.assertEqual(code, 0)
        calls = self.fb.calls("rclone")
        self.assertEqual(calls[0][1:3], ["obscure", "-"])
        self.assertEqual(calls[0][3], "PLAINSECRET")  # on stdin only
        cfg = calls[1]
        self.assertEqual(cfg[1:5], ["config", "create", "sharepoint-app", "onedrive"])
        for kv in ("client_credentials=true", "tenant=contoso.example", "client_id=11111111-2222",
                   "client_secret=OBSCURED123", "drive_type=business", "config_refresh_token=false"):
            self.assertIn(kv, cfg)
        self.assertIn("--no-obscure", cfg)
        self.assertIn("--non-interactive", cfg)
        for argv in calls:
            self.assertFalse(any("PLAINSECRET" in a for a in argv[:-1]), argv)
        self.assertNotIn("PLAINSECRET", out)
        self.assertEqual(G.path, "/sites/getAllSites?$top=1")

    def test_app_setup_needs_terminal_and_reports_signin(self):
        (code, _, _), _ = self.app_setup(tty=False)
        self.assertEqual(code, 2)
        self.assertEqual(self.fb.calls("rclone"), [])
        (code, out, err), _ = self.app_setup(token_error=sp_graph.SignInError("app"))
        self.assertEqual(code, 6)


if __name__ == "__main__":
    unittest.main()
