"""`sharepoint snapshot`: copy one library with rclone, then check it. Stdlib only.

rclone copy only ever adds to the destination: never sync, nothing is deleted.
"""
import errno
import fcntl
import getpass
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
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
    "--stats", "1m", "--stats-log-level", "NOTICE"]
PROGRESS_EVERY = 60  # seconds between progress lines while one library copies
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
        code, shown = None, None
        while code is None:
            try:
                code = CURRENT_CHILD.wait(timeout=PROGRESS_EVERY)
            except subprocess.TimeoutExpired:
                shown = _show_progress(log, shown)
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


def _mib(n):
    return f"{n / 2**20:.1f} MiB"


def progress_line(log_lines):
    """'12 files, 30.9 MiB of 120.0 MiB so far' from rclone's latest stats line, or None."""
    s = next((x["stats"] for x in reversed(log_lines) if isinstance(x.get("stats"), dict)), None)
    if s is None:
        return None
    done, total = int(s.get("bytes", 0)), int(s.get("totalBytes", 0))
    size = f"{_mib(done)} of {_mib(total)}" if total > done else _mib(done)
    return f"{int(s.get('transfers', 0))} files, {size} so far"


def _show_progress(log, shown):
    line = progress_line(core.read_log(log))
    if line and line != shown:
        print(f"    {line}", flush=True)
    return line or shown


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


def _marker(state, key, status, **fields):
    """A row standing for something discovery could not read: never done."""
    row = state.upsert(key, **fields)
    row["status"] = status
    return row


def _plan_site(state, s, folder, auth):
    sid, name = s["id"], s["name"]
    common = {"site": name, "site_url": s["web_url"]}
    if s["access"] == "not-accessible":
        _marker(state, f"site:{sid}", "not-accessible", kind="site", name=name, folder=folder, **common)
        return
    if s["access"] == "failed":  # transient: rediscovered (and the row dropped) on the next run
        _marker(state, f"site:{sid}", "failed", kind="site", name=name, folder=folder,
                error_class=s.get("error_class") or "other", **common)
        return
    state.rows.pop(f"site:{sid}", None)
    if s.get("subsites_access") == "not-accessible":
        if auth == "app":  # under user auth, sites the account can't see are excluded by design
            _marker(state, f"subsites:{sid}", "not-accessible", kind="site", name="(subsites)",
                    folder=f"{folder}/_subsites", **common)
    else:
        state.rows.pop(f"subsites:{sid}", None)
    for d in s["drives"]:
        key = f"lib:{sid}:{d['id']}"
        sub = state.folder_for(key, d["name"], parent=folder, reserved=state_mod.SITE_RESERVED)
        # d["bytes"] is the site's storage (quota.used), not this library's size
        state.upsert(key, kind="library", name=d["name"], web_url=d["web_url"],
                     upstream_bytes=None, folder=f"{folder}/{sub}", **common)
    lists_folder = f"{folder}/_lists"
    if s["lists_access"] == "not-accessible":
        _marker(state, f"lists:{sid}", "not-accessible", kind="list", name="(lists)", folder=lists_folder,
                **common)
    else:
        state.rows.pop(f"lists:{sid}", None)
    for x in s["lists"]:
        key = f"list:{sid}:{x['id']}"
        sub = state.folder_for(key, x["name"], parent=lists_folder)
        state.upsert(key, kind="list", name=x["name"], web_url=x["web_url"],
                     upstream_bytes=None, folder=f"{lists_folder}/{sub}", **common)


def _root(by_id, s):
    """The top site of s's site collection (subsites share its storage)."""
    seen = {s["id"]}
    while s["parent_id"] in by_id and s["parent_id"] not in seen:
        s = by_id[s["parent_id"]]
        seen.add(s["id"])
    return s["id"]


