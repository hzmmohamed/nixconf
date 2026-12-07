import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock
from urllib.parse import parse_qs

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import sp_graph  # noqa: E402
import sp_snapshot_discover as disc  # noqa: E402
from fakebin import FakeBin  # noqa: E402
from fakegraph import FakeGraph, fake_rclone  # noqa: E402

SITE_SEL = "?$select=id,displayName,webUrl"
DRIVE_SEL = "?$select=id,name,webUrl,quota"
LIST_SEL = "?$select=id,displayName,webUrl,list"


def site(i, name, kind="sites"):
    return {"id": i, "displayName": name, "webUrl": f"https://t.sharepoint.com/{kind}/{i}"}


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.fb = FakeBin(Path(self.tmp.name) / "fb")
        self.g = self.enterContext(FakeGraph())
        self.enterContext(mock.patch.dict(os.environ, {
            "PATH": self.fb.env()["PATH"], "SHAREPOINT_GRAPH_URL": self.g.url,
            "SHAREPOINT_ACCOUNT_REMOTE": "acct", "SHAREPOINT_LOGIN_URL": self.g.url,
            "XDG_STATE_HOME": str(Path(self.tmp.name) / "state")}))
        fake_rclone(self.fb, {"acct": {"type": "onedrive", "token": json.dumps({"access_token": "R"})}})

    def site_routes(self, sid, drives=(), lists=(), subs=(), drives_status=200, lists_status=200, subs_status=200):
        r = self.g.route
        r("GET", f"/sites/{sid}/sites{SITE_SEL}", {"value": list(subs)}, subs_status)
        r("GET", f"/sites/{sid}/drives{DRIVE_SEL}", {"value": list(drives)}, drives_status)
        r("GET", f"/sites/{sid}/lists{LIST_SEL}", {"value": list(lists)}, lists_status)


