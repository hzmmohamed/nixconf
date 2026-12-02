import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from datetime import datetime, timedelta
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sharepoint_core as core  # noqa: E402
from fakebin import FakeBin  # noqa: E402

SCRIPT = HERE.parent / "sharepoint_core.py"


def err(msg):
    return {"level": "error", "msg": msg}


class ClassifyTests(unittest.TestCase):
    def test_classify_signin(self):
        for m in ("invalid_grant: token expired", "AADSTS700082 refresh token expired", "401 Unauthorized"):
            self.assertEqual(core.classify([err(m)])[0], "signin", m)

    def test_classify_delete_guard(self):
        c, _ = core.classify([err("Got fatal error on delete: --max-delete threshold reached")])
        self.assertEqual(c, "delete-guard")

    def test_classify_throttled(self):
        self.assertEqual(core.classify([err("HTTP 429 too many")])[0], "throttled")
        self.assertEqual(core.classify([err("activityLimitReached")])[0], "throttled")

    def test_classify_429_word_boundary(self):
        self.assertEqual(core.classify([err("cannot read report_2429.xlsx")])[0], "other")

    def test_classify_network(self):
        for m in ("dial: no such host", "i/o timeout", "connection refused"):
            self.assertEqual(core.classify([err(m)])[0], "network", m)

    def test_classify_other_and_priority(self):
        self.assertEqual(core.classify([err("weird")])[0], "other")
        self.assertEqual(core.classify([err("i/o timeout"), err("401 Unauthorized")])[0], "signin")

    def test_classify_ok(self):
        self.assertEqual(core.classify([{"level": "notice", "msg": "hello"}]), (None, None))
        self.assertEqual(core.classify([]), (None, None))

    def test_parse_stats(self):
        lines = [{"level": "notice", "stats": {"transfers": 3, "bytes": 42, "deletes": 1, "errors": 0}}]
        self.assertEqual(core.parse_stats(lines), {"transferred": 3, "bytes": 42, "deleted": 1})
        self.assertEqual(core.parse_stats([]), {"transferred": 0, "bytes": 0, "deleted": 0})

    def test_parse_duration(self):
        self.assertEqual(core.parse_duration("90s"), 90)
        self.assertEqual(core.parse_duration("15m"), 900)
        self.assertEqual(core.parse_duration("2h"), 7200)
        self.assertEqual(core.parse_duration("3d"), 259200)
        with self.assertRaises(ValueError):
            core.parse_duration("soon")

    def test_web_link(self):
        self.assertEqual(
            core.web_link("https://t/sites/x/Shared Documents", "A b/c#d"),
            "https://t/sites/x/Shared%20Documents/A%20b/c%23d",
        )


class CliTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.home = self.root / "home"
        self.state = self.root / "state"
        self.home.mkdir()
        self.fb = FakeBin(self.root / "fb")
        self.fb.add("systemctl", exit=3)
        self.env = self.fb.env(
            HOME=str(self.home),
            XDG_STATE_HOME=str(self.state),
            SHAREPOINT_MOUNT_DIR=str(self.home / "sharepoint"),
            SHAREPOINT_SYNC_DIR=str(self.home / "data/sharepoint"),
            SHAREPOINT_NIX_MOUNTS="alex",
        )
        self.sp = self.state / "sharepoint"

    def run_core(self, *args, check=True):
        r = subprocess.run([sys.executable, str(SCRIPT), *args], capture_output=True, text=True, env=self.env, timeout=30)
        if check and r.returncode != 0:
            self.fail(f"{args}: rc={r.returncode} {r.stderr}")
        return r

    def status(self):
        return json.loads((self.sp / "status.json").read_text())

    def write_log(self, name, lines):
        p = self.root / name
        p.write_text("".join(json.dumps(x) + "\n" for x in lines))
        return p

    def write_remotes(self):
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "remotes.json").write_text(json.dumps(
            {"alex": {"site": "X", "library": "Docs", "web_url": "https://t.sharepoint.com/sites/x/Shared Documents"}}))

    def test_record_roundtrip(self):
        self.write_remotes()
        d = self.home / "data/sharepoint/field"
        self.run_core("record-start", "copy", "field", "--source", "alex:Field Data", "--dir", str(d))
        self.assertEqual(self.status()["copies"]["field"]["state"], "running")
        log = self.write_log("l.json", [{"level": "notice", "stats": {"transfers": 3, "bytes": 42, "deletes": 1, "errors": 0}}])
        self.run_core("record-end", "copy", "field", "--log", str(log), "--exit", "0", "--started", str(int(time.time()) - 5))
        c = self.status()["copies"]["field"]
        self.assertEqual((c["state"], c["transferred"], c["bytes"], c["deleted"]), ("ok", 3, 42, 1))
        self.assertTrue(c["last_ok"])
        meta = json.loads((d / ".sharepoint.json").read_text())
        self.assertEqual(meta["note"], "Read-only mirror of SharePoint; local edits are replaced on the next copy.")
        self.assertEqual(meta["source"], "alex:Field Data")
        self.assertTrue((self.sp / "synced-field").read_text().strip())

    def test_record_end_missing_log_and_failure(self):
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-end", "copy", "c", "--log", str(self.root / "nope.json"), "--exit", "1")
        c = self.status()["copies"]["c"]
        self.assertEqual((c["state"], c["error_class"]), ("failed", "other"))
        self.assertIsNone(c["last_ok"])

    def test_signin_marks_remote(self):
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        log = self.write_log("l.json", [err("invalid_grant")])
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "1")
        s = self.status()
        self.assertEqual(s["copies"]["c"]["error_class"], "signin")
        self.assertEqual(s["remotes"]["alex"]["state"], "signin")

    def test_backup_record(self):
        self.run_core("record-start", "backup", "b", "--source", "alex:", "--dir", str(self.root / "b"))
        log = self.write_log("l.json", [])
        self.run_core("record-end", "backup", "b", "--log", str(log), "--exit", "0")
        self.assertEqual(self.status()["backups"]["b"]["state"], "ok")
        self.assertTrue((self.sp / "backup-b").exists())

    def test_concurrent_record_keeps_both(self):
        log = self.write_log("l.json", [])
        procs = [subprocess.Popen(
            [sys.executable, str(SCRIPT), "record-end", "copy", f"a{i}", "--log", str(log), "--exit", "0"],
            env=self.env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) for i in range(20)]
        for p in procs:
            self.assertEqual(p.wait(), 0)
        self.assertEqual(sorted(self.status()["copies"]), sorted(f"a{i}" for i in range(20)))

    def test_where_encodes_path(self):
        self.write_remotes()
        d = self.home / "data/sharepoint/field"
        self.run_core("record-start", "copy", "field", "--source", "alex:Field Data", "--dir", str(d))
        p = d / "Q1 #2 %" / "ملف.xlsx"
        r = self.run_core("where", str(p))
        self.assertEqual(json.loads(r.stdout)["web_url"],
            "https://t.sharepoint.com/sites/x/Shared%20Documents/Field%20Data/Q1%20%232%20%25/%D9%85%D9%84%D9%81.xlsx")
        self.assertEqual(json.loads(r.stdout)["kind"], "nix")
        self.assertEqual(self.run_core("where", str(self.root / "elsewhere"), check=False).returncode, 1)

    def test_where_mount(self):
        self.write_remotes()
        r = self.run_core("where", str(self.home / "sharepoint/alex/a b/c.txt"))
        j = json.loads(r.stdout)
        self.assertEqual(j["kind"], "mount")
        self.assertEqual(j["source"], "alex:a b/c.txt")
        self.assertTrue(j["web_url"].endswith("/Shared%20Documents/a%20b/c.txt"))

    def set_last_ok(self, name, delta):
        s = self.status()
        s["copies"][name]["last_ok"] = (datetime.now().astimezone() - delta).isoformat(timespec="seconds")
        (self.sp / "status.json").write_text(json.dumps(s))

    def test_fresh_exit_codes(self):
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.set_last_ok("c", timedelta(hours=1))
        self.assertEqual(self.run_core("fresh", "c", "--within", "2h", check=False).returncode, 0)
        self.assertEqual(self.run_core("fresh", "c", "--within", "30m", check=False).returncode, 1)
        self.assertEqual(self.run_core("fresh", "zzz", "--within", "2h", check=False).returncode, 2)

    def test_fresh_never(self):
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.assertEqual(self.run_core("fresh", "c", "--within", "2h", check=False).returncode, 1)

    def bar(self):
        return json.loads(self.run_core("bar").stdout)

    def test_bar_states(self):
        self.assertEqual(self.bar()["class"], "ok")
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        b = self.bar()
        self.assertEqual(b["class"], "busy")
        log = self.write_log("l.json", [])
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "0")
        b = self.bar()
        self.assertEqual((b["class"], b["text"]), ("ok", ""))
        self.run_core("record-remote", "alex", "signin")
        b = self.bar()
        self.assertEqual((b["class"], b["text"]), ("attention", "1"))
        self.assertIn("sharepoint login", b["tooltip"])

    def test_status_json_mounts(self):
        # Fake systemctl: only the exact expected unit names are active/enabled.
        script = self.fb.bin_dir / "systemctl"
        script.write_text(f"""#!{sys.executable}
import sys
a = sys.argv[1:]
if "list-unit-files" in a:
    print("sharepoint-mount@adh.service enabled enabled")
    print("sharepoint-mount@off.service disabled enabled")
    sys.exit(0)
if "is-active" in a:
    ok = a[-1] in ("sharepoint-mount-alex.service", "sharepoint-mount@adh.service")
    print("active" if ok else "inactive")
    sys.exit(0 if ok else 3)
sys.exit(1)
""")
        script.chmod(0o755)
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertEqual(s["mounts"], {"alex": "active", "adh": "active"})

    def test_signin_cleared_by_remote_ok(self):
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        log = self.write_log("l.json", [err("invalid_grant")])
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "1")
        self.assertEqual(self.bar()["class"], "attention")
        self.run_core("record-remote", "alex", "ok")
        self.assertEqual(self.bar()["class"], "ok")

    def remotes(self):
        return json.loads((self.sp / "remotes.json").read_text())

    def test_remember_merges(self):
        self.write_remotes()
        self.run_core("remember", "b", "--site", "Your OneDrive", "--library", "OneDrive", "--web-url", "")
        r = self.remotes()
        self.assertEqual(sorted(r), ["alex", "b"])
        self.assertEqual(r["b"], {"site": "Your OneDrive", "library": "OneDrive", "web_url": None})

    def test_remember_truncated_file(self):
        self.sp.mkdir(parents=True, exist_ok=True)
        for bad in ('{"a": {"site": "A"}}\n{"b":', '[1, 2]', ''):
            (self.sp / "remotes.json").write_text(bad)
            self.run_core("remember", "c", "--site", "S", "--library", "L", "--web-url", "https://t/x")
            self.assertEqual(self.remotes(), {"c": {"site": "S", "library": "L", "web_url": "https://t/x"}}, bad)
        self.assertEqual([p.name for p in self.sp.iterdir() if p.name.startswith(".tmp-")], [])

    def test_status_json_without_systemctl(self):
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertEqual(s["mounts"], {"alex": "inactive"})


if __name__ == "__main__":
    unittest.main()
