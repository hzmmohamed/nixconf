import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_write  # noqa: E402
from fakegraph import FakeGraph, fake_rclone  # noqa: E402
from test_core import SCRIPT, CoreCase  # noqa: E402

WEB = "https://t.sharepoint.com/sites/x/Shared Documents"
SEL = "?$select=lastModifiedBy,lastModifiedDateTime"
LAUNCHER_ONLY = "allow-write is for you, from a terminal or the launcher, not for agents"


class WriteCase(CoreCase):
    def setUp(self):
        super().setUp()
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "remotes.json").write_text(json.dumps({"alex": {
            "site": "X", "library": "Docs", "web_url": WEB, "drive_id": "b!D"}}))
        self.mnt = self.home / "sharepoint/alex"
        for d in ("Proposals/2026", "Proposals-old", "Contracts"):
            (self.mnt / d).mkdir(parents=True)
        self.cfg = self.home / ".config/sharepoint/writable.json"

    def core(self, *args, env=None):
        """The core with stdin not a terminal (as an agent runs it)."""
        return subprocess.run([sys.executable, str(SCRIPT), *args], capture_output=True, text=True,
                              stdin=subprocess.DEVNULL, env=env or self.env, timeout=30)

    def launcher(self, *args):
        return self.core(*args, env=dict(self.env, SHAREPOINT_FROM_LAUNCHER="1"))

    def file_entries(self):
        return json.loads(self.cfg.read_text())

    def where(self, rel, *extra):
        r = self.core("where", str(self.mnt / rel), *extra)
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout)


class AllowTests(WriteCase):
    def test_allow_write_refuses_without_tty(self):
        self.cfg.parent.mkdir(parents=True)
        self.cfg.write_text("[]")
        for verb in ("allow-write", "deny-write"):
            r = self.core(verb, "alex:Proposals")
            self.assertEqual(r.returncode, 4, r.stderr)
            self.assertIn(f"{verb} is for you, from a terminal or the launcher, not for agents", r.stderr)
        self.assertIn(LAUNCHER_ONLY, self.core("allow-write", "alex:Proposals").stderr)
        self.assertEqual(self.cfg.read_text(), "[]", "unchanged")
        r = self.core("allow-write", "alex:Proposals", env=dict(self.env, SHAREPOINT_FROM_LAUNCHER="0"))
        self.assertEqual(r.returncode, 4)

    def test_allow_from_launcher_env_and_deny(self):
        r = self.launcher("allow-write", "alex:/Proposals/")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("alex:Proposals", r.stdout)
        r = self.launcher("allow-write", str(self.mnt / "Contracts"))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.launcher("allow-write", "alex:proposals").returncode, 0, "already: no duplicate")
        e = self.file_entries()
        self.assertEqual([(x["remote"], x["path"]) for x in e], [("alex", "Proposals"), ("alex", "Contracts")])
        self.assertTrue(all(x["added"] for x in e))
        w = json.loads(self.core("writable", "--json").stdout)
        self.assertEqual([(x["remote"], x["path"], x["nix"]) for x in w],
                         [("alex", "Proposals", False), ("alex", "Contracts", False)])
        self.assertIn("alex:Contracts", self.core("writable").stdout)
        r = self.launcher("deny-write", "alex:PROPOSALS")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual([x["path"] for x in self.file_entries()], ["Contracts"])
        # A subfolder of an allowed folder can't be denied on its own.
        (self.mnt / "Contracts/Old").mkdir()
        r = self.launcher("deny-write", str(self.mnt / "Contracts/Old"))
        self.assertEqual(r.returncode, 1)
        self.assertIn("alex:Contracts", r.stderr)
        self.assertEqual([x["path"] for x in self.file_entries()], ["Contracts"])

    def test_allow_write_rejects_file_and_outside_paths(self):
        (self.mnt / "Contracts/a.pdf").write_text("x")
        outside = self.root / "elsewhere"
        outside.mkdir()
        for target in (str(self.mnt / "Contracts/a.pdf"), str(outside), str(self.mnt / "Nope"), "zed:Proposals",
                       "alex:../x"):
            r = self.launcher("allow-write", target)
            self.assertEqual(r.returncode, 2, (target, r.stderr))
        self.assertFalse(self.cfg.exists())

    def test_nix_entries_cannot_be_denied(self):
        self.env["SHAREPOINT_NIX_WRITABLE"] = "alex:Shared/Out\n\nalex:"
        w = json.loads(self.core("writable", "--json").stdout)
        self.assertEqual([(x["remote"], x["path"], x["nix"]) for x in w],
                         [("alex", "Shared/Out", True), ("alex", "", True)])
        r = self.launcher("deny-write", "alex:shared/out")
        self.assertEqual(r.returncode, 1)
        self.assertIn("host config", r.stderr)
        self.assertIn("(host config)", self.core("writable").stdout)

    def test_nix_entry_wins_over_the_same_file_entry(self):
        self.assertEqual(self.launcher("allow-write", "alex:Proposals").returncode, 0)
        self.env["SHAREPOINT_NIX_WRITABLE"] = "alex:proposals"
        w = json.loads(self.core("writable", "--json").stdout)
        self.assertEqual([(x["remote"], x["path"], x["nix"]) for x in w], [("alex", "Proposals", True)])
        r = self.launcher("deny-write", "alex:Proposals")
        self.assertEqual(r.returncode, 1)
        self.assertIn("comes from the host config", r.stderr)
        self.assertEqual(json.loads(self.core("writable", "--json").stdout)[0]["nix"], True)
        # Covered by the host config: no file entry added.
        r = self.launcher("allow-write", str(self.mnt / "Proposals/2026"))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("host config", r.stdout)
        self.assertEqual([x["path"] for x in self.file_entries()], ["Proposals"])


