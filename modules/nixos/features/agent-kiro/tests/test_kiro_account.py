#!/usr/bin/env python3
"""Tests for kiro_account.py — run via `python3 -m unittest discover`."""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE.parent / "kiro_account.py"
sys.path.insert(0, str(HERE.parent))

import kiro_account  # noqa: E402


class SyncFarmTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.share = self.root / "share"
        self.farm = self.root / "farm"

    def tearDown(self):
        self._tmp.cleanup()

    def test_links_share_entries(self):
        (self.share / "direnv").mkdir(parents=True)
        (self.share / "nvim").mkdir()
        kiro_account.sync_farm(self.share, self.farm)
        for name in ("direnv", "nvim"):
            p = self.farm / name
            self.assertTrue(p.is_symlink())
            self.assertEqual(os.readlink(p), str(self.share / name))
        self.assertTrue((self.farm / "kiro-cli").is_dir())
        self.assertFalse((self.farm / "kiro-cli").is_symlink())

    def test_kiro_cli_in_share_not_linked(self):
        (self.share / "kiro-cli").mkdir(parents=True)
        kiro_account.sync_farm(self.share, self.farm)
        self.assertFalse((self.farm / "kiro-cli").is_symlink())
        self.assertTrue((self.farm / "kiro-cli").is_dir())

    def test_new_entry_linked_on_rerun(self):
        self.share.mkdir()
        kiro_account.sync_farm(self.share, self.farm)
        (self.share / "foo").mkdir()
        kiro_account.sync_farm(self.share, self.farm)
        self.assertTrue((self.farm / "foo").is_symlink())

    def test_dangling_link_pruned(self):
        (self.share / "gone").mkdir(parents=True)
        kiro_account.sync_farm(self.share, self.farm)
        (self.share / "gone").rmdir()
        kiro_account.sync_farm(self.share, self.farm)
        self.assertFalse(os.path.lexists(self.farm / "gone"))

    def test_real_dir_in_farm_untouched(self):
        (self.share / "foo").mkdir(parents=True)
        (self.farm / "foo").mkdir(parents=True)
        (self.farm / "foo" / "keep").write_text("x")
        kiro_account.sync_farm(self.share, self.farm)
        self.assertFalse((self.farm / "foo").is_symlink())
        self.assertEqual((self.farm / "foo" / "keep").read_text(), "x")

    def test_farm_inside_share_not_self_linked(self):
        (self.share / "direnv").mkdir(parents=True)
        farm = self.share / "kiro-work"
        kiro_account.sync_farm(self.share, farm)
        kiro_account.sync_farm(self.share, farm)
        self.assertFalse(os.path.lexists(farm / "kiro-work"))
        self.assertTrue((farm / "direnv").is_symlink())

    def test_missing_share_dir(self):
        kiro_account.sync_farm(self.share, self.farm)
        self.assertEqual(sorted(p.name for p in self.farm.iterdir()), ["kiro-cli"])


class ExecTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.home = Path(self._tmp.name) / "home"
        (self.home / ".local/share/direnv").mkdir(parents=True)
        self.fake = Path(self._tmp.name) / "fake-kiro"
        self.fake.write_text(
            "#!%s\nimport json, os, sys\n"
            "print(json.dumps({'KIRO_HOME': os.environ.get('KIRO_HOME'),"
            " 'XDG_DATA_HOME': os.environ.get('XDG_DATA_HOME'), 'argv': sys.argv[1:]}))\n"
            % sys.executable
        )
        self.fake.chmod(0o755)

    def tearDown(self):
        self._tmp.cleanup()

    def run_wrapper(self, *args, env_extra=None):
        env = {"HOME": str(self.home), "PATH": os.environ.get("PATH", "")}
        env.update(env_extra or {})
        out = subprocess.run(
            [sys.executable, str(SCRIPT), *args, "--", str(self.fake), "whoami", "--format", "json"],
            env=env, capture_output=True, text=True, check=True,
        )
        return json.loads(out.stdout)

    def test_exec_env_with_data_dir(self):
        got = self.run_wrapper("--home-dir", ".kiro-work", "--data-dir", ".local/share/kiro-work")
        self.assertEqual(got["KIRO_HOME"], str(self.home / ".kiro-work"))
        self.assertEqual(got["XDG_DATA_HOME"], str(self.home / ".local/share/kiro-work"))
        self.assertEqual(got["argv"], ["whoami", "--format", "json"])
        self.assertTrue((self.home / ".local/share/kiro-work/direnv").is_symlink())

    def test_exec_env_without_data_dir(self):
        got = self.run_wrapper("--home-dir", ".kiro-x", env_extra={"XDG_DATA_HOME": "/somewhere"})
        self.assertEqual(got["KIRO_HOME"], str(self.home / ".kiro-x"))
        self.assertEqual(got["XDG_DATA_HOME"], "/somewhere")


if __name__ == "__main__":
    unittest.main()
