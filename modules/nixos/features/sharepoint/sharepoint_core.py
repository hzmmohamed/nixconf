#!/usr/bin/env python3
"""SharePoint core: shared state (status.json), rclone run classification,
`where`, `fresh`, `status --json`, the waybar `bar`, notifications
(`notify-scan`, `act`), the pause on metered links (`paused`) and backups
(`budget-plan`, `changes`, `versions`, `restore`). Stdlib only.

State lives in $XDG_STATE_HOME/sharepoint (default ~/.local/state/sharepoint).
Writers take an flock on status.lock and replace the file atomically, so
readers never see a partial file and parallel runs don't lose entries.
"""
import argparse
import html
import select
import signal
import fcntl
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from datetime import datetime, timedelta
from urllib.parse import quote

if __name__ == "__main__":
    # One module instance: the sibling modules (sp_*.py) `import sharepoint_core`.
    sys.modules.setdefault("sharepoint_core", sys.modules[__name__])

NOTE = "Read-only mirror of SharePoint; local edits are replaced on the next copy."

# Across a run's error lines the first class here wins (a dead sign-in
# outranks the network errors it may cause).
CLASSES = [
    ("signin", ("invalid_grant", "AADSTS700082", "401 Unauthorized", r"\berror 401\b",
                r"(?i)\bunauthori[sz]ed\b", r"(?i)\bunauthenticated\b")),
    ("delete-guard", ("max-delete threshold reached",)),
    ("throttled", (r"\b429\b", "activityLimitReached")),
    ("network", ("no such host", "i/o timeout", "connection refused", "network is unreachable",
                 "(?i)temporary failure in name resolution", "TLS handshake timeout", "dial tcp")),
]
# Within one line, a network needle wins: "couldn't fetch token: ... no
# such host" is being offline, not an expired sign-in.
LINE_ORDER = ["network", "signin", "delete-guard", "throttled"]


def state_dir():
    base = os.environ.get("XDG_STATE_HOME") or os.path.join(os.environ.get("HOME", "."), ".local/state")
    return os.path.join(base, "sharepoint")


def now_iso():
    return datetime.now().astimezone().isoformat(timespec="seconds")


def classify(log_lines):
    """(error_class, message) from error-level lines of an rclone JSON log."""
    return classify_msgs([str(x.get("msg", "")) for x in log_lines if x.get("level") == "error"])


def line_class(m):
    needles = dict(CLASSES)
    for cls in LINE_ORDER:
        if any(re.search(n, m) for n in needles[cls]):
            return cls
    return "other"


def classify_msgs(msgs):
    """(error_class, message) from error messages: per line, then by CLASSES."""
    msgs = [m for m in msgs if m.strip()]
    if not msgs:
        return None, None
    found = [(line_class(m), m) for m in msgs]
    for cls, _ in CLASSES:
        for c, m in found:
            if c == cls:
                return cls, m
    return "other", msgs[-1]


def cmd_classify_text(a):
    """The class of free error text on stdin (the hourly check's rclone
    stderr), so the check and runs agree on what is a sign-in problem."""
    cls, _ = classify_msgs(sys.stdin.read().splitlines())
    print(cls or "other")


def parse_stats(log_lines):
    s = {}
    for x in log_lines:
        if isinstance(x.get("stats"), dict):
            s = x["stats"]  # the last (final) stats line wins
    return {"transferred": int(s.get("transfers", 0)), "bytes": int(s.get("bytes", 0)),
            "deleted": int(s.get("deletes", 0))}


def web_link(web_url, rel):
    base = quote(web_url.rstrip("/"), safe=":/%")
    segs = [quote(p, safe="") for p in rel.split("/") if p]
    return "/".join([base] + segs)


def web_url_for(remote, rel, remotes=None):
    """The SharePoint address of remote:rel, or None when the library's web
    address isn't known (a round-1 entry)."""
    wu = ((load_remotes() if remotes is None else remotes).get(remote) or {}).get("web_url")
    return web_link(wu, rel) if wu else None


def parse_duration(s):
    m = re.fullmatch(r"(\d+)([smhd])", s.strip())
    if not m:
        raise ValueError(f"bad duration: {s!r} (use 90s, 15m, 2h, 3d)")
    return int(m.group(1)) * {"s": 1, "m": 60, "h": 3600, "d": 86400}[m.group(2)]


def read_log(path):
    out = []
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f:
                try:
                    x = json.loads(line)
                except ValueError:
                    continue
                if isinstance(x, dict):
                    out.append(x)
    except OSError:
        pass
    return out


def signal_bar():
    """Tell waybar to re-run `bar` (SIGRTMIN+N, N from SHAREPOINT_BAR_SIGNAL).
    Best effort: never fails the write; unset means no signal (tests)."""
    n = os.environ.get("SHAREPOINT_BAR_SIGNAL")
    if not n:
        return
    try:
        subprocess.run(["pkill", f"-RTMIN+{n}", "waybar"], stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=5)
    except (OSError, subprocess.SubprocessError):
        pass


def write_atomic(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path), prefix=".tmp-")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(text)
        os.chmod(tmp, 0o644)
        os.replace(tmp, path)
    except BaseException:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise
    if os.path.basename(path) == "status.json":
        signal_bar()


def empty_status():
    return {"version": 1, "updated": None, "paused": False, "remotes": {}, "copies": {}, "backups": {}}


def load_status():
    try:
        with open(os.path.join(state_dir(), "status.json"), encoding="utf-8") as f:
            s = json.load(f)
    except (OSError, ValueError):
        s = {}
    base = empty_status()
    base.update(s if isinstance(s, dict) else {})
    return base