class CheckTests(WriteCase):
    """`writable --check`, `writable --signed-in`: the launcher asks, the core answers."""

    def check(self, target, *extra):
        r = self.core("writable", "--check", target, *extra, "--json")
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout)

    def test_writable_check(self):
        self.assertEqual(self.launcher("allow-write", "alex:Proposals").returncode, 0)
        got = self.check("alex:proposals", "--dir")
        self.assertEqual((got["allowed"], got["exact"], got["nix"], got["why"]), (True, True, False, None))
        self.assertEqual(got["entry"]["path"], "Proposals")
        got = self.check("alex:Proposals/2026", "--dir")
        self.assertEqual((got["allowed"], got["exact"], got["entry"]["path"]), (True, False, "Proposals"))
        # A file is checked by its folder: exact for the folder it sits in.
        got = self.check("alex:Proposals/a.docx")
        self.assertEqual((got["allowed"], got["exact"]), (True, True))
        got = self.check("alex:Proposals-old", "--dir")
        self.assertEqual((got["allowed"], got["entry"], got["exact"]), (False, None, False))
        self.assertEqual(got["why"], sp_write.refusal("alex", "Proposals-old", is_dir=True))

    def test_writable_check_nix_entry_and_bad_target(self):
        env = dict(self.env, SHAREPOINT_NIX_WRITABLE="alex:")
        r = self.core("writable", "--check", "alex:Contracts/x.pdf", "--json", env=env)
        got = json.loads(r.stdout)
        self.assertEqual((got["allowed"], got["nix"], got["exact"], got["entry"]["path"]), (True, True, False, ""))
        r = self.core("writable", "--check", "nolib:x", "--json")
        self.assertEqual(r.returncode, 2)

    def test_writable_signed_in_exit_code(self):
        r = self.core("writable", "--signed-in")
        self.assertEqual(r.returncode, 6, "the fake rclone fails: no write sign-in")
        self.fb.add("rclone", stdout="sharepoint-nix:\nsharepoint-write:\nalex:\n")
        self.assertEqual(self.core("writable", "--signed-in").returncode, 0)


class AllowedTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.tmp / "sharepoint").mkdir()
        (self.tmp / "sharepoint/writable.json").write_text(json.dumps(
            [{"remote": "alex", "path": "Proposals", "added": "x"}]))
        self.enterContext(mock.patch.dict(os.environ, {
            "XDG_CONFIG_HOME": str(self.tmp), "XDG_STATE_HOME": str(self.tmp / "state"),
            "SHAREPOINT_NIX_WRITABLE": "bob:"}))

    def test_writable_prefix_is_segment_wise(self):
        a = sp_write.allowed
        self.assertEqual(a("alex", "proposals/x.docx"), (True, "Proposals"))
        self.assertEqual(a("alex", "Proposals/2026/y.md"), (True, "Proposals"))
        self.assertEqual(a("alex", "Proposals-old/z"), (False, None))
        self.assertEqual(a("alex", "Contracts/a.pdf"), (False, None))
        self.assertEqual(a("alex", "Proposals"), (False, None), "a file named Proposals sits in the library root")
        self.assertEqual(a("alex", "Proposals", True), (True, "Proposals"), "the folder itself")
        self.assertEqual(a("ALEX", "proposals/x.docx"), (False, None), "remotes are names, not paths")
        self.assertEqual(a("bob", "top.docx"), (True, ""), "'' allows the whole library")

    def test_refusal_text(self):
        self.assertEqual(sp_write.refusal("alex", "Contracts/2026/a.pdf"),
                         "write no: agents may not write in Contracts. Ask the owner, or put a new file in a "
                         "folder that allows it.")
        self.assertIn("in Contracts.", sp_write.refusal("alex", "Contracts", is_dir=True))
        self.assertIn("in alex.", sp_write.refusal("alex", "Contracts"), "a file in the root: the library")


