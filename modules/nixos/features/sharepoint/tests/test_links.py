import json
import os
import sys
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sharepoint_core as core  # noqa: E402
import sp_graph  # noqa: E402
import sp_links  # noqa: E402
from fakegraph import FakeGraph, fake_rclone  # noqa: E402
from test_core import CoreCase  # noqa: E402

WEB = "https://t.sharepoint.com/sites/x/Shared Documents"
SELECT = "?$select=id,name,webUrl,file,folder,size,lastModifiedDateTime,lastModifiedBy,parentReference,sharepointIds"
SHARE = "https://t.sharepoint.com/:w:/s/x/EaBcD?e=abc"


def item(name, drive, parent, **extra):
    d = {"id": "I1", "name": name, "webUrl": "https://t.sharepoint.com/x", "file": {}, "size": 10,
         "lastModifiedDateTime": "2026-12-01T10:00:00Z",
         "lastModifiedBy": {"user": {"displayName": "Sam"}},
         "parentReference": {"driveId": drive, "siteId": "S", "path": parent}}
    d.update(extra)
    return d


class ParseTests(unittest.TestCase):
    def setUp(self):
        self.tmp = self.enterContext(mock.patch.dict(os.environ, {"XDG_STATE_HOME": "/nonexistent-sp-test"}))

    def test_parse_shapes(self):
        p = sp_links.parse
        self.assertEqual(p("https://t.sharepoint.com/sites/x/Shared%20Documents/A/b.docx"),
                         {"kind": "path", "host": "t.sharepoint.com", "path": "/sites/x/Shared Documents/A/b.docx"})
        self.assertEqual(p("https://t.sharepoint.com/:w:/r/sites/x/Shared%20Documents/a.docx?d=w1&csf=1"),
                         {"kind": "path", "host": "t.sharepoint.com", "path": "/sites/x/Shared Documents/a.docx"})
        self.assertEqual(
            p("https://t.sharepoint.com/sites/x/Shared%20Documents/Forms/AllItems.aspx"
              "?viewid=1&id=%2Fsites%2Fx%2FShared%20Documents%2FA"),
            {"kind": "path", "host": "t.sharepoint.com", "path": "/sites/x/Shared Documents/A"})
        self.assertEqual(p("https://t.sharepoint.com/:f:/s/x/EaBc"),
                         {"kind": "share", "url": "https://t.sharepoint.com/:f:/s/x/EaBc"})
        self.assertEqual(p("https://t.sharepoint.com/:x:/g/personal/a/EaBc?e=1")["kind"], "share")
        self.assertIsNone(p("https://example.com/x"))
        self.assertEqual(p("/home/a/sharepoint/alex/x.docx"), {"kind": "local", "path": "/home/a/sharepoint/alex/x.docx"})

    def test_share_id(self):
        self.assertEqual(sp_graph.share_id("https://onedrive.live.com/redir?resid=1231244193912!12&authKey=1201919!12921!1"),
                         "u!aHR0cHM6Ly9vbmVkcml2ZS5saXZlLmNvbS9yZWRpcj9yZXNpZD0xMjMxMjQ0MTkzOTEyITEyJmF1dGhLZXk9MTIwMTkxOSExMjkyMSEx")


class LinkCase(CoreCase):
    def setUp(self):
        super().setUp()
        self.g = self.enterContext(FakeGraph())
        self.sp.mkdir(parents=True, exist_ok=True)
        (self.sp / "remotes.json").write_text(json.dumps({"alex": {
            "site": "X", "library": "Documents", "web_url": WEB, "site_url": "https://t.sharepoint.com/sites/x",
            "drive_id": "b!D", "site_id": "S"}}))
        self.dump = {"acct": {"type": "onedrive", "token": json.dumps({"access_token": "R"})},
                     "alex": {"type": "onedrive", "drive_id": "b!D"}}
        fake_rclone(self.fb, self.dump)
        self.env.update(SHAREPOINT_GRAPH_URL=self.g.url, SHAREPOINT_ACCOUNT_REMOTE="acct")

    def open_json(self, *args):
        r = self.run_core("open", *args, "--json", check=False)
        return r, (json.loads(r.stdout) if r.stdout.strip() else None)

    def share_route(self, body, status=200, url=SHARE):
        self.g.route("GET", f"/shares/{sp_graph.share_id(url)}/driveItem{SELECT}", body, status)


