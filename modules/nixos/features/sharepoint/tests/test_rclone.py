"""Integration tests: the real `sharepoint-sync-run` script (built by Nix,
path in $SHAREPOINT_SYNC_RUN) and real rclone, on local folders.

`checks.sharepoint` sets SHAREPOINT_SYNC_RUN; run by hand with e.g.
SHAREPOINT_SYNC_RUN=<built sharepoint-sync-run>/bin/sharepoint-sync-run (any host with the feature).
Skipped when it is unset. The Graph JSON shaping (jq filters) is tested
when jq is on PATH.
"""
import json
import os
import shutil
import subprocess
import signal
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SYNC_RUN = os.environ.get("SHAREPOINT_SYNC_RUN")


@unittest.skipUnless(SYNC_RUN, "SHAREPOINT_SYNC_RUN not set")
class SyncRunTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.home = self.root / "home"
        self.state = self.root / "state"
        self.src = self.root / "src"
        for d in (self.home, self.state, self.src):
            d.mkdir()
        self.env = dict(os.environ, HOME=str(self.home), XDG_STATE_HOME=str(self.state))
        for k in ("SHAREPOINT_SYNC_DIR", "SHAREPOINT_MOUNT_DIR", "SHAREPOINT_NIX_MOUNTS", "SHAREPOINT_COPY_KIND"):
            self.env.pop(k, None)
        self.dest = self.home / "data/sharepoint"
        self.sp = self.state / "sharepoint"

    def run_sync(self, name, maxdel="none"):
        return subprocess.run([SYNC_RUN, name, str(self.src), maxdel], capture_output=True, text=True,
                              env=self.env, timeout=120)

    def status(self):
        return json.loads((self.sp / "status.json").read_text())

    def test_copy_records_ok(self):
        for i in range(3):
            (self.src / f"f{i}.txt").write_text(f"file {i}\n")
        r = self.run_sync("field")
        self.assertEqual(r.returncode, 0, r.stderr)
        c = self.status()["copies"]["field"]
        self.assertEqual((c["state"], c["transferred"]), ("ok", 3))
        self.assertEqual(c["dir"], str(self.dest / "field"))
        self.assertEqual(c["kind"], "nix")
        meta = self.dest / "field/.sharepoint.json"
        self.assertTrue(meta.exists())
        self.assertTrue((self.sp / "logs/copy-field.jsonl").exists())
        self.assertTrue((self.sp / "synced-field").exists())

        r = self.run_sync("field")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue(meta.exists(), "excluded: the second run must leave .sharepoint.json alone")
        self.assertFalse((self.sp / "set-aside/field").exists() and any((self.sp / "set-aside/field").rglob(".sharepoint.json")))
        c = self.status()["copies"]["field"]
        self.assertEqual((c["state"], c["transferred"]), ("ok", 0))

    def test_delete_guard_sets_aside_and_classifies(self):
        (self.src / "keep.txt").write_text("keep\n")
        dest = self.dest / "renamed"
        dest.mkdir(parents=True)
        extra = [f"old{i}.txt" for i in range(5)]
        for n in extra:
            (dest / n).write_text(n)
        r = self.run_sync("renamed", maxdel="1")
        self.assertNotEqual(r.returncode, 0)
        c = self.status()["copies"]["renamed"]
        self.assertEqual((c["state"], c["error_class"]), ("failed", "delete-guard"))
        removed = [n for n in extra if not (dest / n).exists()]
        self.assertTrue(removed, "rclone deletes up to the limit before aborting")
        aside = self.sp / "set-aside/renamed"
        for n in removed:
            self.assertTrue(list(aside.glob(f"*/{n}")), f"{n} removed from the copy but not set aside")

    def test_killed_run_not_left_running(self):
        # A slow run (bandwidth-limited) stopped like systemd would: SIGTERM.
        (self.src / "big.bin").write_bytes(os.urandom(4 * 1024 * 1024))
        p = subprocess.Popen([SYNC_RUN, "slow", str(self.src), "none", "--bwlimit", "64k"],
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, env=self.env)
        self.addCleanup(lambda: p.poll() is None and p.kill())
        deadline = time.time() + 30
        while time.time() < deadline:
            try:
                if self.status()["copies"]["slow"]["state"] == "running":
                    break
            except (OSError, ValueError, KeyError):
                pass
            time.sleep(0.1)
        time.sleep(1)
        p.send_signal(signal.SIGTERM)
        _, err = p.communicate(timeout=30)
        self.assertNotEqual(p.returncode, 0)
        c = self.status()["copies"]["slow"]
        # Interrupted, not failed: back to its state before the run (never
        # copied), with no error to alarm the bar.
        self.assertEqual((c["state"], c["error_class"]), ("never", None), err)
        self.assertIsNone(c["last_ok"])

    def test_adhoc_kind_and_old_set_aside_pruned(self):
        (self.src / "a.txt").write_text("a\n")
        old = self.sp / "set-aside/adh/2000-01-01T000000"
        old.mkdir(parents=True)
        (old / "x").write_text("x")
        self.env["SHAREPOINT_COPY_KIND"] = "adhoc"
        r = self.run_sync("adh")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.status()["copies"]["adh"]["kind"], "adhoc")
        self.assertFalse(old.exists(), "set-aside older than 30 days is pruned")

    def test_local_edits_counted(self):
        for n in ("a.txt", "b.txt", "c.txt"):
            (self.src / n).write_text(n)
        self.assertEqual(self.run_sync("ed").returncode, 0)
        dest = self.dest / "ed"
        later = time.time() + 60
        for n in ("a.txt", "b.txt"):
            (dest / n).write_text("my local edit\n")
            os.utime(dest / n, (later, later))
        r = self.run_sync("ed")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.status()["copies"]["ed"]["edits_set_aside"], 2)
        self.assertEqual((dest / "a.txt").read_text(), "a.txt", "the copy mirrors SharePoint again")
        self.assertEqual(len(list((self.sp / "set-aside/ed").glob("*/a.txt"))), 1)
        r = self.run_sync("ed")
        self.assertEqual(self.status()["copies"]["ed"]["edits_set_aside"], 0)

    def test_once_flag_drops_delete_guard(self):
        (self.src / "keep.txt").write_text("keep\n")
        dest = self.dest / "once"
        dest.mkdir(parents=True)
        for i in range(5):
            (dest / f"old{i}.txt").write_text("x")
        (self.sp / "once").mkdir(parents=True)
        (self.sp / "once/once").write_text("max-delete=none\n")
        r = self.run_sync("once", maxdel="1")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(sorted(p.name for p in dest.iterdir()), [".sharepoint.json", "keep.txt"])
        self.assertFalse((self.sp / "once/once").exists(), "the flag is used once")


