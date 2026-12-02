import json
import os
import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from fakegraph import FakeGraph, fake_rclone  # noqa: E402
from test_core import CoreCase  # noqa: E402

WEB = "https://t.sharepoint.com/sites/x/Shared Documents"
SEL = "?$select=id,name,eTag,cTag,size,lastModifiedDateTime,lastModifiedBy,file,folder,webUrl"
ITEM = "/drives/b!D/items/I1"
BYPATH = "/drives/b!D/root:/Proposals/Tech v3.docx"
TOKENS = {"acct": {"type": "onedrive", "token": json.dumps({"access_token": "R"})},
          "sharepoint-write": {"type": "onedrive", "token": json.dumps({"access_token": "W"})},
          "alex": {"type": "onedrive", "drive_id": "b!D"}}


def meta(etag="E1", ctag="C1", size=9, when="2026-12-02T09:00:00Z", by="Salma R.", iid="I1",
         name="Tech v3.docx", **extra):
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
                        SHAREPOINT_DRAFTS_DIR=str(self.home / "drafts"))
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


class EditTests(DraftCase):
    def test_edit_creates_draft_and_records_etag(self):
        r = self.edit()
        self.assertEqual(self.draft.read_bytes(), b"server v1")
        self.assertEqual((self.mnt / "Proposals/Tech v3.docx").read_bytes(), b"mount")
        e = self.drafts()[str(self.draft)]
        self.assertEqual((e["remote"], e["path"], e["drive_id"], e["item_id"], e["etag"], e["ctag"], e["state"]),
                         ("alex", "Proposals/Tech v3.docx", "b!D", "I1", '"{E1},1"', '"c:{C1},1"', "editing"))
        self.assertEqual((e["modified"], e["modified_by"], e["size"]), ("2026-12-02T09:00:00Z", "Salma R.", 9))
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
        self.serve_item(meta(), meta(etag="E2", ctag="C2", size=18, when="2026-12-02T10:31:00Z", by="Hazem"),
                        content=b"server v2 adjusted")
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.g.route_seq("GET", ITEM + "/versions?$top=1", [(200, {"value": [{"id": "1.0"}]}),
                                                           (200, {"value": [{"id": "2.0"}]})])
        r = self.send(str(self.draft), "-m", "4.2 rewritten")
        self.assertEqual(r.returncode, 0, r.stderr)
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
        self.serve_item(meta(etag="E9", when="2026-12-02T10:12:00Z"))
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

    def test_send_423_open_in_word_exit_5(self):
        self.edit()
        self.serve_item(meta())
        self.g.route("PUT", ITEM + "/content", {"error": {"code": "resourceLocked"}}, status=423)
        r = self.send(str(self.draft), "-m", "x")
        self.assertEqual(r.returncode, 5, r.stderr)
        self.assertIn("open in Word: not sent", r.stdout + r.stderr)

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
        self.serve_item(meta(etag="E9", when="2026-12-02T10:12:00Z"))
        self.assertEqual(self.send(str(self.draft), "-m", "x").returncode, 3)
        self.g.calls.clear()
        r = self.send(str(self.draft), "-m", "beside", "--as-copy")
        puts = [c for c in self.g.calls if c[0] == "PUT"]
        self.assertEqual(len(puts), 1)
        copy = re.match(r"^/drives/b!D/root:/(Proposals/Tech v3 \(agent [^)]+\)\.docx):/content"
                        r"\?@microsoft\.graph\.conflictBehavior=fail$", puts[0][1])
        self.assertTrue(copy, puts[0][1])
        self.assertEqual(r.returncode, 1)  # no route yet: learn the name, then answer it
        self.g.route("PUT", puts[0][1], meta(iid="C1", name=os.path.basename(copy.group(1)), etag="K"), status=201)
        self.g.calls.clear()
        r = self.send(str(self.draft), "-m", "beside", "--as-copy")
        if r.returncode != 0:  # the minute turned: the name moved on
            self.skipTest("clock crossed a minute between sends")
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
        self.serve_item(meta(etag="E9", when="2026-12-02T10:12:00Z"))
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
