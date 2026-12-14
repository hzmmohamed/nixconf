import contextlib
import io
import json
import os
import stat
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_snapshot_job as job  # noqa: E402
from fakebin import FakeBin  # noqa: E402

CONF = "[tfc]\ntype = onedrive\ntoken = {\"access_token\":\"secret\"}\ndrive_id = b!x\n"

# aws: logs argv; `ssm get-parameter` prints CONF; `s3 cp` copies into/out of
# the dir BUCKET (the seed is missing unless BUCKET/seed/state.json exists).
FAKE_AWS = """
import json, shutil, sys
from pathlib import Path
with open(CALLS, "a") as f:
    f.write(json.dumps(sys.argv) + chr(10))
a = sys.argv[1:]
if a[:2] == ["ssm", "get-parameter"]:
    sys.stdout.write(CONF)
    sys.exit(0)
if a[:2] == ["s3", "cp"]:
    src, dst = a[2], a[3]
    if src.startswith("s3://"):
        p = Path(BUCKET) / src.split("/", 3)[3]
        if not p.exists():
            sys.stderr.write("fatal error: 404")
            sys.exit(1)
        Path(dst).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(p, dst)
        sys.exit(0)
    out = Path(BUCKET) / dst.split("/", 3)[3]
    out.parent.mkdir(parents=True, exist_ok=True)
    data = sys.stdin.buffer.read() if src == "-" else Path(src).read_bytes()
    out.write_bytes(data)
    sys.exit(0)
sys.exit(2)
"""

# sharepoint-core: logs argv, the remote, the conf's mode and whether a seed
# was there; writes one site folder; sleeps SLEEP (SIGTERM → 143), exits CODE.
FAKE_CORE = """
import json, os, signal, sys, time
from pathlib import Path
dest = Path(sys.argv[2])
conf = Path(os.environ["HOME"]) / ".config/rclone/rclone.conf"
with open(CALLS, "a") as f:
    f.write(json.dumps({
        "argv": sys.argv[1:],
        "remote": os.environ.get("SHAREPOINT_ACCOUNT_REMOTE"),
        "mode": oct(conf.stat().st_mode & 0o777) if conf.exists() else None,
        "conf": conf.read_text() if conf.exists() else None,
        "seeded": (dest / "_snapshot/state.json").exists(),
    }) + chr(10))
def term(*_):
    Path(TERMFILE).write_text("TERM")
    sys.exit(143)
signal.signal(signal.SIGTERM, term)
(dest / "Site A/Documents").mkdir(parents=True, exist_ok=True)
(dest / "Site A/Documents/x.txt").write_text("hello")
(dest / "_snapshot").mkdir(exist_ok=True)
(dest / "_snapshot/lock").write_text("1")
deadline = time.time() + SLEEP
while time.time() < deadline:
    time.sleep(0.05)
sys.exit(CODE)
"""


