import contextlib
import io
import json
import subprocess
import sys
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from test_core import SCRIPT  # noqa: E402
from test_drafts import DraftCase  # noqa: E402
import sp_doctor  # noqa: E402
import sp_graph  # noqa: E402

NAME = ".sharepoint-doctor-T1.txt"
PUT_NEW = f"/drives/b!D/root:/Proposals/{NAME}:/content?@microsoft.graph.conflictBehavior=fail"
PROBE = "/drives/b!D/items/P1"
WORD_PUT = "/drives/b!D/root:/Proposals/.sharepoint-doctor-T1.docx:/content?@microsoft.graph.conflictBehavior=fail"


class DoctorCase(DraftCase):
    def setUp(self):
        super().setUp()
        self.env["SHAREPOINT_DOCTOR_STAMP"] = "T1"
        self.env["SHAREPOINT_DOCTOR_WAIT_S"] = "0"

    def doctor(self, *args):
        """The core with stdin not a terminal (as an agent runs it)."""
        return subprocess.run([sys.executable, str(SCRIPT), "doctor", *args], capture_output=True, text=True,
                              stdin=subprocess.DEVNULL, env=self.env, timeout=30)

    def saved(self):
        return json.loads((self.sp / "doctor.json").read_text())

    def probe_routes(self, put=412, session=412):
        self.g.route("PUT", PUT_NEW, {"id": "P1", "name": NAME, "eTag": '"{E},1"'}, status=201)
        self.g.route("PUT", PROBE + "/content", {"error": {"code": "preconditionFailed"}} if put == 412 else {"id": "P1"},
                     status=put)
        if session == 412:
            self.g.route("POST", PROBE + "/createUploadSession", {"error": {"code": "preconditionFailed"}}, status=412)
        else:
            self.g.route("POST", PROBE + "/createUploadSession", {"uploadUrl": self.g.url + "/up/1"}, status=200)
            self.g.route("DELETE", "/up/1", b"", status=204)
        self.g.route("DELETE", PROBE, b"", status=204)


