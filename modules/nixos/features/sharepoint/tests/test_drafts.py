import json
import os
import re
import sys
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from fakegraph import FakeGraph, fake_rclone  # noqa: E402
from test_core import CoreCase  # noqa: E402
import sharepoint_core as core  # noqa: E402
import sp_drafts  # noqa: E402

WEB = "https://t.sharepoint.com/sites/x/Shared Documents"
SEL = "?$select=id,name,eTag,cTag,size,lastModifiedDateTime,lastModifiedBy,file,folder,webUrl"
ITEM = "/drives/b!D/items/I1"
BYPATH = "/drives/b!D/root:/Proposals/Tech v3.docx"
TOKENS = {"acct": {"type": "onedrive", "token": json.dumps({"access_token": "R"})},
          "sharepoint-write": {"type": "onedrive", "token": json.dumps({"access_token": "W"})},
          "alex": {"type": "onedrive", "drive_id": "b!D"}}


def ago_iso(minutes):
    """A UTC timestamp `minutes` ago, kept inside today so sp_drafts shows it as a bare HH:MM."""
    now = datetime.now().astimezone()
    t = max(now - timedelta(minutes=minutes), now.replace(hour=0, minute=0, second=0, microsecond=0))
    return t.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def meta(etag="E1", ctag="C1", size=9, when=None, by="Salma R.", iid="I1",
         name="Tech v3.docx", **extra):
    when = when or ago_iso(60)
    d = {"id": iid, "name": name, "eTag": f'"{{{etag}}},1"', "cTag": f'"c:{{{ctag}}},1"', "size": size,
         "lastModifiedDateTime": when, "lastModifiedBy": {"user": {"displayName": by}}, "file": {},
         "webUrl": f"https://t.sharepoint.com/sites/x/Shared%20Documents/Proposals/{name}"}
    d.update(extra)
    return d


class DraftCase(CoreCase):
    def setUp(self):
        super().setUp()
        self.g = self.enterContext(FakeGraph())
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "remotes.json").write_text(json.dumps({"alex": {
            "site": "X", "library": "Docs", "web_url": WEB, "drive_id": "b!D"}}))
        self.mnt = self.home / "sharepoint/alex"
        for d in ("Proposals", "Contracts"):
            (self.mnt / d).mkdir(parents=True)
        (self.mnt / "Proposals/Tech v3.docx").write_bytes(b"mount")
        cfg = self.home / ".config/sharepoint/writable.json"
        cfg.parent.mkdir(parents=True)
        cfg.write_text(json.dumps([{"remote": "alex", "path": "Proposals", "added": "2026-12-02T10:00:00+01:00"}]))
        self.rclone(TOKENS)
        self.env.update(SHAREPOINT_GRAPH_URL=self.g.url, SHAREPOINT_ACCOUNT_REMOTE="acct",
                        SHAREPOINT_DRAFTS_DIR=str(self.home / "drafts"), SHAREPOINT_CORE="/fake/sharepoint-core",
                        SHAREPOINT_LOCK_RETRY_S="0", SHAREPOINT_LOCK_WAIT_S="0")
        # Never the real ones: a transient unit, a notification, the launcher.
        for tool in ("systemd-run", "notify-send", "vicinae"):
            self.fb.add(tool)
        self.draft = self.home / "drafts/alex/Proposals/Tech v3.docx"

    def rclone(self, dump):
        fake_rclone(self.fb, dump, lsf_exit=0 if "sharepoint-write" in dump else 1,
                    lsf_stderr="" if "sharepoint-write" in dump else "didn't find section in config file")

    def serve_item(self, *metas, content=b"server v1"):
        """The item by path (edit) and by id (send), and its content."""
        self.g.route("GET", BYPATH + SEL, metas[0])
        self.g.route_seq("GET", ITEM + SEL, [(200, m) for m in metas])
        self.g.route("GET", ITEM + "/content", content, headers={"Content-Type": "application/octet-stream"})

    def drafts(self):
        return json.loads((self.sp / "drafts.json").read_text())

    def edit(self, *extra):
        self.serve_item(meta())
        r = self.run_core("edit", str(self.mnt / "Proposals/Tech v3.docx"), *extra, check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r

    def calls(self, method, path_part):
        return [c for c in self.g.calls if c[0] == method and path_part in c[1]]

    def route_copies(self, rel="Proposals/Tech v3.docx"):
        """Answer the PUT of the dated copy names for this minute and the
        next two, so a send that crosses a minute still finds its route."""
        now = datetime.now().astimezone()
        names = [sp_drafts.copy_name(rel, now + timedelta(minutes=k)) for k in range(3)]
        for n in names:
            self.g.route("PUT", f"/drives/b!D/root:/{n}:/content?@microsoft.graph.conflictBehavior=fail",
                         meta(iid="K1", name=os.path.basename(n), etag="K"), status=201)
        return names

    def locked(self, holder="i:0#.f|membership|karim@t.com"):
        msg = f"The file Proposals/Tech v3.docx is locked for shared use by {holder}"
        self.g.route("PUT", ITEM + "/content", {"error": {"code": "resourceLocked", "message": msg}}, status=423)

    def queue(self, note="figures updated"):
        """A working copy queued behind Word (wait 0)."""
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta())
        self.locked()
        r = self.run_core("send", str(self.draft), "-m", note, check=False)
        self.assertEqual(r.returncode, 5, r.stderr)
        return r

    def journal(self):
        p = self.sp / "sent.jsonl"
        return [json.loads(x) for x in p.read_text().splitlines() if x] if p.exists() else []

    def write_journal(self, *entries):
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "sent.jsonl").write_text("".join(json.dumps(e) + "\n" for e in entries))

    def entry(self, i="1-aaaaaaaa", path="Proposals/Tech v3.docx", ago=timedelta(0), **kw):
        e = {"id": i, "time": (datetime.now().astimezone() - ago).isoformat(timespec="seconds"),
             "draft": str(self.draft), "remote": "alex", "path": path, "drive_id": "b!D", "item_id": "I1",
             "version_before": "1.0", "version_after": "2.0", "note": "n", "by": "t1", "size_before": 9,
             "size_after": 8, "new_file": False, "as_copy": False, "undone": False}
        e.update(kw)
        return e


