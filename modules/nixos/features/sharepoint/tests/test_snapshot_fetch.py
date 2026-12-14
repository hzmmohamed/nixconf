import contextlib
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_snapshot as snap  # noqa: E402
import sp_snapshot_fetch as sf  # noqa: E402
import sp_snapshot_pack as sp  # noqa: E402
from test_snapshot_pack import build_tree, files  # noqa: E402

PART = 1 << 20


class Bucket:
    """A dir `pack` wrote into; its `get` copies objects out and logs the keys."""

    def __init__(self, root):
        self.root = root
        self.calls = []
        self.corrupt = {}  # key -> how many more downloads come out corrupt

    def put(self, key, stream):
        p = self.root / key
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(stream.read())

    def get(self, key, path):
        self.calls.append(key)
        src = self.root / key
        if not src.exists():
            raise FileNotFoundError(f"s3://fake/{key}: not found")
        if self.corrupt.get(key):
            self.corrupt[key] -= 1
            data = bytearray(src.read_bytes())
            data[0] ^= 0xFF
            Path(path).write_bytes(bytes(data))
            return
        shutil.copyfile(src, path)

    def parts(self):
        return [k for k in self.calls if k != "manifest.json"]


class FetchCase(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.tmp = Path(self._t.name)
        self.src = self.tmp / "src"
        self.src.mkdir()
        self.dest = self.tmp / "drive"
        self.dest.mkdir()
        self.bucket = Bucket(self.tmp / "bucket")

    def pack(self, tree=build_tree):
        tree(self.src)
        self.manifest = sp.pack(self.src, self.bucket.put, part_bytes=PART)
        (self.bucket.root / "manifest.json").write_text(json.dumps(self.manifest))
        return self.manifest

    @property
    def incoming(self):
        return self.dest / "_snapshot" / "incoming"

    def progress(self):
        return json.loads((self.incoming / "progress.json").read_text())

    def run_quiet(self, fn, *a):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = fn(*a)
        return code, out.getvalue()

    def fetch(self, max_bytes=None, restart=False):
        return self.run_quiet(sf.fetch, self.dest, self.bucket.get, max_bytes, restart)

    def unpack(self):
        return self.run_quiet(sf.unpack, self.dest)

    def all_keys(self):
        return [p["key"] for a in self.manifest["archives"] for p in a["parts"]]


def big_snapshot_only(root):
    """Only the snapshot's own archive, 2.8 MiB of noise: three parts of up to 1 MiB."""
    (root / "_snapshot").mkdir()
    (root / "_snapshot" / "blob").write_bytes(os.urandom(2 * PART + PART * 8 // 10))


class TestFetchUnpack(FetchCase):
    def test_fetch_then_unpack_round_trip(self):
        self.pack()
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.unpack()[0], 0)
        want = files(self.src)
        for gone in ("_snapshot/lock", "_snapshot/incoming/p"):
            del want[gone]
        got = files(self.dest)
        for mine in ("_snapshot/lock", "_snapshot/incoming/manifest.json", "_snapshot/incoming/progress.json"):
            del got[mine]
        self.assertEqual(got, want)
        self.assertEqual(sorted(p.name for p in self.incoming.iterdir()), ["manifest.json", "progress.json"])
        prog = self.progress()
        self.assertEqual(prog["unpacked"], [a["name"] for a in self.manifest["archives"]])
        self.assertEqual(sorted(prog["verified"]), sorted(self.all_keys()))

    def test_budget_whole_parts(self):
        self.pack(big_snapshot_only)
        keys = self.all_keys()
        self.assertEqual(len(keys), 3)
        code, _ = self.fetch(max_bytes=PART * 5 // 2)
        self.assertEqual(code, 7)
        self.assertEqual(sorted(self.progress()["verified"]), keys[:2])
        self.assertEqual(self.bucket.parts(), keys[:2])
        self.bucket.calls.clear()
        code, _ = self.fetch(max_bytes=PART * 5 // 2)
        self.assertEqual(code, 0)
        self.assertEqual(self.bucket.parts(), keys[2:])
        self.assertEqual(sorted(self.progress()["verified"]), keys)

    def test_budget_below_one_part(self):
        self.pack(big_snapshot_only)
        code, out = self.fetch(max_bytes=10)
        self.assertEqual(code, 7)
        self.assertEqual(self.bucket.parts(), [])
        self.assertIn("1.0 MiB", out)
        self.assertIn(self.all_keys()[0], out)

    def test_no_manifest(self):
        code, out = self.fetch()
        self.assertEqual(code, 1)
        self.assertIn("manifest.json", out)
        self.assertFalse(self.incoming.exists())

    def test_bad_part_refetched_once(self):
        self.pack()
        first = self.all_keys()[0]
        self.bucket.corrupt[first] = 1
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.bucket.parts().count(first), 2)
        self.assertIn(first, self.progress()["verified"])

    def test_bad_part_twice_fails(self):
        self.pack()
        first = self.all_keys()[0]
        self.bucket.corrupt[first] = 2
        code, out = self.fetch()
        self.assertEqual(code, 1)
        self.assertEqual(self.bucket.parts().count(first), 2)
        self.assertNotIn(first, self.progress()["verified"])
        self.assertIn(first, out)
        self.assertFalse(any(p.name.endswith(".tmp") for p in self.incoming.iterdir()))

    def test_unpack_refuses_incomplete(self):
        self.pack()
        self.assertEqual(self.fetch()[0], 0)
        last = self.all_keys()[-1]
        (self.incoming / Path(last).name).unlink()
        code, out = self.unpack()
        self.assertEqual(code, 1)
        self.assertIn(last, out)
        self.assertEqual(sorted(p.name for p in self.dest.iterdir()), ["_snapshot"])
        self.assertEqual(sorted(p.name for p in (self.dest / "_snapshot").iterdir()), ["incoming", "lock"])
        self.assertEqual(self.progress()["unpacked"], [])

    def test_unpack_before_fetch(self):
        self.assertEqual(self.unpack()[0], 1)

    def test_unpack_resumes(self):
        self.pack()
        self.assertEqual(self.fetch()[0], 0)
        first = self.manifest["archives"][0]
        prog = self.progress()
        prog["unpacked"] = [first["name"]]
        (self.incoming / "progress.json").write_text(json.dumps(prog))
        for p in first["parts"]:
            (self.incoming / Path(p["key"]).name).unlink()
        self.assertEqual(self.unpack()[0], 0)
        top = sorted(p.name for p in self.dest.iterdir())
        self.assertNotIn(first["members"][0], top)
        for arc in self.manifest["archives"][1:]:
            for m in arc["members"]:
                self.assertIn(m, top)
        self.assertEqual(self.progress()["unpacked"], [a["name"] for a in self.manifest["archives"]])

    def test_lock_held(self):
        self.pack()
        with contextlib.redirect_stdout(io.StringIO()):
            held = snap._lock(self.dest)
        self.addCleanup(held.close)
        self.assertEqual(self.fetch()[0], 5)
        self.assertEqual(self.bucket.calls, [])
        self.assertEqual(self.unpack()[0], 5)

    def test_snapshot_state_superseded(self):
        self.pack()
        archived = (self.src / "_snapshot" / "state.json").read_bytes()
        (self.dest / "_snapshot").mkdir()
        (self.dest / "_snapshot" / "state.json").write_text('{"old": true, "padding": "' + "x" * 100 + '"}')
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.unpack()[0], 0)
        self.assertEqual((self.dest / "_snapshot" / "state.json").read_bytes(), archived)

    def test_fetch_again_after_unpack_fetches_nothing(self):
        self.pack()
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.unpack()[0], 0)
        self.bucket.calls.clear()
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.bucket.parts(), [])

    def new_job(self):
        self.manifest["created"] = "2026-12-01T00:00:00+00:00"
        (self.bucket.root / "manifest.json").write_text(json.dumps(self.manifest))
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.unpack()[0], 0)
        (self.src / "-dash/Docs/y").write_bytes(b"changed")
        self.manifest = sp.pack(self.src, self.bucket.put, part_bytes=PART)
        self.manifest["created"] = "2026-12-14T00:00:00+00:00"
        (self.bucket.root / "manifest.json").write_text(json.dumps(self.manifest))
        self.bucket.calls.clear()

    def test_new_job_refused_without_restart(self):
        self.pack()
        self.new_job()
        (self.incoming / "stray.tmp").write_bytes(b"x")
        before = sorted(p.name for p in self.incoming.iterdir())
        prog = self.progress()
        code, out = self.fetch()
        self.assertEqual(code, 1)
        self.assertIn("2026-12-01T00:00:00+00:00", out)
        self.assertIn("2026-12-14T00:00:00+00:00", out)
        self.assertIn("--restart", out)
        self.assertEqual(self.bucket.parts(), [])
        self.assertEqual(sorted(p.name for p in self.incoming.iterdir()), before)
        self.assertEqual(self.progress(), prog)

    def test_new_job_restart_keeps_same_parts(self):
        self.pack()
        self.new_job()
        (self.incoming / "stray.tmp").write_bytes(b"x")
        (self.incoming / "a-dir").mkdir()
        self.assertEqual(self.fetch(restart=True)[0], 0)
        self.assertFalse((self.incoming / "stray.tmp").exists())
        self.assertTrue((self.incoming / "a-dir").is_dir())
        self.assertEqual(sorted(self.bucket.parts()), sorted(self.all_keys()))
        self.assertEqual(self.unpack()[0], 0)
        self.assertEqual((self.dest / "-dash/Docs/y").read_bytes(), b"changed")

    def test_corrupt_progress(self):
        self.pack()
        self.assertEqual(self.fetch()[0], 0)
        (self.incoming / "progress.json").write_text('{"verified": ')
        code, out = self.fetch()
        self.assertEqual(code, 1)
        self.assertIn("progress.json is corrupt", out)
        code, out = self.unpack()
        self.assertEqual(code, 1)
        self.assertIn("progress.json is corrupt", out)
        self.assertEqual(sorted(p.name for p in self.dest.iterdir()), ["_snapshot"])

    def test_corrupt_drive_manifest(self):
        self.pack()
        self.assertEqual(self.fetch()[0], 0)
        (self.incoming / "manifest.json").write_text("not json")
        code, out = self.unpack()
        self.assertEqual(code, 1)
        self.assertIn("manifest.json is corrupt", out)
        code, out = self.fetch()
        self.assertEqual(code, 1)
        self.assertIn("created unreadable", out)

    def test_unknown_manifest_keys_ignored(self):
        self.pack()
        self.manifest["snapshot_exit"] = 0
        (self.bucket.root / "manifest.json").write_text(json.dumps(self.manifest))
        self.assertEqual(self.fetch()[0], 0)
        self.assertEqual(self.unpack()[0], 0)


