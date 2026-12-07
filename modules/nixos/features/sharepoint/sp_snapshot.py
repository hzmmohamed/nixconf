"""`sharepoint snapshot`: copy one library with rclone, then check it. Stdlib only.

rclone copy only ever adds to the destination: never sync, nothing is deleted.
"""
import json
import shutil
import subprocess
from pathlib import Path

import sharepoint_core as core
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
    dest = Path(dest)
    sites = discover.discover(g, auth)
    by_id = {s["id"]: s for s in sites}
    chosen = _selected(sites, only)
    state = state_mod.State.load(dest)
    for s in chosen:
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
    return out