class DiscoverTests(Base):
    def test_discover_user_sites_drives_lists(self):
        self.g.route("GET", f"/sites?search=*&$select=id,displayName,webUrl", {"value": [
            site("A", "Alpha Site"), site("P", "Pat", "personal/pat"),
            site("W", "My workspace", "contentstorage/x")]})
        self.site_routes("A", drives=[
            {"id": "D1", "name": "Documents", "webUrl": "https://t/d1", "quota": {"used": 42}},
            {"id": "D2", "name": "preservation hold library", "webUrl": "https://t/d2"}],
            lists=[
                {"id": "L1", "displayName": "Tasks", "webUrl": "https://t/l1", "list": {"hidden": False, "template": "genericList"}},
                {"id": "L2", "displayName": "Secret", "webUrl": "https://t/l2", "list": {"hidden": True, "template": "genericList"}},
                {"id": "L3", "displayName": "Documents", "webUrl": "https://t/l3", "list": {"hidden": False, "template": "documentLibrary"}}])
        out = disc.discover(sp_graph.Graph("read"), "user")
        self.assertEqual([s["id"] for s in out], ["A"])
        a = out[0]
        self.assertEqual((a["name"], a["web_url"], a["parent_id"], a["access"]),
                         ("Alpha Site", "https://t.sharepoint.com/sites/A", None, "ok"))
        self.assertEqual(a["drives"], [{"id": "D1", "name": "Documents", "web_url": "https://t/d1", "bytes": 42}])
        self.assertEqual(a["lists"], [{"id": "L1", "name": "Tasks", "web_url": "https://t/l1"}])
        self.assertTrue(all(p.startswith("/sites") for p in self.g.paths()))
        self.assertEqual(set(self.g.paths("GET")), set(self.g.paths()))

    def test_discover_subsites_nested_and_deduped(self):
        self.g.route("GET", f"/sites?search=*&$select=id,displayName,webUrl", {"value": [
            site("A", "Alpha Site"), site("A1", "Alpha Sub")]})
        self.site_routes("A", subs=[site("A1", "Alpha Sub")])
        self.site_routes("A1", subs=[site("A2", "Alpha Subsub")])
        self.site_routes("A2")
        out = {s["id"]: s for s in disc.discover(sp_graph.Graph("read"), "user")}
        self.assertEqual(sorted(out), ["A", "A1", "A2"])
        self.assertIsNone(out["A"]["parent_id"])
        self.assertEqual(out["A1"]["parent_id"], "A")
        self.assertEqual(out["A2"]["parent_id"], "A1")

    def test_discover_reports_progress(self):
        self.g.route("GET", f"/sites?search=*&$select=id,displayName,webUrl", {"value": [
            site("A", "Alpha Site"), site("A1", "Alpha Sub")]})
        self.site_routes("A")
        self.site_routes("A1", subs=[site("A2", "Alpha Subsub")])
        self.site_routes("A2")
        calls = []
        disc.discover(sp_graph.Graph("read"), "user", progress=lambda d, t: calls.append((d, t)))
        self.assertEqual(calls, [(1, 2), (2, 3), (3, 3)])  # the total grows as subsites turn up

    def test_discover_403_site_not_accessible(self):
        self.g.route("GET", f"/sites?search=*&$select=id,displayName,webUrl", {"value": [
            site("B", "Beta Site"), site("A", "Alpha Site")]})
        self.site_routes("B", drives_status=403, lists=[{"id": "L", "displayName": "X", "webUrl": "u", "list": {}}])
        self.site_routes("A", drives=[{"id": "D", "name": "Documents", "webUrl": "u"}], lists_status=403)
        out = {s["id"]: s for s in disc.discover(sp_graph.Graph("read"), "user")}
        self.assertEqual((out["B"]["access"], out["B"]["drives"], out["B"]["lists"]), ("not-accessible", [], []))
        self.assertEqual((out["A"]["access"], out["A"]["lists"], out["A"]["lists_access"]),
                         ("ok", [], "not-accessible"))
        self.assertEqual(out["B"]["lists_access"], "not-accessible")
        self.assertEqual(len(out["A"]["drives"]), 1)

    def test_discover_site_failure_marks_only_that_site(self):
        self.g.route("GET", f"/sites?search=*&$select=id,displayName,webUrl", {"value": [
            site("A", "Alpha Site"), site("B", "Beta Site"), site("C", "Gamma Site")]})
        self.site_routes("A", drives_status=500)
        self.site_routes("B", drives=[{"id": "D", "name": "Documents", "webUrl": "u"}])
        self.site_routes("C")
        g = sp_graph.Graph("read")
        real = g.get

        def get(path):
            if path.startswith("/sites/C/drives"):
                raise sp_graph.GraphError("GET drives: no such host")
            return real(path)

        with mock.patch.object(g, "get", side_effect=get):
            out = {s["id"]: s for s in disc.discover(g, "user", sleep=lambda _: None)}
        self.assertEqual((out["A"]["access"], out["A"]["error_class"], out["A"]["drives"]), ("failed", "other", []))
        self.assertEqual((out["C"]["access"], out["C"]["error_class"]), ("failed", "network"))
        self.assertEqual((out["B"]["access"], len(out["B"]["drives"])), ("ok", 1))

    def test_discover_top_listing_failure_raises(self):
        self.g.route("GET", f"/sites?search=*&$select=id,displayName,webUrl", {}, 500)
        with self.assertRaises(sp_graph.GraphError):
            disc.discover(sp_graph.Graph("read"), "user", sleep=lambda _: None)

    def test_discover_subsites_denied_is_marked(self):
        self.g.route("GET", "/sites/getAllSites?$select=id,displayName,webUrl", {"value": [site("A", "Alpha Site")]})
        self.site_routes("A", drives=[{"id": "D", "name": "Documents", "webUrl": "u"}], subs_status=403)
        out = disc.discover(sp_graph.Graph("read"), "app")
        self.assertEqual((out[0]["access"], out[0]["subsites_access"], len(out[0]["drives"])),
                         ("ok", "not-accessible", 1))

    def test_discover_app_uses_get_all_sites(self):
        self.g.route("GET", "/sites/getAllSites?$select=id,displayName,webUrl", {"value": [site("A", "Alpha Site")]})
        self.site_routes("A")
        out = disc.discover(sp_graph.Graph("read"), "app")
        self.assertEqual([s["id"] for s in out], ["A"])


