"""`sharepoint snapshot`: copy one library with rclone, then check it. Stdlib only.

rclone copy only ever adds to the destination: never sync, nothing is deleted.
"""
import errno
import fcntl
import json
import os
import re
import shutil
import signal
import subprocess
from datetime import datetime, timezone
from pathlib import Path

import sharepoint_core as core
import sp_graph
import sp_snapshot_discover as discover
import sp_snapshot_state as state_mod

LOCAL_ENCODING = "Slash,LtGt,DoubleQuote,Colon,Question,Asterisk,Pipe,BackSlash,Ctl,RightSpace,RightPeriod,InvalidUtf8,Dot"
COPY_FLAGS = [
    "--local-encoding", LOCAL_ENCODING, "--ignore-size", "--ignore-checksum", "--modify-window", "1s",
    "--transfers", "4", "--tpslimit", "8", "--retries", "5", "--low-level-retries", "20",
    "--onedrive-expose-onenote-files", "--use-json-log", "--log-level", "NOTICE",
    "--stats", "24h", "--stats-log-level", "NOTICE"]
MAX_SHOWN = 20  # the row cap for error messages and missing names

CURRENT_CHILD = None  # the running rclone copy, for a SIGTERM handler to terminate


def remote_spec(auth, drive_id):
    remote = discover.app_remote() if auth == "app" else (core.account_remote() or "sharepoint-account")
    return f"{remote},drive_id={drive_id},drive_type=documentLibrary:"