class EditTests(DraftCase):
    def test_edit_creates_draft_and_records_etag(self):
        r = self.edit()
        self.assertEqual(self.draft.read_bytes(), b"server v1")
        self.assertEqual((self.mnt / "Proposals/Tech v3.docx").read_bytes(), b"mount")
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["remote"], e["path"], e["drive_id"], e["item_id"], e["etag"], e["ctag"], e["state"]),
                         ("alex", "Proposals/Tech v3.docx", "b!D", "I1", '"{E1},1"', '"c:{C1},1"', "editing"))
        self.assertEqual((e["modified_by"], e["size"]), ("Salma R.", 9))
        self.assertEqual(sp_drafts.hhmm(e["modified"]), sp_drafts.parse_time(e["modified"]).strftime("%H:%M"))
        lines = r.stdout.splitlines()
        self.assertEqual(lines[0], f"working copy {self.draft}")
        self.assertRegex(lines[1], r"^from         .*\d\d:\d\d, by Salma R\. \(.*ago\)$")
        self.assertEqual(lines[2], "write        yes: you allowed agents to write in Proposals on 2 Dec")
        self.assertEqual(lines[3], "note         Send checks again.")
        self.assertEqual(self.calls("GET", "/content")[0][2].get("Authorization"), "Bearer R")
        r = self.run_core("edit", str(self.mnt / "Proposals/Tech v3.docx"), "--json")
        j = json.loads(r.stdout)
        self.assertEqual((j["draft"], j["write"]["allowed"]), (str(self.draft), True))

    def test_edit_refuses_outside_allow_list_exit_4(self):
        (self.mnt / "Contracts/signed.pdf").write_bytes(b"x")
        r = self.run_core("edit", str(self.mnt / "Contracts/signed.pdf"), check=False)
        self.assertEqual(r.returncode, 4, r.stderr)
        self.assertEqual(r.stderr.strip(), "write no: agents may not write in Contracts. Ask the owner, or put a new "
                                           "file in a folder that allows it.")
        self.assertEqual(self.g.calls, [])

    def test_edit_folder_exit_2(self):
        self.g.route("GET", "/drives/b!D/root:/Proposals/Sub" + SEL, meta(name="Sub", folder={}))
        (self.mnt / "Proposals/Sub").mkdir()
        r = self.run_core("edit", str(self.mnt / "Proposals/Sub"), check=False)
        self.assertEqual(r.returncode, 2, r.stderr)

    def test_edit_existing_changed_draft_needs_refresh(self):
        self.edit()
        self.draft.write_bytes(b"agent's change")
        r = self.run_core("edit", str(self.mnt / "Proposals/Tech v3.docx"), check=False)
        self.assertEqual(r.returncode, 1)
        self.assertIn(f"a working copy with changes exists: {self.draft}; use it, or --refresh", r.stderr)
        self.assertEqual(self.draft.read_bytes(), b"agent's change")
        # The draft itself only re-prints it.
        r = self.run_core("edit", str(self.draft))
        self.assertIn(f"working copy {self.draft}", r.stdout)
        self.assertEqual(self.draft.read_bytes(), b"agent's change")

    def test_edit_refresh_keeps_mine(self):
        self.edit()
        self.draft.write_bytes(b"agent's change")
        (self.draft.parent / "Tech v3.mine.docx").write_bytes(b"older mine")
        r = self.run_core("edit", "--refresh", str(self.draft))
        self.assertEqual(self.draft.read_bytes(), b"server v1")
        self.assertEqual((self.draft.parent / "Tech v3.mine (2).docx").read_bytes(), b"agent's change")
        self.assertEqual((self.draft.parent / "Tech v3.mine.docx").read_bytes(), b"older mine")
        self.assertIn("Tech v3.mine (2).docx", r.stdout)
        self.assertEqual(self.drafts()[str(self.draft)]["state"], "editing")

    def test_download_follows_redirect_without_token(self):
        with FakeGraph() as dl:
            dl.route("GET", "/dl/x", b"redirected", headers={"Content-Type": "application/octet-stream"})
            self.g.route("GET", BYPATH + SEL, meta())
            self.g.route("GET", ITEM + "/content", b"", status=302, headers={"Location": dl.url + "/dl/x"})
            self.run_core("edit", str(self.mnt / "Proposals/Tech v3.docx"))
            self.assertEqual(self.draft.read_bytes(), b"redirected")
            self.assertNotIn("Authorization", dl.calls[0][2])


