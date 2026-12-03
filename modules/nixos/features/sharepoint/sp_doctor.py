"""`sharepoint doctor`: a one-time probe of three tenant behaviours the
user runs after deploying. Stdlib only.

  shares        does Graph answer /shares/{id}/driveItem for a pasted link?
                (no: `open` falls back to plain links and search)
  if_match_*    does a PUT / an upload session honour If-Match? (no: the
                eTag is re-checked by hand, before the first chunk)
  word_web      what happens to a PUT while the file is open in Word for
                the web (a 423 is expected)

Results go to $state/doctor.json; a check not run this time keeps its
earlier result, so the probes can be run one at a time. The probe files
are created and deleted by doctor itself: the one delete in the feature.
"""
import io
import json
import os
import sys
import time
import zipfile

import sharepoint_core as core
import sp_drafts
import sp_graph
import sp_links
import sp_write

UNTESTED = {"shares": "untested", "if_match_put": "untested", "if_match_session": "untested",
            "word_web": "untested"}
BOGUS = '"bogus"'

CONTENT_TYPES = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
                 '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                 '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                 '<Default Extension="xml" ContentType="application/xml"/>'
                 '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.'
                 'wordprocessingml.document.main+xml"/></Types>')
RELS = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/'
        'officeDocument" Target="word/document.xml"/></Relationships>')
DOCUMENT = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
            '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>'
            '<w:p><w:r><w:t>sharepoint doctor probe</w:t></w:r></w:p></w:body></w:document>')


def minimal_docx():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", CONTENT_TYPES)
        z.writestr("_rels/.rels", RELS)
        z.writestr("word/document.xml", DOCUMENT)
    return buf.getvalue()


def stamp():
    return os.environ.get("SHAREPOINT_DOCTOR_STAMP") or time.strftime("%Y%m%d-%H%M%S")


def doctor_file():
    return os.path.join(core.state_dir(), "doctor.json")


def load_results():
    try:
        with open(doctor_file(), encoding="utf-8") as f:
            d = json.load(f)
    except (OSError, ValueError):
        d = {}
    return dict(UNTESTED, **d) if isinstance(d, dict) else dict(UNTESTED)


# --- the probes -------------------------------------------------------------------------

def create(g, did, folder, name, data):
    """PUT a new file (a name clash fails); (status, item)."""
    rel = "/".join(x for x in (sp_write.norm(folder), name) if x)
    st, _, out = g.request("PUT", f"{sp_drafts.by_path(did, rel)}:/content?@microsoft.graph.conflictBehavior=fail",
                           data=data, headers={"Content-Type": "application/octet-stream"},
                           timeout=sp_drafts.TIMEOUT * 5)
    return st, out


def remove(g, did, iid, say):
    """Delete the probe file; True when it is gone."""
    try:
        st, _, _ = g.request("DELETE", sp_drafts.by_id(did, iid), timeout=sp_drafts.TIMEOUT)
    except sp_graph.GraphError as ex:
        say(f"could not delete the probe file ({ex}); delete it by hand in SharePoint")
        return False
    if sp_drafts.ok(st):
        say("deleted the probe file doctor created")
        return True
    say(f"could not delete the probe file (HTTP {st}); delete it by hand in SharePoint")
    return False


def verdict(st):
    """honoured, ignored, or None (no verdict: any other status)."""
    return "honoured" if st == 412 else "ignored" if sp_drafts.ok(st) else None


def probe_if_match(g, did, iid, res, say=print):
    """A bogus If-Match on a PUT to the item, then on a new upload session;
    each verdict goes into `res` as soon as it is seen, none for a status
    that says nothing (the earlier value stays)."""
    st, _, _ = g.request("PUT", f"{sp_drafts.by_id(did, iid)}/content", data=b"doctor probe, second write",
                         headers={"If-Match": BOGUS, "Content-Type": "application/octet-stream"},
                         timeout=sp_drafts.TIMEOUT * 5)
    if verdict(st):
        res["if_match_put"] = verdict(st)
    else:
        say(f"if-match put: HTTP {st}, no verdict")
    st, _, sess = g.request("POST", f"{sp_drafts.by_id(did, iid)}/createUploadSession", body={},
                            headers={"If-Match": BOGUS}, timeout=sp_drafts.TIMEOUT)
    if verdict(st):
        res["if_match_session"] = verdict(st)
    else:
        say(f"if-match up: HTTP {st}, no verdict")
    if sp_drafts.ok(st) and isinstance(sess, dict) and sess.get("uploadUrl"):
        sp_drafts.cancel(g, sess["uploadUrl"])