def copy_library(spec, dest_dir, log, popen=subprocess.Popen):
    global CURRENT_CHILD
    argv = ["rclone", "copy", spec, str(dest_dir), *COPY_FLAGS, "--log-file", str(log)]
    CURRENT_CHILD = popen(argv, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        code = CURRENT_CHILD.wait()
    finally:
        CURRENT_CHILD = None
    lines = core.read_log(log)
    stats = core.parse_stats(lines)
    errors = [str(x.get("msg", "")) for x in lines if x.get("level") == "error"]
    error_class, _ = core.classify(lines)
    if code != 0 and error_class is None:
        error_class = "other"
    return {"exit": code, "files": stats["transferred"], "bytes": stats["bytes"],
            "error_class": error_class, "errors": errors[:MAX_SHOWN]}


def _lsf(target, *extra):
    r = subprocess.run(["rclone", "lsf", "-R", "--files-only", *extra, str(target)],
                       capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"rclone lsf failed ({r.returncode}): {r.stderr.strip()[:200]}")
    return {x for x in r.stdout.splitlines() if x}


def verify_library(spec, dest_dir):
    """Upstream file names missing locally: sorted, at most MAX_SHOWN. Raises
    when either listing fails (never 'nothing missing' on an error)."""
    upstream = _lsf(spec, "--onedrive-expose-onenote-files")
    local = _lsf(dest_dir, "--local-encoding", LOCAL_ENCODING)
    return sorted(upstream - local)[:MAX_SHOWN]


def _selected(sites, only):
    """Sites to plan: all, or those whose name (or an ancestor's) contains `only`."""
    if not only:
        return list(sites)
    by_id = {s["id"]: s for s in sites}
    needle = only.casefold()

    def hit(s, seen=()):
        if needle in s["name"].casefold():
            return True
        parent = by_id.get(s["parent_id"])
        return bool(parent) and parent["id"] not in seen and hit(parent, (*seen, s["id"]))

    return [s for s in sites if hit(s)]


def _site_folder(state, by_id, s, seen=()):
    """The site's folder path (relative to dest), assigning parents first."""
    key = f"site:{s['id']}"
    if key in state.folders:
        return state.folders[key]
    parent = by_id.get(s["parent_id"])
    if parent is None or parent["id"] in seen:
        state.folder_for(key, s["name"])
    else:
        base = _site_folder(state, by_id, parent, (*seen, s["id"]))
        state.folder_for(key, s["name"], parent=f"{base}/_subsites")
    return state.folders[key]


def _plan_site(state, s, folder):
    sid, name = s["id"], s["name"]
    common = {"site": name, "site_url": s["web_url"]}
    if s["access"] == "not-accessible":
        row = state.upsert(f"site:{sid}", kind="site", name=name, folder=folder, **common)
        row["status"] = "not-accessible"
        return
    state.rows.pop(f"site:{sid}", None)
    for d in s["drives"]:
        key = f"lib:{sid}:{d['id']}"
        sub = state.folder_for(key, d["name"], parent=folder)
        state.upsert(key, kind="library", name=d["name"], web_url=d["web_url"],
                     upstream_bytes=d["bytes"], folder=f"{folder}/{sub}", **common)
    lists_folder = f"{folder}/_lists"
    if s["lists_access"] == "not-accessible":
        row = state.upsert(f"lists:{sid}", kind="list", name="(lists)", folder=lists_folder, **common)
        row["status"] = "not-accessible"
    else:
        state.rows.pop(f"lists:{sid}", None)
    for x in s["lists"]:
        key = f"list:{sid}:{x['id']}"
        sub = state.folder_for(key, x["name"], parent=lists_folder)
        state.upsert(key, kind="list", name=x["name"], web_url=x["web_url"],
                     upstream_bytes=None, folder=f"{lists_folder}/{sub}", **common)


def plan(dest, auth, g, only=None):
    """Discover, assign stable folders, upsert state rows, write
    _snapshot/plan.json and save state. Never touches row status except
    the not-accessible cases; raises what discovery raises."""
    return _plan(dest, auth, g, only)[0]


def _plan(dest, auth, g, only):
    """plan(), plus the keys of the library and list rows this discovery found."""
    dest = Path(dest)
    sites = discover.discover(g, auth)
    by_id = {s["id"]: s for s in sites}
    chosen = _selected(sites, only)
    state = state_mod.State.load(dest)
    for s in sites:  # every site gets its rows, so a run limited by `only` never reads as complete
        _plan_site(state, s, _site_folder(state, by_id, s))
    ids = {s["id"] for s in chosen}
    done = sum(r.get("bytes") or 0 for k, r in state.rows.items()
               if r.get("status") == "done" and k.split(":")[1] in ids)
    upper = sum(d["bytes"] for s in chosen for d in s["drives"])
    free = shutil.disk_usage(dest).free
    out = {"sites": len(chosen), "libraries": sum(len(s["drives"]) for s in chosen),
           "lists": sum(len(s["lists"]) for s in chosen), "upper_bound_bytes": upper,
           "already_copied_bytes": done, "free_bytes": free, "fits": upper - done <= free}
    (dest / state_mod.SNAP).mkdir(parents=True, exist_ok=True)
    core.write_atomic(str(dest / state_mod.SNAP / "plan.json"), json.dumps(out, indent=1) + "\n")
    state.save()
    ok = [s for s in chosen if s["access"] == "ok"]
    keys = {f"lib:{s['id']}:{d['id']}" for s in ok for d in s["drives"]}
    keys |= {f"list:{s['id']}:{x['id']}" for s in ok for x in s["lists"]}
    return out, keys


# --- the run loop ---------------------------------------------------------

DEST_GONE = (errno.ENOENT, errno.EIO, errno.ENODEV)
DENIED = re.compile(r"\b40[34]\b|accessDenied|itemNotFound")


class _Stop(Exception):
    """Ends the run with `code`; the current row keeps its status."""

    def __init__(self, code, child=None):
        super().__init__(code)
        self.code, self.child = code, child


def _now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def _dest_ok(dest, allow_not_mount):
    return dest.is_dir() and (allow_not_mount or os.path.ismount(dest))


def _check_dest(dest, allow_not_mount):
    if not _dest_ok(dest, allow_not_mount):
        print(f"{dest} is gone or no longer a mount point: plug the drive in and run the same command again.",
              flush=True)
        raise _Stop(4)


def _lock(dest):
    """The open, flocked lock file, or None (after saying who holds it)."""
    snapdir = dest / state_mod.SNAP
    snapdir.mkdir(exist_ok=True)
    f = open(snapdir / "lock", "a+", encoding="utf-8")
    try:
        fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        f.seek(0)
        who = f.read().strip() or "pid unknown"
        f.close()
        print(f"Another snapshot is already running on {dest} ({who}).", flush=True)
        return None
    f.seek(0)
    f.truncate()
    f.write(f"pid {os.getpid()} started {_now()}\n")
    f.flush()
    return f


class _Signals:
    """SIGTERM/SIGINT stop the copy and end the run, once: while stopping
    (reaping the child, writing the manifest) further signals do nothing."""

    def __init__(self):
        self.stopping = False
        self.old = {}

    def install(self):
        self.old = {s: signal.signal(s, self._handler) for s in (signal.SIGTERM, signal.SIGINT)}

    def restore(self):
        for s, h in self.old.items():
            signal.signal(s, h)

    def _handler(self, signum, _frame):
        if self.stopping:
            return
        self.stopping = True
        child = CURRENT_CHILD
        if child is not None:
            child.terminate()  # reaped by run(): wait() here could deadlock with copy_library's
        raise _Stop(143 if signum == signal.SIGTERM else 130, child)


def _reap(child):
    if child is None:
        return
    try:
        child.wait(timeout=30)
    except subprocess.TimeoutExpired:
        child.kill()
        child.wait()


def _signin_stop(row, auth, err=None):
    row.update(status="failed", error_class="signin")
    err = err or sp_graph.SignInError("app" if auth == "app" else "read")
    print(f"{err} Then run the same command again.", flush=True)
    raise _Stop(6)


def _fresh_log(dest, folder):
    log = dest / state_mod.SNAP / "logs" / (folder.replace("/", "--") + ".jsonl")
    log.parent.mkdir(parents=True, exist_ok=True)
    log.unlink(missing_ok=True)  # rclone --log-file appends
    return log


def _denied(res):
    """Nothing copied and every error a 403/404: the library is not ours to read."""
    return res["files"] == 0 and bool(res["errors"]) and all(DENIED.search(m) for m in res["errors"])


def _verify(row, spec, target, dest, auth, allow_not_mount):
    try:
        missing = verify_library(spec, target)
    except RuntimeError as e:
        _check_dest(dest, allow_not_mount)
        cls = core.line_class(str(e))
        if cls == "signin":
            _signin_stop(row, auth)
        row.update(status="failed", error_class=cls, errors=[str(e)])
        return
    if missing:
        row.update(status="failed", error_class="missing", errors=[f"missing: {m}" for m in missing])
    else:
        row.update(status="done", error_class=None)


def _run_library(key, row, dest, auth, allow_not_mount):
    target = dest / row["folder"]
    target.mkdir(parents=True, exist_ok=True)  # an empty library still needs a local listing
    spec = remote_spec(auth, key.split(":", 2)[2])
    res = copy_library(spec, target, _fresh_log(dest, row["folder"]))
    _check_dest(dest, allow_not_mount)
    row.update(files=res["files"], bytes=res["bytes"], errors=res["errors"][:state_mod.MAX_ERRORS])
    if res["error_class"] == "signin":
        _signin_stop(row, auth)
    if res["exit"] != 0 or res["errors"]:
        status = "not-accessible" if _denied(res) else "failed"
        row.update(status=status, error_class=res["error_class"] or "other")
        return
    _verify(row, spec, target, dest, auth, allow_not_mount)


def _run_list(key, row, dest, g, auth):
    _, sid, lid = key.split(":", 2)
    try:
        r = discover.export_list(g, sid, lid, dest / row["folder"])
    except sp_graph.SignInError as e:
        _signin_stop(row, auth, e)
    except discover.HttpError as e:
        denied = e.status in (403, 404)
        row.update(status="not-accessible" if denied else "failed", error_class=None if denied else "other",
                   errors=[str(e)])
        return
    except sp_graph.GraphError as e:
        row.update(status="failed", error_class="network", errors=[str(e)])
        return
    row.update(status="done", error_class=None, errors=[], files=r["items"], attachments=r["attachments"])


def _todo(state, keys, auth):
    """Rows of this discovery that still need a run, in folder order."""
    rows = [(k, r) for k, r in state.rows.items() if k in keys and state_mod.next_action(r, auth) == "run"]
    return sorted(rows, key=lambda kr: kr[1].get("folder", ""))


def _copy_rows(state, todo, dest, g, auth, allow_not_mount):
    for i, (key, row) in enumerate(todo, 1):
        row.update(status="copying", auth=auth, last_attempt=_now())
        state.save()
        print(f"[{i}/{len(todo)}] {row['folder']}: copying", flush=True)
        if key.startswith("lib:"):
            _run_library(key, row, dest, auth, allow_not_mount)
        else:
            _run_list(key, row, dest, g, auth)
        state.save()
        cls = f" ({row['error_class']})" if row.get("error_class") else ""
        print(f"[{i}/{len(todo)}] {row['folder']}: {row['status']}{cls}", flush=True)


def _body(dest, auth, only, force_space, allow_not_mount, g, box):
    try:
        out, keys = _plan(dest, auth, g, only)
    except sp_graph.SignInError as e:
        print(f"{e} Then run the same command again.", flush=True)
        return 6
    except sp_graph.GraphError as e:
        print(f"Could not list the sites ({e}); nothing changed, run the same command again.", flush=True)
        return 1
    if not out["fits"] and not force_space:
        print(f"Does not fit: up to {out['upper_bound_bytes'] - out['already_copied_bytes']} bytes to copy, "
              f"{out['free_bytes']} free. Use a bigger drive or narrow with --only.", flush=True)
        return 3
    state = box["state"] = state_mod.State.load(dest)
    state.started = state.started or box["started"]
    _copy_rows(state, _todo(state, keys, auth), dest, g, auth, allow_not_mount)
    v, _ = state_mod.verdict(state, {auth})
    return 1 if v == "incomplete" else 0


def _finish(dest, auth, allow_not_mount, box, code):
    """Record the run and describe the drive, when it is still there."""
    if not _dest_ok(dest, allow_not_mount):
        return
    try:
        state = box["state"] or state_mod.State.load(dest)
        state.started = state.started or box["started"]
        state.runs.append({"started": box["started"], "ended": _now(), "auth": auth, "exit": code})
        state.save()
        state_mod.write_manifest(dest, state)
        state_mod.write_readme(dest, state)
    except OSError:
        pass  # the drive went away meanwhile: nothing left to describe it on


def _under(path, dest):
    if not isinstance(path, (str, bytes, os.PathLike)):
        return False
    return Path(os.path.abspath(os.fsdecode(path))).is_relative_to(os.path.abspath(dest))


def _drive_gone(e, dest, allow_not_mount):
    on_dest = _under(e.filename, dest)
    return e.errno in DEST_GONE and (on_dest or not _dest_ok(dest, allow_not_mount))


def run(dest, auth, only, force_space, allow_not_mount, g=None):
    """Copy every selected row that still needs it. Exit codes: 0 ok,
    1 incomplete, 3 doesn't fit, 4 drive gone, 5 already running,
    6 sign-in, 143/130 SIGTERM/SIGINT."""
    dest = Path(dest)
    if not _dest_ok(dest, allow_not_mount):
        print(f"{dest} does not exist or is not a mount point.", flush=True)
        return 4
    try:
        lock = _lock(dest)
    except OSError as e:
        if _drive_gone(e, dest, allow_not_mount):
            print(f"{dest}: {e.strerror}.", flush=True)
            return 4
        raise
    if lock is None:
        return 5
    box, code, sig = {"state": None, "started": _now()}, 1, _Signals()
    try:
        sig.install()
        code = _body(dest, auth, only, force_space, allow_not_mount, g or discover.graph_for(auth), box)
    except _Stop as e:
        _reap(e.child)
        code = e.code
    except OSError as e:
        if not _drive_gone(e, dest, allow_not_mount):
            raise
        print(f"{dest}: {e.strerror}; plug the drive in and run the same command again.", flush=True)
        code = 4
    finally:
        sig.stopping = True
        _finish(dest, auth, allow_not_mount, box, code)
        sig.restore()
        lock.close()
    return code