class WhereTests(WriteCase):
    def test_where_reports_write_and_refusal_text(self):
        self.launcher("allow-write", "alex:Proposals")
        f = self.mnt / "Proposals/2026/y.md"
        f.write_text("x")
        os.utime(f, (1764583200, 1764583200))
        w = self.where("Proposals/2026/y.md", "--offline")
        self.assertEqual(w["write"], {"allowed": True, "how": "sharepoint edit <file>, then sharepoint send",
                                      "why": None, "signed_in": False})
        self.assertEqual(w["changed"], {"when": None, "by": None}, "offline: never the local mtime")
        w = self.where("Contracts/a.pdf", "--offline")
        self.assertEqual(w["write"], {"allowed": False, "how": None, "signed_in": False, "why":
                                      "write no: agents may not write in Contracts. Ask the owner, or put a new "
                                      "file in a folder that allows it."})
        self.assertEqual(w["changed"], {"when": None, "by": None})
        w = self.where("Contracts", "--offline")
        self.assertIn("may not write in Contracts.", w["write"]["why"], "a folder is named as itself")
        w = self.where("top.docx", "--offline")
        self.assertIn("may not write in Docs.", w["write"]["why"])
        self.assertTrue(self.where("Proposals", "--offline")["write"]["allowed"], "the allowed folder itself")
        self.assertEqual(self.fb.calls("rclone")[-1][1:], ["listremotes"])

    def test_where_changed_by_from_graph_and_write_signin(self):
        self.launcher("allow-write", "alex:Proposals")
        with FakeGraph() as g:
            fake_rclone(self.fb, {"acct": {"type": "onedrive", "token": json.dumps({"access_token": "R"})},
                                  "sharepoint-write": {"type": "onedrive"}})
            self.env.update(SHAREPOINT_GRAPH_URL=g.url, SHAREPOINT_ACCOUNT_REMOTE="acct")
            g.route("GET", f"/drives/b!D/root:/Proposals/a #1.docx{SEL}",
                    {"lastModifiedDateTime": "2026-12-01T10:00:00Z",
                     "lastModifiedBy": {"user": {"displayName": "Sam"}}})
            w = self.where("Proposals/a #1.docx")
            self.assertEqual(w["changed"], {"when": "2026-12-01T10:00:00Z", "by": "Sam"})
            self.assertTrue(w["write"]["signed_in"])
            self.assertEqual(g.calls[-1][2].get("Authorization"), "Bearer R")
            # Not on SharePoint (404): nulls, still exit 0.
            w = self.where("Contracts/b.pdf")
            self.assertEqual(w["changed"], {"when": None, "by": None})
            # --offline: no Graph call at all.
            n = len(g.calls)
            self.where("Proposals/a #1.docx", "--offline")
            self.assertEqual(len(g.calls), n)
        # Graph unreachable: nulls, exit 0.
        self.assertEqual(self.where("Proposals/a #1.docx")["changed"], {"when": None, "by": None})

    def test_where_changed_survives_signin_errors(self):
        fake_rclone(self.fb, {"acct": {"type": "onedrive"}}, lsf_exit=1,
                    lsf_stderr="couldn't fetch token: invalid_grant: AADSTS700082 expired")
        self.env.update(SHAREPOINT_GRAPH_URL="http://127.0.0.1:9", SHAREPOINT_ACCOUNT_REMOTE="acct")
        w = self.where("Contracts/a.pdf")
        self.assertEqual(w["changed"], {"when": None, "by": None})
        self.assertFalse(w["write"]["signed_in"])

    def test_where_one_deadline_when_config_dump_hangs(self):
        script = self.fb.bin_dir / "rclone"
        script.write_text("\n".join([
            f"#!{sys.executable}",
            "import sys, time",
            "a = sys.argv[1:]",
            # Each step slow but within its own limit; only one deadline
            # keeps the sum under 12 s (per-step limits alone: 2.5 + 5 + 6).
            "if a[:1] == ['listremotes']:",
            "    time.sleep(2.5)",
            "    print('acct:')",
            "    sys.exit(0)",
            "if a[:1] == ['lsf']:",
            "    time.sleep(5)",
            "    sys.exit(0)",
            "time.sleep(30)",  # config dump hangs
        ]) + "\n")
        script.chmod(0o755)
        self.env.update(SHAREPOINT_GRAPH_URL="http://127.0.0.1:9", SHAREPOINT_ACCOUNT_REMOTE="acct")
        t = time.monotonic()
        w = self.where("Contracts/a.pdf")
        self.assertLess(time.monotonic() - t, 12)
        self.assertEqual(w["changed"], {"when": None, "by": None})
        self.assertFalse(w["write"]["signed_in"])

    def test_where_stays_quick_when_rclone_hangs(self):
        self.fb.add("rclone", sleep=30)
        self.env.update(SHAREPOINT_GRAPH_URL="http://127.0.0.1:9", SHAREPOINT_ACCOUNT_REMOTE="acct")
        t = time.monotonic()
        w = self.where("Contracts/a.pdf")
        self.assertLess(time.monotonic() - t, 12)
        self.assertEqual(w["changed"], {"when": None, "by": None})
        self.assertFalse(w["write"]["signed_in"])


class LocateTests(WriteCase):
    def test_open_where_agree_on_drafts(self):
        self.env["SHAREPOINT_DRAFTS_DIR"] = str(self.home / "sharepoint-drafts")
        dr = self.home / "sharepoint-drafts/alex/Proposals/p.docx"
        dr.parent.mkdir(parents=True)
        dr.write_text("d")
        w = json.loads(self.core("where", str(dr), "--offline").stdout)
        self.assertEqual((w["source"], w["kind"]), ("alex:Proposals/p.docx", "draft"))
        r = self.core("open", str(dr), "--json")
        self.assertEqual(r.returncode, 0, r.stderr)
        o = json.loads(r.stdout)
        self.assertEqual((o["remote"], o["rel"]), ("alex", "Proposals/p.docx"))


if __name__ == "__main__":
    unittest.main()