def etag_of(g, did, iid):
    st, _, item = g.request("GET", f"{sp_drafts.by_id(did, iid)}?$select=eTag", timeout=sp_drafts.TIMEOUT)
    return item.get("eTag") if sp_drafts.ok(st) and isinstance(item, dict) else None


def probe_word(g, did, folder, stamp_, say, wait_s, ask, done=None):
    """Upload a docx, let the user open and type in it in Word for the web,
    then PUT it under the current eTag. {"status", "etag_changed"}; the
    probe file is deleted either way. `done["deleted"]` says whether that
    delete went through (absent: it never ran, or was interrupted)."""
    st, item = create(g, did, folder, f".sharepoint-doctor-{stamp_}.docx", minimal_docx())
    if not sp_drafts.ok(st) or not isinstance(item, dict) or not item.get("id"):
        say(f"word: could not upload the probe docx ({sp_drafts.error_text(st, item)})")
        return {"status": None, "etag_changed": None}
    iid = item["id"]
    try:
        say(f"Open this in Word for the web: {item.get('webUrl') or '(no link returned)'}")
        say("Type a word in it, leave it open, then press Enter here.")
        ask()
        before = etag_of(g, did, iid)
        say(f"waiting {wait_s:g} s for Word to save...")
        time.sleep(wait_s)
        after = etag_of(g, did, iid)
        if after is None:
            say("word: could not read the eTag again; no save was tried")
            return {"status": None, "etag_changed": None}
        st, _, _ = g.request("PUT", f"{sp_drafts.by_id(did, iid)}/content", data=minimal_docx(),
                             headers={"If-Match": after, "Content-Type": "application/octet-stream"},
                             timeout=sp_drafts.TIMEOUT * 5)
        return {"status": st, "etag_changed": None if before is None or after is None else before != after}
    finally:
        gone = remove(g, did, iid, say)
        if done is not None:
            done["deleted"] = gone


# --- the command ------------------------------------------------------------------------

def out(label, status, text):
    print(f"{label:<14}{status:<9}{text}")


def signin(kind):
    try:
        sp_graph.token(kind)
        return "ok"
    except (sp_graph.SignInError, sp_graph.GraphError):
        return "missing"


def check_share(link, res):
    p = sp_links.parse(link)
    if not p or p["kind"] == "local":
        print(f"{link}: not a SharePoint link", file=sys.stderr)
        return 2
    st, _, body = sp_graph.Graph("read").request("GET", f"/shares/{sp_graph.share_id(link)}/driveItem")
    if sp_drafts.ok(st):
        res["shares"] = "ok"
    elif st in (400, 401, 403):
        res["shares"] = "refused"
    else:
        print(f"shares: HTTP {st} ({sp_drafts.error_text(st, body)}), no verdict; try another link",
              file=sys.stderr)
    return 0


def probe_folder(a, res):
    """0, or the exit code of a refusal."""
    remote, folder = sp_write.resolve(a.probe_folder)
    if remote is None:
        print(folder, file=sys.stderr)
        return 2
    if not sp_write.allowed(remote, folder, is_dir=True)[0]:
        print(sp_write.refusal(remote, folder, is_dir=True), file=sys.stderr)
        return 4
    did = sp_graph.drive_id(remote)
    if not did:
        print(f"{remote}: no drive id known (sharepoint add reconnects it)", file=sys.stderr)
        return 1
    g = sp_graph.Graph("write")
    name = stamp()
    st, item = create(g, did, folder, f".sharepoint-doctor-{name}.txt", b"doctor probe")
    if not sp_drafts.ok(st) or not isinstance(item, dict) or not item.get("id"):
        print(f"probe upload refused: {sp_drafts.error_text(st, item)}", file=sys.stderr)
        return 1 if st != 401 else 6
    try:
        probe_if_match(g, did, item["id"], res)
    finally:
        remove(g, did, item["id"], print)
    if a.word:
        def ask():
            input()
        done = {}
        try:
            res["word_web"] = probe_word(g, did, folder, name, print,
                                         sp_drafts.env_seconds("SHAREPOINT_DOCTOR_WAIT_S", 60), ask, done)
        except (EOFError, KeyboardInterrupt):
            if done.get("deleted"):
                print("\ndoctor: stopped before the Word step finished; the probe file was deleted", file=sys.stderr)
            else:
                where = sp_write.norm(folder) or "the library's top folder"
                print(f"\ndoctor: stopped before the Word step finished; delete .sharepoint-doctor-{name}.docx "
                      f"by hand in SharePoint ({where})", file=sys.stderr)
            return 1
    return 0