class TestSize(unittest.TestCase):
    def test_parse_size(self):
        self.assertEqual(sf.parse_size("20G"), 20 * 2**30)
        self.assertEqual(sf.parse_size("500M"), 500 * 2**20)
        self.assertEqual(sf.parse_size("1T"), 2**40)
        self.assertEqual(sf.parse_size("4096"), 4096)
        for bad in ("", "G", "1.5G", "-1G", "10X"):
            with self.assertRaises(ValueError):
                sf.parse_size(bad)


class TestCli(FetchCase):
    def cli(self, *argv):
        import sharepoint_core as core
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = core.main(list(argv))
        return code, out.getvalue() + err.getvalue()

    def test_drive_gone(self):
        gone = str(self.tmp / "nope")
        self.assertEqual(self.cli("snapshot-fetch", gone, "--bucket", "b", "--allow-not-mount")[0], 4)
        self.assertEqual(self.cli("snapshot-unpack", gone, "--allow-not-mount")[0], 4)
        # a plain dir is not a mount point
        self.assertEqual(self.cli("snapshot-unpack", str(self.dest))[0], 4)

    def test_cli_wires_bucket_and_budget(self):
        seen = {}

        def fake_fetch(dest, get, max_bytes, restart):
            seen.update(dest=dest, max_bytes=max_bytes, restart=restart)
            return 7

        orig = sf.fetch
        sf.fetch = fake_fetch
        self.addCleanup(setattr, sf, "fetch", orig)
        code, _ = self.cli("snapshot-fetch", str(self.dest), "--bucket", "b", "--max-transfer", "20G",
                           "--allow-not-mount")
        self.assertEqual(code, 7)
        self.assertEqual(seen, {"dest": self.dest, "max_bytes": 20 * 2**30, "restart": False})
        self.cli("snapshot-fetch", str(self.dest), "--bucket", "b", "--restart", "--allow-not-mount")
        self.assertEqual(seen, {"dest": self.dest, "max_bytes": None, "restart": True})


if __name__ == "__main__":
    unittest.main()
