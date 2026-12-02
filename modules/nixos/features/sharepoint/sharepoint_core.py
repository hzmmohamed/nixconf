#!/usr/bin/env python3
"""SharePoint core: shared state (status.json), rclone run classification,
`where`, `fresh`, `status --json`, the waybar `bar`, notifications
(`notify-scan`, `act`) and the pause on metered links (`paused`). Stdlib only.

State lives in $XDG_STATE_HOME/sharepoint (default ~/.local/state/sharepoint).
Writers take an flock on status.lock and replace the file atomically, so
readers never see a partial file and parallel runs don't lose entries.
"""
import argparse
import select
import signal
import fcntl
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from datetime import datetime
from urllib.parse import quote

NOTE = "Read-only mirror of SharePoint; local edits are replaced on the next copy."

# First matching class wins, in this order.
CLASSES = [
    ("signin", ("invalid_grant", "AADSTS700082", "401 Unauthorized")),
    ("delete-guard", ("max-delete threshold reached",)),
    ("throttled", (r"\b429\b", "activityLimitReached")),
    ("network", ("no such host", "i/o timeout", "connection refused")),
]


def state_dir():
    base = os.environ.get("XDG_STATE_HOME") or os.path.join(os.environ.get("HOME", "."), ".local/state")
    return os.path.join(base, "sharepoint")


def now_iso():
    return datetime.now().astimezone().isoformat(timespec="seconds")


def classify(log_lines):
    """(error_class, message) from error-level lines of an rclone JSON log."""
    msgs = [str(x.get("msg", "")) for x in log_lines if x.get("level") == "error"]
    if not msgs:
        return None, None
    for cls, needles in CLASSES:
        for m in msgs:
            if any(re.search(n, m) for n in needles):
                return cls, m
    return "other", msgs[-1]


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
        r[a.remote] = {"site": a.site, "library": a.library, "web_url": a.web_url or None}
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


def cmd_record_start(a):
    with locked_status() as s:
        e = section(s, a.what).setdefault(a.name, new_copy() if a.what == "copy" else new_backup())
        e.update(source=a.source, dir=a.dir, state="running", last_attempt=now_iso())
        if a.what == "copy":
            e["kind"] = a.kind