class OpenTests(LinkCase):
    def test_open_plain_link_arabic_and_percent(self):
        url = ("https://t.sharepoint.com/sites/x/Shared%20Documents/Q1%20%232%20%25/"
               "%D9%85%D9%84%D9%81.xlsx")
        r = self.run_core("open", url, "--print", check=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(r.stdout.strip(), f"{self.home}/sharepoint/alex/Q1 #2 %/ملف.xlsx")
        self.assertEqual(self.g.calls, [])
        r, info = self.open_json(url)
        self.assertEqual((info["remote"], info["rel"], info["kind"], info["connected"]),
                         ("alex", "Q1 #2 %/ملف.xlsx", "file", True))

    def test_open_share_link_resolves_through_graph(self):
        self.share_route(item("D1.docx", "b!D", "/drive/root:/Deliverables",
                              sharepointIds={"listId": "L1", "listItemId": "7",
                                             "siteUrl": "https://t.sharepoint.com/sites/x"}))
        r, info = self.open_json(SHARE)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(info["local"], f"{self.home}/sharepoint/alex/Deliverables/D1.docx")
        self.assertEqual((info["remote"], info["rel"], info["name"], info["kind"]),
                         ("alex", "Deliverables/D1.docx", "D1.docx", "file"))
        self.assertEqual((info["modified_by"], info["size"], info["library"], info["site"]),
                         ("Sam", 10, "Documents", "X"))
        self.assertEqual(info["versions_url"],
                         "https://t.sharepoint.com/sites/x/_layouts/15/Versions.aspx?list=L1&ID=7")
        self.assertEqual(self.g.calls[0][2].get("Authorization"), "Bearer R")

    def test_open_share_link_refused_is_exit_4(self):
        self.share_route({"error": {"code": "accessDenied"}}, status=403)
        r = self.run_core("open", SHARE, check=False)
        self.assertEqual(r.returncode, 4, r.stderr)
        self.assertIn("address-bar link", r.stderr)
        self.assertIn("search", r.stderr)
        r, info = self.open_json(SHARE)
        self.assertEqual((r.returncode, info["exit"]), (4, 4))
        self.assertIn("address-bar link", info["error"])

    def test_open_not_connected_is_exit_3(self):
        self.share_route(item("x.docx", "b!OTHER", "/drives/b!OTHER/root:/Folder", parentReference={
            "driveId": "b!OTHER", "siteId": "S2", "path": "/drives/b!OTHER/root:/Folder"}))
        self.g.route("GET", "/drives/b!OTHER?$select=name,webUrl",
                     {"name": "Documents", "webUrl": "https://t.sharepoint.com/sites/y/Shared%20Documents"})
        self.g.route("GET", "/sites/S2?$select=id,displayName,webUrl",
                     {"id": "S2", "displayName": "Y", "webUrl": "https://t.sharepoint.com/sites/y"})
        r, info = self.open_json(SHARE)
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertEqual((info["connected"], info["library"], info["site"], info["site_id"], info["drive_id"]),
                         (False, "Documents", "Y", "S2", "b!OTHER"))
        self.assertIsNone(info["local"])
        self.assertEqual(info["rel"], "Folder/x.docx")

    def test_open_connect_adds_and_mounts(self):
        self.test_open_not_connected_is_exit_3()
        cli = self.fb.bin_dir / "spcli"
        log = self.root / "cli.jsonl"
        entry = {"site": "Y", "library": "Documents", "web_url": "https://t.sharepoint.com/sites/y/Shared Documents",
                 "drive_id": "b!OTHER"}
        cli.write_text("\n".join([
            f"#!{sys.executable}",
            "import json, os, sys",
            f"open({str(log)!r}, 'a').write(json.dumps(sys.argv[1:]) + chr(10))",
            "if sys.argv[1] == 'add':",
            f"    p = {str(self.sp / 'remotes.json')!r}",
            "    r = json.load(open(p))",
            f"    r['y'] = {entry!r}",
            "    json.dump(r, open(p, 'w'))",
            "    print('y → Y / Documents')",
        ]) + "\n")
        cli.chmod(0o755)
        self.env["SHAREPOINT_CLI"] = str(cli)
        r, info = self.open_json(SHARE, "--connect")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(info["local"], f"{self.home}/sharepoint/y/Folder/x.docx")
        calls = [json.loads(x) for x in log.read_text().splitlines()]
        self.assertEqual(calls, [["add", "", "S2", "Documents"], ["mount", "y"]])

    def test_open_plain_link_unmatched_falls_back_to_site_lookup(self):
        url = "https://t.sharepoint.com/sites/y/Shared%20Documents/A%20b/c.docx"
        self.g.route("GET", "/sites/t.sharepoint.com:/sites/y?$select=id,displayName,webUrl",
                     {"id": "S2", "displayName": "Y", "webUrl": "https://t.sharepoint.com/sites/y"})
        self.g.route("GET", "/sites/S2/drives?$select=id,name,webUrl", {"value": [
            {"id": "b!Y", "name": "Documents", "webUrl": "https://t.sharepoint.com/sites/y/Shared%20Documents"}]})
        self.g.route("GET", f"/drives/b!Y/root:/A b/c.docx:{SELECT}",
                     item("c.docx", "b!Y", "/drives/b!Y/root:/A%20b"))
        self.g.route("GET", "/drives/b!Y?$select=name,webUrl", {"name": "Documents"})
        self.g.route("GET", "/sites/S?$select=id,displayName,webUrl", {"id": "S", "displayName": "Y"})
        r, info = self.open_json(url)
        self.assertEqual(r.returncode, 3, r.stderr)
        self.assertEqual((info["rel"], info["library"], info["connected"]), ("A b/c.docx", "Documents", False))

    def test_open_not_sharepoint_is_exit_2(self):
        r = self.run_core("open", "https://example.com/x", check=False)
        self.assertEqual(r.returncode, 2, r.stderr)
        self.assertEqual(self.g.calls, [])

    def test_open_signed_out_is_exit_6(self):
        fake_rclone(self.fb, self.dump, lsf_exit=1, lsf_stderr=(
            "couldn't fetch token: invalid_grant: maybe token expired? - try refreshing with "
            '"rclone config reconnect acct:"\n'))
        r = self.run_core("open", SHARE, check=False)
        self.assertEqual(r.returncode, 6, r.stderr)
        self.assertIn("sharepoint login", r.stderr)

    def test_open_offline_is_exit_1_not_signin(self):
        fake_rclone(self.fb, self.dump, lsf_exit=1, lsf_stderr=(
            'couldn\'t fetch token: Post "https://login.microsoftonline.com/common/oauth2/v2.0/token": '
            "dial tcp: lookup login.microsoftonline.com: no such host\n"))
        r = self.run_core("open", SHARE, check=False)
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertNotIn("sharepoint login", r.stderr)
        self.assertIn("no such host", r.stderr)

    def test_open_server_error_is_exit_1_not_no_access(self):
        self.share_route({"error": {"code": "serviceNotAvailable"}}, status=503)
        r, info = self.open_json(SHARE)
        self.assertEqual((r.returncode, info["exit"]), (1, 1))
        self.assertIn("503", info["error"])
        self.assertNotIn("address-bar", r.stderr)

    def test_open_throttled_plain_link_is_exit_1(self):
        url = "https://t.sharepoint.com/sites/y/Shared%20Documents/c.docx"
        self.g.route("GET", "/sites/t.sharepoint.com:/sites/y?$select=id,displayName,webUrl",
                     {"error": {"code": "activityLimitReached"}}, status=429)
        r = self.run_core("open", url, check=False)
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("429", r.stderr)

    def test_open_copy_listed_first(self):
        d = self.home / "data/sharepoint/field"
        d.mkdir(parents=True)
        (d / "D1.docx").write_text("x")
        s = core.empty_status()
        s["copies"]["field"] = dict(core.new_copy(), kind="adhoc", source="alex:Deliverables", dir=str(d))
        (self.sp / "status.json").write_text(json.dumps(s))
        url = "https://t.sharepoint.com/sites/x/Shared%20Documents/Deliverables/D1.docx"
        r, info = self.open_json(url)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(info["copies"], [str(d / "D1.docx")])
        self.assertEqual(info["local"], f"{self.home}/sharepoint/alex/Deliverables/D1.docx")
        r = self.run_core("open", url, "--print")
        self.assertEqual(r.stdout.strip(), str(d / "D1.docx"))

    def test_open_local_path(self):
        p = f"{self.home}/sharepoint/alex/Deliverables/D1.docx"
        r, info = self.open_json(p)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual((info["remote"], info["rel"], info["web_url"]),
                         ("alex", "Deliverables/D1.docx",
                          "https://t.sharepoint.com/sites/x/Shared%20Documents/Deliverables/D1.docx"))
        self.assertEqual(self.g.calls, [])


class SearchTests(LinkCase):
    def test_search_groups_connected(self):
        hits = [
            {"resource": {"name": "b.docx", "webUrl": "https://t.sharepoint.com/sites/y/Shared%20Documents/b.docx",
                          "lastModifiedDateTime": "2026-11-01T00:00:00Z",
                          "parentReference": {"driveId": "b!Y"}}},
            {"resource": {"name": "a.docx", "webUrl": "https://t.sharepoint.com/sites/x/Shared%20Documents/P/a.docx",
                          "lastModifiedDateTime": "2026-12-01T00:00:00Z",
                          "lastModifiedBy": {"user": {"displayName": "Sam"}},
                          "parentReference": {"driveId": "b!D"}}},
        ]
        self.g.route("POST", "/search/query", {"value": [{"hitsContainers": [{"hits": hits}]}]})
        r = self.run_core("search", "report", "--json", "--limit", "5")
        out = json.loads(r.stdout)
        self.assertEqual([h["connected"] for h in out], [True, False])
        self.assertEqual(out[0]["local"], f"{self.home}/sharepoint/alex/P/a.docx")
        self.assertEqual((out[0]["remote"], out[0]["rel"], out[0]["modified_by"]), ("alex", "P/a.docx", "Sam"))
        self.assertIsNone(out[1]["local"])
        body = json.loads(self.g.calls[0][3])
        self.assertEqual(body, {"requests": [{"entityTypes": ["driveItem"], "query": {"queryString": "report"},
                                              "from": 0, "size": 5}]})


class RememberTests(CoreCase):
    def test_remember_keeps_new_fields(self):
        self.run_core("remember", "alex", "--site", "X", "--library", "Docs", "--web-url", "U",
                      "--drive-id", "b!D", "--site-id", "S", "--site-url", "SU")
        r = json.loads((self.sp / "remotes.json").read_text())["alex"]
        self.assertEqual(r, {"site": "X", "library": "Docs", "web_url": "U", "drive_id": "b!D",
                             "site_id": "S", "site_url": "SU"})


if __name__ == "__main__":
    unittest.main()
