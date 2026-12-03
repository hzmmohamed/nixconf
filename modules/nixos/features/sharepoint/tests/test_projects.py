import hashlib
import html
import json
import os
import shutil
import subprocess
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from test_core import CoreCase  # noqa: E402

REMOTE = "32-wri-numo"
WEB = "https://t.sharepoint.com/sites/WRINUMO/Shared Documents"


class ProjectCase(CoreCase):
    def setUp(self):
        super().setUp()
        self.tfc = self.home / "work/tfc"
        self.legacy_root = self.tfc / "sharepoint"
        self.run_dir = self.root / "run"
        self.env.update(SHAREPOINT_PROJECTS_DIR=str(self.tfc), SHAREPOINT_MOUNT_DIR=str(self.legacy_root),
                        SHAREPOINT_NIX_MOUNTS="", XDG_RUNTIME_DIR=str(self.run_dir),
                        SHAREPOINT_DRAFTS_DIR=str(self.home / "sharepoint-drafts"))
        self.sp.mkdir(parents=True, exist_ok=True)
        self.write({REMOTE: {"site": "WRI NUMO", "library": "Documents", "web_url": WEB}})

    def write(self, remotes):
        (self.sp / "remotes.json").write_text(json.dumps(remotes, ensure_ascii=False))

    def remotes(self):
        return json.loads((self.sp / "remotes.json").read_text())

    def mount_dir(self, remote=REMOTE, *extra):
        return self.run_core("mount-dir", remote, *extra).stdout.strip()

    def proj(self):
        return self.tfc / "wri-numo"


