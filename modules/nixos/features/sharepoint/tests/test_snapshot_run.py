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


if __name__ == "__main__":
    unittest.main()