MEANING = {
    "shares": {
        "ok": "ok: `open` resolves pasted sharing links",
        "refused": "refused: `open` falls back to plain links and search by name",
    },
    "if_match_put": {
        "honoured": "honoured: `send` of a small file is refused by SharePoint if it changed",
        "ignored": "ignored: `send` re-checks the eTag itself right before the upload",
    },
    "if_match_session": {
        "honoured": "honoured: `send` of a large file is refused by SharePoint if it changed",
        "ignored": "ignored: `send` re-checks the eTag after creating the session, before any chunk",
    },
}
COMMANDS = {
    "shares": "sharepoint doctor --share-link <a SharePoint sharing link>",
    "if_match_put": "sharepoint doctor --probe-folder <folder>",
    "if_match_session": "sharepoint doctor --probe-folder <folder>",
    "word_web": "sharepoint doctor --probe-folder <folder> --word",
}
LABELS = {"shares": "shares", "if_match_put": "if-match put", "if_match_session": "if-match up"}


def report(res):
    out("read sign-in", res["read_signin"],
        "`open` and `where` can ask SharePoint" if res["read_signin"] == "ok" else "ask the user: sharepoint login")
    out("write sign-in", res["write_signin"],
        "`send` can upload" if res["write_signin"] == "ok" else "ask the user: sharepoint login --write")
    for k in ("shares", "if_match_put", "if_match_session"):
        v = res[k]
        out(LABELS[k], v, MEANING[k].get(v) or f"not tested yet: {COMMANDS[k]}")
    w = res["word_web"]
    if isinstance(w, dict):
        st = w.get("status")
        if st == 423:
            text = "a lock was seen: `send` queues the file (exit 5) and retries"
        elif st is None:
            text = "the probe could not run"
        elif st == 412:
            text = "Word saved meanwhile (eTag changed): `send`'s check catches this"
        elif sp_drafts.ok(st):
            text = "no lock seen: `send` may overwrite a file open in Word"
        else:
            text = f"HTTP {st}, no verdict"
        out("word", str(st), f"{text} (eTag changed: {w.get('etag_changed')})")
    else:
        out("word", "untested", f"not tested yet: {COMMANDS['word_web']}")
    if "untested" in (res["shares"], res["if_match_put"], res["if_match_session"], res["word_web"]):
        print("(<folder>: one agents may write in, see `sharepoint writable`; a path or remote:path)")


def cmd_doctor(a):
    if a.word and not a.probe_folder:
        print("--word needs --probe-folder <folder>: the probe docx goes there", file=sys.stderr)
        return 2
    if a.word and not (sys.stdin is not None and sys.stdin.isatty()):
        print("--word needs a terminal: you open the file in Word for the web while doctor waits", file=sys.stderr)
        return 2
    res = load_results()
    res["read_signin"] = signin("read")
    res["write_signin"] = signin("write")
    rc = 0
    try:
        if a.share_link:
            rc = check_share(a.share_link, res) if res["read_signin"] == "ok" else 6
        if not rc and a.probe_folder:
            rc = probe_folder(a, res) if res["write_signin"] == "ok" else 6
    except sp_graph.SignInError:
        rc = 6
    except sp_graph.GraphError as ex:
        print(f"doctor: {ex}", file=sys.stderr)
        rc = 1
    res["checked"] = core.now_iso()
    core.write_atomic(doctor_file(), json.dumps(res, indent=1, ensure_ascii=False) + "\n")
    if a.json:
        print(json.dumps(res, indent=1, ensure_ascii=False))
    else:
        report(res)
    if rc in (0, 6) and "missing" in (res["read_signin"], res["write_signin"]):
        return 6
    return rc


def register(sub):
    q = sub.add_parser("doctor", help="probe three tenant behaviours once (links, If-Match, Word locks)")
    q.add_argument("--share-link", metavar="<url>", help="a SharePoint sharing link, to test /shares")
    q.add_argument("--probe-folder", metavar="<path|remote:path>",
                   help="an allowed folder: a probe file is created there, tested and deleted")
    q.add_argument("--word", action="store_true", help="also test a save from Word for the web (needs a terminal)")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_doctor)