def _bound(state, by_id, chosen):
    """Per site collection of the chosen sites: (root, upper bound, bytes done).
    Every library of a collection reports the collection's storage
    (quota.used, versions and recycle bin included), so the bound is its
    largest figure, counted once."""
    upper, done = {}, {}
    for s in chosen:
        r = _root(by_id, s)
        upper[r] = max([upper.get(r, 0), *(d["bytes"] for d in s["drives"])])
    ids = {s["id"] for s in chosen}
    for k, row in state.rows.items():
        sid = k.split(":")[1]
        if row.get("status") == "done" and sid in ids:
            r = _root(by_id, by_id[sid])
            done[r] = done.get(r, 0) + (row.get("bytes") or 0)
    return [(r, upper[r], done.get(r, 0)) for r in upper]


def _listing_progress(done, total):
    if done % 10 == 0 and done < total:
        print(f"    {done} of {total} sites listed", flush=True)


def plan(dest, auth, g, only=None):
    """Discover, assign stable folders, upsert state rows, write
    _snapshot/plan.json and save state. Never touches row status except
    the not-accessible cases; raises what discovery raises."""
    return _plan(dest, auth, g, only)[0]


def _plan(dest, auth, g, only):
    """plan(), plus the keys of the library and list rows this discovery found."""
    dest = Path(dest)
    print("Listing the sites (a few minutes; every site is listed, even with --only)...", flush=True)
    sites = discover.discover(g, auth, progress=_listing_progress)
    print(f"Listed {len(sites)} sites.", flush=True)
    by_id = {s["id"]: s for s in sites}
    chosen = _selected(sites, only)
    state = state_mod.State.load(dest)
    for key in [k for k, r in state.rows.items()  # a marker for a site discovery no longer returns
                if k.startswith("site:") and k[5:] not in by_id and r.get("status") != "done"]:
        del state.rows[key]
    for s in sites:  # every site gets its rows, so a run limited by `only` never reads as complete
        _plan_site(state, s, _site_folder(state, by_id, s), auth)
    colls = sorted(({"root": r, "folder": state.folders.get(f"site:{r}", ""), "upper_bound_bytes": u,
                     "copied_bytes": d} for r, u, d in _bound(state, by_id, chosen)),
                   key=lambda c: c["folder"])
    to_copy = sum(max(0, c["upper_bound_bytes"] - c["copied_bytes"]) for c in colls)
    free = shutil.disk_usage(dest).free
    out = {"sites": len(chosen), "libraries": sum(len(s["drives"]) for s in chosen),
           "lists": sum(len(s["lists"]) for s in chosen),
           "upper_bound_bytes": sum(c["upper_bound_bytes"] for c in colls),
           "already_copied_bytes": sum(c["copied_bytes"] for c in colls), "to_copy_bytes": to_copy,
           "free_bytes": free, "fits": to_copy <= free, "site_collections": colls}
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
NO_SPACE = re.compile(r"(?i)no space left on device")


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


def _holder(dest):
    """Who holds the snapshot lock on dest ("pid … started …"), or None;
    takes nothing and writes nothing."""
    try:
        f = open(dest / state_mod.SNAP / "lock", encoding="utf-8")
    except FileNotFoundError:
        return None
    with f:
        try:
            fcntl.flock(f, fcntl.LOCK_SH | fcntl.LOCK_NB)
        except BlockingIOError:
            return f.read().strip() or "pid unknown"
        fcntl.flock(f, fcntl.LOCK_UN)
    return None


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


LOG_NAME_MAX = 200  # bytes; exFAT allows 255 UTF-16 units per name


def _log_name(key, folder):
    """logs/<site>--<library>.jsonl; a long one is cut, with a hash of the row key to keep it unique."""
    name = folder.replace("/", "--")
    if len(name.encode()) + len(".jsonl") <= LOG_NAME_MAX:
        return name + ".jsonl"
    tag = "-" + hashlib.sha1(key.encode()).hexdigest()[:10] + ".jsonl"
    cut = name.encode()[:LOG_NAME_MAX - len(tag)].decode("utf-8", "ignore")
    return cut + tag


def _space_stop(row, dest):
    if row is not None:
        row.update(status="failed", error_class="space")
    print(f"{dest} is full: free some space or use a bigger drive, then run the same command again.",
          flush=True)
    raise _Stop(3)


def _fresh_log(dest, key, folder):
    log = dest / state_mod.SNAP / "logs" / _log_name(key, folder)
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
        files, size = _local_totals(target)  # the whole copy, not just this attempt's transfers
        row.update(status="done", error_class=None, files=files, bytes=size)