class DoctorTests(DoctorCase):
    def test_doctor_reports_untested_without_flags(self):
        r = self.doctor()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("sharepoint doctor --share-link <a SharePoint sharing link>", r.stdout)
        self.assertIn("--probe-folder <folder>", r.stdout)
        self.assertIn("--word", r.stdout)
        d = self.saved()
        self.assertEqual((d["read_signin"], d["write_signin"]), ("ok", "ok"))
        self.assertEqual((d["shares"], d["if_match_put"], d["if_match_session"], d["word_web"]),
                         ("untested",) * 4)
        self.assertEqual(self.g.calls, [])

    def test_doctor_missing_signin_exits_6(self):
        self.rclone({"acct": TOKENS_ACCT})  # no write remote
        r = self.doctor()
        self.assertEqual(r.returncode, 6, r.stderr)
        self.assertIn("login --write", r.stdout)
        self.assertEqual(self.saved()["write_signin"], "missing")

    def test_doctor_share_refused(self):
        link = "https://t.sharepoint.com/:w:/s/x/EaBc123?e=zz"
        sid = sp_graph.share_id(link)
        self.g.route("GET", f"/shares/{sid}/driveItem", {"error": {"code": "accessDenied"}}, status=403)
        r = self.doctor("--share-link", link)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.saved()["shares"], "refused")
        self.assertIn("refused", r.stdout)
        self.assertIn("plain links", r.stdout)

    def test_doctor_share_ok_and_not_a_link(self):
        link = "https://t.sharepoint.com/:w:/s/x/EaBc123?e=zz"
        self.g.route("GET", f"/shares/{sp_graph.share_id(link)}/driveItem", {"id": "I9"})
        self.assertEqual(self.doctor("--share-link", link).returncode, 0)
        self.assertEqual(self.saved()["shares"], "ok")
        r = self.doctor("--share-link", "https://example.com/x")
        self.assertEqual(r.returncode, 2)

    def test_doctor_if_match_honoured_and_cleans_up(self):
        self.probe_routes(put=412, session=412)
        r = self.doctor("--probe-folder", "alex:Proposals")
        self.assertEqual(r.returncode, 0, r.stderr)
        d = self.saved()
        self.assertEqual((d["if_match_put"], d["if_match_session"]), ("honoured", "honoured"))
        self.assertEqual(d["shares"], "untested")  # kept as the default
        self.assertEqual(self.g.paths("DELETE"), [PROBE])
        bogus = [c for c in self.g.calls if c[0] in ("PUT", "POST") and PROBE in c[1]]
        self.assertEqual(len(bogus), 2)
        for c in bogus:
            self.assertEqual(c[2].get("If-Match"), '"bogus"')
        self.assertIn("deleted", r.stdout)

    def test_doctor_if_match_ignored_session_cancelled(self):
        self.probe_routes(put=200, session=200)
        r = self.doctor("--probe-folder", str(self.mnt / "Proposals"))
        self.assertEqual(r.returncode, 0, r.stderr)
        d = self.saved()
        self.assertEqual((d["if_match_put"], d["if_match_session"]), ("ignored", "ignored"))
        self.assertEqual(self.g.paths("DELETE"), ["/up/1", PROBE])

    def test_doctor_other_status_is_no_verdict_and_keeps_earlier(self):
        self.probe_routes(put=412, session=412)
        self.doctor("--probe-folder", "alex:Proposals")
        self.probe_routes(put=403, session=412)
        r = self.doctor("--probe-folder", "alex:Proposals")
        self.assertIn("HTTP 403, no verdict", r.stdout)
        d = self.saved()
        self.assertEqual((d["if_match_put"], d["if_match_session"]), ("honoured", "honoured"))

    def test_doctor_keeps_put_verdict_when_session_request_fails(self):
        self.probe_routes(put=412, session=412)
        self.g.routes.pop(("POST", PROBE + "/createUploadSession"))
        res = {}
        with mock.patch.dict("os.environ", self.env):
            g = sp_graph.Graph("write")
            with mock.patch.object(g, "request", side_effect=[(412, {}, None), sp_graph.GraphError("down")]):
                with self.assertRaises(sp_graph.GraphError):
                    sp_doctor.probe_if_match(g, "b!D", "P1", res)
        self.assertEqual(res, {"if_match_put": "honoured"})

    def test_report_word_lines(self):
        for st, want in ((423, "a lock was seen"), (200, "no lock seen"), (412, "Word saved meanwhile"),
                         (None, "the probe could not run")):
            res = dict(sp_doctor.UNTESTED, read_signin="ok", write_signin="ok",
                       word_web={"status": st, "etag_changed": True})
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                sp_doctor.report(res)
            self.assertIn(want, buf.getvalue())

    def test_word_probe_skips_put_when_second_etag_unreadable(self):
        self.g.route("PUT", WORD_PUT, {"id": "W1", "webUrl": "u"}, status=201)
        self.g.route_seq("GET", "/drives/b!D/items/W1?$select=eTag", [(200, {"eTag": '"{A},1"'}), (500, {})])
        self.g.route("DELETE", "/drives/b!D/items/W1", b"", status=204)
        with mock.patch.dict("os.environ", self.env):
            g = sp_graph.Graph("write")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                res = sp_doctor.probe_word(g, "b!D", "Proposals", "T1", lambda x: None, 0, lambda: None)
        self.assertEqual(out.getvalue(), "")
        self.assertEqual(res["status"], None)
        self.assertEqual([c for c in self.g.calls if c[0] == "PUT" and c[1].endswith("W1/content")], [])
        self.assertEqual(self.g.paths("DELETE"), ["/drives/b!D/items/W1"])

    def test_word_probe_interrupted_leaves_untested_and_saves(self):
        self.probe_routes()
        self.g.route("PUT", WORD_PUT, {"id": "W1", "webUrl": "u"}, status=201)
        self.g.route("DELETE", "/drives/b!D/items/W1", b"", status=204)
        res = dict(sp_doctor.UNTESTED)
        a = mock.Mock(probe_folder="alex:Proposals", word=True)
        with mock.patch.dict("os.environ", self.env), mock.patch("builtins.input", side_effect=EOFError):
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                rc = sp_doctor.probe_folder(a, res)
        self.assertIn("Open this in Word for the web", out.getvalue())
        self.assertIn("deleted the probe file doctor created", out.getvalue())
        self.assertIn("stopped before the Word step finished", err.getvalue())
        self.assertEqual(rc, 1)
        self.assertEqual(res["word_web"], "untested")
        self.assertIn("/drives/b!D/items/W1", self.g.paths("DELETE"))

    def test_word_probe_interrupted_and_delete_failed_says_so(self):
        self.probe_routes()
        self.g.route("PUT", WORD_PUT, {"id": "W1", "webUrl": "u"}, status=201)
        self.g.route("DELETE", "/drives/b!D/items/W1", {"error": {"code": "accessDenied"}}, status=403)
        res = dict(sp_doctor.UNTESTED)
        a = mock.Mock(probe_folder="alex:Proposals", word=True)
        with mock.patch.dict("os.environ", self.env), mock.patch("builtins.input", side_effect=KeyboardInterrupt):
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                rc = sp_doctor.probe_folder(a, res)
        self.assertEqual(rc, 1)
        self.assertIn("could not delete the probe file (HTTP 403)", out.getvalue())
        self.assertNotIn("the probe file was deleted", err.getvalue())
        self.assertIn("stopped before the Word step finished; delete .sharepoint-doctor-T1.docx by hand "
                      "in SharePoint (Proposals)", err.getvalue())

    def test_doctor_keeps_earlier_results(self):
        self.probe_routes()
        self.doctor("--probe-folder", "alex:Proposals")
        link = "https://t.sharepoint.com/:w:/s/x/EaBc123?e=zz"
        self.g.route("GET", f"/shares/{sp_graph.share_id(link)}/driveItem", {"id": "I9"})
        self.doctor("--share-link", link)
        d = self.saved()
        self.assertEqual((d["shares"], d["if_match_put"]), ("ok", "honoured"))

    def test_doctor_probe_folder_must_be_allowed(self):
        self.probe_routes()
        r = self.doctor("--probe-folder", "alex:Contracts")
        self.assertEqual(r.returncode, 4, r.stderr)
        self.assertIn("agents may not write in Contracts", r.stderr)
        self.assertEqual(self.g.calls, [])

    def test_doctor_word_needs_tty(self):
        self.probe_routes()
        r = self.doctor("--probe-folder", "alex:Proposals", "--word")
        self.assertEqual(r.returncode, 2, r.stderr)
        self.assertIn("--word needs a terminal: you open the file in Word for the web while doctor waits",
                      r.stderr)
        self.assertEqual(self.g.calls, [])

    def test_doctor_word_needs_probe_folder(self):
        r = self.doctor("--word")
        self.assertEqual(r.returncode, 2)

    def test_word_probe_records_status_and_deletes(self):
        docx = "/drives/b!D/root:/Proposals/.sharepoint-doctor-T1.docx:/content?@microsoft.graph.conflictBehavior=fail"
        self.g.route("PUT", docx, {"id": "W1", "webUrl": "https://t.sharepoint.com/x.docx", "eTag": '"{A},1"'},
                     status=201)
        self.g.route_seq("GET", "/drives/b!D/items/W1?$select=eTag",
                         [(200, {"eTag": '"{A},1"'}), (200, {"eTag": '"{B},2"'})])
        self.g.route("PUT", "/drives/b!D/items/W1/content",
                     {"error": {"code": "resourceLocked"}}, status=423)
        self.g.route("DELETE", "/drives/b!D/items/W1", b"", status=204)
        out = []
        with mock.patch.dict("os.environ", self.env):
            g = sp_graph.Graph("write")
            res = sp_doctor.probe_word(g, "b!D", "Proposals", "T1", out.append, 0, lambda: None)
        self.assertEqual(res, {"status": 423, "etag_changed": True})
        self.assertEqual(self.g.paths("DELETE"), ["/drives/b!D/items/W1"])
        put = [c for c in self.g.calls if c[0] == "PUT" and c[1].endswith("W1/content")][0]
        self.assertEqual(put[2].get("If-Match"), '"{B},2"')
        self.assertTrue(any("https://t.sharepoint.com/x.docx" in x for x in out))


TOKENS_ACCT = {"type": "onedrive", "token": json.dumps({"access_token": "R"})}

if __name__ == "__main__":
    unittest.main()