def cmd_record_end(a):
    lines = read_log(a.log)
    cls, msg = classify(lines)
    ok = a.exit == 0
    if not ok and cls is None:
        cls, msg = "other", f"rclone exited {a.exit}"
    stats = parse_stats(lines)
    stamp = now_iso()
    with locked_status() as s:
        e = section(s, a.what).setdefault(a.name, new_copy() if a.what == "copy" else new_backup())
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
            e.update(added=stats["transferred"], deleted=stats["deleted"])
        remote, path = split_source(e["source"])
        if remote:
            if not ok and cls == "signin":
                s["remotes"][remote] = {"state": "signin", "checked": stamp, "error": msg}
            elif ok:
                s["remotes"][remote] = {"state": "ok", "checked": stamp, "error": None}
        source, dirpath, kind = e["source"], e["dir"], e.get("kind", "nix")
    if ok:
        # Legacy stamps (line formats the older scripts wrote).
        write_atomic(os.path.join(state_dir(), ("synced-" if a.what == "copy" else "backup-") + a.name), stamp + "\n")
        if a.what == "copy" and dirpath:
            remote, path = split_source(source)
            wu = load_remotes().get(remote, {}).get("web_url")
            meta = {"source": source, "web_url": web_link(wu, path) if wu else None, "last_ok": stamp,
                    "kind": kind, "note": NOTE}
            write_atomic(os.path.join(dirpath, ".sharepoint.json"), json.dumps(meta, indent=1) + "\n")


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
    """Enabled sharepoint-mount@<name> instances, like the CLI's adhoc_mounts."""
    try:
        r = subprocess.run(["systemctl", "--user", "list-unit-files", "--no-legend", "sharepoint-mount@*.service"],
                           capture_output=True, text=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        return []
    out = []
    for line in r.stdout.splitlines():
        cols = line.split()
        m = re.fullmatch(r"sharepoint-mount@(.+)\.service", cols[0]) if len(cols) > 1 and cols[1] == "enabled" else None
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


def cmd_status(a):
    s = load_status()
    s["mounts"] = mounts_live(s)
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


def cmd_where(a):
    path = os.path.normpath(os.path.abspath(os.path.expanduser(a.path)))
    s, remotes = load_status(), load_remotes()
    best = None
    for name, c in s["copies"].items():
        if c.get("dir") and under(path, c["dir"]) and (best is None or len(c["dir"]) > len(best["dir"])):
            best = c
    if best:
        remote, base = split_source(best["source"])
        rel = os.path.relpath(path, best["dir"])
        rel = "" if rel == "." else rel
        full = "/".join(x for x in (base.strip("/"), rel) if x)
        wu = remotes.get(remote, {}).get("web_url")
        out = {"source": f"{remote}:{full}", "kind": best.get("kind", "nix"),
               "web_url": web_link(wu, full) if wu else None,
               "last_ok": best.get("last_ok"), "age_s": age_s(best.get("last_ok"))}
    else:
        mroot = os.environ.get("SHAREPOINT_MOUNT_DIR") or os.path.join(os.environ.get("HOME", "."), "sharepoint")
        if not under(path, mroot) or path == os.path.normpath(mroot):
            print("not under a SharePoint mount or copy", file=sys.stderr)
            return 1
        parts = os.path.relpath(path, mroot).split(os.sep)
        remote, rel = parts[0], "/".join(parts[1:])
        wu = remotes.get(remote, {}).get("web_url")
        out = {"source": f"{remote}:{rel}", "kind": "mount", "web_url": web_link(wu, rel) if wu else None,
               "last_ok": None, "age_s": None}
    print(json.dumps(out, ensure_ascii=False))
    return 0


def cmd_fresh(a):
    c = load_status()["copies"].get(a.copy)
    if c is None:
        return 2
    age = age_s(c.get("last_ok"))
    return 0 if age is not None and age <= parse_duration(a.within) else 1


def cmd_bar(a):
    s = load_status()
    problems, signin = [], set()
    for r, v in s["remotes"].items():
        if v.get("state") == "signin":
            signin.add(r)
        elif v.get("state") == "error":
            problems.append(f"{r}: {v.get('error') or 'error'}")
    busy = []
    for kind in ("copies", "backups"):
        for n, c in s[kind].items():
            if c.get("state") == "running":
                busy.append(n)
            elif c.get("state") == "failed":
                if c.get("error_class") != "signin":  # signin lives on the remote
                    problems.append(f"{n}: {c.get('error_class')}: {c.get('error') or 'failed'}")
    tip = [f"{r}: sign-in expired, run `sharepoint login`" for r in sorted(signin)] + problems
    n = len(signin) + len(problems)
    if n:
        out = {"text": str(n), "class": "attention", "tooltip": "\n".join(tip)}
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


def problems(s):
    """{key: (title, body, [(action, label)])} from status.json."""
    out = {}
    signin = sorted(r for r, v in s["remotes"].items() if v.get("state") == "signin")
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
        if ratio >= 0.95 or b.get("error_class") == "budget":
            p = 95
        elif ratio >= 0.80:
            p = 80
        else:
            continue
        out[f"budget:{n}"] = (f"{n} backup at {p}% of its budget",
                              f"{used} of {budget} bytes (current and kept versions).", [("open", "Open backup")])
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


def cmd_notify_scan(a):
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
    return 0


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
    names = set(s["copies"]) | set(os.environ.get("SHAREPOINT_NIX_SYNCS", "").split())
    try:
        for f in os.listdir(os.path.join(state_dir(), "adhoc")):
            m = re.fullmatch(r"copy-(.+)\.env", f)
            if m:
                names.add(m.group(1))
    except OSError:
        pass
    return sorted(names)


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
    if action == "open-web":
        c = s["copies"].get(name, {})
        remote, path = split_source(c.get("source", ""))
        wu = load_remotes().get(remote, {}).get("web_url")
        target = web_link(wu, path) if wu else c.get("dir")
        return run(["xdg-open", target]) if target else 1
    if action == "show":
        root = os.path.join(state_dir(), "set-aside", name)
        try:
            runs = sorted(d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d)))
        except OSError:
            runs = []
        return run(["xdg-open", os.path.join(root, runs[-1]) if runs else root])
    if action == "open":
        d = s["backups"].get(name, {}).get("dir")
        return run(["xdg-open", d]) if d else 1
    print(f"unknown action {action!r}", file=sys.stderr)
    return 2


def cmd_act(a):
    return act(a.action, a.problem)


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
            q.set_defaults(fn=cmd_record_start)
        else:
            q.add_argument("--log", required=True)
            q.add_argument("--exit", type=int, required=True)
            q.add_argument("--started", type=int)
            q.add_argument("--edits", type=int, help="local edits set aside by this run")
            q.set_defaults(fn=cmd_record_end)
    q = sub.add_parser("record-remote")
    q.add_argument("remote")
    q.add_argument("state", choices=("ok", "signin", "error", "unset"))
    q.add_argument("--error")
    q.set_defaults(fn=cmd_record_remote)
    q = sub.add_parser("remember")
    q.add_argument("remote")
    q.add_argument("--site", required=True)
    q.add_argument("--library", required=True)
    q.add_argument("--web-url", default="")
    q.set_defaults(fn=cmd_remember)
    q = sub.add_parser("status")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_status)
    q = sub.add_parser("where")
    q.add_argument("path")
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
    q.add_argument("action", choices=("login", "force", "force-all", "open-web", "show", "open"))
    q.add_argument("problem")
    q.set_defaults(fn=cmd_act)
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