def _local_totals(target):
    """(files, bytes) under target, leaving out rclone's unfinished .partial files."""
    files = size = 0
    for root, _, names in os.walk(target):
        for n in names:
            if n.endswith(".partial"):
                continue
            try:
                size += os.lstat(os.path.join(root, n)).st_size
            except FileNotFoundError:
                continue
            files += 1
    return files, size


def _run_library(key, row, dest, auth, allow_not_mount):
    target = dest / row["folder"]
    target.mkdir(parents=True, exist_ok=True)  # an empty library still needs a local listing
    spec = remote_spec(auth, key.split(":", 2)[2])
    res = copy_library(spec, target, _fresh_log(dest, key, row["folder"]))
    _check_dest(dest, allow_not_mount)
    row.update(files=res["files"], bytes=res["bytes"], errors=res["errors"][:state_mod.MAX_ERRORS])
    if res["error_class"] == "signin":
        _signin_stop(row, auth)
    if any(NO_SPACE.search(m) for m in res["errors"]):
        _space_stop(row, dest)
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
    except OSError as e:
        if e.errno == errno.ENOSPC:
            _space_stop(row, dest)
        raise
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
        print(f"Does not fit: up to {out['to_copy_bytes']} bytes to copy, "
              f"{out['free_bytes']} free. Use a bigger drive or narrow with --only.", flush=True)
        return 3
    state = box["state"] = state_mod.State.load(dest)
    state.started = state.started or box["started"]
    todo = _todo(state, keys, auth)
    if not todo:
        done = sum(1 for r in state.rows.values() if r.get("status") == "done")
        rest = sum(1 for k, r in state.rows.items() if k not in keys and r.get("status") != "done")
        print(f"Nothing to copy: {done} rows done, {rest} not selected.", flush=True)
    _copy_rows(state, todo, dest, g, auth, allow_not_mount)
    v, _ = state_mod.verdict(state, {auth})
    return 1 if v == "incomplete" else 0


def _finish(dest, auth, allow_not_mount, box, code):
    """Record the run and describe the drive, when it is still there; the
    state, or None when the drive is gone."""
    if not _dest_ok(dest, allow_not_mount):
        return None
    state = box["state"]
    try:
        state = state or state_mod.State.load(dest)
        state.started = state.started or box["started"]
        state.runs.append({"started": box["started"], "ended": _now(), "auth": auth, "exit": code})
        state.save()
        state_mod.write_manifest(dest, state)
        state_mod.write_readme(dest, state)
    except (OSError, ValueError):
        pass  # the drive went away or filled up meanwhile: describe what we can
    return state


def _under(path, dest):
    if not isinstance(path, (str, bytes, os.PathLike)):
        return False
    return Path(os.path.abspath(os.fsdecode(path))).is_relative_to(os.path.abspath(dest))


def _drive_gone(e, dest, allow_not_mount):
    on_dest = _under(e.filename, dest)
    return e.errno in DEST_GONE and (on_dest or not _dest_ok(dest, allow_not_mount))


def run(dest, auth, only, force_space, allow_not_mount, g=None):
    """Copy every selected row that still needs it. Exit codes: 0 ok,
    1 incomplete, 3 does not fit or the drive is full, 4 drive gone, 5 already running,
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
        if e.errno == errno.ENOSPC:
            print(f"{dest} is full: free some space or use a bigger drive, then run the same command again.",
                  flush=True)
            code = 3
        elif not _drive_gone(e, dest, allow_not_mount):
            raise
        else:
            print(f"{dest}: {e.strerror}; plug the drive in and run the same command again.", flush=True)
            code = 4
    finally:
        sig.stopping = True
        state = _finish(dest, auth, allow_not_mount, box, code)
        sig.restore()
        lock.close()
    print(_summary(state, code), flush=True)
    return code


EXIT_MEANING = {
    0: "every row done",
    1: "incomplete, see README.txt; run the same command again to retry what is not done",
    3: "does not fit: the drive is (or would be) full",
    4: "the drive is gone or no longer a mount point",
    6: "the sign-in is missing or expired",
    130: "interrupted", 143: "stopped",
}


def _summary(state, code):
    """The run's last line: what the state holds and what the exit code means."""
    meaning = EXIT_MEANING.get(code, "stopped by an error")
    if state is None:
        return f"Exit {code}: {meaning}."
    counts = {}
    for r in state.rows.values():
        counts[r.get("status", "pending")] = counts.get(r.get("status", "pending"), 0) + 1
    rows = ", ".join(f"{n} {k}" for k, n in sorted(counts.items())) or "no rows"
    return f"Exit {code}: {meaning}. Rows: {rows}."


