"""Working copies (8B): `edit` takes a copy of a SharePoint file into the
drafts folder, `send` puts it back, checked; `drafts`, `discard`.

edit records the item's eTag/cTag in $state/drafts.json (keyed by the
draft's real path). send refuses (exit 3, nothing sent) when SharePoint's
file changed since: it compares eTag and cTag right before the upload, and
the upload itself carries If-Match. Over SMALL_UPLOAD_MAX it goes through an
upload session, and the item is checked again after the session is created
and before any chunk goes up (in case a tenant ignores If-Match there).
New files and --as-copy never replace anything (conflictBehavior=fail).
No delete, no rename.

send uses the separate write sign-in (`sharepoint login --write`); edit
reads with the read-only one. Both only in folders the allow-list
(sp_write) allows.

Exit codes: 0 ok; 1 other failure; 2 bad input (not a file under a
library, a folder, not a working copy); 3 SharePoint's file changed, is
gone, or the name is taken; 4 agents may not write there; 5 open in Word,
not sent; 6 the read or write sign-in is missing.
"""
import fcntl
import json
import os
import shlex
import shutil
import sys
import tempfile
import time
from contextlib import contextmanager
from datetime import datetime
from urllib.parse import quote

import sharepoint_core as core
import sp_graph
import sp_projects
import sp_write