class SendTests(DraftCase):
    def send(self, *args):
        return self.run_core("send", *args, check=False)

    def test_send_happy_path_if_match_and_redownload(self):
        self.edit()
        self.draft.write_bytes(b"agent v2")
        before = meta()
        self.serve_item(before, meta(etag="E2", ctag="C2", size=18, when=ago_iso(30), by="Hazem"),
                        content=b"server v2 adjusted")
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.g.route_seq("GET", ITEM + "/versions?$top=1", [(200, {"value": [{"id": "1.0"}]}),
                                                           (200, {"value": [{"id": "2.0"}]})])
        r = self.send(str(self.draft), "-m", "4.2 rewritten")
        self.assertEqual(r.returncode, 0, r.stderr)
        # The replaced version, for the launcher's "Replaced" line.
        j = self.journal()[0]
        self.assertEqual((j["replaced_modified"], j["replaced_by"]), (before["lastModifiedDateTime"], "Salma R."))
        put = self.calls("PUT", ITEM + "/content")
        self.assertEqual(len(put), 1)
        self.assertEqual(put[0][2].get("If-Match"), '"{E1},1"')
        self.assertEqual(put[0][2].get("Authorization"), "Bearer W")
        self.assertEqual(put[0][3], b"agent v2")
        self.assertEqual(self.draft.read_bytes(), b"server v2 adjusted")
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["state"], e["etag"], e["ctag"], e["size"], e["note"]),
                         ("sent", '"{E2},1"', '"c:{C2},1"', 18, "4.2 rewritten"))
        self.assertTrue(e["sent_at"])
        out = r.stdout.splitlines()
        self.assertRegex(out[0], r"^checked      unchanged on SharePoint since \d\d:\d\d$")
        self.assertRegex(out[1], r"^sent         \d\d:\d\d, X › Docs › Proposals › Tech v3\.docx$")
        self.assertTrue(out[2].startswith("previous     kept in SharePoint's version history"))
        self.assertEqual(out[3], "link         https://t.sharepoint.com/sites/x/Shared%20Documents/Proposals/Tech v3.docx")

    def test_send_refuses_when_etag_changed(self):
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta(etag="E9", when=ago_iso(20)))
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertEqual(self.calls("PUT", ""), [])
        self.assertIn("Nothing was sent", r.stdout)
        self.assertRegex(r.stdout, r"stopped      Salma R\. saved a newer version at \d\d:\d\d\. You started from "
                                   r"\d\d:\d\d\. Nothing was sent\.")
        self.assertIn("sharepoint edit --refresh", r.stdout)
        self.assertIn(f"sharepoint send --as-copy '{self.draft}' -m \"<what changed>\"", r.stdout)
        self.assertRegex(r.stdout, r'under a dated name, e\.g\. "Tech v3 \(agent \d+ \w{3} \d\d\.\d\d\)\.docx"')
        self.assertEqual(self.drafts()[str(self.draft)]["state"], "behind")
        self.assertEqual(self.draft.read_bytes(), b"agent v2")

    def test_send_refuses_when_ctag_changed(self):
        self.edit()
        self.serve_item(meta(ctag="C9"))
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertEqual(self.calls("PUT", ""), [])

    def test_send_412_from_server(self):
        self.edit()
        self.serve_item(meta(), meta(etag="E9"))
        self.g.route("PUT", ITEM + "/content", {"error": {"code": "resourceModified"}}, status=412)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertIn("Nothing was sent", r.stdout)
        self.assertEqual(self.drafts()[str(self.draft)]["state"], "behind")

    def test_send_gone_exit_3(self):
        self.edit()
        self.g.routes.pop(("GET", ITEM + SEL))
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertIn("gone or moved on SharePoint", r.stdout + r.stderr)

    def test_send_new_file_conflict_fail(self):
        new = self.home / "drafts/alex/Proposals/New memo.md"
        new.parent.mkdir(parents=True)
        new.write_text("hello")
        put = "/drives/b!D/root:/Proposals/New memo.md:/content?@microsoft.graph.conflictBehavior=fail"
        self.g.route("PUT", put, {"error": {"code": "nameAlreadyExists"}}, status=409)
        r = self.send(str(new), "-m", "new memo")
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertIn("a file of that name exists on SharePoint", r.stdout + r.stderr)
        self.assertEqual([c[1] for c in self.g.calls if c[0] == "PUT"], [put])
        # Free name: created, then recorded as sent.
        self.g.route("PUT", put, meta(iid="N1", name="New memo.md", etag="N"), status=201)
        self.g.route("GET", "/drives/b!D/items/N1/content", b"hello", headers={"Content-Type": "text/plain"})
        self.g.route("GET", "/drives/b!D/items/N1" + SEL, meta(iid="N1", name="New memo.md", etag="N", size=5))
        r = self.send(str(new), "-m", "new memo")
        self.assertEqual(r.returncode, 0, r.stderr)
        e = self.drafts()[str(new)]
        self.assertEqual((e["item_id"], e["state"], e["etag"]), ("N1", "sent", '"{N},1"'))

    def test_send_as_copy_name(self):
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta(etag="E9"))
        r = self.send(str(self.draft), "-m", "x", "--as-copy")
        puts = [c for c in self.g.calls if c[0] == "PUT"]
        self.assertEqual(len(puts), 1)
        self.assertRegex(puts[0][1], r"^/drives/b!D/root:/Proposals/Tech v3 \(agent \d{1,2} [A-Z][a-z]{2} "
                                     r"\d\d\.\d\d\)\.docx:/content\?@microsoft\.graph\.conflictBehavior=fail$")
        self.assertNotIn("If-Match", puts[0][2])
        self.assertEqual(puts[0][3], b"agent v2")
        self.assertEqual(r.returncode, 1)  # the fake has no answer for that name: 404
        self.assertEqual(self.draft.read_bytes(), b"agent v2")

    def test_send_as_copy_success_leaves_original_record(self):
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta(etag="E9", when=ago_iso(20)))
        self.assertEqual(self.send(str(self.draft), "-m", "x").returncode, 3)
        names = self.route_copies()
        self.g.calls.clear()
        r = self.send(str(self.draft), "-m", "beside", "--as-copy")
        self.assertEqual(r.returncode, 0, r.stderr)
        puts = [c for c in self.g.calls if c[0] == "PUT"]
        self.assertEqual(len(puts), 1)
        copy = re.match(r"^/drives/b!D/root:/(Proposals/Tech v3 \(agent [^)]+\)\.docx):/content"
                        r"\?@microsoft\.graph\.conflictBehavior=fail$", puts[0][1])
        self.assertTrue(copy, puts[0][1])
        self.assertIn(copy.group(1), names)
        self.assertIn("beside       the original, unchanged", r.stdout)
        self.assertEqual(self.calls("GET", "/content"), [])
        self.assertEqual(self.draft.read_bytes(), b"agent v2")
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["state"], e["item_id"], e["etag"], e["ctag"]), ("behind", "I1", '"{E1},1"', '"c:{C1},1"'))
        self.assertEqual(e["copy_name"], copy.group(1))
        self.assertTrue(e["copy_sent_at"])
        self.assertRegex(self.run_core("drafts").stdout.splitlines()[1],
                         r"^behind: newer version \d\d:\d\d, copy sent \d\d:\d\d")

    def test_send_upload_through_but_refresh_fails_is_sent(self):
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta())
        self.g.route("PUT", ITEM + "/content", meta(etag="E2", ctag="C2", size=8))
        self.g.route("GET", ITEM + "/content", {"error": {"code": "generalException"}}, status=500)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("warning: the working copy wasn't refreshed:", r.stdout)
        self.assertRegex(r.stdout, r"(?m)^sent         ")
        self.assertNotIn("Nothing was sent", r.stdout + r.stderr)
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["state"], e["etag"], e["ctag"]), ("sent", '"{E2},1"', '"c:{C2},1"'))
        self.assertEqual(self.draft.read_bytes(), b"agent v2")

    def test_send_401_is_write_signin_403_is_exit_1(self):
        self.edit()
        self.g.route("GET", ITEM + SEL, {"error": {"code": "InvalidAuthenticationToken"}}, status=401)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 6, r.stderr)
        self.assertIn("Writing needs the second sign-in; ask the user to run: sharepoint login --write", r.stderr)
        self.serve_item(meta())
        self.g.route("PUT", ITEM + "/content", {"error": {"code": "InvalidAuthenticationToken"}}, status=401)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 6, r.stderr)
        self.assertIn("sharepoint login --write", r.stderr)
        self.g.route("PUT", ITEM + "/content", {"error": {"code": "accessDenied", "message": "Access denied"}},
                     status=403)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("Access denied", r.stderr)

    def test_large_send_rechecks_before_chunks(self):
        self.edit()
        self.draft.write_bytes(b"x" * (5 * 1024 * 1024))
        self.serve_item(meta(), meta(etag="E9"))
        self.g.route("POST", ITEM + "/createUploadSession", {"uploadUrl": self.g.url + "/up/s1"})
        self.g.route("DELETE", "/up/s1", b"", status=204)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 3, r.stderr)
        post = self.calls("POST", "/createUploadSession")
        self.assertEqual(post[0][2].get("If-Match"), '"{E1},1"')
        self.assertEqual(len(self.calls("DELETE", "/up/s1")), 1)
        self.assertEqual(self.calls("PUT", ""), [])
        self.assertIn("Nothing was sent", r.stdout)

    def test_large_send_chunks(self):
        self.edit()
        self.draft.write_bytes(b"0123456789")
        self.env.update(SHAREPOINT_SMALL_UPLOAD_MAX="4", SHAREPOINT_CHUNK="4")
        self.serve_item(meta(), meta(), meta(etag="E2"), content=b"0123456789")
        self.g.route("POST", ITEM + "/createUploadSession", {"uploadUrl": self.g.url + "/up/s1"})
        self.g.route_seq("PUT", "/up/s1", [(202, {"nextExpectedRanges": ["4-"]}),
                                          (202, {"nextExpectedRanges": ["8-"]}), (200, meta(etag="E2"))])
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 0, r.stderr)
        puts = self.calls("PUT", "/up/s1")
        self.assertEqual([c[2].get("Content-Range") for c in puts],
                         ["bytes 0-3/10", "bytes 4-7/10", "bytes 8-9/10"])
        self.assertEqual(b"".join(c[3] for c in puts), b"0123456789")
        self.assertEqual(self.drafts()[str(self.draft)]["etag"], '"{E2},1"')

    def test_send_refuses_outside_allow_list_exit_4(self):
        d = self.home / "drafts/alex/Contracts/a.md"
        d.parent.mkdir(parents=True)
        d.write_text("x")
        r = self.send(str(d), "-m", "x")
        self.assertEqual(r.returncode, 4, r.stderr)
        self.assertIn("agents may not write in Contracts", r.stderr)

    def test_send_not_a_draft_exit_2(self):
        r = self.send(str(self.mnt / "Proposals/Tech v3.docx"), "-m", "x")
        self.assertEqual(r.returncode, 2, r.stderr)

    def test_send_without_write_signin_exit_6(self):
        self.edit()
        self.rclone({k: v for k, v in TOKENS.items() if k != "sharepoint-write"})
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 6, r.stderr)
        self.assertIn("Writing needs the second sign-in; ask the user to run: sharepoint login --write", r.stderr)
        self.assertEqual(self.calls("PUT", ""), [])