# --- the command ----------------------------------------------------------

UNIT = "sharepoint-snapshot"
GIB = 2**30


def _gib(n):
    return f"{n / GIB:.1f} GiB" if n >= GIB else f"{n / 2**20:.1f} MiB"


def _unit_active():
    try:
        r = subprocess.run(["systemctl", "--user", "is-active", UNIT], capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.SubprocessError):
        return False
    return r.stdout.strip() == "active"


def _core_argv():
    exe = os.environ.get("SHAREPOINT_CORE")
    return [exe] if exe else [sys.executable, os.path.abspath(core.__file__)]


def _print_plan(out):
    print(f"{out['sites']} sites, {out['libraries']} libraries, {out['lists']} lists")
    print(f"Upper bound: {_gib(out['upper_bound_bytes'])} (site storage, counted once per site collection; "
          "includes older versions and the recycle bin, so the files alone are less)")
    print(f"Already copied: {_gib(out['already_copied_bytes'])}; to copy: up to {_gib(out['to_copy_bytes'])}")
    print(f"Free: {_gib(out['free_bytes'])}")
    print("It fits." if out["fits"] else "It does not fit: use a bigger drive or narrow with --only.")


def _cmd_plan(a, dest):
    if not _dest_ok(dest, a.allow_not_mount):
        print(f"{dest} does not exist or is not a mount point.", file=sys.stderr)
        return 4
    try:
        lock = _lock(dest)  # plan writes state.json: never beside a running snapshot
    except OSError as e:
        print(f"{dest}: {e.strerror or e}.", file=sys.stderr)
        return 4 if _drive_gone(e, dest, a.allow_not_mount) else 1
    if lock is None:
        return 5
    try:
        out = plan(dest, a.auth, discover.graph_for(a.auth), a.only)
    except sp_graph.SignInError as e:
        print(f"{e} Then run the same command again.", file=sys.stderr)
        return 6
    except sp_graph.GraphError as e:
        print(f"Could not list the sites: {e}", file=sys.stderr)
        return 1
    finally:
        lock.close()
    _print_plan(out)
    return 0 if out["fits"] else 3


def _detach(a, dest):
    if not _dest_ok(dest, a.allow_not_mount):
        print(f"{dest} does not exist or is not a mount point.", file=sys.stderr)
        return 4
    if _unit_active():
        print(f"{UNIT} is already running: follow it with `sharepoint snapshot-status {dest}`.", file=sys.stderr)
        return 5
    who = _holder(dest)
    if who:  # a --foreground run (or --plan) holds the drive
        print(f"Another snapshot is already running on {dest} ({who}).", file=sys.stderr)
        return 5
    env = ["SHAREPOINT_ACCOUNT_REMOTE", "SHAREPOINT_APP_REMOTE", "PATH"]
    setenv = [f"--setenv={k}={os.environ[k]}" for k in env if os.environ.get(k)]
    argv = ["systemd-run", "--user", "--unit", UNIT, "--collect", "--property=KillMode=mixed", *setenv,
            *_core_argv(), "snapshot", str(dest), "--auth", a.auth]
    if a.only:
        argv += ["--only", a.only]
    for flag, on in (("--force-space", a.force_space), ("--allow-not-mount", a.allow_not_mount)):
        if on:
            argv.append(flag)
    argv.append("--foreground")
    r = subprocess.run(argv, capture_output=True, text=True)
    if r.returncode != 0:
        print(f"systemd-run failed ({r.returncode}): {(r.stderr or r.stdout).strip()}", file=sys.stderr)
        return 1
    print(f"Started {UNIT}. Follow it with:\n  sharepoint snapshot-status {dest}\n"
          f"  journalctl --user -u {UNIT} -f")
    return 0


