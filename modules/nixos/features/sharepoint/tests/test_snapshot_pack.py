import hashlib
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

import sp_snapshot_pack as sp  # noqa: E402

PART = 1 << 20


def build_tree(root):
    def w(rel, data=b"x"):
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)
        os.utime(p, (1_700_000_000, 1_700_000_000))

    w("Site A/Documents/x.docx", os.urandom(3 << 20))
    w("-dash/Docs/y", b"dash")
    w("Ｑ？ name␠/z.txt", b"zed")
    (root / "Empty/Lib").mkdir(parents=True)
    w("_snapshot/state.json", b"{}")
    w("_snapshot/lock", b"1")
    w("_snapshot/incoming/p", b"partial")
    w("Site A/_snapshot/lock", b"real content")
    w("README.txt", b"hello")


class Store:
    """A `put` that keeps what it receives, in memory."""

    def __init__(self):
        self.parts = {}

    def __call__(self, key, stream):
        self.parts[key] = stream.read()


def files(root):
    out = {}
    for p in sorted(root.rglob("*")):
        rel = p.relative_to(root).as_posix()
        out[rel] = None if p.is_dir() else (p.read_bytes(), int(p.stat().st_mtime))
    return out


class PackCase(unittest.TestCase):
    def setUp(self):
        self._t = tempfile.TemporaryDirectory()
        self.addCleanup(self._t.cleanup)
        self.root = Path(self._t.name) / "src"
        self.root.mkdir()
        build_tree(self.root)
        self.store = Store()
        self.manifest = sp.pack(self.root, self.store, part_bytes=PART)


class TestPack(PackCase):
    def test_round_trip(self):
        out = Path(self._t.name) / "out"
        out.mkdir()
        for arc in self.manifest["archives"]:
            data = b"".join(self.store.parts[p["key"]] for p in arc["parts"])
            subprocess.run(
                "zstd -d | tar -x -C " + str(out), shell=True, input=data, check=True
            )
        want = files(self.root)
        for gone in ("_snapshot/lock", "_snapshot/incoming", "_snapshot/incoming/p"):
            del want[gone]
        self.assertEqual(files(out), want)
        self.assertIn("Empty/Lib", want)
        self.assertFalse((out / "_snapshot/lock").exists())
        self.assertFalse((out / "_snapshot/incoming").exists())

    def test_parts_sizes_and_hashes(self):
        self.assertEqual(self.manifest["version"], 1)
        self.assertEqual(self.manifest["part_bytes"], PART)
        multi = 0
        for arc in self.manifest["archives"]:
            pat = re.compile(r"^archives/" + re.escape(arc["name"]) + r"\.tar\.zst\.\d{4}$")
            parts = arc["parts"]
            multi += len(parts) > 1
            for i, p in enumerate(parts):
                self.assertRegex(p["key"], pat)
                self.assertTrue(p["key"].endswith(f".{i:04d}"))
                data = self.store.parts[p["key"]]
                self.assertEqual(p["bytes"], len(data))
                self.assertEqual(p["sha256"], hashlib.sha256(data).hexdigest())
                if i < len(parts) - 1:
                    self.assertEqual(len(data), PART)
                else:
                    self.assertTrue(0 < len(data) <= PART)
        self.assertGreater(multi, 0)

    def test_snapshot_archive_last(self):
        arcs = sp.archives(self.root)
        self.assertEqual(arcs[-1][1], ["_snapshot", "README.txt"])
        self.assertTrue(arcs[-1][0].endswith("-_snapshot"))
        names = [m for _, ms in arcs[:-1] for m in ms]
        self.assertEqual(names, sorted(names))
        self.assertEqual([n[:3] for n, _ in arcs], [f"{i:03d}" for i in range(len(arcs))])

    def test_no_readme(self):
        (self.root / "README.txt").unlink()
        self.assertEqual(sp.archives(self.root)[-1][1], ["_snapshot"])


class TestSlug(unittest.TestCase):
    def test_slug(self):
        for s in ("Ｑ？ a/b", "x" * 200, "Site A"):
            self.assertRegex(sp.slug(s), r"^[A-Za-z0-9._-]{1,60}$")
        self.assertEqual(sp.slug("ok-name_1.2"), "ok-name_1.2")
        self.assertTrue(sp.slug(""))


if __name__ == "__main__":
    unittest.main()