class QueueTests(DraftCase):
    def test_lock_wait_text(self):
        self.assertEqual(sp_drafts.lock_text(60, 600), "Trying again every minute for 10 minutes.")
        self.assertEqual(sp_drafts.lock_text(30, 90), "Trying again every 30 s for 2 minutes.")

    def test_lock_env_clamped_and_defaults(self):
        with mock.patch.dict(os.environ, {"SHAREPOINT_LOCK_RETRY_S": "0", "SHAREPOINT_LOCK_WAIT_S": "soon"}):
            self.assertEqual((sp_drafts.lock_retry_s(), sp_drafts.lock_wait_s()), (0.05, 600))
        with mock.patch.dict(os.environ, {"SHAREPOINT_LOCK_RETRY_S": "x", "SHAREPOINT_LOCK_WAIT_S": "-5"}):
            self.assertEqual((sp_drafts.lock_retry_s(), sp_drafts.lock_wait_s()), (60, 0))

    def notify_starts(self):
        return [c for c in self.fb.calls("systemctl")
                if c[1:] == ["--user", "start", "--no-block", "sharepoint-notify.service"]]

    def test_leaving_the_queue_refreshes_notifications(self):
        self.queue()
        self.assertEqual(len(self.notify_starts()), 1)
        # Sent by hand.
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.assertEqual(self.run_core("send", str(self.draft), "-m", "x").returncode, 0)
        self.assertEqual(len(self.notify_starts()), 2)
        # A plain send of a draft that wasn't queued: no refresh.
        self.serve_item(meta())
        self.draft.write_bytes(b"agent v3")
        self.run_core("send", str(self.draft), "-m", "y")
        self.assertEqual(len(self.notify_starts()), 2)
        # Queued again, then discarded.
        self.serve_item(meta())
        self.locked()
        self.assertEqual(self.run_core("send", str(self.draft), "-m", "z", check=False).returncode, 5)
        self.assertEqual(len(self.notify_starts()), 3)
        self.run_core("discard", str(self.draft))
        self.assertEqual(len(self.notify_starts()), 4)

    def test_expired_queue_problem(self):
        self.queue()
        d = self.drafts()
        d[str(self.draft)]["queued_at"] = (datetime.now().astimezone() - timedelta(days=8)).isoformat()
        (self.sp / "drafts.json").write_text(json.dumps(d))
        with mock.patch.dict(os.environ, self.env, clear=True):
            p = core.problems(core.load_status())
        self.assertEqual(p[f"queued:{self.draft}"], (
            "1 file was not sent: open in Word for a week",
            "Tech v3.docx stays a working copy. Send it again, or as a copy.",
            [("send-copy", "Send as a copy")]))

    def test_sent_bad_since_exit_2(self):
        r = self.run_core("sent", "--since", "bad", check=False)
        self.assertEqual(r.returncode, 2)
        self.assertEqual(len(r.stderr.strip().splitlines()), 1, r.stderr)
        self.assertNotIn("Traceback", r.stderr)

    def test_send_423_waits_then_queues_exit_5(self):
        r = self.queue()
        out = r.stdout.splitlines()
        self.assertTrue(out[0].startswith("waiting      karim@t.com has this file open in Word. Trying again "),
                        out)
        self.assertRegex(out[1], r"^queued       still open at \d\d:\d\d\. It stays in the queue; the owner has "
                                 r"been told\. Your working copy is safe\.$")
        self.assertEqual(len(self.calls("PUT", "")), 1)
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["state"], e["note"]), ("queued", "figures updated"))
        self.assertTrue(e["queued_at"])
        self.assertIn(["systemctl", "--user", "start", "--no-block", "sharepoint-notify.service"],
                      [[Path(c[0]).name, *c[1:]] for c in self.fb.calls("systemctl")])
        self.assertEqual(self.draft.read_bytes(), b"agent v2")
        self.assertEqual(self.journal(), [])
        self.assertTrue(self.run_core("drafts").stdout.splitlines()[1].startswith("queued: open in Word"))

    def test_send_423_retry_rechecks_etag(self):
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta())
        self.env.update(SHAREPOINT_LOCK_WAIT_S="5")
        self.g.route_seq("PUT", ITEM + "/content", [(423, {"error": {"code": "resourceLocked"}}),
                                                   (200, meta(etag="E2"))])
        r = self.run_core("send", str(self.draft), "-m", "x", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue(r.stdout.startswith("waiting      Someone has this file open in Word."), r.stdout)
        self.assertEqual(len(self.calls("PUT", ITEM + "/content")), 2)
        checks = [c for c in self.g.calls if c[:2] == ("GET", ITEM + SEL)]
        self.assertGreaterEqual(len(checks), 2)
        self.assertEqual(self.drafts()[str(self.draft)]["state"], "sent")

    def test_send_queued_retries_and_sends(self):
        self.queue()
        queued_at = self.drafts()[str(self.draft)]["queued_at"]
        self.g.calls.clear()
        r = self.run_core("send-queued", check=False)  # still open: stays queued, same clock
        self.assertEqual(r.returncode, 0, r.stderr)
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["state"], e["queued_at"]), ("queued", queued_at))
        self.assertEqual(len(self.calls("PUT", "")), 1)
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.g.route_seq("GET", ITEM + "/versions?$top=1", [(200, {"value": [{"id": "1.0"}]}),
                                                           (200, {"value": [{"id": "2.0"}]})])
        r = self.run_core("send-queued", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["state"], e["note"]), ("sent", "figures updated"))
        self.assertNotIn("queued_at", e)
        j = self.journal()
        self.assertEqual(len(j), 1)
        self.assertEqual((j[0]["note"], j[0]["version_before"], j[0]["version_after"]),
                         ("figures updated", "1.0", "2.0"))

    def test_send_queued_journals_the_queuing_sender(self):
        self.env["T3_THREAD_ID"] = "thread-q"
        self.queue()
        self.assertEqual(self.drafts()[str(self.draft)]["by"], "thread-q")
        self.env.pop("T3_THREAD_ID")  # the timer's run: no thread, its own cwd
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.assertEqual(self.run_core("send-queued").returncode, 0)
        self.assertEqual([e["by"] for e in self.journal()], ["thread-q"])

    def test_draft_made_before_migrate_sends_and_discards(self):
        self.edit()
        self.env["SHAREPOINT_PROJECTS_DIR"] = str(self.home / "work/tfc")
        self.run_core("migrate-projects")
        self.assertEqual(self.run_core("mount-dir", "alex").stdout.strip(), str(self.home / "work/tfc/x/Docs"))
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta())
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        r = self.run_core("send", str(self.draft), "-m", "after migrate", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual([e["path"] for e in self.journal()], ["Proposals/Tech v3.docx"])
        r = self.run_core("discard", str(self.draft), check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertFalse(self.draft.exists())
        self.assertEqual(self.drafts(), {})

    def test_queued_problem_escapes_markup(self):
        d = {str(self.home / "drafts/alex/Proposals/R&D <draft>.docx"): {
            "remote": "alex", "path": "Proposals/R&D <draft>.docx", "state": "queued",
            "queued_at": core.now_iso()}}
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "drafts.json").write_text(json.dumps(d))
        with mock.patch.dict(os.environ, self.env, clear=True):
            (title, body, _), = core.problems(core.load_status()).values()
        self.assertTrue(body.startswith("R&amp;D &lt;draft&gt;.docx is open on someone's PC."), body)

    def test_send_queued_leaves_old_entries(self):
        self.queue()
        old = (datetime.now().astimezone() - timedelta(days=8)).isoformat(timespec="seconds")
        d = self.drafts()
        d[str(self.draft)]["queued_at"] = old
        (self.sp / "drafts.json").write_text(json.dumps(d))
        self.g.calls.clear()
        self.assertEqual(self.run_core("send-queued").returncode, 0)
        self.assertEqual(self.g.calls, [])
        self.assertEqual(self.drafts()[str(self.draft)]["state"], "queued")
        self.assertTrue(self.run_core("drafts").stdout.splitlines()[1].startswith("queued 7+ days: not retried"))

    def test_send_queued_success_refreshes_notifications(self):
        self.queue()
        n = len([c for c in self.fb.calls("systemctl") if "sharepoint-notify.service" in c])
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.run_core("send-queued")
        self.assertEqual(len([c for c in self.fb.calls("systemctl") if "sharepoint-notify.service" in c]), n + 1)

    def test_queued_problem_and_send_copy_action(self):
        self.queue()
        with mock.patch.dict(os.environ, self.env, clear=True):
            p = core.problems(core.load_status())
        key = f"queued:{self.draft}"
        self.assertEqual(p[key], ("1 file is waiting: open in Word",
                                  "Tech v3.docx is open on someone's PC. It will be sent when it's closed, "
                                  "or send it as a copy.",
                                  [("send-copy", "Send as a copy"), ("keep", "Keep waiting")]))
        self.assertEqual(self.run_core("act", "keep", key).returncode, 0)
        names = self.route_copies()
        self.g.calls.clear()
        r = self.run_core("act", "send-copy", key, check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        puts = [c[1] for c in self.g.calls if c[0] == "PUT"]
        self.assertEqual(len(puts), 1)
        self.assertTrue(any(f"root:/{n}:/content" in puts[0] for n in names), puts)
        e = self.drafts()[str(self.draft)]
        self.assertEqual(e["state"], "editing")
        self.assertNotIn("queued_at", e)
        self.assertTrue(e["copy_sent_at"])
        with mock.patch.dict(os.environ, self.env, clear=True):
            self.assertNotIn(key, core.problems(core.load_status()))
        j = self.journal()
        self.assertEqual((len(j), j[0]["as_copy"], j[0]["note"]), (1, True, "figures updated"))


class JournalTests(DraftCase):
    def test_journal_line_and_sent_list(self):
        self.env["T3_THREAD_ID"] = "thread-7"
        self.edit()
        self.draft.write_bytes(b"agent v2")
        self.serve_item(meta(), meta(etag="E2", size=18), content=b"server v2")
        self.g.route("PUT", ITEM + "/content", meta(etag="E2", size=18))
        self.g.route_seq("GET", ITEM + "/versions?$top=1", [(200, {"value": [{"id": "1.0"}]}),
                                                           (200, {"value": [{"id": "2.0"}]})])
        self.assertEqual(self.run_core("send", str(self.draft), "-m", "4.2 rewritten").returncode, 0)
        j = self.journal()
        self.assertEqual(len(j), 1)
        e = j[0]
        self.assertEqual(sorted(e), sorted(["id", "time", "draft", "remote", "path", "drive_id", "item_id",
                                            "version_before", "version_after", "note", "by", "size_before",
                                            "size_after", "new_file", "as_copy", "undone", "replaced_modified",
                                        "replaced_by"]))
        self.assertRegex(e["id"], r"^\d{13}-[0-9a-f]{8}$")
        self.assertEqual((e["by"], e["path"], e["item_id"], e["version_before"], e["version_after"], e["note"],
                          e["size_before"], e["size_after"], e["new_file"], e["as_copy"], e["undone"]),
                         ("thread-7", "Proposals/Tech v3.docx", "I1", "1.0", "2.0", "4.2 rewritten", 9, 18,
                          False, False, False))
        self.assertEqual(self.fb.calls("systemd-run")[-1][1:],
                         ["--user", "--collect", "--quiet", "--on-active=10s", "--unit=sharepoint-sent-notify",
                          "--", "/fake/sharepoint-core", "notify-sent"])
        # An older one, outside the default week; and one waiting.
        old = self.entry("0-bbbbbbbb", path="Proposals/Old.md", ago=timedelta(days=10))
        (self.sp / "sent.jsonl").write_text(json.dumps(old) + "\n" + (self.sp / "sent.jsonl").read_text())
        d = self.drafts()
        w = str(self.home / "drafts/alex/Proposals/ملخص.docx")
        d[w] = {"remote": "alex", "path": "Proposals/ملخص.docx", "state": "queued", "note": "figures",
                "queued_at": core.now_iso()}
        (self.sp / "drafts.json").write_text(json.dumps(d))
        s = json.loads(self.run_core("sent", "--json").stdout)
        self.assertEqual([x.get("id") for x in s], [None, e["id"]])
        self.assertEqual((s[0]["waiting"], s[0]["draft"], s[0]["note"]), (True, w, "figures"))
        s = json.loads(self.run_core("sent", "--json", "--since", "30d").stdout)
        self.assertEqual([x.get("id") for x in s], [None, e["id"], "0-bbbbbbbb"])
        txt = self.run_core("sent").stdout
        self.assertIn("Tech v3.docx", txt)
        self.assertIn("ملخص.docx", txt)
        self.assertNotIn("Old.md", txt)

    def test_undo_restores_version(self):
        self.write_journal(self.entry())
        self.g.route("GET", ITEM + "/versions?$top=1", {"value": [{"id": "2.0"}]})
        self.g.route("GET", ITEM + "/versions/1.0", {"id": "1.0", "lastModifiedDateTime": "2026-12-02T09:00:00Z"})
        self.g.route("POST", ITEM + "/versions/1.0/restoreVersion", b"", status=204)
        r = self.run_core("undo", "1-aaaaaaaa", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertRegex(r.stdout.strip(), r"^undone: Tech v3\.docx is back to the version of .*\d\d:\d\d$")
        post = self.calls("POST", "/restoreVersion")
        self.assertEqual(len(post), 1)
        self.assertEqual(post[0][2].get("Authorization"), "Bearer W")
        self.assertTrue(self.journal()[0]["undone"])
        s = json.loads(self.run_core("sent", "--json").stdout)
        self.assertTrue(s[0]["undone"])

    def test_undo_refuses_new_file_and_changed_since(self):
        self.write_journal(self.entry("1-new", new_file=True), self.entry("2-copy", as_copy=True),
                           self.entry("3-nobefore", version_before=None), self.entry("4-changed"))
        r = self.run_core("undo", "1-new", check=False)
        self.assertEqual(r.returncode, 1)
        self.assertIn("undo of a new file would be a delete: remove it on SharePoint", r.stderr)
        self.assertEqual(self.run_core("undo", "2-copy", check=False).returncode, 1)
        self.assertEqual(self.run_core("undo", "3-nobefore", check=False).returncode, 1)
        self.g.route("GET", ITEM + "/versions?$top=1", {"value": [{"id": "3.0"}]})
        r = self.run_core("undo", "4-changed", check=False)
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertIn("changed since the agent's send; open the version history instead", r.stdout + r.stderr)
        self.assertEqual(self.calls("POST", ""), [])
        self.assertFalse(any(e["undone"] for e in self.journal()))
        self.assertEqual(self.run_core("undo", "9-unknown", check=False).returncode, 2)

    def test_notify_sent_batches(self):
        self.write_journal(self.entry("0-old", path="Proposals/Old.md", ago=timedelta(days=3)),
                           self.entry("1-a"), self.entry("2-b", path="Proposals/Sub/kickoff-deck.html"))
        r = self.run_core("notify-sent", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        calls = self.fb.calls("notify-send")
        self.assertEqual(len(calls), 1)
        argv = calls[0]
        self.assertIn("--action=review=Review", argv)
        self.assertIn("--action=undo=Undo both", argv)
        self.assertIn("--wait", argv)
        self.assertEqual(argv[-2:], ["An agent sent 2 files to X",
                                     "Tech v3.docx and kickoff-deck.html, in Proposals. "
                                     "The earlier versions are kept on SharePoint."])
        self.assertTrue((self.sp / "sent-notified").read_text().strip())
        # Nothing new: no second message.
        self.run_core("notify-sent")
        self.assertEqual(len(self.fb.calls("notify-send")), 1)
        # One more, and "Review" clicked: the launcher's list.
        self.write_journal(*self.journal(), self.entry("3-c", path="Proposals/c.md", ago=timedelta(seconds=-5)))
        self.fb.add("notify-send", stdout="review\n")
        self.run_core("notify-sent")
        argv = self.fb.calls("notify-send")[-1]
        self.assertIn("--action=undo=Undo", argv)
        self.assertEqual(argv[-2], "An agent sent 1 file to X")
        self.assertEqual(self.fb.calls("vicinae")[-1][1:], ["deeplink", "vicinae://launch/@hfahmi/sharepoint/sent"])

    def test_notify_sent_counts_lines_not_times(self):
        self.write_journal(self.entry("1-a"))
        self.run_core("notify-sent")
        self.assertEqual((self.sp / "sent-notified").read_text().strip(), "1")
        # Appended later with an earlier time (a send that started first): still told.
        self.write_journal(*self.journal(), self.entry("2-b", path="Proposals/b.md", ago=timedelta(minutes=1)))
        self.run_core("notify-sent")
        calls = self.fb.calls("notify-send")
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[1][-2], "An agent sent 1 file to X")
        self.assertTrue(calls[1][-1].startswith("b.md, in Proposals."), calls[1])
        self.assertEqual((self.sp / "sent-notified").read_text().strip(), "2")

    def test_notify_sent_converts_an_old_stamp(self):
        old = self.entry("1-a", ago=timedelta(minutes=10))
        self.write_journal(old, self.entry("2-b", path="Proposals/b.md"))
        (self.sp / "sent-notified").write_text(old["time"] + "\n")
        self.run_core("notify-sent")
        (argv,) = self.fb.calls("notify-send")
        self.assertEqual(argv[-2], "An agent sent 1 file to X")
        self.assertEqual((self.sp / "sent-notified").read_text().strip(), "2")

    def test_notify_sent_and_undo_escape_markup(self):
        self.write_journal(self.entry("1-a", path="Proposals/R&D <draft>.docx"))
        self.route_undo(current="3.0")
        self.fb.add("notify-send", stdout="undo\n")
        self.run_core("notify-sent")
        calls = self.fb.calls("notify-send")
        self.assertEqual(calls[0][-1], "R&amp;D &lt;draft&gt;.docx, in Proposals. "
                                       "The earlier versions are kept on SharePoint.")
        self.assertEqual(calls[1][1:], ["-a", "SharePoint", "Put back 0 files",
                                        "R&amp;D &lt;draft&gt;.docx: changed since: open the version history"])

    def route_undo(self, iid="I1", current="2.0"):
        item = f"/drives/b!D/items/{iid}"
        self.g.route("GET", item + "/versions?$top=1", {"value": [{"id": current}]})
        self.g.route("GET", item + "/versions/1.0", {"id": "1.0", "lastModifiedDateTime": "2026-12-02T09:00:00Z"})
        self.g.route("POST", item + "/versions/1.0/restoreVersion", b"", status=204)

    def test_notify_sent_undo_mixed_batch(self):
        self.write_journal(self.entry("1-a"), self.entry("2-new", path="Proposals/New.md", item_id="N1",
                                                         new_file=True, version_before=None))
        self.route_undo()
        self.fb.add("notify-send", stdout="undo\n")
        self.assertEqual(self.run_core("notify-sent").returncode, 0)
        calls = self.fb.calls("notify-send")
        self.assertIn("--action=undo=Undo", calls[0])
        self.assertEqual(self.calls("POST", "/restoreVersion")[0][1], ITEM + "/versions/1.0/restoreVersion")
        self.assertEqual(len(self.calls("POST", "")), 1)
        self.assertEqual(calls[1][1:], ["-a", "SharePoint", "Put back 1 file"])
        self.assertEqual(len(calls), 2)
        self.assertEqual([e["undone"] for e in self.journal()], [True, False])

    def test_undo_sent_outcome_lists_failures(self):
        self.write_journal(self.entry("1-a"), self.entry("3-b", path="Proposals/B.docx", item_id="I2"))
        self.route_undo()
        self.route_undo("I2", current="3.0")
        r = self.run_core("act", "undo-sent", "sent:1-a,3-b", check=False)
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertEqual(self.fb.calls("notify-send")[-1][1:],
                         ["-a", "SharePoint", "Put back 1 file", "B.docx: changed since: open the version history"])

    def test_notify_sent_new_files_only_no_undo(self):
        self.write_journal(self.entry("1-n", path="Proposals/a.md", new_file=True, version_before=None),
                           self.entry("2-c", path="Proposals/b.md", as_copy=True))
        self.run_core("notify-sent")
        argv = self.fb.calls("notify-send")[0]
        self.assertFalse([x for x in argv if x.startswith("--action=undo")], argv)
        self.assertIn("--action=review=Review", argv)


class DraftsTests(DraftCase):
    def test_drafts_table(self):
        self.edit()
        r = self.run_core("drafts")
        lines = r.stdout.splitlines()
        self.assertEqual(lines[0].split(), ["STATE", "FROM", "FILE"])
        self.assertRegex(lines[1], r"^editing\s+\d\d:\d\d Salma\s+alex/Proposals/Tech v3\.docx$")
        self.draft.write_bytes(b"agent's change")
        os.utime(self.draft, (os.path.getmtime(self.draft) + 5,) * 2)
        lines = self.run_core("drafts").stdout.splitlines()
        self.assertTrue(lines[1].startswith("changed here"), lines[1])
        d = json.loads(self.run_core("drafts", "--json").stdout)
        self.assertEqual((d[0]["draft"], d[0]["state"], d[0]["changed"]), (str(self.draft), "editing", True))
        # behind shows the newer version's time
        self.serve_item(meta(etag="E9", when=ago_iso(20)))
        self.run_core("send", str(self.draft), "-m", "x", check=False)
        line = self.run_core("drafts").stdout.splitlines()[1]
        self.assertRegex(line, r"^behind: newer version \d\d:\d\d\s+\d\d:\d\d Salma")

    def test_discard_moves_aside(self):
        self.edit()
        r = self.run_core("discard", str(self.draft))
        self.assertFalse(self.draft.exists())
        self.assertEqual(self.drafts(), {})
        moved = list((self.sp / "discarded").glob("*/Proposals/Tech v3.docx"))
        self.assertEqual(len(moved), 1)
        self.assertEqual(moved[0].read_bytes(), b"server v1")
        self.assertIn(str(moved[0]), r.stdout)
        r = self.run_core("discard", str(self.mnt / "Proposals/Tech v3.docx"), check=False)
        self.assertEqual(r.returncode, 2)
        self.assertTrue(re.search("not a working copy", r.stderr))


if __name__ == "__main__":
    unittest.main()