class GetAllTests(Base):
    def test_get_all_retry_after(self):
        self.g.route_seq("GET", "/x", [(429, {}, {"Retry-After": "3"}), (200, {"value": [1, 2]})])
        sleeps = []
        self.assertEqual(disc.get_all(sp_graph.Graph("read"), "/x", sleep=sleeps.append), (200, [1, 2]))
        self.assertEqual(sleeps, [3])

    def test_get_all_retry_defaults_caps_and_gives_up(self):
        self.g.route_seq("GET", "/x", [(503, {}, {}), (429, {}, {"Retry-After": "999"})])
        sleeps = []
        self.assertEqual(disc.get_all(sp_graph.Graph("read"), "/x", sleep=sleeps.append), (429, []))
        self.assertEqual(sleeps, [10] + [120] * 6)
        self.assertEqual(len(self.g.paths()), 8)

    def test_get_all_retries_server_errors_with_backoff(self):
        self.g.route_seq("GET", "/x", [(500, {}), (502, {}), (504, {}), (200, {"value": [1]})])
        sleeps = []
        self.assertEqual(disc.get_all(sp_graph.Graph("read"), "/x", sleep=sleeps.append), (200, [1]))
        self.assertEqual(sleeps, [10, 20, 40])

    def test_get_all_retries_network_errors(self):
        answers = [sp_graph.GraphError("no such host"), (200, {}, {"value": [1]})]

        class G:
            kind = "read"

            def get(self, url):
                a = answers.pop(0)
                if isinstance(a, Exception):
                    raise a
                return a

        sleeps = []
        self.assertEqual(disc.get_all(G(), "/x", sleep=sleeps.append), (200, [1]))
        self.assertEqual(sleeps, [10])
        answers[:] = [sp_graph.GraphError("down")] * 8
        with self.assertRaises(sp_graph.GraphError):
            disc.get_all(G(), "/x", sleep=sleeps.append)
        self.assertEqual(sleeps[1:], [10, 20, 40, 80, 120, 120, 120])

    def test_get_all_pagination(self):
        self.g.route("GET", "/x", {"value": [1], "@odata.nextLink": self.g.url + "/x?page=2"})
        self.g.route("GET", "/x?page=2", {"value": [2, 3]})
        self.assertEqual(disc.get_all(sp_graph.Graph("read"), "/x"), (200, [1, 2, 3]))

    def test_get_all_errors(self):
        self.g.route("GET", "/gone", {}, 404)
        self.assertEqual(disc.get_all(sp_graph.Graph("read"), "/gone"), (404, []))
        self.g.route("GET", "/401", {}, 401)
        with self.assertRaises(sp_graph.SignInError) as cm:
            disc.get_all(sp_graph.Graph("read"), "/401")
        self.assertEqual(cm.exception.kind, "read")


    def test_get_all_renews_user_token_once_on_401(self):
        self.g.route_seq("GET", "/x", [(401, {}), (200, {"value": [1]})])
        with mock.patch.object(sp_graph, "token", side_effect=["T1", "T2"]):
            self.assertEqual(disc.get_all(sp_graph.Graph("read"), "/x"), (200, [1]))
        self.assertEqual([c[2]["Authorization"] for c in self.g.calls], ["Bearer T1", "Bearer T2"])

    def test_get_all_second_401_is_signin(self):
        self.g.route("GET", "/x", {}, 401)
        with mock.patch.object(sp_graph, "token", side_effect=["T1", "T2"]), \
                self.assertRaises(sp_graph.SignInError):
            disc.get_all(sp_graph.Graph("read"), "/x")
        self.assertEqual(len(self.g.calls), 2)


