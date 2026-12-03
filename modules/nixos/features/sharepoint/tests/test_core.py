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

    def test_classify_network_beats_token_mention(self):
        offline = ('couldn\'t fetch token: Post "https://login.microsoftonline.com/common/oauth2/v2.0/token": '
                   'dial tcp: lookup login.microsoftonline.com: no such host')
        self.assertEqual(core.classify([err(offline)])[0], "network")
        expired = ("couldn't fetch token: invalid_grant: maybe token expired? - try refreshing with "
                   '"rclone config reconnect alex:"')
        self.assertEqual(core.classify([err(expired)])[0], "signin")
        self.assertEqual(core.classify([err("AADSTS700082: The refresh token has expired due to inactivity")])[0],
                         "signin")
        self.assertEqual(core.classify([err("HTTP error 401 (401 Unauthorized) returned body: {}")])[0], "signin")
        self.assertEqual(core.classify([err("cannot read report 401.xlsx")])[0], "other")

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


class CoreCase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.home = self.root / "home"
        self.state = self.root / "state"
        self.home.mkdir()
        self.fb = FakeBin(self.root / "fb")
        self.fb.add("systemctl", exit=3)
        self.fb.add("rclone", exit=1)  # never a real rclone; tests that need one use fake_rclone
        self.env = self.fb.env(
            HOME=str(self.home),
            XDG_STATE_HOME=str(self.state),
            XDG_CONFIG_HOME=str(self.home / ".config"),
            SHAREPOINT_MOUNT_DIR=str(self.home / "sharepoint"),
            SHAREPOINT_SYNC_DIR=str(self.home / "data/sharepoint"),
            SHAREPOINT_NIX_MOUNTS="alex",
            SHAREPOINT_PROJECTS_DIR="",  # legacy layout unless a test sets it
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

class CliTests(CoreCase):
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

    def test_bar_signal_after_status_write(self):
        self.fb.add("pkill")
        self.env["SHAREPOINT_BAR_SIGNAL"] = "14"
        self.run_core("record-remote", "alex", "ok")
        self.assertIn(["pkill", "-RTMIN+14", "waybar"], [[Path(c[0]).name, *c[1:]] for c in self.fb.calls("pkill")])

    def test_bar_signal_unset_and_pkill_failure(self):
        self.fb.add("pkill", exit=1)
        self.run_core("record-remote", "alex", "ok")  # unset: no signal
        self.assertEqual(self.fb.calls("pkill"), [])
        self.env["SHAREPOINT_BAR_SIGNAL"] = "14"
        self.run_core("record-remote", "alex", "ok")  # pkill fails: write still succeeds
        self.assertEqual(self.status()["remotes"]["alex"]["state"], "ok")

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

    def classify_text(self, text):
        r = subprocess.run([sys.executable, str(SCRIPT), "classify-text"], input=text, capture_output=True,
                           text=True, env=self.env, timeout=30)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def test_classify_text_for_the_check(self):
        offline = ('2026/12/02 10:00:00 ERROR : couldn\'t fetch token: Post "https://login.microsoftonline.com/x": '
                   "dial tcp: lookup login.microsoftonline.com: no such host\n"
                   "2026/12/02 10:00:00 CRITICAL: Failed to create file system: failed to get root\n")
        self.assertEqual(self.classify_text(offline), "network")
        expired = ("ERROR : couldn't fetch token: invalid_grant: AADSTS700082: The refresh token has expired\n"
                   "Failed to create file system\n")
        self.assertEqual(self.classify_text(expired), "signin")
        self.assertEqual(self.classify_text("something odd\n"), "other")
        self.assertEqual(self.classify_text(""), "other")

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

    def test_bar_one_signin_problem_and_no_account_remote(self):
        self.env["SHAREPOINT_ACCOUNT_REMOTE"] = "sharepoint-account"
        for r in ("alex", "bea", "sharepoint-account"):
            self.run_core("record-remote", r, "signin")
        b = self.bar()
        self.assertEqual((b["class"], b["text"]), ("attention", "1"))
        self.assertIn("alex, bea", b["tooltip"])
        self.assertNotIn("sharepoint-account", b["tooltip"])
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertEqual(sorted(s["remotes"]), ["alex", "bea"])
        self.assertNotIn("sharepoint-account", self.with_env(core.problems)["signin"][1])
        self.run_core("record-remote", "alex", "ok")
        self.run_core("record-remote", "bea", "ok")
        self.assertEqual(self.bar()["class"], "ok", "the account remote alone never shows")

    def test_bar_counts_what_notifies(self):
        log = self.write_log("ok.json", [])
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "0", "--edits", "2")
        b = self.bar()
        self.assertEqual((b["class"], b["text"]), ("attention", "1"), "edits set aside")
        self.assertIn("2 local edits set aside", b["tooltip"])
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "0", "--edits", "0")
        s = self.status()
        bk = core.new_backup()
        bk.update(budget_bytes=100, bytes_current=70, bytes_versions=15)
        s["backups"]["lib"] = bk
        (self.sp / "status.json").write_text(json.dumps(s))
        b = self.bar()
        self.assertEqual((b["class"], b["text"]), ("attention", "1"), "budget at 80%")
        self.assertIn("80%", b["tooltip"])
        # A failed delete-guard copy is one problem, not two.
        bk.update(bytes_current=10)
        s["backups"]["lib"] = bk
        (self.sp / "status.json").write_text(json.dumps(s))
        glog = self.write_log("g.json", [err("Got fatal error on delete: --max-delete threshold reached")])
        self.run_core("record-end", "copy", "c", "--log", str(glog), "--exit", "1")
        self.assertEqual(self.bar()["text"], "1")

    def test_removed_copies_are_ignored(self):
        self.env["SHAREPOINT_NIX_SYNCS"] = "kept"
        for n in ("kept", "dropped", "adh", "gone"):
            self.run_core("record-start", "copy", n, "--source", "alex:P", "--dir", str(self.root / n))
            log = self.write_log(f"{n}.json", [err("boom")])
            self.run_core("record-end", "copy", n, "--log", str(log), "--exit", "1")
        (self.sp / "adhoc").mkdir()
        (self.sp / "adhoc/copy-adh.env").write_text('SRC="alex:P"\nMAXDELETE=200\n')
        b = self.bar()
        self.assertEqual(b["text"], "2", b["tooltip"])
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertEqual(sorted(s["copies"]), ["adh", "kept"])
        self.assertEqual(self.with_env(core.all_copies), ["adh", "kept"], "force-all starts only these")

    def with_env(self, fn):
        old = dict(os.environ)
        os.environ.update(self.env)
        try:
            return fn(core.load_status())
        finally:
            os.environ.clear()
            os.environ.update(old)

    def test_forget_copy(self):
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-start", "copy", "d", "--source", "alex:P", "--dir", str(self.root / "d"))
        self.run_core("forget", "copy", "c")
        self.run_core("forget", "copy", "never-there")
        self.assertEqual(sorted(self.status()["copies"]), ["d"])

    def test_interrupted_run_keeps_previous_state(self):
        log = self.write_log("ok.json", [])
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "0")
        before = self.status()["copies"]["c"]
        for rc in ("143", "130"):
            self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
            self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", rc)
            c = self.status()["copies"]["c"]
            self.assertEqual((c["state"], c["last_ok"], c["error_class"], c["error"]),
                             ("ok", before["last_ok"], None, None), rc)
            self.assertNotIn("prev_state", c)
        self.assertEqual(self.bar()["class"], "ok")
        # A failed copy stopped mid-run stays failed, with its error.
        flog = self.write_log("f.json", [err("boom")])
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-end", "copy", "c", "--log", str(flog), "--exit", "1")
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-end", "copy", "c", "--log", str(log), "--exit", "143")
        c = self.status()["copies"]["c"]
        self.assertEqual((c["state"], c["error"]), ("failed", "boom"))
        # A first run interrupted: never copied, not failed.
        self.run_core("record-start", "backup", "b", "--source", "alex:", "--dir", str(self.root / "b"))
        self.run_core("record-end", "backup", "b", "--log", str(log), "--exit", "143")
        self.assertEqual(self.status()["backups"]["b"]["state"], "never")
        # TERM with error lines logged: a real failure.
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.run_core("record-end", "copy", "c", "--log", str(flog), "--exit", "143")
        self.assertEqual(self.status()["copies"]["c"]["state"], "failed")

    def test_status_json_mounts(self):
        # Ad hoc mounts are the instances wired into default.target.wants
        # (`sharepoint mount` uses add-wants); fake systemctl answers is-active.
        wants = self.home / ".config/systemd/user/default.target.wants"
        wants.mkdir(parents=True)
        (wants / "sharepoint-mount@adh.service").symlink_to("/nowhere/sharepoint-mount@.service")
        (wants / "other.service").symlink_to("/nowhere/other.service")
        script = self.fb.bin_dir / "systemctl"
        script.write_text(f"""#!{sys.executable}
import sys
a = sys.argv[1:]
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

    def test_status_json_mount_dir_and_libraries(self):
        self.write_remotes()
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertTrue(s["mount_dir"])
        self.assertEqual(sorted(s["libraries"]), ["alex"])
        self.assertIs(s["write_signed_in"], False)  # the fake rclone fails

    def test_status_json_write_signed_in(self):
        self.fb.add("rclone", stdout="sharepoint-nix:\nsharepoint-write:\nalex:\n")
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertIs(s["write_signed_in"], True)


class NotifyTests(CoreCase):
    """notify-scan / act / paused, against fake notify-send, busctl, systemctl."""

    def setUp(self):
        super().setUp()
        self.fb.add("notify-send", stdout="42\n")
        self.fb.add("busctl")
        self.fb.add("systemd-run")
        self.fb.add("xdg-open")

    def scan(self):
        return self.run_core("notify-scan")

    def notified(self):
        return json.loads((self.sp / "notified.json").read_text())

    def calls(self, tool):
        return self.fb.calls(tool)

    def fail_copy(self, name, msg, kind="nix"):
        self.run_core("record-start", "copy", name, "--source", "alex:Field Data", "--dir", str(self.root / name),
                      "--kind", kind)
        log = self.write_log(f"{name}.json", [err(msg)])
        self.run_core("record-end", "copy", name, "--log", str(log), "--exit", "1")

    def wait_for(self, pred, what):
        deadline = time.time() + 10
        while time.time() < deadline:
            if pred():
                return
            time.sleep(0.05)
        self.fail(f"timed out waiting for {what}")

    def test_signin_dedup_one_notification(self):
        for r in ("alex", "bea", "cy"):
            self.run_core("record-remote", r, "signin")
        self.scan()
        calls = self.calls("notify-send")
        self.assertEqual(len(calls), 1, calls)
        argv = calls[0]
        for flag in ("-p", "--wait", "-u", "critical", "-a", "SharePoint", "--action=login=Sign in",
                     "Sign in to SharePoint again"):
            self.assertIn(flag, argv)
        self.assertNotIn("-r", argv)
        self.assertEqual(self.notified()["signin"]["id"], 42)
        self.scan()
        self.assertEqual(len(self.calls("notify-send")), 1)

    def test_cleared_problem_closes(self):
        self.run_core("record-remote", "alex", "signin")
        self.scan()
        self.run_core("record-remote", "alex", "ok")
        self.scan()
        self.assertEqual(self.calls("busctl"), [[
            str(self.fb.bin_dir / "busctl"), "--user", "call", "org.freedesktop.Notifications",
            "/org/freedesktop/Notifications", "org.freedesktop.Notifications", "CloseNotification", "u", "42"]])
        self.assertEqual(self.notified(), {})
        self.scan()
        self.assertEqual(len(self.calls("busctl")), 1)

    def test_delete_guard_actions(self):
        self.fail_copy("field", "Got fatal error on delete: --max-delete threshold reached")
        self.scan()
        argv = self.calls("notify-send")[0]
        self.assertIn("--action=force=Copy anyway", argv)
        self.assertIn("--action=open-web=Open on SharePoint", argv)
        self.assertTrue(any(x.startswith("field stopped itself: ") and x.endswith(" files would be deleted")
                            for x in argv), argv)
        # A rerun hitting the guard again keeps the one notification.
        self.run_core("record-start", "copy", "field", "--source", "alex:Field Data", "--dir", str(self.root / "f"))
        self.scan()
        self.assertEqual(self.calls("busctl"), [])
        self.assertEqual(len(self.calls("notify-send")), 1)

    def test_edits_title_change_replaces(self):
        self.run_core("record-start", "copy", "field", "--source", "alex:P", "--dir", str(self.root / "f"))
        log = self.write_log("ok.json", [])
        self.run_core("record-end", "copy", "field", "--log", str(log), "--exit", "0", "--edits", "2")
        self.assertEqual(self.status()["copies"]["field"]["edits_set_aside"], 2)
        self.scan()
        argv = self.calls("notify-send")[0]
        self.assertIn("field: 2 local edits set aside", argv)
        self.assertIn("--action=show=Show files", argv)
        self.run_core("record-end", "copy", "field", "--log", str(log), "--exit", "0", "--edits", "3")
        self.scan()
        calls = self.calls("notify-send")
        self.assertEqual(len(calls), 2)
        self.assertIn("field: 3 local edits set aside", calls[1])
        i = calls[1].index("-r")
        self.assertEqual(calls[1][i + 1], "42")
        self.run_core("record-end", "copy", "field", "--log", str(log), "--exit", "0", "--edits", "0")
        self.scan()
        self.assertEqual(len(self.calls("busctl")), 1)

    def test_paused_and_budget_problems(self):
        self.sp.mkdir(parents=True, exist_ok=True)
        s = core.empty_status()
        s["paused"] = True
        s["paused_by"] = "metered"
        b = core.new_backup()
        b.update(budget_bytes=100, bytes_current=70, bytes_versions=26, dir=str(self.root / "b"))
        s["backups"]["lib"] = b
        (self.sp / "status.json").write_text(json.dumps(s))
        self.scan()
        argvs = self.calls("notify-send")
        titles = {a[-2] for a in argvs}
        self.assertEqual(titles, {"Copying paused on a metered link", "lib backup at 95% of its budget"})
        self.assertTrue(any("--action=force-all=Copy now anyway" in a for a in argvs))
        self.assertTrue(any("--action=open=Open backup" in a for a in argvs))
        s["backups"]["lib"].update(budget_bytes=400 * 1024 ** 3, bytes_current=300 * 1024 ** 3,
                                   bytes_versions=30 * 1024 ** 3)
        self.assertEqual(core.problems(s)["budget:lib"][1], "330.0G of 400.0G (current and kept versions).")

    def test_scan_rescans_when_status_changes_meanwhile(self):
        # notify-send that, while the first scan shows the sign-in problem,
        # clears it (as a check finishing meanwhile would).
        script = self.fb.bin_dir / "notify-send"
        script.write_text(f"""#!{sys.executable}
import json, os, sys
with open({str(self.fb.calls_dir / "notify-send.jsonl")!r}, "a") as f:
    f.write(json.dumps(sys.argv) + chr(10))
p = {str(self.sp / "status.json")!r}
s = json.load(open(p))
if s["remotes"]["alex"]["state"] == "signin":
    s["remotes"]["alex"]["state"] = "ok"
    open(p + ".new", "w").write(json.dumps(s))
    os.replace(p + ".new", p)
print(42, flush=True)
""")
        script.chmod(0o755)
        self.run_core("record-remote", "alex", "signin")
        self.scan()
        self.assertEqual(len(self.calls("busctl")), 1, "the second pass closed what the first showed")
        self.assertEqual(self.notified(), {})

    def test_reboot_renotifies(self):
        self.run_core("record-remote", "alex", "signin")
        self.scan()
        n = self.notified()
        n["signin"]["boot"] = "another-boot"
        (self.sp / "notified.json").write_text(json.dumps(n))
        self.scan()
        calls = self.calls("notify-send")
        self.assertEqual(len(calls), 2)
        self.assertNotIn("-r", calls[1], "ids from another boot are stale")

    def test_click_runs_action(self):
        self.fb.add("notify-send", stdout="42\nforce\n")
        self.fail_copy("field", "max-delete threshold reached", kind="adhoc")
        self.scan()
        self.wait_for(lambda: self.calls("systemctl"), "the copy to start")
        self.assertEqual(self.calls("systemctl")[-1][1:], ["--user", "start", "--no-block", "sharepoint-copy@field.service"])
        self.assertEqual((self.sp / "once/field").read_text().strip(), "max-delete=none")
        # Handled: not shown again while the problem stays.
        self.wait_for(lambda: self.notified()["delete-guard:field"].get("done"), "done mark")
        self.scan()
        self.assertEqual(len(self.calls("notify-send")), 1)

    def test_act_login_and_force_all(self):
        self.env["SHAREPOINT_CLI"] = "/x/bin/sharepoint"
        self.run_core("act", "login", "signin")
        self.assertEqual(self.calls("systemd-run")[0][1:], ["--user", "--collect", "--quiet", "--", "/x/bin/sharepoint", "login"])
        self.env["SHAREPOINT_NIX_SYNCS"] = "nixy"
        self.fail_copy("adh", "boom", kind="adhoc")
        self.fail_copy("uncopied", "boom", kind="adhoc")  # no env file any more
        (self.sp / "adhoc").mkdir()
        (self.sp / "adhoc/copy-adh.env").write_text('SRC="alex:P"\nMAXDELETE=200\n')
        self.run_core("act", "force-all", "paused")
        started = sorted(c[-1] for c in self.calls("systemctl") if "start" in c)
        self.assertEqual(started, ["sharepoint-copy@adh.service", "sharepoint-sync-nixy.service"])
        self.assertEqual((self.sp / "once/adh").read_text().strip(), "")

    def test_act_once(self):
        self.env["SHAREPOINT_NIX_SYNCS"] = "nixy"
        self.run_core("act", "once", "copy:nixy")
        self.assertEqual(self.calls("systemctl")[-1][1:], ["--user", "start", "--no-block", "sharepoint-sync-nixy.service"])
        self.assertEqual((self.sp / "once/nixy").read_text(), "", "a plain one-off run: the delete guard stays")
        self.assertEqual(self.run_core("act", "once", "copy:nope", check=False).returncode, 1)

    def test_act_open_web(self):
        self.write_remotes()
        self.fail_copy("field", "max-delete threshold reached")
        self.run_core("act", "open-web", "delete-guard:field")
        self.assertEqual(self.calls("systemd-run")[0][1:], [
            "--user", "--collect", "--quiet", "--", "xdg-open",
            "https://t.sharepoint.com/sites/x/Shared%20Documents/Field%20Data"])
        self.assertEqual(self.calls("xdg-open"), [], "launched in its own unit, not from the scan's cgroup")

    def paused(self, **env):
        r = subprocess.run([sys.executable, str(SCRIPT), "paused", *env.pop("args", [])], capture_output=True,
                           text=True, env=dict(self.env, **env), timeout=30)
        return r.returncode

    def test_paused_metered(self):
        self.fb.add("agent-net", stdout=json.dumps({"metered": True}))
        self.assertEqual(self.paused(), 0)
        self.assertTrue(self.status()["paused"])
        self.assertEqual(self.paused(SHAREPOINT_PAUSE_ON_METERED="0"), 1)
        self.assertFalse(self.status()["paused"])
        # agent-net's real shape.
        self.fb.add("agent-net", stdout=json.dumps({"state": "metered", "connection": "hotspot"}))
        self.assertEqual(self.paused(), 0)
        self.fb.add("agent-net", stdout=json.dumps({"state": "unmetered"}))
        self.assertEqual(self.paused(), 1)

    def test_paused_flag_once_and_missing_agent_net(self):
        self.assertEqual(self.paused(), 1, "no agent-net: not metered")
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "paused").write_text("")
        self.run_core("record-start", "copy", "c", "--source", "alex:P", "--dir", str(self.root / "c"))
        self.assertEqual(self.paused(args=["--copy", "c"]), 0)
        s = self.status()
        self.assertEqual((s["paused"], s["paused_by"], s["copies"]["c"]["state"]), (True, "user", "paused"))
        (self.sp / "once").mkdir()
        (self.sp / "once/c").write_text("")
        self.assertEqual(self.paused(args=["--copy", "c"]), 1, "a one-off run goes ahead")
        old = time.time() - 7200
        os.utime(self.sp / "once/c", (old, old))
        self.assertEqual(self.paused(args=["--copy", "c"]), 0, "a stale one-off flag is ignored")


class BackupTests(CoreCase):
    """budget-plan, changes, versions, restore and backup records."""

    def setUp(self):
        super().setUp()
        self.bdir = self.home / "backup/sharepoint/b"

    def put(self, rel, data):
        p = self.bdir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data if isinstance(data, bytes) else data.encode())
        return p

    def stamp(self, days_ago):
        return (datetime.now() - timedelta(days=days_ago)).strftime("%Y-%m-%dT%H%M")

    def test_budget_prunes_oldest_versions_first(self):
        self.put("versions/2026-11-01T0000/old.bin", b"x" * 60)
        self.put("journal/2026-11-01T0000.txt", "- old.bin\n")
        self.put("versions/2026-11-15T0000/newer.bin", b"x" * 60)
        self.put("current/c.bin", b"x" * 100)
        self.run_core("record-start", "backup", "b", "--source", "alex:", "--dir", str(self.bdir), "--budget", "200")
        r = self.run_core("budget-plan", "b", "--upstream-bytes", "100")
        self.assertEqual(r.stdout.split(), ["2026-11-01T0000"])
        self.assertEqual(sorted(p.name for p in (self.bdir / "versions").iterdir()), ["2026-11-15T0000"])
        self.assertFalse((self.bdir / "journal/2026-11-01T0000.txt").exists(), "its journal goes with it")
        self.assertEqual((self.bdir / "current/c.bin").stat().st_size, 100, "current/ is never touched")
        b = self.status()["backups"]["b"]
        self.assertEqual((b["budget_bytes"], b["bytes_versions"], b["versions"]), (200, 60, 1))

    def test_budget_refuses_when_upstream_too_big(self):
        self.put("versions/2026-11-01T0000/old.bin", b"x" * 60)
        self.put("versions/2026-11-15T0000/newer.bin", b"x" * 60)
        self.put("current/c.bin", b"x" * 100)
        r = self.run_core("budget-plan", "b", "--upstream-bytes", "300", "--budget", "200", "--dir", str(self.bdir),
                          check=False)
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertIn("budget", r.stderr)
        self.assertEqual(r.stdout, "")
        self.assertEqual(len(list((self.bdir / "versions").iterdir())), 2, "nothing removed")

    def test_budget_iec_and_keep_days(self):
        old, new = self.stamp(100), self.stamp(1)
        self.put(f"versions/{old}/a", b"a")
        self.put(f"journal/{old}.txt", "* a\n")
        self.put(f"versions/{new}/b", b"b")
        self.put("versions/not-a-stamp/c", b"c")
        r = self.run_core("budget-plan", "b", "--upstream-bytes", "0", "--budget", "1K", "--keep-days", "90",
                          "--dir", str(self.bdir))
        self.assertEqual(r.stdout.split(), [old])
        self.assertTrue((self.bdir / f"versions/{new}").exists())
        self.assertTrue((self.bdir / "versions/not-a-stamp").exists(), "unknown folders are left alone")
        self.assertFalse((self.bdir / f"journal/{old}.txt").exists())
        r = self.run_core("budget-plan", "b", "--upstream-bytes", "5", "--budget", "none", "--dir", str(self.bdir))
        self.assertEqual(r.stdout, "")

    def test_budget_refusal_recorded(self):
        self.run_core("record-start", "backup", "b", "--source", "alex:", "--dir", str(self.bdir), "--budget", "200")
        log = self.write_log("l.json", [])
        self.run_core("record-end", "backup", "b", "--log", str(log), "--exit", "3", "--error-class", "budget",
                      "--error", "upstream 300 B alone exceeds the budget 200 B")
        b = self.status()["backups"]["b"]
        self.assertEqual((b["state"], b["error_class"]), ("failed", "budget"))
        self.assertIn("exceeds", b["error"])
        self.assertIn("exceeds", (self.sp / "backup-b.error").read_text())
        probs = core.problems(self.status())
        self.assertIn("budget:b", probs)

    def test_backup_record_journal_counts_and_sizes(self):
        self.put("current/a", b"x" * 10)
        self.put("versions/2026-11-15T0000/b", b"x" * 5)
        j = self.put("journal/2026-11-20T0000.txt", "+ a\n+ n\n* c\n- d\n- e\n- f\n")
        self.run_core("record-start", "backup", "b", "--source", "alex:", "--dir", str(self.bdir), "--budget", "1G",
                      "--keep-days", "30")
        log = self.write_log("l.json", [])
        (self.sp / "backup-b.error").write_text("old\n")
        self.run_core("record-end", "backup", "b", "--log", str(log), "--exit", "0", "--journal", str(j))
        b = self.status()["backups"]["b"]
        self.assertEqual((b["added"], b["changed"], b["deleted"]), (2, 1, 3))
        self.assertEqual((b["bytes_current"], b["bytes_versions"], b["versions"]), (10, 5, 1))
        self.assertEqual((b["budget_bytes"], b["keep_days"]), (1024 ** 3, 30))
        self.assertTrue(b["oldest_version"].startswith("2026-11-15T00:00"))
        legacy = (self.sp / "backup-b").read_text()
        self.assertRegex(legacy, r"(?m)^last=.+\ncurrent=.+\nversions=.+ in 1 runs, kept 30 days\nbudget=1\.0G$")
        self.assertFalse((self.sp / "backup-b.error").exists())

    def test_changes_since(self):
        recent, old = self.stamp(2), self.stamp(10)
        self.put(f"journal/{recent}.txt", "+ new file.txt\n* تقارير/ملف 1.xlsx\n")
        self.put(f"journal/{old}.txt", "- gone.txt\n")
        r = self.run_core("changes", "--backup", "b", "--since", "7d")
        lines = r.stdout.splitlines()
        self.assertEqual(len(lines), 2, r.stdout)
        self.assertEqual([ln.split(" ", 2)[1:] for ln in lines], [["+", "new file.txt"], ["*", "تقارير/ملف 1.xlsx"]])
        self.assertTrue(datetime.fromisoformat(lines[0].split(" ")[0]))
        r = self.run_core("changes", "--since", "30d", "--json")
        out = json.loads(r.stdout)
        self.assertEqual(len(out), 3)
        self.assertEqual({x["backup"] for x in out}, {"b"})
        self.assertEqual(out[0]["path"], "gone.txt", "oldest first")

    def test_versions_query(self):
        self.put("versions/2026-11-01T0000/Reports/Q1.xlsx", b"12345")
        self.put("versions/2026-11-15T0000/Reports/q1.xlsx", b"123")
        self.put("versions/2026-11-15T0000/other.txt", b"1")
        out = json.loads(self.run_core("versions", "b", "q1").stdout)
        self.assertEqual(out, [{"path": "Reports/q1.xlsx", "stamp": "2026-11-15T0000", "size": 3},
                               {"path": "Reports/Q1.xlsx", "stamp": "2026-11-01T0000", "size": 5}])
        self.assertEqual(len(json.loads(self.run_core("versions", "b").stdout)), 3)

    def test_restore_unicode_path(self):
        rel = "تقارير/ملف 1.xlsx"
        self.put(f"versions/2026-11-15T0000/{rel}", "old version")
        self.put(f"current/{rel}", "current version")
        r = self.run_core("restore", "b", rel, "--version", "2026-11-15T0000")
        first = self.home / "Restored/b/تقارير/ملف 1.xlsx"
        self.assertEqual(r.stdout.strip(), str(first))
        self.assertEqual(first.read_text(), "old version")
        r = self.run_core("restore", "b", rel)
        second = self.home / "Restored/b/تقارير/ملف 1 (2).xlsx"
        self.assertEqual(r.stdout.strip(), str(second))
        self.assertEqual(second.read_text(), "current version")
        self.assertEqual(first.read_text(), "old version", "never overwritten")
        r = self.run_core("restore", "b", rel)
        self.assertTrue(r.stdout.strip().endswith("ملف 1 (3).xlsx"))

    def test_restore_awkward_names(self):
        rel = 'Q1 #2 %/it\'s "x".xlsx'
        self.put(f"current/{rel}", "now")
        self.put(f"versions/2026-11-15T0000/{rel}", "then")
        first = self.home / "Restored/b" / rel
        self.assertEqual(self.run_core("restore", "b", rel).stdout.strip(), str(first))
        second = self.home / 'Restored/b/Q1 #2 %/it\'s "x" (2).xlsx'
        r = self.run_core("restore", "b", rel, "--version", "2026-11-15T0000")
        self.assertEqual(r.stdout.strip(), str(second))
        self.assertEqual((first.read_text(), second.read_text()), ("now", "then"))
        out = json.loads(self.run_core("versions", "b", "#2 %").stdout)
        self.assertEqual([x["path"] for x in out], [rel])

    def test_restore_refuses_escapes(self):
        self.put("current/a.txt", "a")
        (self.home / "secret.txt").write_text("s")
        for args in (["../../../secret.txt"], ["/etc/passwd"], ["a.txt", "--version", "../current"],
                     ["missing.txt"]):
            r = self.run_core("restore", "b", *args, check=False)
            self.assertNotEqual(r.returncode, 0, args)
        r = self.run_core("restore", "../b", "a.txt", check=False)
        self.assertNotEqual(r.returncode, 0)
        self.assertFalse((self.home / "Restored").exists() and any((self.home / "Restored").rglob("secret.txt")))


if __name__ == "__main__":
    unittest.main()