BACKUP_RUN = os.environ.get("SHAREPOINT_BACKUP_RUN")


@unittest.skipUnless(BACKUP_RUN, "SHAREPOINT_BACKUP_RUN not set")
class BackupRunTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.home = self.root / "home"
        self.state = self.root / "state"
        self.src = self.root / "src"
        for d in (self.home, self.state, self.src):
            d.mkdir()
        self.env = dict(os.environ, HOME=str(self.home), XDG_STATE_HOME=str(self.state))
        self.dest = self.home / "backup/sharepoint/lib"
        self.sp = self.state / "sharepoint"

    def run_backup(self, budget="none", keep="90"):
        return subprocess.run([BACKUP_RUN, "lib", str(self.src), str(self.dest), keep, budget], capture_output=True,
                              text=True, env=self.env, timeout=120)

    def status(self):
        return json.loads((self.sp / "status.json").read_text())["backups"]["lib"]

    def test_backup_journal_and_versions(self):
        for n in ("changed.txt", "deleted.txt", "same.txt"):
            (self.src / n).write_text(f"{n} v1\n")
        r = self.run_backup()
        self.assertEqual(r.returncode, 0, r.stderr)
        b = self.status()
        self.assertEqual((b["state"], b["added"]), ("ok", 3))
        later = time.time() + 120
        (self.src / "changed.txt").write_text("changed.txt v2, longer\n")
        os.utime(self.src / "changed.txt", (later, later))
        (self.src / "deleted.txt").unlink()
        r = self.run_backup()
        self.assertEqual(r.returncode, 0, r.stderr)
        journal = "".join(p.read_text() for p in sorted((self.dest / "journal").glob("*.txt")))
        self.assertIn("* changed.txt\n", journal)
        self.assertIn("- deleted.txt\n", journal)
        self.assertNotIn("= same.txt", journal, "only +, - and * lines are kept")
        for n in ("changed.txt", "deleted.txt"):
            self.assertTrue(list((self.dest / "versions").glob(f"*/{n}")), f"{n} not kept under versions/<stamp>/")
        self.assertEqual((self.dest / "current/changed.txt").read_text(), "changed.txt v2, longer\n")
        b = self.status()
        self.assertEqual((b["state"], b["changed"], b["deleted"]), ("ok", 1, 1))
        self.assertGreater(b["bytes_versions"], 0)
        self.assertRegex((self.sp / "backup-lib").read_text(), r"(?m)^versions=.+ in 1 runs, kept 90 days$")
        self.assertTrue((self.sp / "logs/backup-lib.jsonl").exists())

    def test_backup_refuses_over_budget(self):
        (self.src / "big.bin").write_bytes(b"x" * 4096)
        r = self.run_backup(budget="1K")
        self.assertEqual(r.returncode, 3, r.stderr)
        b = self.status()
        self.assertEqual((b["state"], b["error_class"], b["budget_bytes"]), ("failed", "budget", 1024))
        self.assertFalse((self.dest / "current/big.bin").exists())
        self.assertTrue((self.sp / "backup-lib.error").exists())


JQ = shutil.which("jq")


@unittest.skipUnless(JQ, "jq not on PATH")
class GraphShapingTests(unittest.TestCase):
    def jq(self, filt, values):
        stdin = "".join(json.dumps(v) + "\n" for v in values)
        r = subprocess.run([JQ, "-s", "-f", str(HERE.parent / filt)], input=stdin, capture_output=True, text=True,
                           timeout=10)
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout)

    def test_sites_shape(self):
        out = self.jq("graph-sites.jq", [
            {"id": "t,2,3", "displayName": "zeta", "webUrl": "https://t/sites/z"},
            {"id": "t,1,2", "displayName": "Alpha Survey", "webUrl": "https://t/sites/a"},
        ])
        self.assertEqual(out, [
            {"id": "onedrive", "name": "Your OneDrive", "web_url": None},
            {"id": "t,1,2", "name": "Alpha Survey", "web_url": "https://t/sites/a"},
            {"id": "t,2,3", "name": "zeta", "web_url": "https://t/sites/z"},
        ])

    def test_libraries_shape(self):
        out = self.jq("graph-drives.jq", [
            {"id": "b!x", "name": "Documents", "webUrl": "https://t/sites/a/Shared Documents", "driveType": "x"},
        ])
        self.assertEqual(out, [{"id": "b!x", "name": "Documents", "web_url": "https://t/sites/a/Shared Documents"}])
        self.assertEqual(self.jq("graph-drives.jq", []), [])


if __name__ == "__main__":
    unittest.main()