def cmd_snapshot(a):
    dest = Path(os.path.abspath(a.dest))
    if a.plan:
        return _cmd_plan(a, dest)
    if not a.foreground:
        return _detach(a, dest)
    try:
        return run(str(dest), a.auth, a.only, a.force_space, a.allow_not_mount)
    except OSError as e:
        print(f"snapshot stopped: {e.strerror or e}", file=sys.stderr)
        return 1


def cmd_snapshot_status(a):
    dest = Path(a.dest)
    state = state_mod.State.load(dest)
    counts, copied, failures, copying = {}, 0, [], None
    for r in state.rows.values():
        status = r.get("status", "pending")
        counts[status] = counts.get(status, 0) + 1
        if status == "done":
            copied += r.get("bytes") or 0
        if status == "copying":
            copying = r.get("folder")
        if status == "failed":
            failures.append({"folder": r.get("folder"), "status": status,
                             "error_class": r.get("error_class"), "last_attempt": r.get("last_attempt")})
    failures.sort(key=lambda f: f["last_attempt"] or "", reverse=True)
    try:
        upper = json.loads((dest / state_mod.SNAP / "plan.json").read_text(encoding="utf-8"))["upper_bound_bytes"]
    except (OSError, ValueError, KeyError):
        upper = None
    out = {"counts": counts, "bytes_copied": copied, "upper_bound_bytes": upper, "copying": copying,
           "failures": failures[:5], "unit_active": _unit_active()}
    if a.json:
        print(json.dumps(out, indent=1))
        return 0
    print(f"{UNIT}: {'running' if out['unit_active'] else 'not running'}")
    print("Rows: " + (", ".join(f"{n} {k}" for k, n in sorted(counts.items())) or "none yet"))
    print(f"Copied: {_gib(copied)}" + (f" of up to {_gib(upper)}" if upper else ""))
    if copying:
        print(f"Copying: {copying}")
    for f in out["failures"]:
        print(f"Failed: {f['folder']} ({f['error_class']}), last tried {f['last_attempt']}")
    return 0


def cmd_snapshot_app_setup(a):
    if not sys.stdin.isatty():
        print("snapshot-app-setup asks for the client secret: run it in a terminal.", file=sys.stderr)
        return 2
    tenant = input("Tenant (directory) id or domain: ").strip()
    client_id = input("Application (client) id: ").strip()
    secret = getpass.getpass("Client secret (not shown): ").strip()
    if not (tenant and client_id and secret):
        print("Tenant, client id and secret are all needed.", file=sys.stderr)
        return 2
    remote = discover.app_remote()
    try:
        ob = subprocess.run(["rclone", "obscure", "-"], input=secret, capture_output=True, text=True)
        if ob.returncode != 0 or not ob.stdout.strip():
            print("rclone obscure failed.", file=sys.stderr)
            return 1
        cr = subprocess.run(["rclone", "config", "create", remote, "onedrive", "client_credentials=true",
                             f"tenant={tenant}", f"client_id={client_id}", f"client_secret={ob.stdout.strip()}",
                             "drive_type=business", "config_refresh_token=false", "--non-interactive",
                             "--no-obscure"], capture_output=True, text=True)
    except OSError as e:
        print(f"rclone: {e}", file=sys.stderr)
        return 1
    if cr.returncode != 0:
        print(f"rclone config create failed: {cr.stderr.strip()[:200]}", file=sys.stderr)
        return 1
    print(f"Remote {remote} written. Testing the sign-in...")
    try:
        g = discover.AppGraph()
        g.ensure_token()
        status, _, body = g.get("/sites/getAllSites?$top=1")
    except sp_graph.SignInError as e:
        print(f"{e} Check the tenant, client id and secret, and that the app has Sites.Read.All.", file=sys.stderr)
        return 6
    except sp_graph.GraphError as e:
        print(f"Could not reach Graph: {e}", file=sys.stderr)
        return 1
    if not 200 <= status < 300:
        print(f"The token works but /sites/getAllSites answered {status}: the app needs Sites.Read.All "
              "with admin consent.", file=sys.stderr)
        return 1
    seen = len(body.get("value") or []) if isinstance(body, dict) else 0
    print(f"App sign-in works; it can see sites ({seen} in the first page). Use `--auth app`.")
    return 0