class AppTests(Base):
    def setUp(self):
        super().setUp()
        self.enterContext(mock.patch.dict(os.environ, {"SHAREPOINT_APP_REMOTE": "app"}))
        self.dump = {"app": {"type": "onedrive", "tenant": "tid", "client_id": "cid", "client_secret": "OBSCURED"}}
        fake_rclone(self.fb, self.dump, reveal={"OBSCURED": "s3cret"})

    def test_app_token_flow(self):
        self.g.route("POST", "/tid/oauth2/v2.0/token", {"access_token": "T", "expires_in": 3600})
        self.g.route("GET", "/y", {"value": []})
        g = disc.graph_for("app")
        self.assertIsInstance(g, disc.AppGraph)
        self.assertEqual(disc.get_all(g, "/y"), (200, []))
        posts = [c for c in self.g.calls if c[0] == "POST"]
        self.assertEqual(len(posts), 1)
        form = parse_qs(posts[0][3].decode())
        self.assertEqual(form["grant_type"], ["client_credentials"])
        self.assertEqual(form["scope"], ["https://graph.microsoft.com/.default"])
        self.assertEqual(form["client_id"], ["cid"])
        self.assertEqual(form["client_secret"], ["s3cret"])
        gets = [c for c in self.g.calls if c[0] == "GET"]
        self.assertEqual(gets[0][2]["Authorization"], "Bearer T")
        # The revealed secret never appears on an rclone argv.
        self.assertNotIn("s3cret", json.dumps(self.fb.calls("rclone")))
        disc.get_all(g, "/y")
        self.assertEqual(len([c for c in self.g.calls if c[0] == "POST"]), 1)

    def test_app_token_refreshes_when_near_expiry(self):
        self.g.route_seq("POST", "/tid/oauth2/v2.0/token", [
            (200, {"access_token": "T1", "expires_in": 100}), (200, {"access_token": "T2", "expires_in": 3600})])
        self.g.route("GET", "/y", {"value": []})
        g = disc.graph_for("app")
        disc.get_all(g, "/y")
        disc.get_all(g, "/y")
        self.assertEqual([c[2]["Authorization"] for c in self.g.calls if c[0] == "GET"], ["Bearer T1", "Bearer T2"])

    def test_app_missing_remote_signin_error(self):
        fake_rclone(self.fb, {"acct": {}})
        with self.assertRaises(sp_graph.SignInError) as cm:
            disc.graph_for("app").ensure_token()
        self.assertEqual(cm.exception.kind, "app")
        self.assertIn("sharepoint snapshot-app-setup", str(cm.exception))

    def test_app_reveal_failure_signin_error(self):
        fake_rclone(self.fb, self.dump)  # no reveal table: `rclone reveal` exits 1
        with self.assertRaises(sp_graph.SignInError) as cm:
            disc.graph_for("app").ensure_token()
        self.assertEqual(cm.exception.kind, "app")

    def test_app_token_rejected_signin_error(self):
        self.g.route("POST", "/tid/oauth2/v2.0/token", {"error": "invalid_client"}, 401)
        with self.assertRaises(sp_graph.SignInError) as cm:
            disc.graph_for("app").ensure_token()
        self.assertEqual(cm.exception.kind, "app")

    def test_graph_for_user_and_unknown(self):
        self.assertIs(type(disc.graph_for("user")), sp_graph.Graph)
        with self.assertRaises(ValueError):
            disc.graph_for("bogus")


class ExportListTests(Base):
    def test_export_list_json_csv(self):
        items = [{"id": "1", "fields": {"Title": "One", "Status": "Open", "Attachments": True}},
                 {"id": "2", "fields": {"Title": "Two", "Tags": ["a", "b"]}}]
        self.g.route("GET", "/sites/S/lists/L/items?$expand=fields", {"value": items})
        base = Path(self.tmp.name) / "out" / "Tasks"
        r = disc.export_list(sp_graph.Graph("read"), "S", "L", base)
        self.assertEqual(r, {"items": 2, "attachments": True})
        self.assertEqual(json.loads(base.with_suffix(".json").read_text()), items)
        lines = base.with_suffix(".csv").read_text().splitlines()
        self.assertEqual(lines[0], "id,Attachments,Status,Tags,Title")
        self.assertIn('"[""a"", ""b""]"', lines[2])
        self.assertEqual(sorted(p.name for p in base.parent.iterdir()), ["Tasks.csv", "Tasks.json"])

    def test_export_list_no_attachments_and_failure(self):
        self.g.route("GET", "/sites/S/lists/L/items?$expand=fields", {"value": [{"id": "1", "fields": {"Title": "T"}}]})
        base = Path(self.tmp.name) / "T"
        self.assertEqual(disc.export_list(sp_graph.Graph("read"), "S", "L", base), {"items": 1, "attachments": False})
        with self.assertRaises(sp_graph.GraphError):
            disc.export_list(sp_graph.Graph("read"), "S", "NOPE", Path(self.tmp.name) / "U")

    def test_export_list_http_status_and_dotted_name(self):
        self.g.route("GET", "/sites/S/lists/L/items?$expand=fields", {"value": []})
        base = Path(self.tmp.name) / "v1.2 Plan"
        disc.export_list(sp_graph.Graph("read"), "S", "L", base)
        self.assertEqual(sorted(p.name for p in base.parent.glob("v1*")), ["v1.2 Plan.csv", "v1.2 Plan.json"])
        with self.assertRaises(disc.HttpError) as cm:
            disc.export_list(sp_graph.Graph("read"), "S", "NOPE", Path(self.tmp.name) / "U")
        self.assertEqual(cm.exception.status, 404)


if __name__ == "__main__":
    unittest.main()