@contextmanager
def locked_status():
    """Read-modify-write status.json under flock; yields the dict to mutate."""
    os.makedirs(state_dir(), exist_ok=True)
    with open(os.path.join(state_dir(), "status.lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        s = load_status()
        yield s
        s["updated"] = now_iso()
        write_atomic(os.path.join(state_dir(), "status.json"), json.dumps(s, indent=1) + "\n")


def load_remotes():
    """remotes.json, or {} when missing, unreadable, truncated or not an object."""
    try:
        with open(os.path.join(state_dir(), "remotes.json"), encoding="utf-8") as f:
            r = json.load(f)
    except (OSError, ValueError):
        return {}
    return r if isinstance(r, dict) else {}


def cmd_remember(a):
    """Record a connected library (site, library, drive webUrl) in remotes.json."""
    os.makedirs(state_dir(), exist_ok=True)
    with open(os.path.join(state_dir(), "remotes.lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        r = load_remotes()
        new = not isinstance(r.get(a.remote), dict)
        e = {} if new else r[a.remote]
        e.update(site=a.site, library=a.library, web_url=a.web_url or None)
        # Round-2 fields only when known: a refresh without them (or an
        # older caller) keeps what is there, and so does `project`.
        for k in ("drive_id", "site_id", "site_url"):
            if getattr(a, k, None):
                e[k] = getattr(a, k)
        r[a.remote] = e
        if new:
            # A library connected with projectsDir set goes straight to its
            # project; older ones keep their path until migrate-projects.
            import sp_projects
            sp_projects.assign(a.remote, r)
        write_atomic(os.path.join(state_dir(), "remotes.json"), json.dumps(r, indent=1, ensure_ascii=False) + "\n")


def split_source(source):
    remote, _, path = source.partition(":")
    return remote, path


def new_copy():
    return {"kind": "nix", "source": "", "dir": "", "state": "never", "last_ok": None, "last_attempt": None,
            "duration_s": 0, "transferred": 0, "bytes": 0, "deleted": 0, "edits_set_aside": 0,
            "error_class": None, "error": None}


def new_backup():
    return {"source": "", "dir": "", "state": "never", "last_ok": None, "last_attempt": None, "duration_s": 0,
            "bytes_current": 0, "bytes_versions": 0, "budget_bytes": None, "keep_days": 90, "versions": 0,
            "oldest_version": None, "added": 0, "changed": 0, "deleted": 0, "error_class": None, "error": None}


def section(s, what):
    return s["copies"] if what == "copy" else s["backups"]


def nix_syncs():
    """Copies declared in Nix, or None when SHAREPOINT_NIX_SYNCS is unset (the
    units and the CLI always set it; unset means no filtering, as in tests)."""
    v = os.environ.get("SHAREPOINT_NIX_SYNCS")
    return None if v is None else v.split()


def adhoc_copies():
    out = set()
    try:
        for f in os.listdir(os.path.join(state_dir(), "adhoc")):
            m = re.fullmatch(r"copy-(.+)\.env", f)
            if m:
                out.add(m.group(1))
    except OSError:
        pass
    return out


def known_copy(name, syncs=None, adhoc=None):
    """A copy still declared (Nix) or set up (ad hoc). One removed from Nix,
    or `uncopy`'d, may linger in status.json; readers skip it."""
    syncs = nix_syncs() if syncs is None else syncs
    if syncs is None:
        return True
    return name in syncs or name in (adhoc_copies() if adhoc is None else adhoc)


def account_remote():
    return os.environ.get("SHAREPOINT_ACCOUNT_REMOTE") or None


def view(s):
    """status.json as readers see it: without copies no longer set up and
    without the hidden account remote (the sign-in, not a library)."""
    s = dict(s)
    syncs, adhoc = nix_syncs(), adhoc_copies()
    s["copies"] = {n: c for n, c in s["copies"].items() if known_copy(n, syncs, adhoc)}
    acct = account_remote()
    s["remotes"] = {r: v for r, v in s["remotes"].items() if r != acct}
    return s


def cmd_forget(a):
    """Drop a copy from status.json (`sharepoint uncopy`)."""
    with locked_status() as s:
        section(s, a.what).pop(a.name, None)


def cmd_record_start(a):
    with locked_status() as s:
        e = section(s, a.what).setdefault(a.name, new_copy() if a.what == "copy" else new_backup())
        if e.get("state") != "running":
            e["prev_state"] = e.get("state") or "never"  # back to it if the run is interrupted
        e.update(source=a.source, dir=a.dir, state="running", last_attempt=now_iso())
        if a.what == "copy":
            e["kind"] = a.kind
        else:
            if a.budget is not None:
                e["budget_bytes"] = parse_size(a.budget)
            if a.keep_days is not None:
                e["keep_days"] = a.keep_days


INTERRUPTED = (130, 143)  # SIGINT, SIGTERM (a stop, logout or shutdown)


def cmd_record_end(a):
    lines = read_log(a.log)
    cls, msg = classify(lines)
    ok = a.exit == 0
    if a.exit in INTERRUPTED and cls is None and not a.error_class:
        # Stopped, not failed: back to the state before the run, its
        # last_ok and error left as they were.
        with locked_status() as s:
            e = section(s, a.what).get(a.name)
            if e is not None:
                prev = e.pop("prev_state", None)
                e["state"] = prev if prev and prev != "running" else ("ok" if e.get("last_ok") else "never")
        return
    if not ok and a.error_class:
        cls, msg = a.error_class, a.error or msg or a.error_class
    if not ok and cls is None:
        cls, msg = "other", f"rclone exited {a.exit}"
    stats = parse_stats(lines)
    counts = journal_counts(a.journal) if a.what == "backup" and a.journal else None
    stamp = now_iso()
    with locked_status() as s:
        e = section(s, a.what).setdefault(a.name, new_copy() if a.what == "copy" else new_backup())
        e.pop("prev_state", None)
        if a.started:
            e["duration_s"] = max(0, int(time.time()) - a.started)
        if ok:
            e.update(state="ok", last_ok=stamp, error_class=None, error=None)
        else:
            e.update(state="failed", error_class=cls, error=msg)
        if a.what == "copy":
            e.update(stats)
            if a.edits is not None:
                e["edits_set_aside"] = a.edits
        else:
            if counts is not None:
                e.update(counts)
            else:
                e.update(added=stats["transferred"], changed=0, deleted=stats["deleted"])
            if e.get("dir"):
                e.update(backup_sizes(e["dir"]))
        remote, path = split_source(e["source"])
        if remote:
            if not ok and cls == "signin":
                s["remotes"][remote] = {"state": "signin", "checked": stamp, "error": msg}
            elif ok:
                s["remotes"][remote] = {"state": "ok", "checked": stamp, "error": None}
        source, dirpath, kind = e["source"], e["dir"], e.get("kind", "nix")
        entry = dict(e)
    if a.what == "backup":
        write_backup_legacy(a.name, entry, ok, stamp)
    elif ok:
        # Legacy stamp (the line format the older scripts wrote).
        write_atomic(os.path.join(state_dir(), "synced-" + a.name), stamp + "\n")
        if a.what == "copy" and dirpath:
            remote, path = split_source(source)
            wu = load_remotes().get(remote, {}).get("web_url")
            meta = {"source": source, "web_url": web_link(wu, path) if wu else None, "last_ok": stamp,
                    "kind": kind, "note": NOTE}
            write_atomic(os.path.join(dirpath, ".sharepoint.json"), json.dumps(meta, indent=1) + "\n")
            try:  # the project's offline/ link and AGENTS.md; never fails the run
                import sp_projects
                sp_projects.project_sync()
            except Exception as err:  # noqa: BLE001
                print(f"sharepoint-core: project-sync: {err}", file=sys.stderr)


def cmd_record_remote(a):
    with locked_status() as s:
        s["remotes"][a.remote] = {"state": a.state, "checked": now_iso(), "error": a.error}


def unit_active(unit):
    try:
        r = subprocess.run(["systemctl", "--user", "is-active", unit], capture_output=True, text=True, timeout=10)
        return "active" if r.stdout.strip() == "active" else "inactive"
    except (OSError, subprocess.SubprocessError):
        return "inactive"


def adhoc_mounts():
    """Ad hoc sharepoint-mount@<name> instances: the CLI wires each into
    default.target.wants by hand (the template has no [Install])."""
    cfg = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.environ.get("HOME", "."), ".config")
    wants = os.path.join(cfg, "systemd", "user", "default.target.wants")
    try:
        names = sorted(os.listdir(wants))
    except OSError:
        return []
    out = []
    for n in names:
        m = re.fullmatch(r"sharepoint-mount@(.+)\.service", n)
        if m:
            out.append(m.group(1))
    return out


def mounts_live(s):
    out = {}
    for n in os.environ.get("SHAREPOINT_NIX_MOUNTS", "").split():
        out[n] = unit_active(f"sharepoint-mount-{n}.service")
    for n in adhoc_mounts():
        out.setdefault(n, unit_active(f"sharepoint-mount@{n}.service"))
    return out


def mount_root():
    return os.environ.get("SHAREPOINT_MOUNT_DIR") or os.path.join(os.environ.get("HOME", "."), "sharepoint")


def remote_mount_dir(remote):
    """Where a library is mounted: its project folder, else <mountDir>/<remote>."""
    import sp_projects
    return sp_projects.remote_mount_dir(remote)


def cmd_status(a):
    """status.json plus what readers (the launcher) need live: mounts and
    their root, and remotes.json as `libraries`, and project folders."""
    s = view(load_status())
    s["mounts"] = mounts_live(s)
    s["mount_dir"] = mount_root()
    s["libraries"] = load_remotes()
    import sp_projects
    s["mount_paths"] = {r: sp_projects.remote_mount_dir(r) for r in sp_projects.mounted_remotes()}
    s["projects"] = sp_projects.project_list()
    print(json.dumps(s, indent=1 if a.json else None))


def age_s(iso):
    if not iso:
        return None
    try:
        return max(0, int((datetime.now().astimezone() - datetime.fromisoformat(iso)).total_seconds()))
    except ValueError:
        return None


def under(path, root):
    root = os.path.normpath(root)
    return path == root or path.startswith(root + os.sep)


WHERE_ONLINE_S = 10  # where's whole online lookup (sign-in check, token, GET)


def last_change(remote, rel, deadline):
    """(when, by) of remote:rel from SharePoint, else (None, None), done by
    `deadline` (time.monotonic()): drive_id, the token's rclone calls and
    the GET each get what is left of it. Every failure (no sign-in,
    offline, timeout, no drive id, not found) is (None, None)."""
    import sp_graph
    try:
        did = sp_graph.drive_id(remote, timeout=sp_graph.time_left(WHERE_ONLINE_S, deadline))
        if not did:
            return None, None
        g = sp_graph.Graph("read")
        g.ensure_token(WHERE_ONLINE_S, deadline)
        left = sp_graph.time_left(WHERE_ONLINE_S, deadline)
        item = "/root" + (":/" + "/".join(quote(x, safe="") for x in rel.split("/") if x) if rel else "")
        st, _, body = g.request(
            "GET", f"/drives/{quote(did, safe='!')}{item}?$select=lastModifiedBy,lastModifiedDateTime", timeout=left)
    except Exception:  # noqa: BLE001 -- a nicety: never changes where's answer
        return None, None
    if not 200 <= st < 300 or not isinstance(body, dict):
        return None, None
    by = body.get("lastModifiedBy") or {}
    who = next((by[k].get("displayName") for k in ("user", "application")
                if isinstance(by.get(k), dict) and by[k].get("displayName")), None)
    return body.get("lastModifiedDateTime") or None, who


def cmd_where(a):
    import sp_projects
    import sp_write
    path = os.path.normpath(os.path.abspath(os.path.expanduser(a.path)))
    s, remotes = load_status(), load_remotes()
    loc = sp_projects.locate_or_guess(path)
    if loc is None:
        print("not under a SharePoint mount or copy", file=sys.stderr)
        return 1
    remote, rel = loc["remote"], loc["rel"]
    out = {"source": f"{remote}:{rel}", "kind": loc["kind"], "web_url": web_url_for(remote, rel, remotes),
           "last_ok": None, "age_s": None}
    if loc["kind"] == "copy":
        c = s["copies"].get(loc.get("name"), {})
        out.update(kind=c.get("kind", "nix"), last_ok=c.get("last_ok"), age_s=age_s(c.get("last_ok")))
    import sp_graph
    deadline = time.monotonic() + WHERE_ONLINE_S
    is_dir = os.path.isdir(path)
    ok, _ = sp_write.allowed(remote, rel, is_dir=is_dir)
    out["write"] = {"allowed": ok, "how": sp_write.HOW if ok else None,
                    "why": None if ok else sp_write.refusal(remote, rel, is_dir=is_dir),
                    "signed_in": sp_write.write_signed_in(timeout=sp_graph.time_left(3, deadline))}
    # SharePoint's own answer only: a draft's mtime is the agent's edit, not SharePoint's.
    when, by = (None, None) if a.offline else last_change(remote, rel, deadline)
    out["changed"] = {"when": when, "by": by}
    print(json.dumps(out, ensure_ascii=False))
    return 0


def cmd_fresh(a):
    c = load_status()["copies"].get(a.copy)
    if c is None:
        return 2
    age = age_s(c.get("last_ok"))
    return 0 if age is not None and age <= parse_duration(a.within) else 1


def attention(s):
    """{key: tooltip line}: what the bar counts. Everything problems()
    notifies about (but the pause, which has its own look), remotes that
    can't be reached, and failed runs no notification covers. A sign-in
    is one problem, however many libraries it stops."""
    s = view(s)
    out = {}
    for k, (title, _, _) in _problems(s).items():
        if k == "paused":
            continue
        if k == "signin":
            title = ("Sign-in expired (" + ", ".join(signin_remotes(s)) + "): run `sharepoint login`")
        out[k] = title
    for r, v in sorted(s["remotes"].items()):
        if v.get("state") == "error":
            out[f"remote:{r}"] = f"{r}: {v.get('error') or 'error'}"
    for kind, covered in (("copies", "delete-guard"), ("backups", "budget")):
        for n, c in sorted(s[kind].items()):
            if c.get("state") != "failed" or c.get("error_class") == "signin":  # signin lives on the remote
                continue
            if c.get("error_class") == covered and f"{covered}:{n}" in out:
                continue
            out[f"failed-{kind}:{n}"] = f"{n}: {c.get('error_class')}: {c.get('error') or 'failed'}"
    return out


def cmd_bar(a):
    s = view(load_status())
    att = attention(s)
    busy = [n for kind in ("copies", "backups") for n, c in s[kind].items() if c.get("state") == "running"]
    if att:
        out = {"text": str(len(att)), "class": "attention", "tooltip": "\n".join(att.values())}
    elif busy:
        out = {"text": "", "class": "busy", "tooltip": "Syncing: " + ", ".join(busy)}
    elif s.get("paused"):
        out = {"text": "", "class": "paused", "tooltip": "SharePoint copies paused"}
    else:
        out = {"text": "", "class": "ok", "tooltip": "SharePoint: all up to date"}
    print(json.dumps(out, ensure_ascii=False))


# --- Pause on metered links -------------------------------------------------

ONCE_MAX_AGE = 3600  # a one-off run flag older than this is ignored


def once_flag(name):
    """Contents of a fresh $state/once/<name> (a one-off run asked for from a
    notification), or None. Stale flags (a run that never started) are ignored,
    so a skipped run can't drop the delete guard hours later."""
    p = os.path.join(state_dir(), "once", name)
    try:
        if time.time() - os.path.getmtime(p) > ONCE_MAX_AGE:
            return None
        with open(p, encoding="utf-8") as f:
            return f.read()
    except OSError:
        return None


def metered():
    """agent-net's view: {"state": "metered"} (its real shape) or
    {"metered": true}. Missing, failing or odd output: not metered."""
    try:
        r = subprocess.run(["agent-net", "--json"], capture_output=True, text=True, timeout=5)
        d = json.loads(r.stdout)
    except (OSError, subprocess.SubprocessError, ValueError):
        return False
    return isinstance(d, dict) and (d.get("metered") is True or d.get("state") == "metered")


def cmd_paused(a):
    """Exit 0 when copies should pause (the units' ExecCondition inverts it)."""
    if a.copy and once_flag(a.copy) is not None:
        return 1
    by = None
    if os.path.exists(os.path.join(state_dir(), "paused")):
        by = "user"
    elif os.environ.get("SHAREPOINT_PAUSE_ON_METERED", "1") != "0" and metered():
        by = "metered"
    cur = load_status()
    c = cur["copies"].get(a.copy) if a.copy else None
    if cur.get("paused") != bool(by) or cur.get("paused_by") != by or (by and c and c.get("state") != "paused"):
        with locked_status() as s:  # write only on change: status.json triggers notify-scan
            s["paused"], s["paused_by"] = bool(by), by
            if by and a.copy and a.copy in s["copies"]:
                s["copies"][a.copy]["state"] = "paused"
    return 0 if by else 1


# --- Notifications ------------------------------------------------------------
#
# One notification per problem key, recorded in $state/notified.json as
# {key: {"id", "title", "pid", "boot", "done"}} (flock on notified.lock,
# atomic replace). A changed title replaces the notification (-r id); a
# cleared problem closes it. Each notification has a detached waiter
# (`notify-child`) holding `notify-send --wait`, which runs `act` on a click.
# `done` marks one the user dismissed or acted on: not shown again while the
# problem stays. A new boot shows open problems again.

SIGNIN_TITLE = "Sign in to SharePoint again"
PAUSED_TITLE = "Copying paused on a metered link"


def signin_remotes(s):
    return sorted(r for r, v in s["remotes"].items() if v.get("state") == "signin")


def problems(s):
    """{key: (title, body, [(action, label)])} from status.json and
    drafts.json; title and body are Pango markup (names escaped)."""
    return {k: (html.escape(t, quote=False), html.escape(b, quote=False), acts)
            for k, (t, b, acts) in _problems(s).items()}


def _problems(s):
    s = view(s)
    out = {}
    signin = signin_remotes(s)
    if signin:
        out["signin"] = (SIGNIN_TITLE, "The sign-in expired for " + ", ".join(signin)
                         + ". Copies and mounts wait until you sign in.", [("login", "Sign in")])
    for n, c in sorted(s["copies"].items()):
        if c.get("error_class") == "delete-guard" and c.get("state") != "ok":
            k = c.get("deleted") or 0
            out[f"delete-guard:{n}"] = (
                f"{n} stopped itself: {k} files would be deleted",
                f"An upstream rename or cleanup in {c.get('source')} would delete more than the copy allows "
                f"(at least {k}). Files already removed are set aside in {os.path.join(state_dir(), 'set-aside', n)}.",
                [("force", "Copy anyway"), ("open-web", "Open on SharePoint")])
        e = c.get("edits_set_aside") or 0
        if e > 0:
            out[f"edits:{n}"] = (
                f"{n}: {e} local edits set aside",
                "The copy is read-only: files you changed in it were moved aside and replaced by SharePoint's.",
                [("show", "Show files")])
    if s.get("paused") and s.get("paused_by", "metered") == "metered":
        out["paused"] = (PAUSED_TITLE, "SharePoint copies wait for an unmetered link.",
                         [("force-all", "Copy now anyway")])
    for n, b in sorted(s["backups"].items()):
        budget = b.get("budget_bytes")
        if not budget:
            continue
        used = (b.get("bytes_current") or 0) + (b.get("bytes_versions") or 0)
        ratio = used / budget
        if b.get("error_class") == "budget" and b.get("state") == "failed":
            out[f"budget:{n}"] = (f"{n} backup stopped: it doesn't fit its budget",
                                  f"{b.get('error') or 'Over budget.'} Raise the budget in the host config.",
                                  [("open", "Open backup")])
            continue
        if ratio >= 0.95:
            p = 95
        elif ratio >= 0.80:
            p = 80
        else:
            continue
        out[f"budget:{n}"] = (f"{n} backup at {p}% of its budget",
                              f"{human(used)} of {human(budget)} (current and kept versions).", [("open", "Open backup")])
    # Working copies queued behind Word (sp_drafts): drafts.json, not status.json.
    import sp_drafts
    for path, d in sorted(load_json("drafts.json").items()):
        if isinstance(d, dict) and d.get("state") == "queued":
            name = os.path.basename(d.get("path") or path)
            if sp_drafts.queue_expired(d):  # send-queued no longer tries it
                out[f"queued:{path}"] = (
                    "1 file was not sent: open in Word for a week",
                    f"{name} stays a working copy. Send it again, or as a copy.",
                    [("send-copy", "Send as a copy")])
                continue
            out[f"queued:{path}"] = (
                "1 file is waiting: open in Word",
                f"{name} is open on someone's PC. It will be sent when it's closed, or send it as a copy.",
                [("send-copy", "Send as a copy"), ("keep", "Keep waiting")])
    return out


def boot_id():
    try:
        with open("/proc/sys/kernel/random/boot_id") as f:
            return f.read().strip()
    except OSError:
        return ""


def load_json(name):
    try:
        with open(os.path.join(state_dir(), name), encoding="utf-8") as f:
            d = json.load(f)
    except (OSError, ValueError):
        return {}
    return d if isinstance(d, dict) else {}


@contextmanager
def locked_notified():
    os.makedirs(state_dir(), exist_ok=True)
    with open(os.path.join(state_dir(), "notified.lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        n = load_json("notified.json")
        yield n
        write_atomic(os.path.join(state_dir(), "notified.json"), json.dumps(n, indent=1, ensure_ascii=False) + "\n")


def is_waiter(pid):
    try:
        with open(f"/proc/{pid}/cmdline", "rb") as f:
            return b"notify-child" in f.read()
    except (OSError, TypeError):
        return False


def stop_waiter(pid):
    if pid and is_waiter(pid):
        try:
            os.killpg(pid, signal.SIGTERM)
        except OSError:
            pass


def close_notification(nid):
    try:
        subprocess.run(["busctl", "--user", "call", "org.freedesktop.Notifications", "/org/freedesktop/Notifications",
                        "org.freedesktop.Notifications", "CloseNotification", "u", str(nid)],
                       capture_output=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        pass


def spawn_waiter(key, argv):
    """Start a detached `notify-child`; returns (process, id or None)."""
    os.makedirs(os.path.join(state_dir(), "logs"), exist_ok=True)
    with open(os.path.join(state_dir(), "logs", "notify.log"), "a") as errlog:
        p = subprocess.Popen([sys.executable, os.path.abspath(__file__), "notify-child", key, json.dumps(argv)],
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=errlog, start_new_session=True)
    ready, _, _ = select.select([p.stdout], [], [], 15)
    line = p.stdout.readline().decode(errors="replace").strip() if ready else ""
    p.stdout.close()
    return p, (int(line) if line.isdigit() else None)


def status_sig():
    try:
        st = os.stat(os.path.join(state_dir(), "status.json"))
        return (st.st_mtime_ns, st.st_size, st.st_ino)
    except OSError:
        return None


SCAN_PASSES = 5


def cmd_notify_scan(a):
    """Scan until status.json holds still: a change while this oneshot runs
    merges into the running job (PathChanged, ExecStopPost) instead of
    starting another scan, so the scan looks again itself."""
    for _ in range(SCAN_PASSES):
        sig = status_sig()
        scan_once()
        if status_sig() == sig:
            break
    return 0


def scan_once():
    want = problems(load_status())
    boot = boot_id()
    started = []
    with locked_notified() as n:
        for key in [k for k in n if k not in want]:
            e = n.pop(key)
            if isinstance(e, dict):
                stop_waiter(e.get("pid"))
                if e.get("id") and e.get("boot") == boot:
                    close_notification(e["id"])
        for key, (title, body, actions) in want.items():
            e = n.get(key) if isinstance(n.get(key), dict) else None
            replace = None
            if e and e.get("boot") == boot:
                same = e.get("title") == title
                if same and (e.get("done") or is_waiter(e.get("pid"))):
                    continue
                replace = e.get("id")
            elif e:
                pass  # another boot: its notification (and id) are gone
            if e:
                stop_waiter(e.get("pid"))
            argv = ["notify-send", "-p", "-a", "SharePoint", "-u", "critical"]
            if replace:
                argv += ["-r", str(replace)]
            argv += [f"--action={k}={label}" for k, label in actions] + ["--wait", title, body]
            p, nid = spawn_waiter(key, argv)
            started.append(p)
            if nid is None:
                n.pop(key, None)  # no notification daemon: try again next scan
                continue
            n[key] = {"id": nid, "title": title, "pid": p.pid, "boot": boot, "done": False}
    for p in started:  # let the waiters go on, now their entries are written
        try:
            p.stdin.close()
        except OSError:
            pass


def notify_child(key, argv_json):
    """Detached waiter: print the id for notify-scan, wait for the click."""
    try:
        p = subprocess.Popen(json.loads(argv_json), stdout=subprocess.PIPE, stdin=subprocess.DEVNULL, text=True)
    except OSError as e:
        print(f"notify-send: {e}", file=sys.stderr)
        print("", flush=True)
        return 1
    print(p.stdout.readline().strip(), flush=True)
    devnull = os.open(os.devnull, os.O_WRONLY)
    os.dup2(devnull, 1)
    sys.stdin.read()  # notify-scan closes it once our entry is written
    action = p.stdout.readline().strip()
    p.wait()
    with locked_notified() as n:
        e = n.get(key)
        mine = isinstance(e, dict) and e.get("pid") == os.getpid()
        if mine:
            e["done"] = True
    if mine and action:
        return act(action, key)
    return 0


def copy_unit(name, kind=None):
    if name in os.environ.get("SHAREPOINT_NIX_SYNCS", "").split() or kind == "nix":
        return f"sharepoint-sync-{name}.service"
    return f"sharepoint-copy@{name}.service"


def all_copies(s):
    return sorted(set(view(s)["copies"]) | set(nix_syncs() or []) | adhoc_copies())


def run_once(s, name, text):
    """Start one run of a copy now, past the pause; `text` may drop the guard."""
    write_atomic(os.path.join(state_dir(), "once", name), text)
    kind = s["copies"].get(name, {}).get("kind")
    run(["systemctl", "--user", "start", "--no-block", copy_unit(name, kind)])


def run(argv):
    try:
        r = subprocess.run(argv, timeout=30)
        return r.returncode
    except (OSError, subprocess.SubprocessError) as e:
        print(f"{argv[0]}: {e}", file=sys.stderr)
        return 1


def launch(argv):
    """A GUI program, in its own transient unit (like `login`): not in
    sharepoint-notify's cgroup, where a restart of the scan would take it."""
    return run(["systemd-run", "--user", "--collect", "--quiet", "--", *argv])


def act(action, problem):
    s = load_status()
    _, _, name = problem.partition(":")
    if action == "login":
        # The only path from a notification to a sign-in: the user clicked it.
        return run(["systemd-run", "--user", "--collect", "--quiet", "--",
                    os.environ.get("SHAREPOINT_CLI", "sharepoint"), "login"])
    if action == "force":
        run_once(s, name, "max-delete=none\n")
        return 0
    if action == "force-all":
        for c in all_copies(s):
            run_once(s, c, "")
        return 0
    if action == "once":  # one copy now, past the pause (the launcher's "Copy Again Now")
        if name not in all_copies(s):
            print(f"no copy {name!r}", file=sys.stderr)
            return 1
        run_once(s, name, "")
        return 0
    if action == "open-web":
        c = s["copies"].get(name, {})
        remote, path = split_source(c.get("source", ""))
        wu = load_remotes().get(remote, {}).get("web_url")
        target = web_link(wu, path) if wu else c.get("dir")
        return launch(["xdg-open", target]) if target else 1
    if action == "show":
        root = os.path.join(state_dir(), "set-aside", name)
        try:
            runs = sorted(d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d)))
        except OSError:
            runs = []
        return launch(["xdg-open", os.path.join(root, runs[-1]) if runs else root])
    if action == "open":
        d = s["backups"].get(name, {}).get("dir")
        return launch(["xdg-open", d]) if d else 1
    if action == "keep":  # a queued draft: keep waiting (the notification is done)
        return 0
    if action == "send-copy":  # queued:<draft path>
        import sp_drafts
        e = load_json("drafts.json").get(name)
        if not isinstance(e, dict):
            print(f"no working copy {name!r}", file=sys.stderr)
            return 1
        # Leaving the queue refreshes the notifications (sp_drafts).
        return sp_drafts.send_one(name, e.get("note") or "sent as a copy", as_copy=True, wait=False)
    if action == "review":  # the launcher's "Sent by agents"
        import sp_drafts
        return run(["vicinae", "deeplink", sp_drafts.SENT_DEEPLINK])
    if action == "undo-sent":  # sent:<id>,<id>...
        import sp_drafts
        return sp_drafts.undo_batch([i for i in name.split(",") if i])
    print(f"unknown action {action!r}", file=sys.stderr)
    return 2


def cmd_act(a):
    return act(a.action, a.problem)


# --- Backups ------------------------------------------------------------------
#
# <backupDir>/<name>/current/ mirrors upstream; files a run replaces or deletes
# move to versions/<stamp>/ (rclone --backup-dir), and the run's changes
# (`+ path`, `* path`, `- path`) go to journal/<stamp>.txt. Stamps are local
# time, %Y-%m-%dT%H%M (the format the backup script always used).

STAMP_FMT = "%Y-%m-%dT%H%M"
IEC = {"": 1, "B": 1, "K": 1024, "M": 1024 ** 2, "G": 1024 ** 3, "T": 1024 ** 4, "P": 1024 ** 5}


def parse_size(s):
    """Bytes from '200', '400G', '1.5T' (IEC, like numfmt --from=iec); None for 'none'."""
    if s is None or str(s).strip().lower() in ("", "none"):
        return None
    m = re.fullmatch(r"(\d+(?:\.\d+)?)\s*([KMGTPB]?)(?:i?B)?", str(s).strip().upper())
    if not m:
        raise ValueError(f"bad size: {s!r} (use 200, 400G, 1T)")
    return int(float(m.group(1)) * IEC[m.group(2)])


def human(n):
    """Like du -h / numfmt --to=iec: 512, 1.5K, 20G."""
    n = float(n or 0)
    for unit in ("", "K", "M", "G", "T"):
        if n < 1024 or unit == "T":
            return f"{int(n)}" if unit == "" else f"{n:.1f}{unit}"
        n /= 1024


def parse_stamp(name):
    try:
        return datetime.strptime(name, STAMP_FMT).astimezone()
    except ValueError:
        return None


def tree_bytes(path):
    total = 0
    for root, _, files in os.walk(path):
        for f in files:
            try:
                total += os.lstat(os.path.join(root, f)).st_size
            except OSError:
                pass
    return total


def version_dirs(bdir):
    """[(stamp, datetime, path)] of versions/<stamp>/, oldest first; folders
    that aren't a stamp are left out (and so never pruned)."""
    root = os.path.join(bdir, "versions")
    out = []
    try:
        names = os.listdir(root)
    except OSError:
        return out
    for n in names:
        t = parse_stamp(n)
        p = os.path.join(root, n)
        if t is not None and os.path.isdir(p) and not os.path.islink(p):
            out.append((n, t, p))
    return sorted(out, key=lambda x: x[1])


def backup_sizes(bdir):
    vs = version_dirs(bdir)
    return {"bytes_current": tree_bytes(os.path.join(bdir, "current")),
            "bytes_versions": tree_bytes(os.path.join(bdir, "versions")),
            "versions": len(vs), "oldest_version": vs[0][1].isoformat(timespec="seconds") if vs else None}


def journal_lines(path):
    """(op, path) of a journal's +, * and - lines."""
    out = []
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f:
                line = line.rstrip("\n")
                if len(line) > 2 and line[0] in "+-*" and line[1] == " ":
                    out.append((line[0], line[2:]))
    except OSError:
        pass
    return out


def journal_counts(path):
    ops = [op for op, _ in journal_lines(path)]
    return {"added": ops.count("+"), "changed": ops.count("*"), "deleted": ops.count("-")}


def write_backup_legacy(name, e, ok, stamp):
    """$state/backup-<name> (the key=value lines `sharepoint status` shows) on
    success; $state/backup-<name>.error while the last run failed."""
    err = os.path.join(state_dir(), f"backup-{name}.error")
    if not ok:
        write_atomic(err, f"backup {name} failed ({e.get('error_class')}): {e.get('error')}\n")
        return
    try:
        os.unlink(err)
    except OSError:
        pass
    budget = e.get("budget_bytes")
    write_atomic(os.path.join(state_dir(), f"backup-{name}"),
                 f"last={stamp}\ncurrent={human(e.get('bytes_current'))}\n"
                 f"versions={human(e.get('bytes_versions'))} in {e.get('versions', 0)} runs, "
                 f"kept {e.get('keep_days')} days\nbudget={human(budget) if budget else 'none'}\n")


def backup_root():
    return os.environ.get("SHAREPOINT_BACKUP_DIR") or os.path.join(os.environ.get("HOME", "."), "backup/sharepoint")


def valid_name(name):
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", name or ""):
        raise ValueError(f"bad backup name: {name!r}")
    return name


def backup_dir(name, s=None):
    s = load_status() if s is None else s
    d = s["backups"].get(name, {}).get("dir")
    return d or os.path.join(backup_root(), valid_name(name))


def all_backups(s):
    out = {n: b.get("dir") or os.path.join(backup_root(), n) for n, b in s["backups"].items()}
    try:
        for n in os.listdir(backup_root()):
            if n not in out and os.path.isdir(os.path.join(backup_root(), n, "journal")):
                out[n] = os.path.join(backup_root(), n)
    except OSError:
        pass
    return out


def remove_tree(path):
    shutil.rmtree(path, ignore_errors=True)


def cmd_budget_plan(a):
    """Make room before a backup run: drop versions older than --keep-days,
    then the oldest versions until upstream + versions fit the budget.
    Prints the removed stamps. Exit 3 (nothing removed) when upstream alone
    doesn't fit. current/ is never touched."""
    s = load_status()
    e = s["backups"].get(a.backup, {})
    bdir = a.dir or backup_dir(a.backup, s)
    budget = parse_size(a.budget) if a.budget is not None else e.get("budget_bytes")
    if budget is not None and a.upstream_bytes > budget:
        print(f"backup {a.backup}: upstream {human(a.upstream_bytes)} alone exceeds the budget {human(budget)}",
              file=sys.stderr)
        with locked_status() as st:
            st["backups"].setdefault(a.backup, new_backup())["budget_bytes"] = budget
        return 3
    vs = version_dirs(bdir)
    sizes = {n: tree_bytes(p) for n, _, p in vs}
    used = sum(sizes.values())
    removed = []
    cutoff = datetime.now().astimezone() - timedelta(days=a.keep_days) if a.keep_days is not None else None
    for n, t, p in vs:  # oldest first: stop at the first one that may stay
        aged = cutoff is not None and t < cutoff
        over = budget is not None and a.upstream_bytes + used > budget
        if not (aged or over):
            break
        remove_tree(p)
        removed.append(n)
        used -= sizes[n]
    jdir = os.path.join(bdir, "journal")
    try:
        journals = os.listdir(jdir)
    except OSError:
        journals = []
    for f in journals:
        t = parse_stamp(f[:-4]) if f.endswith(".txt") else None
        if t is not None and (f[:-4] in removed or (cutoff is not None and t < cutoff)):
            try:
                os.unlink(os.path.join(jdir, f))
            except OSError:
                pass
    for n in removed:
        print(n)
    with locked_status() as st:
        b = st["backups"].setdefault(a.backup, new_backup())
        b["budget_bytes"] = budget
        if not b.get("dir"):
            b["dir"] = bdir
        b.update(backup_sizes(bdir))
    return 0


def cmd_changes(a):
    s = load_status()
    since = datetime.now().astimezone() - timedelta(seconds=parse_duration(a.since))
    backups = {a.backup: backup_dir(a.backup, s)} if a.backup else all_backups(s)
    rows = []
    for name, bdir in sorted(backups.items()):
        try:
            files = os.listdir(os.path.join(bdir, "journal"))
        except OSError:
            continue
        for f in files:
            t = parse_stamp(f[:-4]) if f.endswith(".txt") else None
            if t is None or t < since:
                continue
            for op, path in journal_lines(os.path.join(bdir, "journal", f)):
                rows.append({"backup": name, "stamp": t.isoformat(timespec="seconds"), "op": op, "path": path,
                             "_t": t})
    rows.sort(key=lambda r: r["_t"])
    for r in rows:
        del r["_t"]
    if a.json:
        print(json.dumps(rows, ensure_ascii=False, indent=1))
    else:
        for r in rows:
            path = r["path"] if a.backup else f"{r['backup']}:{r['path']}"
            print(f"{r['stamp']} {r['op']} {path}")
    return 0


def cmd_versions(a):
    bdir = backup_dir(valid_name(a.backup))
    q = (a.query or "").casefold()
    out = []
    for stamp, _, p in version_dirs(bdir):
        for root, _, files in os.walk(p):
            for f in files:
                full = os.path.join(root, f)
                rel = os.path.relpath(full, p).replace(os.sep, "/")
                if q in rel.casefold():
                    try:
                        size = os.lstat(full).st_size
                    except OSError:
                        continue
                    out.append({"path": rel, "stamp": stamp, "size": size})
    out.sort(key=lambda x: x["stamp"], reverse=True)
    out.sort(key=lambda x: x["path"].casefold())  # stable: a path's newest version first
    print(json.dumps(out, ensure_ascii=False, indent=1))
    return 0


def inside(base, rel):
    """base/rel, refusing absolute paths and anything resolving outside base."""
    if not rel or os.path.isabs(rel):
        raise ValueError(f"not a path inside the backup: {rel!r}")
    base = os.path.realpath(base)
    p = os.path.realpath(os.path.join(base, rel))
    if p == base or not p.startswith(base + os.sep):
        raise ValueError(f"not a path inside the backup: {rel!r}")
    return p


def unique_dest(path):
    """path, or 'name (2).ext', 'name (3).ext', ... when it exists."""
    if not os.path.lexists(path):
        return path
    d, base = os.path.split(path)
    stem, ext = os.path.splitext(base)
    if os.path.isdir(path):
        stem, ext = base, ""
    i = 2
    while os.path.lexists(os.path.join(d, f"{stem} ({i}){ext}")):
        i += 1
    return os.path.join(d, f"{stem} ({i}){ext}")


def cmd_restore(a):
    name = valid_name(a.backup)
    bdir = backup_dir(name)
    if a.version:
        if parse_stamp(a.version) is None:
            raise ValueError(f"bad version stamp: {a.version!r} (as `sharepoint versions` lists them)")
        root = os.path.join(bdir, "versions", a.version)
    else:
        root = os.path.join(bdir, "current")
    src = inside(root, a.path.rstrip("/"))
    if not os.path.exists(src):
        print(f"{a.path}: not in {root}", file=sys.stderr)
        return 1
    home = os.environ.get("HOME", ".")
    dest = unique_dest(os.path.join(home, "Restored", name, os.path.relpath(src, os.path.realpath(root))))
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    if os.path.isdir(src):
        shutil.copytree(src, dest, symlinks=True)
    else:
        shutil.copy2(src, dest, follow_symlinks=False)
    print(dest)
    return 0


def parser():
    p = argparse.ArgumentParser(prog="sharepoint-core")
    sub = p.add_subparsers(dest="cmd", required=True)
    for name in ("record-start", "record-end"):
        q = sub.add_parser(name)
        q.add_argument("what", choices=("copy", "backup"))
        q.add_argument("name")
        if name == "record-start":
            q.add_argument("--source", required=True)
            q.add_argument("--dir", required=True)
            q.add_argument("--kind", choices=("nix", "adhoc"), default="nix")
            q.add_argument("--budget", help="backups: size budget (400G, 1T, none)")
            q.add_argument("--keep-days", type=int, help="backups: days versions are kept")
            q.set_defaults(fn=cmd_record_start)
        else:
            q.add_argument("--log", required=True)
            q.add_argument("--exit", type=int, required=True)
            q.add_argument("--started", type=int)
            q.add_argument("--edits", type=int, help="local edits set aside by this run")
            q.add_argument("--journal", help="backups: this run's journal (+, *, - lines) to count")
            q.add_argument("--error-class", choices=("signin", "delete-guard", "throttled", "network", "budget", "other"),
                           help="a failure's class when it isn't rclone's (e.g. budget)")
            q.add_argument("--error", help="its message")
            q.set_defaults(fn=cmd_record_end)
    q = sub.add_parser("record-remote")
    q.add_argument("remote")
    q.add_argument("state", choices=("ok", "signin", "error", "unset"))
    q.add_argument("--error")
    q.set_defaults(fn=cmd_record_remote)
    q = sub.add_parser("forget", help="drop a copy or backup from status.json")
    q.add_argument("what", choices=("copy", "backup"))
    q.add_argument("name")
    q.set_defaults(fn=cmd_forget)
    q = sub.add_parser("classify-text", help="error class of rclone error text on stdin")
    q.set_defaults(fn=cmd_classify_text)
    q = sub.add_parser("remember")
    q.add_argument("remote")
    q.add_argument("--site", required=True)
    q.add_argument("--library", required=True)
    q.add_argument("--web-url", default="")
    q.add_argument("--drive-id", default="")
    q.add_argument("--site-id", default="")
    q.add_argument("--site-url", default="")
    q.set_defaults(fn=cmd_remember)
    q = sub.add_parser("status")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_status)
    q = sub.add_parser("where")
    q.add_argument("path")
    q.add_argument("--offline", action="store_true", help="no Graph call: changed.by stays null")
    q.set_defaults(fn=cmd_where)
    q = sub.add_parser("fresh")
    q.add_argument("copy")
    q.add_argument("--within", required=True)
    q.set_defaults(fn=cmd_fresh)
    q = sub.add_parser("bar")
    q.set_defaults(fn=cmd_bar)
    q = sub.add_parser("paused", help="exit 0 when copies should pause (metered link or $state/paused)")
    q.add_argument("--copy", help="the copy about to run: marked paused; a one-off run flag goes ahead")
    q.set_defaults(fn=cmd_paused)
    q = sub.add_parser("notify-scan", help="show, replace and close notifications to match status.json")
    q.set_defaults(fn=cmd_notify_scan)
    q = sub.add_parser("act", help="run a notification's action")
    q.add_argument("action", choices=("login", "force", "force-all", "once", "open-web", "show", "open", "keep",
                                      "send-copy", "review", "undo-sent"))
    q.add_argument("problem")
    q.set_defaults(fn=cmd_act)
    q = sub.add_parser("budget-plan", help="prune versions so upstream + versions fit; exit 3 if upstream alone doesn't")
    q.add_argument("backup")
    q.add_argument("--upstream-bytes", type=int, required=True)
    q.add_argument("--budget", help="400G, 1T or none (default: status.json's budget_bytes)")
    q.add_argument("--dir", help="the backup's folder (default: status.json, else $SHAREPOINT_BACKUP_DIR/<backup>)")
    q.add_argument("--keep-days", type=int, help="also drop versions older than this")
    q.set_defaults(fn=cmd_budget_plan)
    q = sub.add_parser("changes", help="what backups saw change upstream")
    q.add_argument("--backup")
    q.add_argument("--since", required=True, help="90s, 15m, 2h, 7d")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_changes)
    q = sub.add_parser("versions", help="kept versions of a backup's files (JSON)")
    q.add_argument("backup")
    q.add_argument("query", nargs="?", default="")
    q.set_defaults(fn=cmd_versions)
    q = sub.add_parser("restore", help="copy a file from a backup to ~/Restored/<backup>/, never overwriting")
    q.add_argument("backup")
    q.add_argument("path")
    q.add_argument("--version", help="a versions/<stamp> (default: current/)")
    q.set_defaults(fn=cmd_restore)
    import sp_doctor
    import sp_drafts
    import sp_links  # siblings import this module; loaded late to avoid a cycle
    import sp_projects
    import sp_snapshot
    import sp_thunar
    import sp_write

    sp_doctor.register(sub)
    sp_drafts.register(sub)
    sp_links.register(sub)
    sp_projects.register(sub)
    sp_snapshot.register(sub)
    sp_thunar.register(sub)
    sp_write.register(sub)
    return p


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    if argv[:1] == ["notify-child"] and len(argv) == 3:
        return notify_child(argv[1], argv[2])
    a = parser().parse_args(argv)
    try:
        return a.fn(a) or 0
    except ValueError as e:
        print(f"sharepoint-core: {e}", file=sys.stderr)
        return 64


if __name__ == "__main__":
    sys.exit(main())