SMALL_UPLOAD_MAX = 4 * 1024 * 1024  # Graph's limit for a single PUT
CHUNK = 10 * 1024 * 1024  # upload session chunks: a multiple of 320 KiB
SELECT = "$select=id,name,eTag,cTag,size,lastModifiedDateTime,lastModifiedBy,file,folder,webUrl"
WRITE_SIGNIN = "Writing needs the second sign-in; ask the user to run: sharepoint login --write"
MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
DAYS = ("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
TIMEOUT = 60


def small_upload_max():
    return int(os.environ.get("SHAREPOINT_SMALL_UPLOAD_MAX") or SMALL_UPLOAD_MAX)


def chunk_size():
    return int(os.environ.get("SHAREPOINT_CHUNK") or CHUNK)


# --- state ------------------------------------------------------------------------

def drafts_file():
    return os.path.join(core.state_dir(), "drafts.json")


def load_drafts():
    try:
        with open(drafts_file(), encoding="utf-8") as f:
            d = json.load(f)
    except (OSError, ValueError):
        return {}
    return d if isinstance(d, dict) else {}


@contextmanager
def locked_drafts():
    """Read-modify-write drafts.json under flock; yields the dict to mutate."""
    os.makedirs(core.state_dir(), exist_ok=True)
    with open(os.path.join(core.state_dir(), "drafts.lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        d = load_drafts()
        yield d
        core.write_atomic(drafts_file(), json.dumps(d, indent=1, ensure_ascii=False) + "\n")


def journal_append(entry):
    """One line in $state/sent.jsonl: Task 5 (undo, notifications). Until
    then a no-op. entry: {id, time, draft, remote, path, drive_id, item_id,
    version_before, version_after, note, by, size_before, size_after,
    new_file, as_copy, undone}."""
    return None


# --- times ------------------------------------------------------------------------

def parse_time(iso):
    if not iso:
        return None
    try:
        t = datetime.fromisoformat(iso.replace("Z", "+00:00"))
    except ValueError:
        return None
    return (t if t.tzinfo else t.astimezone()).astimezone()


def hhmm(iso):
    """14:02 today, else 30 Nov 14:02."""
    t = parse_time(iso)
    if t is None:
        return "?"
    if t.date() == datetime.now().astimezone().date():
        return f"{t:%H:%M}"
    return f"{t.day} {MONTHS[t.month - 1]} {t:%H:%M}"


def when(iso):
    """today 14:02, yesterday 14:02, 30 Nov 14:02."""
    t = parse_time(iso)
    if t is None:
        return "?"
    days = (datetime.now().astimezone().date() - t.date()).days
    if days == 0:
        return f"today {t:%H:%M}"
    if days == 1:
        return f"yesterday {t:%H:%M}"
    return f"{t.day} {MONTHS[t.month - 1]} {t:%H:%M}"


def short(iso):
    """For the table: 14:02 today, Mon within the week, else 30 Nov."""
    t = parse_time(iso)
    if t is None:
        return "?"
    days = (datetime.now().astimezone().date() - t.date()).days
    if days == 0:
        return f"{t:%H:%M}"
    if 0 < days < 7:
        return DAYS[t.weekday()]
    return f"{t.day} {MONTHS[t.month - 1]}"


def ago(iso):
    t = parse_time(iso)
    if t is None:
        return "?"
    m = max(0, int((datetime.now().astimezone() - t).total_seconds()) // 60)
    if m < 1:
        return "just now"
    if m < 60:
        return f"{m} min ago"
    if m < 24 * 60:
        return f"{m // 60} h {m % 60} min ago" if m % 60 else f"{m // 60} h ago"
    return f"{m // (24 * 60)} d ago"


def day(iso):
    t = parse_time(iso)
    return f"{t.day} {MONTHS[t.month - 1]}" if t else None


def line(label, text):
    print(f"{label:<13}{text}")


# --- Graph helpers ----------------------------------------------------------------

def q_drive(did):
    return quote(did, safe="!")


def by_path(did, rel):
    return f"/drives/{q_drive(did)}/root:/{quote(rel, safe='/')}"


def by_id(did, iid):
    return f"/drives/{q_drive(did)}/items/{quote(iid, safe='!')}"


def who(item):
    by = (item or {}).get("lastModifiedBy") or {}
    return next((by[k].get("displayName") or by[k].get("email") for k in ("user", "application")
                 if isinstance(by.get(k), dict) and (by[k].get("displayName") or by[k].get("email"))), None)


def error_text(st, body):
    if isinstance(body, dict) and isinstance(body.get("error"), dict):
        e = body["error"]
        return e.get("message") or e.get("code") or f"HTTP {st}"
    return f"HTTP {st}"


def ok(st):
    return 200 <= st < 300


def download(g, did, iid, dest):
    """The item's content into dest: a temp file in its folder, then
    os.replace. Graph answers /content with a redirect to a pre-signed URL,
    followed here without the token."""
    st, h, body = g.request("GET", by_id(did, iid) + "/content", redirect=False, timeout=TIMEOUT * 5)
    if st in (301, 302, 303, 307, 308) and h.get("location"):
        st, h, body = g.request("GET", h["location"], timeout=TIMEOUT * 5)
    if not ok(st):
        raise DraftError(1, f"download failed: {error_text(st, body)}")
    if not isinstance(body, bytes):
        body = json.dumps(body).encode("utf-8")
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(dest), prefix=".sp-download-")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(body)
        os.chmod(tmp, 0o644)
        os.replace(tmp, dest)
    except BaseException:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise


def latest_version(g, did, iid):
    try:
        st, _, body = g.request("GET", by_id(did, iid) + "/versions?$top=1", timeout=TIMEOUT)
    except sp_graph.GraphError:
        return None
    if ok(st) and isinstance(body, dict) and body.get("value"):
        return (body["value"][0] or {}).get("id")
    return None


class DraftError(Exception):
    def __init__(self, code, msg, out=False):
        super().__init__(msg)
        self.code, self.out = code, out


# --- drafts -----------------------------------------------------------------------

def draft_path(remote, rel):
    return os.path.realpath(os.path.join(sp_projects.drafts_root(remote), rel))


def stamp_now(path):
    """edited_at for a fresh draft: its mtime set to a whole second, so any
    later write (even in that second) shows as a change."""
    t = int(time.time())
    os.utime(path, (t, t))
    return datetime.fromtimestamp(t).astimezone().isoformat(timespec="seconds")


def changed(e, path):
    try:
        st = os.stat(path)
    except OSError:
        return False
    t = parse_time(e.get("edited_at"))
    return st.st_size != e.get("size") or (t is not None and st.st_mtime > t.timestamp())


def record(item, remote, rel, did, path, state, **extra):
    e = {"remote": remote, "path": rel, "drive_id": did, "item_id": item.get("id"), "etag": item.get("eTag"),
         "ctag": item.get("cTag"), "modified": item.get("lastModifiedDateTime"), "modified_by": who(item),
         "size": os.path.getsize(path), "edited_at": stamp_now(path), "state": state}
    e.update(extra)
    return e


def write_line(remote, rel):
    allowed, via = sp_write.allowed(remote, rel)
    if not allowed:
        return "no: " + sp_write.refusal(remote, rel).removeprefix("write no: ")
    x = next((x for x in sp_write.entries() if x["remote"] == remote and x["path"] == via), {})
    folder = (sp_write.segs(via) or [sp_write.library_name(remote)])[-1]
    if x.get("nix"):
        return f"yes: the host config lets agents write in {folder}"
    on = f" on {day(x.get('added'))}" if day(x.get("added")) else ""
    return f"yes: you allowed agents to write in {folder}{on}"


def show_draft(path, e, remote, rel, mine=None, as_json=False):
    if as_json:
        print(json.dumps({"draft": path, "remote": remote, "path": rel, "entry": e,
                          "write": {"allowed": sp_write.allowed(remote, rel)[0]}, "mine": mine},
                         ensure_ascii=False))
        return
    line("working copy", path)
    if e:
        line("from", f"{when(e.get('modified'))}, by {e.get('modified_by') or '?'} ({ago(e.get('modified'))})")
    else:
        line("new", "not on SharePoint yet: send creates it, refused if the name is taken")
    line("write", write_line(remote, rel))
    if mine:
        line("yours", f"kept as {mine}")
    line("note", "Send checks again.")


def cmd_edit(a):
    loc = sp_projects.locate(a.path)
    if loc is None or not loc["rel"]:
        print(f"{a.path}: not a file in a SharePoint library, copy or drafts folder", file=sys.stderr)
        return 2
    remote, rel = loc["remote"], loc["rel"]
    path = draft_path(remote, rel)
    drafts = load_drafts()
    e = drafts.get(path)
    if loc["kind"] == "draft" and not a.refresh:
        show_draft(path, e, remote, rel, as_json=a.json)
        return 0
    if not sp_write.allowed(remote, rel)[0]:
        print(sp_write.refusal(remote, rel), file=sys.stderr)
        return 4
    has_changes = os.path.exists(path) and (e is None or changed(e, path))
    if has_changes and not a.refresh:
        print(f"a working copy with changes exists: {path}; use it, or --refresh", file=sys.stderr)
        return 1
    did = (e or {}).get("drive_id") or sp_graph.drive_id(remote)
    if not did:
        print(f"no drive id for {remote}: reconnect it (sharepoint add)", file=sys.stderr)
        return 1
    g = sp_graph.Graph("read")
    try:
        st, _, item = g.request("GET", f"{by_path(did, rel)}?{SELECT}", timeout=TIMEOUT)
        if st == 404:
            print(f"not on SharePoint: {remote}:{rel}", file=sys.stderr)
            return 2
        if not ok(st) or not isinstance(item, dict):
            print(f"{remote}:{rel}: {error_text(st, item)}", file=sys.stderr)
            return 1
        if "folder" in item:
            print(f"{remote}:{rel} is a folder: edit one file at a time", file=sys.stderr)
            return 2
        mine = None
        if has_changes:
            stem, ext = os.path.splitext(path)
            mine = core.unique_dest(f"{stem}.mine{ext}")
            os.replace(path, mine)
        download(g, did, item["id"], path)
    except sp_graph.SignInError as ex:
        print(str(ex), file=sys.stderr)
        return 6
    except sp_graph.GraphError as ex:
        print(f"SharePoint unreachable: {ex}", file=sys.stderr)
        return 1
    except DraftError as ex:
        print(str(ex), file=sys.stderr)
        return ex.code
    with locked_drafts() as d:
        d[path] = e = record(item, remote, rel, did, path, "editing")
    show_draft(path, e, remote, rel, mine=mine, as_json=a.json)
    return 0


# --- send -------------------------------------------------------------------------

def copy_name(rel, now=None):
    now = now or datetime.now().astimezone()
    folder, name = os.path.split(rel)
    stem, ext = os.path.splitext(name)
    new = f"{stem} (agent {now.day} {MONTHS[now.month - 1]} {now:%H.%M}){ext}"
    return f"{folder}/{new}" if folder else new


def stopped(path, e, item, rel):
    """Mark the draft behind and print the frame's refusal."""
    with locked_drafts() as d:
        if path in d:
            d[path].update(state="behind", newer_modified=(item or {}).get("lastModifiedDateTime"),
                           newer_by=who(item))
    if item:
        what = f"{who(item) or 'Someone'} saved a newer version at {hhmm(item.get('lastModifiedDateTime'))}."
    else:
        what = "Someone saved a newer version."
    line("stopped", f"{what} You started from {hhmm(e.get('modified'))}. Nothing was sent.")
    f = shlex.quote(path)
    copy = os.path.basename(copy_name(rel))
    line("choose", f"sharepoint edit --refresh {f}    take the newer version as the working copy, "
                   "yours is kept beside it; redo your change")
    line("", f'sharepoint send --as-copy {f} -m "<what changed>"   upload yours beside it under a dated name, '
             f'e.g. "{copy}"')
    return 3


def same(e, item):
    return item.get("eTag") == e.get("etag") and item.get("cTag") == e.get("ctag")


def get_item(g, did, iid):
    st, _, item = g.request("GET", f"{by_id(did, iid)}?{SELECT}", timeout=TIMEOUT)
    if st == 401:
        raise sp_graph.SignInError(g.kind)
    if st == 404:
        raise DraftError(3, "gone or moved on SharePoint: nothing was sent", out=True)
    if not ok(st) or not isinstance(item, dict):
        raise DraftError(1, f"SharePoint: {error_text(st, item)}")
    return item


def upload_status(st, body, new):
    """None for a 2xx, else (exit code, message)."""
    if ok(st):
        return None
    if st == 401:
        return 6, WRITE_SIGNIN
    if st == 409 and new:
        return 3, "a file of that name exists on SharePoint. Nothing was sent."
    if st == 423:
        return 5, "open in Word: not sent"
    return 1, f"SharePoint refused the upload: {error_text(st, body)}"


def upload(g, path, target, size, etag=None, recheck=None):
    """PUT (small) or an upload session (large). target: ("id", did, iid)
    replaces that item under If-Match etag; ("path", did, rel) creates a
    new file, failing on a name clash. Returns (status, body). recheck()
    runs after the session is created, before any chunk; False cancels."""
    kind, did, ref = target
    new = kind == "path"
    hdr = {} if new else {"If-Match": etag}
    if size <= small_upload_max():
        with open(path, "rb") as f:
            data = f.read()
        url = (f"{by_path(did, ref)}:/content?@microsoft.graph.conflictBehavior=fail" if new
               else f"{by_id(did, ref)}/content")
        st, _, out = g.request("PUT", url, data=data, timeout=TIMEOUT * 5,
                               headers=dict(hdr, **{"Content-Type": "application/octet-stream"}))
        return st, out
    url = f"{by_path(did, ref)}:/createUploadSession" if new else f"{by_id(did, ref)}/createUploadSession"
    body = {"item": {"@microsoft.graph.conflictBehavior": "fail"}} if new else {}
    st, h, sess = g.request("POST", url, body=body, headers=hdr, timeout=TIMEOUT)
    if not ok(st) or not isinstance(sess, dict) or not sess.get("uploadUrl"):
        return st, sess
    up = sess["uploadUrl"]
    try:
        if recheck is not None and not recheck():
            cancel(g, up)
            return 412, None
        n = chunk_size()
        with open(path, "rb") as f:
            start = 0
            while True:
                chunk = f.read(n)
                end = start + len(chunk) - 1
                st, h, out = g.request("PUT", up, data=chunk, timeout=TIMEOUT * 5,
                                       headers={"Content-Range": f"bytes {start}-{end}/{size}"})
                if not ok(st):
                    cancel(g, up)
                    return st, out
                start = end + 1
                if start >= size:
                    return st, out
    except BaseException:
        cancel(g, up)
        raise


def cancel(g, up):
    try:
        g.request("DELETE", up, timeout=TIMEOUT)
    except sp_graph.GraphError:
        pass


def crumbs(remote, rel):
    e = sp_projects.entry(remote)
    return " › ".join([e.get("site") or remote, e.get("library") or remote] + sp_write.segs(rel))


def send_one(draft, note, as_copy=False, wait=True):
    """Send a working copy back; the exit code. `wait` is Task 5's (423:
    wait, then queue); here a 423 exits 5."""
    path = os.path.realpath(os.path.expanduser(draft))
    loc = sp_projects.locate(path)
    if loc is None or loc["kind"] != "draft" or not os.path.isfile(path):
        print(f"{draft}: not a working copy (sharepoint edit <file> makes one; a new file goes under "
              "the drafts folder)", file=sys.stderr)
        return 2
    remote, rel = loc["remote"], loc["rel"]
    if not sp_write.allowed(remote, rel)[0]:
        print(sp_write.refusal(remote, rel), file=sys.stderr)
        return 4
    try:
        return _send(path, remote, rel, note, as_copy)
    except sp_graph.SignInError as ex:
        print(WRITE_SIGNIN if ex.kind == "write" else str(ex), file=sys.stderr)
        return 6
    except sp_graph.GraphError as ex:
        print(f"SharePoint unreachable, nothing was sent: {ex}", file=sys.stderr)
        return 1
    except DraftError as ex:
        print(str(ex), file=sys.stdout if ex.out else sys.stderr)
        return ex.code


def _send(path, remote, rel, note, as_copy):
    e = load_drafts().get(path)
    new = e is None or not e.get("item_id")
    did = (e or {}).get("drive_id") or sp_graph.drive_id(remote)
    if not did:
        raise DraftError(1, f"no drive id for {remote}: reconnect it (sharepoint add)")
    g = sp_graph.Graph("write")
    g.ensure_token(timeout=30)
    size = os.path.getsize(path)
    before = version_before = None
    if not new and not as_copy:
        before = get_item(g, did, e["item_id"])
        if not same(e, before):
            return stopped(path, e, before, rel)
        version_before = latest_version(g, did, e["item_id"])
    if new or as_copy:
        target_rel = copy_name(rel) if as_copy else rel
        target = ("path", did, target_rel)
        st, body = upload(g, path, target, size)
    else:
        target_rel = rel

        def recheck():
            return same(e, get_item(g, did, e["item_id"]))
        st, body = upload(g, path, ("id", did, e["item_id"]), size, etag=e["etag"], recheck=recheck)
    if st == 412 and not new and not as_copy:
        try:
            now = get_item(g, did, e["item_id"])
        except DraftError:
            now = None
        return stopped(path, e, now, rel)
    bad = upload_status(st, body, new or as_copy)
    if bad:
        code, msg = bad
        if code in (3, 5):
            line("stopped", msg)
        else:
            print(msg, file=sys.stderr)
        return code
    # It went through: from here on nothing may report "not sent".
    sent_at = core.now_iso()
    after = body if isinstance(body, dict) else {}
    iid = after.get("id")
    version_after = warn = None
    try:
        if not iid:
            st, _, it = g.request("GET", f"{by_path(did, target_rel)}?{SELECT}", timeout=TIMEOUT)
            iid = it.get("id") if ok(st) and isinstance(it, dict) else None
        if iid and not as_copy:
            # SharePoint adjusts Office files on upload: the draft becomes what it holds.
            download(g, did, iid, path)
            after = get_item(g, did, iid)
            with locked_drafts() as d:
                d[path] = record(after, remote, rel, did, path, "sent", sent_at=sent_at, note=note)
        version_after = latest_version(g, did, iid) if iid else None
    except (sp_graph.GraphError, sp_graph.SignInError, DraftError, OSError) as ex:
        warn = str(ex)
        if not as_copy:
            with locked_drafts() as d:
                if isinstance(body, dict) and body.get("eTag"):
                    d[path] = record(body, remote, rel, did, path, "sent", sent_at=sent_at, note=note)
                elif path in d:
                    d[path].update(state="sent", sent_at=sent_at, note=note)
    if as_copy and e is not None:
        # The draft still maps to the original: its state and tags stay.
        with locked_drafts() as d:
            if path in d:
                d[path].update(copy_sent_at=sent_at, copy_name=target_rel)
    journal_append({
        "id": f"{int(time.time() * 1000)}-{os.urandom(4).hex()}", "time": sent_at, "draft": path,
        "remote": remote, "path": target_rel, "drive_id": did, "item_id": iid,
        "version_before": version_before, "version_after": version_after,
        "note": note, "by": os.environ.get("T3_THREAD_ID") or os.getcwd(),
        "size_before": (before or {}).get("size"), "size_after": after.get("size", size),
        "new_file": new, "as_copy": as_copy, "undone": False})
    if before:
        line("checked", f"unchanged on SharePoint since {hhmm(e.get('modified'))}")
    line("sent", f"{hhmm(sent_at)}, {crumbs(remote, target_rel)}")
    if before:
        line("previous", f"kept in SharePoint's version history ({hhmm(before.get('lastModifiedDateTime'))}, "
                         f"{who(before) or '?'})")
    elif as_copy:
        line("beside", "the original, unchanged")
    else:
        line("new", "a new file on SharePoint")
    if after.get("webUrl"):
        line("link", after["webUrl"])
    if warn:
        print(f"warning: the working copy wasn't refreshed: {warn}")
    return 0


def cmd_send(a):
    return send_one(a.draft, a.message, as_copy=a.as_copy, wait=not a.no_wait)


# --- drafts, discard --------------------------------------------------------------

def state_text(e, path):
    base = _state_text(e, path)
    return f"{base}, copy sent {short(e['copy_sent_at'])}" if e.get("copy_sent_at") else base


def _state_text(e, path):
    s = e.get("state")
    if s == "behind":
        return f"behind: newer version {short(e.get('newer_modified'))}" if e.get("newer_modified") else "behind"
    if s == "queued":
        return "queued: open in Word"
    if s == "sent":
        return f"sent {short(e.get('sent_at'))}"
    return "changed here" if changed(e, path) else "editing"


def shown_file(e):
    """<project or remote>/<path in drive>, the middle cut to … when long."""
    remote = e.get("remote") or "?"
    top = sp_projects.project_of(sp_projects.entry(remote)) or remote
    s = sp_write.segs(e.get("path"))
    full = "/".join([top] + s)
    return full if len(full) <= 60 or len(s) < 2 else f"{top}/…/{s[-1]}"


def cmd_drafts(a):
    d = load_drafts()
    rows = []
    for path, e in sorted(d.items(), key=lambda kv: kv[1].get("edited_at") or "", reverse=True):
        rows.append(dict(e, draft=path, changed=changed(e, path), exists=os.path.exists(path)))
    if a.json:
        print(json.dumps(rows, ensure_ascii=False, indent=1))
        return 0
    if not rows:
        print("No working copies (sharepoint edit <file> makes one).")
        return 0
    print(f"{'STATE':<31}{'FROM':<14}FILE")
    for r in rows:
        by = "you" if r.get("state") == "sent" else ((r.get("modified_by") or "?").split() or ["?"])[0]
        frm = f"{short(r.get('modified'))} {by}"
        print(f"{state_text(r, r['draft']):<31}{frm:<14}{shown_file(r)}")
    return 0


def cmd_discard(a):
    path = os.path.realpath(os.path.expanduser(a.draft))
    loc = sp_projects.locate(path)
    if loc is None or loc["kind"] != "draft" or not loc["rel"]:
        print(f"{a.draft}: not a working copy", file=sys.stderr)
        return 2
    dest = None
    if os.path.lexists(path):
        if os.path.isdir(path):
            print(f"{a.draft}: a folder; discard one working copy at a time", file=sys.stderr)
            return 2
        stamp = datetime.now().strftime("%Y-%m-%dT%H%M%S")
        dest = core.unique_dest(os.path.join(core.state_dir(), "discarded", stamp, loc["rel"]))
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        shutil.move(path, dest)
    with locked_drafts() as d:
        known = d.pop(path, None) is not None
    if dest is None and not known:
        print(f"{a.draft}: no such working copy", file=sys.stderr)
        return 2
    print(f"discarded {path}" + (f" (kept in {dest})" if dest else ""))
    return 0


def register(sub):
    q = sub.add_parser("edit", help="a working copy of a SharePoint file, to change and send back")
    q.add_argument("path")
    q.add_argument("--refresh", action="store_true", help="take SharePoint's version; yours is kept as .mine")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_edit)
    q = sub.add_parser("send", help="send a working copy back, refused if SharePoint's file changed")
    q.add_argument("draft")
    q.add_argument("-m", "--message", required=True, help="what changed")
    q.add_argument("--as-copy", action="store_true", help="upload beside the original under a dated name")
    q.add_argument("--no-wait", action="store_true", help="don't wait while the file is open in Word")
    q.set_defaults(fn=cmd_send)
    q = sub.add_parser("drafts", help="working copies and their state")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_drafts)
    q = sub.add_parser("discard", help="move a working copy aside and forget it")
    q.add_argument("draft")
    q.set_defaults(fn=cmd_discard)