class JobCase(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.tmp = Path(t.name)
        self.fb = FakeBin(self.tmp / "fb")
        self.bucket = self.tmp / "bucket"
        self.bucket.mkdir()
        self.home = self.tmp / "home"
        self.home.mkdir()
        self.root = self.tmp / "snap"
        self.log = self.tmp / "snapshot-job.log"
        self.log.write_text("job started\n")
        self.termfile = self.tmp / "term"
        self.fb.add("shutdown")
        self.fb.add("poweroff")
        self._script("aws", FAKE_AWS, CALLS=str(self.fb.calls_dir / "aws.jsonl"),
                     BUCKET=str(self.bucket), CONF=CONF)
        env = {
            "PATH": f"{self.fb.bin_dir}:{os.environ.get('PATH', '')}",
            "HOME": str(self.home),
        }
        p = mock.patch.dict(os.environ, env)
        p.start()
        self.addCleanup(p.stop)
        os.environ.pop("XDG_CONFIG_HOME", None)
        os.environ.pop("RCLONE_CONFIG", None)
        os.environ.pop("SHAREPOINT_ACCOUNT_REMOTE", None)
        self.packed = []

    def _script(self, name, body, **consts):
        p = self.fb.bin_dir / name
        head = [f"#!{sys.executable}"] + [f"{k} = {v!r}" for k, v in consts.items()]
        p.write_text("\n".join(head) + "\n" + body)
        p.chmod(0o755)
        return p

    def core(self, code=0, sleep=0.0):
        core = self._script("fake-core", FAKE_CORE, CALLS=str(self.fb.calls_dir / "core.jsonl"),
                            TERMFILE=str(self.termfile), SLEEP=sleep, CODE=code)
        os.environ["SHAREPOINT_CORE"] = str(core)

    def fake_pack(self, root, put):
        self.packed.append({"term_seen": self.termfile.exists(), "root": Path(root)})
        put("archives/000-x.tar.zst.0000", io.BytesIO(b"part"))
        return {"version": 1, "created": "now", "part_bytes": 4, "archives": []}

    def run_job(self, deadline_s=60, pack=None):
        err = io.StringIO()
        try:
            with contextlib.redirect_stderr(err), contextlib.redirect_stdout(err):
                return job.run_job(self.root, "bkt", "/sp/conf", deadline_s,
                                   log=self.log, pack=pack or self.fake_pack)
        finally:
            self.output = err.getvalue()

    def aws_keys(self):
        """The S3 keys `aws s3 cp` wrote to, in order."""
        return [c[4].split("/", 3)[3] for c in self.fb.calls("aws")
                if c[1:3] == ["s3", "cp"] and c[4].startswith("s3://")]

    def conf(self):
        return self.home / ".config/rclone/rclone.conf"

    def assert_ended(self):
        self.assertIn("job.log", self.aws_keys())
        self.assertEqual((self.bucket / "job.log").read_text().splitlines()[0], "job started")
        self.assertEqual(len(self.fb.calls("poweroff")), 1)
        self.assertFalse(self.conf().exists())


class RunJob(JobCase):
    def test_order_of_setup(self):
        self.core(0)
        self.assertEqual(self.run_job(), 0)
        self.assertEqual(self.fb.calls("shutdown")[0][1:], ["-h", "+1440"])
        ssm = self.fb.calls("aws")[0]
        self.assertEqual(ssm[1:3], ["ssm", "get-parameter"])
        self.assertIn("--with-decryption", ssm)
        self.assertIn("/sp/conf", ssm)
        (call,) = self.fb.calls("core")
        self.assertEqual(call["argv"], ["snapshot", str(self.root), "--foreground", "--allow-not-mount"])
        self.assertEqual(call["remote"], "tfc")
        self.assertEqual(call["conf"], CONF)
        self.assertNotIn("secret", self.output)
        self.assert_ended()

    def test_signin_refused_short_circuits(self):
        self.core(6)
        self.assertEqual(self.run_job(), 6)
        self.assertEqual(self.packed, [])
        self.assertNotIn("manifest.json", self.aws_keys())
        self.assert_ended()

    def test_deadline_terminates_then_packs(self):
        self.core(0, sleep=30)
        self.assertEqual(self.run_job(deadline_s=1), 143)
        self.assertEqual(self.termfile.read_text(), "TERM")
        self.assertEqual(len(self.packed), 1)
        self.assertTrue(self.packed[0]["term_seen"])
        manifest = json.loads((self.bucket / "manifest.json").read_text())
        self.assertEqual(manifest["snapshot_exit"], 143)
        self.assert_ended()

    def test_manifest_last(self):
        import sp_snapshot_pack
        self.core(1)
        self.assertEqual(self.run_job(pack=sp_snapshot_pack.pack), 1)
        keys = [k for k in self.aws_keys() if k != "job.log"]
        self.assertEqual(keys[-1], "manifest.json")
        parts = [k for k in keys if k.startswith("archives/")]
        self.assertEqual([p.rsplit(".", 1)[0] for p in parts],
                         ["archives/000-Site_A.tar.zst", "archives/001-_snapshot.tar.zst"])
        self.assertLess(max(keys.index(p) for p in parts), keys.index("manifest.json"))
        manifest = json.loads((self.bucket / "manifest.json").read_text())
        self.assertEqual(manifest["snapshot_exit"], 1)
        self.assertEqual([p["key"] for a in manifest["archives"] for p in a["parts"]], parts)
        self.assert_ended()

    def test_seed_missing_ok(self):
        self.core(0)
        self.assertEqual(self.run_job(), 0)
        seed = [c for c in self.fb.calls("aws") if c[1:4] == ["s3", "cp", "s3://bkt/seed/state.json"]]
        self.assertEqual(seed[0][4], str(self.root / "_snapshot/state.json"))
        (call,) = self.fb.calls("core")
        self.assertFalse(call["seeded"])
        self.assertEqual(len(self.packed), 1)
        self.assert_ended()

    def test_seed_present_is_copied(self):
        (self.bucket / "seed").mkdir()
        (self.bucket / "seed/state.json").write_text("{}")
        self.core(0)
        self.run_job()
        (call,) = self.fb.calls("core")
        self.assertTrue(call["seeded"])

    def test_conf_permissions(self):
        self.core(0)
        self.run_job()
        (call,) = self.fb.calls("core")
        self.assertEqual(call["mode"], "0o600")
        self.assertFalse(self.conf().exists())

    def test_pack_failure_still_powers_off(self):
        def boom(root, put):
            raise RuntimeError("tar exited 2")
        self.core(0)
        self.assertEqual(self.run_job(pack=boom), 1)
        self.assertNotIn("manifest.json", self.aws_keys())
        self.assertIn("tar exited 2", self.output)
        self.assert_ended()

    def test_unexpected_error_powers_off(self):
        self.core(0)
        with mock.patch.object(job, "_snapshot", side_effect=KeyError("boom")):
            self.assertEqual(self.run_job(), 1)
        self.assertIn("Traceback", self.output)
        self.assert_ended()

    def test_bad_parameter_powers_off(self):
        self._script("aws", FAKE_AWS, CALLS=str(self.fb.calls_dir / "aws.jsonl"),
                     BUCKET=str(self.bucket), CONF="no section here\n")
        self.core(0)
        self.assertEqual(self.run_job(), 1)
        self.assertEqual(self.fb.calls("core"), [])
        self.assert_ended()

    def test_root_created(self):
        self.core(0)
        self.assertFalse(self.root.exists())
        self.run_job()
        self.assertTrue(self.root.is_dir())


class LogUploader(JobCase):
    def test_uploads_periodically(self):
        # >= 1 periodic upload (0.2 s period, 3 s snapshot) + the final one;
        # loose on purpose, for a loaded builder.
        self.core(0, sleep=3.0)
        err = io.StringIO()
        with contextlib.redirect_stderr(err), contextlib.redirect_stdout(err):
            job.run_job(self.root, "bkt", "/sp/conf", 60, log=self.log,
                        pack=self.fake_pack, log_every=0.2)
        self.assertGreaterEqual(self.aws_keys().count("job.log"), 2)


class JobSignalled(JobCase):
    def test_sigterm_still_cleans_up(self):
        """The 24 h shutdown SIGTERMs the job mid-run: finally still runs."""
        import signal
        import threading
        import time
        self.core(0, sleep=30)
        calls = self.fb.calls_dir / "core.jsonl"

        def kill_when_running():
            end = time.time() + 20
            while not calls.exists() and time.time() < end:
                time.sleep(0.05)
            os.kill(os.getpid(), signal.SIGTERM)

        before = signal.getsignal(signal.SIGTERM)
        threading.Thread(target=kill_when_running, daemon=True).start()
        with self.assertRaises(SystemExit) as cm:
            self.run_job()
        self.assertEqual(cm.exception.code, 143)
        self.assertEqual(self.termfile.read_text(), "TERM")  # the snapshot was stopped too
        self.assertEqual(self.packed, [])
        self.assertIs(signal.getsignal(signal.SIGTERM), before)
        self.assert_ended()

    def test_poweroff_failure_logged(self):
        self.fb.add("poweroff", exit=1)
        self.core(0)
        self.assertEqual(self.run_job(), 0)
        self.assertIn("poweroff exited 1", self.output)

    def test_poweroff_missing_logged(self):
        (self.fb.bin_dir / "poweroff").unlink()
        os.environ["PATH"] = str(self.fb.bin_dir) + ":" + os.path.dirname(sys.executable)
        self.core(0)
        self.assertEqual(self.run_job(), 0)
        self.assertIn("poweroff failed", self.output)


class Cli(unittest.TestCase):
    def test_verb_hidden_and_parsed(self):
        import sharepoint_core
        p = sharepoint_core.parser()
        self.assertNotIn("\n    snapshot-job", p.format_help())  # in the choices, not listed
        with mock.patch.object(job, "run_job", return_value=7) as rj:
            a = p.parse_args(["snapshot-job", "--bucket", "b", "--param", "/p"])
            self.assertEqual(a.fn(a), 7)
        args, kw = rj.call_args
        self.assertEqual(args[:4], (Path("/var/lib/snapshot"), "b", "/p", 20 * 3600))
        self.assertEqual(kw["log"], Path("/var/log/snapshot-job.log"))


if __name__ == "__main__":
    unittest.main()