class ProjectTests(ProjectCase):
    def test_migrate_assigns_project_and_mount_dir(self):
        self.assertEqual(self.mount_dir(), str(self.legacy_root / REMOTE), "legacy until migrated")
        r = self.run_core("migrate-projects")
        self.assertIn(f"{REMOTE} → {self.proj() / 'Documents'}", r.stdout)
        self.assertEqual(self.mount_dir(), str(self.proj() / "Documents"))
        marker = json.loads((self.proj() / ".sharepoint-project.json").read_text())
        md = (self.proj() / "AGENTS.md").read_bytes()
        self.assertEqual(marker, {"slug": "wri-numo", "site_url": "https://t.sharepoint.com/sites/WRINUMO",
                                  "site_name": "WRI NUMO", "agents_md_sha256": hashlib.sha256(md).hexdigest()})
        e = self.remotes()[REMOTE]
        self.assertEqual((e["project"], e["site_url"]), ("wri-numo", "https://t.sharepoint.com/sites/WRINUMO"))

    def test_migrate_dry_run_changes_nothing(self):
        r = self.run_core("migrate-projects", "--dry-run")
        self.assertIn(f"{REMOTE} → {self.proj() / 'Documents'}", r.stdout)
        self.assertNotIn("project", self.remotes()[REMOTE])
        self.assertFalse(self.proj().exists())

    def plan(self, url, *extra):
        r = self.run_core("project-plan", url, *extra, "--json", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout)

    def test_project_plan_follows_assign_and_creates_nothing(self):
        # A new site: its slug; a folder that isn't ours is skipped (-2).
        (self.tfc / "alex-paratransit").mkdir(parents=True)
        url = "https://t.sharepoint.com/sites/AlexParatransit"
        self.assertEqual(self.plan(url, "--site-name", "Alex Paratransit"),
                         {"slug": "alex-paratransit-2", "dir": str(self.tfc / "alex-paratransit-2"), "exists": False})
        self.assertFalse((self.tfc / "alex-paratransit-2").exists())
        # No Latin name: the address's last segment.
        self.assertEqual(self.plan("https://t.sharepoint.com/sites/Mashrou3", "--site-name", "مشروع")["slug"],
                         "mashrou3")
        # A site with a project already: that one, whatever the name.
        self.run_core("migrate-projects")
        got = self.plan("https://t.sharepoint.com/sites/WRINUMO/", "--site-name", "Other name")
        self.assertEqual(got, {"slug": "wri-numo", "dir": str(self.proj()), "exists": True})
        self.assertEqual(sorted(self.remotes()), [REMOTE], "nothing recorded")

    def test_project_plan_without_projects_dir(self):
        self.env["SHAREPOINT_PROJECTS_DIR"] = ""
        self.assertEqual(self.plan("https://t.sharepoint.com/sites/X", "--site-name", "X"),
                         {"slug": None, "dir": None, "exists": False})

    def test_project_slug_collision_and_arabic_site(self):
        self.proj().mkdir(parents=True)
        (self.proj() / "keep.txt").write_text("mine")
        (self.tfc / "mashrou3").write_text("a file")
        self.write({REMOTE: {"site": "WRI NUMO", "library": "Documents", "web_url": WEB},
                    "ar": {"site": "مشروع", "library": "Documents",
                           "web_url": "https://t.sharepoint.com/sites/Mashrou3/Shared Documents",
                           "site_url": "https://t.sharepoint.com/sites/Mashrou3"}})
        self.run_core("migrate-projects")
        self.assertEqual(self.mount_dir(), str(self.tfc / "wri-numo-2/Documents"))
        self.assertEqual(sorted(p.name for p in self.proj().iterdir()), ["keep.txt"], "existing entry untouched")
        self.assertEqual((self.proj() / "keep.txt").read_text(), "mine")
        self.assertEqual(self.remotes()["ar"]["project"], "mashrou3-2")
        self.assertEqual((self.tfc / "mashrou3").read_text(), "a file")
        self.assertEqual(json.loads((self.tfc / "mashrou3-2/.sharepoint-project.json").read_text())["site_name"],
                         "مشروع")
        # No collision: the Arabic name falls back to the site address.
        self.write({"ar": {"site": "مشروع", "library": "Documents",
                           "site_url": "https://t.sharepoint.com/sites/Mashrou3"}})
        (self.tfc / "mashrou3").unlink()
        shutil.rmtree(self.tfc / "mashrou3-2")
        self.run_core("migrate-projects")
        self.assertEqual(self.remotes()["ar"]["project"], "mashrou3")

    def test_same_site_libraries_share_a_project(self):
        self.write({REMOTE: {"site": "WRI NUMO", "library": "Documents", "web_url": WEB},
                    "numo-data": {"site": "WRI NUMO", "library": "Data/Raw",
                                  "web_url": "https://t.sharepoint.com/sites/WRINUMO/Data"},
                    "numo-offline": {"site": "WRI NUMO", "library": "offline",
                                     "web_url": "https://t.sharepoint.com/sites/WRINUMO/offline"}})
        self.run_core("migrate-projects")
        self.assertEqual(self.mount_dir("numo-data"), str(self.proj() / "Data-Raw"))
        self.assertEqual(self.mount_dir("numo-offline"), str(self.proj() / "offline (library)"))

    def test_legacy_mount_dir_becomes_symlink_only_when_empty(self):
        legacy = self.legacy_root / REMOTE
        legacy.mkdir(parents=True)
        self.run_core("migrate-projects")
        r = self.run_core("mount-dir", REMOTE, "--prepare")
        self.assertEqual(r.stdout.strip(), str(self.proj() / "Documents"))
        self.assertTrue((self.proj() / "Documents").is_dir())
        self.assertTrue(legacy.is_symlink())
        self.assertFalse(os.path.isabs(os.readlink(legacy)), "relative link")
        self.assertEqual(os.path.realpath(legacy), os.path.realpath(self.proj() / "Documents"))
        self.assertEqual((self.run_dir / "sharepoint" / f"mount-{REMOTE}").read_text().strip(),
                         str(self.proj() / "Documents"))
        # Again: the link stays.
        self.run_core("mount-dir", REMOTE, "--prepare")
        self.assertTrue(legacy.is_symlink())
        # A non-empty real dir is left alone, with a warning.
        legacy.unlink()
        legacy.mkdir()
        (legacy / "x.docx").write_text("x")
        r = self.run_core("mount-dir", REMOTE, "--prepare")
        self.assertFalse(legacy.is_symlink())
        self.assertEqual((legacy / "x.docx").read_text(), "x")
        self.assertIn(str(legacy), r.stderr)

    def test_new_remote_gets_project_on_remember(self):
        self.run_core("remember", "fresh", "--site", "New Site", "--library", "Documents",
                      "--web-url", "https://t.sharepoint.com/sites/newsite/Shared Documents",
                      "--site-url", "https://t.sharepoint.com/sites/newsite")
        self.assertEqual(self.remotes()["fresh"]["project"], "new-site")
        self.assertEqual(self.mount_dir("fresh"), str(self.tfc / "new-site/Documents"))
        self.assertTrue((self.tfc / "new-site/.sharepoint-project.json").exists())

    def test_existing_remote_keeps_legacy_until_migrate(self):
        self.run_core("remember", REMOTE, "--site", "WRI NUMO", "--library", "Documents", "--web-url", WEB,
                      "--site-url", "https://t.sharepoint.com/sites/WRINUMO")
        self.assertNotIn("project", self.remotes()[REMOTE])
        self.assertEqual(self.mount_dir(), str(self.legacy_root / REMOTE))
        self.run_core("migrate-projects")
        self.run_core("remember", REMOTE, "--site", "WRI NUMO", "--library", "Documents", "--web-url", WEB)
        self.assertEqual(self.remotes()[REMOTE]["project"], "wri-numo", "a refresh keeps the project")

    def test_no_projects_dir_keeps_legacy(self):
        self.env["SHAREPOINT_PROJECTS_DIR"] = ""
        self.run_core("remember", "fresh", "--site", "New Site", "--library", "Documents")
        self.assertNotIn("project", self.remotes()["fresh"])
        self.assertEqual(self.mount_dir("fresh"), str(self.legacy_root / "fresh"))
        self.assertEqual(self.run_core("migrate-projects", check=False).returncode, 2)

    def copy_counts(self):
        d = self.home / "data/sharepoint/counts"
        d.mkdir(parents=True)
        log = self.write_log("ok.json", [])
        self.run_core("record-start", "copy", "counts", "--source", f"{REMOTE}:Data/Counts", "--dir", str(d))
        self.run_core("record-end", "copy", "counts", "--log", str(log), "--exit", "0")
        return d

    def test_agents_md_content_and_claude_link(self):
        self.run_core("migrate-projects")
        d = self.copy_counts()  # record-end syncs the project
        off = self.proj() / "offline/counts"
        self.assertTrue(off.is_symlink())
        self.assertEqual(os.path.realpath(off), os.path.realpath(d))
        md = (self.proj() / "AGENTS.md").read_text()
        self.assertTrue(md.startswith("# WRI NUMO: written by `sharepoint`"), md)
        self.assertIn("Site        https://t.sharepoint.com/sites/WRINUMO\n", md)
        self.assertIn("Documents   ./Documents   SharePoint's files, read-only, opened on demand\n", md)
        self.assertIn("offline     ./offline     full copies for bulk reading: counts (Data/Counts, last copied ", md)
        self.assertIn("drafts      ./drafts      your working copies. The only place to write.\n", md)
        self.assertIn("Agents may write: nowhere yet (only the user can allow a folder)", md)
        self.assertIn("Never: delete, rename, write under ./Documents or ./offline, run sharepoint login "
                      "or sharepoint allow-write\n", md)
        self.assertIn("sharepoint fresh counts --within 2h", md)
        claude = self.proj() / "CLAUDE.md"
        self.assertTrue(claude.is_symlink())
        self.assertEqual(os.readlink(claude), "AGENTS.md")
        self.assertFalse((self.proj() / "drafts").exists(), "drafts/ only when there is something in it")
        mtime = (self.proj() / "AGENTS.md").stat().st_mtime_ns
        os.utime(self.proj() / "AGENTS.md", ns=(mtime - 10**9, mtime - 10**9))
        self.run_core("project-sync")
        self.assertEqual((self.proj() / "AGENTS.md").stat().st_mtime_ns, mtime - 10**9, "unchanged: not rewritten")
        # An uncopied copy's link goes; offline/ goes with it when empty.
        self.run_core("forget", "copy", "counts")
        self.run_core("project-sync")
        self.assertFalse((self.proj() / "offline").exists())
        self.assertNotIn("./offline     full copies", (self.proj() / "AGENTS.md").read_text())

    def test_agents_md_lists_writable_folders(self):
        self.run_core("migrate-projects")
        cfg = self.home / ".config/sharepoint"
        cfg.mkdir(parents=True)
        (cfg / "writable.json").write_text(json.dumps([{"remote": REMOTE, "path": "Proposals", "added": "x"},
                                                       {"remote": "other", "path": "", "added": "x"}]))
        self.env["SHAREPOINT_NIX_WRITABLE"] = f"{REMOTE}:Reports/2026"
        self.run_core("project-sync")
        md = (self.proj() / "AGENTS.md").read_text()
        self.assertIn("Agents may write: Documents/Proposals, Documents/Reports/2026\n", md)

    def test_where_through_old_and_new_paths(self):
        legacy = self.legacy_root / REMOTE
        legacy.mkdir(parents=True)
        self.run_core("migrate-projects")
        self.run_core("mount-dir", REMOTE, "--prepare")
        (self.proj() / "Documents/a b.docx").write_text("x")
        old = json.loads(self.run_core("where", str(legacy / "a b.docx")).stdout)
        new = json.loads(self.run_core("where", str(self.proj() / "Documents/a b.docx")).stdout)
        self.assertEqual(old["source"], f"{REMOTE}:a b.docx")
        self.assertEqual(new["source"], old["source"])
        self.assertEqual(new["kind"], "mount")
        self.assertTrue(new["web_url"].endswith("/Shared%20Documents/a%20b.docx"))
        # Through the offline link: the copy.
        d = self.copy_counts()
        (d / "c.csv").write_text("1")
        w = json.loads(self.run_core("where", str(self.proj() / "offline/counts/c.csv")).stdout)
        self.assertEqual((w["source"], w["kind"]), (f"{REMOTE}:Data/Counts/c.csv", "nix"))
        # A draft.
        dr = self.proj() / "drafts/Documents/Plans/p.docx"
        dr.parent.mkdir(parents=True)
        dr.write_text("d")
        w = json.loads(self.run_core("where", str(dr)).stdout)
        self.assertEqual((w["source"], w["kind"]), (f"{REMOTE}:Plans/p.docx", "draft"))

    def test_status_json_mount_paths(self):
        self.run_core("migrate-projects")
        s = json.loads(self.run_core("status", "--json").stdout)
        self.assertEqual(s["mount_paths"], {REMOTE: str(self.proj() / "Documents")})
        self.assertEqual([p["slug"] for p in s["projects"]], ["wri-numo"])
        p = s["projects"][0]
        self.assertEqual(p["libraries"], [{"remote": REMOTE, "dir": str(self.proj() / "Documents"), "mounted": False}])
        self.assertEqual((p["dir"], p["site_url"], p["site_name"]),
                         (str(self.proj()), "https://t.sharepoint.com/sites/WRINUMO", "WRI NUMO"))
        j = json.loads(self.run_core("projects", "--json").stdout)
        self.assertEqual(j, s["projects"])

    def drafts_roots(self, env):
        code = ("import sp_projects, json; "
                f"print(json.dumps([sp_projects.drafts_root({REMOTE!r}), sp_projects.drafts_root('solo')]))")
        r = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, env=env,
                           cwd=str(HERE.parent))
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout)

    def test_drafts_root_with_and_without_project(self):
        self.write({REMOTE: {"site": "WRI NUMO", "library": "Documents", "web_url": WEB},
                    "solo": {"site": "Solo", "library": "Docs"}})
        self.run_core("migrate-projects")
        self.assertEqual(self.drafts_roots(self.env),
                         [str(self.proj() / "drafts/Documents"), str(self.tfc / "solo/drafts/Docs")])
        self.assertFalse((self.proj() / "drafts").exists(), "created only when a draft is made")
        env = dict(self.env, SHAREPOINT_PROJECTS_DIR="")
        self.assertEqual(self.drafts_roots(env),
                         [str(self.home / "sharepoint-drafts" / REMOTE), str(self.home / "sharepoint-drafts/solo")])

    def asides(self):
        return sorted(p.name for p in self.proj().glob("AGENTS.md.local-*"))

    def test_agents_md_hand_edit_is_kept_aside(self):
        self.fb.add("notify-send")
        self.run_core("migrate-projects")
        md = self.proj() / "AGENTS.md"
        generated = md.read_text()
        with open(self.proj() / "CLAUDE.md", "a", encoding="utf-8") as f:  # through the link
            f.write("\nMy notes: R&D <draft> lives in Proposals.\n")
        r = self.run_core("project-sync")
        (aside,) = self.asides()
        self.assertRegex(aside, r"^AGENTS\.md\.local-\d{4}-\d\d-\d\dT\d{6}$")
        self.assertIn("My notes: R&D <draft>", (self.proj() / aside).read_text())
        self.assertEqual(md.read_text(), generated)
        self.assertIn(aside, r.stderr)
        (note,) = [c[1:] for c in self.fb.calls("notify-send")]
        self.assertIn(html.escape(str(self.proj() / aside), quote=False), " ".join(note))
        # Kept aside once: the next sync leaves everything as it is.
        self.run_core("project-sync")
        self.assertEqual(self.asides(), [aside])
        self.assertEqual(len(self.fb.calls("notify-send")), 1)

    def test_agents_md_unchanged_is_rewritten_not_kept_aside(self):
        self.fb.add("notify-send")
        self.run_core("migrate-projects")
        cfg = self.home / ".config/sharepoint"
        cfg.mkdir(parents=True)
        (cfg / "writable.json").write_text(json.dumps([{"remote": REMOTE, "path": "Proposals", "added": "x"}]))
        r = self.run_core("project-sync")
        self.assertIn("Agents may write: Documents/Proposals\n", (self.proj() / "AGENTS.md").read_text())
        self.assertEqual(self.asides(), [])
        self.assertEqual((r.stderr, self.fb.calls("notify-send")), ("", []))
        marker = json.loads((self.proj() / ".sharepoint-project.json").read_text())
        self.assertEqual(marker["agents_md_sha256"],
                         hashlib.sha256((self.proj() / "AGENTS.md").read_bytes()).hexdigest())

    def test_agents_md_older_marker_without_hash(self):
        self.fb.add("notify-send")
        self.run_core("migrate-projects")
        mk = self.proj() / ".sharepoint-project.json"
        m = json.loads(mk.read_text())
        del m["agents_md_sha256"]
        mk.write_text(json.dumps(m))
        # The file is what would be written: nothing to keep.
        self.run_core("project-sync")
        self.assertEqual(self.asides(), [])
        self.assertIn("agents_md_sha256", json.loads(mk.read_text()))
        # Unknown, and different from the new text: kept aside (the safe way).
        mk.write_text(json.dumps(m))
        (self.proj() / "AGENTS.md").write_text("an older generated text\n")
        self.run_core("project-sync", check=False)
        self.assertEqual(len(self.asides()), 1)

    def test_draft_made_before_migrate_still_located(self):
        old = self.home / "sharepoint-drafts" / REMOTE / "Plans/p.docx"
        old.parent.mkdir(parents=True)
        old.write_text("d")
        self.run_core("migrate-projects")
        w = json.loads(self.run_core("where", str(old), "--offline").stdout)
        self.assertEqual((w["source"], w["kind"]), (f"{REMOTE}:Plans/p.docx", "draft"))
        new = self.proj() / "drafts/Documents/Plans/q.docx"
        new.parent.mkdir(parents=True)
        new.write_text("d")
        w = json.loads(self.run_core("where", str(new), "--offline").stdout)
        self.assertEqual((w["source"], w["kind"]), (f"{REMOTE}:Plans/q.docx", "draft"))


if __name__ == "__main__":
    unittest.main()