def _drive_cmd(a, body):
    """Run `body(dest)` for a fetch/unpack verb: 4 when the drive is gone, before or during."""
    dest = Path(os.path.abspath(a.dest))
    if not _dest_ok(dest, a.allow_not_mount):
        print(f"{dest} does not exist or is not a mount point.", file=sys.stderr)
        return 4
    try:
        code = body(dest)
    except OSError as e:
        print(f"{dest}: {e.strerror or e}.", file=sys.stderr)
        return 4 if _drive_gone(e, dest, a.allow_not_mount) else 1
    if code and not _dest_ok(dest, a.allow_not_mount):
        print(f"{dest} is gone or no longer a mount point: plug the drive in and run the same command again.",
              file=sys.stderr)
        return 4
    return code


def cmd_snapshot_fetch(a):
    import sp_snapshot_fetch as sf
    return _drive_cmd(a, lambda dest: sf.fetch(dest, sf.s3_get(a.bucket), a.max_transfer, a.restart))


def cmd_snapshot_unpack(a):
    import sp_snapshot_fetch as sf
    return _drive_cmd(a, sf.unpack)


def cmd_snapshot_job(a):
    import sp_snapshot_job as job
    return job.run_job(Path(a.root), a.bucket, a.param, int(a.deadline_hours * 3600), log=Path(a.log))


def _size(s):
    import argparse
    import sp_snapshot_fetch as sf
    try:
        return sf.parse_size(s)
    except ValueError as e:
        raise argparse.ArgumentTypeError(str(e)) from None


def register(sub):
    q = sub.add_parser("snapshot", help="copy every site onto a drive, resumable (a transient user unit)")
    q.add_argument("dest")
    q.add_argument("--auth", choices=("user", "app"), default="user")
    q.add_argument("--plan", action="store_true", help="only print sizes against the free space")
    q.add_argument("--only", metavar="S", help="only sites whose name contains S")
    q.add_argument("--force-space", action="store_true")
    q.add_argument("--allow-not-mount", action="store_true")
    q.add_argument("--foreground", action="store_true", help="run here, not as a unit")
    q.set_defaults(fn=cmd_snapshot)
    q = sub.add_parser("snapshot-status", help="progress of a snapshot")
    q.add_argument("dest")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_snapshot_status)
    q = sub.add_parser("snapshot-fetch", help="fetch a snapshot's parts from S3 onto the drive, capped per round")
    q.add_argument("dest")
    q.add_argument("--bucket", required=True)
    q.add_argument("--max-transfer", metavar="SIZE", type=_size, help="stop before going over SIZE (20G, 500M)")
    q.add_argument("--restart", action="store_true",
                   help="the bucket holds a new job: drop the drive's unfinished fetch and start over")
    q.add_argument("--allow-not-mount", action="store_true")
    q.set_defaults(fn=cmd_snapshot_fetch)
    q = sub.add_parser("snapshot-unpack", help="unpack the fetched parts into the snapshot layout")
    q.add_argument("dest")
    q.add_argument("--allow-not-mount", action="store_true")
    q.set_defaults(fn=cmd_snapshot_unpack)
    # No help: unlisted, like the internal record-* verbs. The one-off cloud run (sharepoint-snapshot-job).
    q = sub.add_parser("snapshot-job")
    q.add_argument("--bucket", required=True)
    q.add_argument("--param", required=True, help="SSM parameter holding `rclone config show <remote>`")
    q.add_argument("--root", default="/var/lib/snapshot")
    q.add_argument("--deadline-hours", type=float, default=20)
    q.add_argument("--log", default="/var/log/snapshot-job.log", help="the file the job's output goes to")
    q.set_defaults(fn=cmd_snapshot_job)
    q = sub.add_parser("snapshot-app-setup", help="store the app-only credentials and test them")
    q.set_defaults(fn=cmd_snapshot_app_setup)
