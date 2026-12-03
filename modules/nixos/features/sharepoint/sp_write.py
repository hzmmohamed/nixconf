"""Where agents may write (9A): the allow-list, `allow-write`, `deny-write`,
`writable`, and whether the separate write sign-in exists.

The list is $XDG_CONFIG_HOME/sharepoint/writable.json,
[{"remote", "path" (folder in the drive, no leading slash; '' = the whole
library), "added"}], plus the host config's entries in
SHAREPOINT_NIX_WRITABLE (newline-separated `remote:path`), which can't be
denied by hand. A folder allows everything under it, matched segment-wise
and case-insensitively (`Proposals` doesn't allow `Proposals-old`); a
file is checked by its parent folder.

Only the user changes the list: allow-write and deny-write refuse unless
stdin is a terminal or the launcher says it runs them
(SHAREPOINT_FROM_LAUNCHER=1).
"""
import fcntl
import json
import os
import re
import subprocess
import sys

import sharepoint_core as core

HOW = "sharepoint edit <file>, then sharepoint send"
REMOTE_RE = re.compile(r"^([A-Za-z0-9][A-Za-z0-9_.-]*):(.*)$", re.S)


def config_file():
    cfg = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.environ.get("HOME", "."), ".config")
    return os.path.join(cfg, "sharepoint", "writable.json")


def segs(path):
    return [s for s in (path or "").replace("\\", "/").split("/") if s]


def norm(path):
    return "/".join(segs(path))


def load_file():
    try:
        with open(config_file(), encoding="utf-8") as f:
            w = json.load(f)
    except (OSError, ValueError):
        return []
    return [x for x in w if isinstance(x, dict) and x.get("remote")] if isinstance(w, list) else []


def nix_entries():
    out = []
    for line in os.environ.get("SHAREPOINT_NIX_WRITABLE", "").splitlines():
        r, sep, p = line.strip().partition(":")
        if r and sep:
            out.append({"remote": r, "path": norm(p), "added": None, "nix": True})
    return out


def entries():
    """The file's entries, then the host config's ({"remote", "path",
    "added", "nix"}); one per (remote, path), case-insensitive."""
    nix = nix_entries()
    nix_keys = {(x["remote"], x["path"].casefold()) for x in nix}
    out, seen = [], set()
    for x in [{"remote": x["remote"], "path": norm(x.get("path")), "added": x.get("added"), "nix": False}
              for x in load_file()] + nix:
        k = (x["remote"], x["path"].casefold())
        if k not in seen:
            seen.add(k)
            # In the host config too: that one decides (it can't be denied by hand).
            out.append(dict(x, nix=True) if k in nix_keys else x)
    return out


def covers(folder, path_segs):
    f = [s.casefold() for s in segs(folder)]
    return len(f) <= len(path_segs) and [s.casefold() for s in path_segs[:len(f)]] == f


def allowed(remote, rel, is_dir=False):
    """(True, the allowing entry's path) when agents may write remote:rel,
    else (False, None). A file is checked by its folder."""
    s = segs(rel)
    folder = s if is_dir else s[:-1]
    best = None
    for x in entries():
        if x["remote"] == remote and covers(x["path"], folder):
            if best is None or len(segs(x["path"])) > len(segs(best)):
                best = x["path"]
    return (True, best) if best is not None else (False, None)


def library_name(remote):
    e = core.load_remotes().get(remote)
    return (e.get("library") if isinstance(e, dict) else None) or remote


def refusal(remote, rel, is_dir=False):
    folder = segs(rel) if is_dir else segs(rel)[:-1]
    where = folder[0] if folder else library_name(remote)
    return (f"write no: agents may not write in {where}. Ask the owner, or put a new file in a folder "
            "that allows it.")


def write_signed_in(timeout=30):
    """The write remote exists (rclone listremotes); False when rclone fails
    or takes longer than `timeout` seconds."""
    import sp_graph
    remote = sp_graph.remote_of("write")
    try:
        r = subprocess.run(["rclone", "listremotes"], capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.SubprocessError):
        return False
    return r.returncode == 0 and f"{remote}:" in r.stdout.splitlines()


# --- allow-write / deny-write -----------------------------------------------------

def from_user():
    if os.environ.get("SHAREPOINT_FROM_LAUNCHER") == "1":
        return True
    try:
        return sys.stdin is not None and sys.stdin.isatty()
    except (OSError, ValueError):
        return False


def known_remotes():
    import sp_projects
    return set(sp_projects.mounted_remotes())


def resolve(target):
    """(remote, path) of `<path|remote:path>`, or (None, error)."""
    m = REMOTE_RE.match(target)
    local = os.path.expanduser(target)
    if m and not os.path.lexists(local) and not target.startswith(("/", ".", "~")):
        remote, path = m.group(1), m.group(2)
        if ".." in segs(path):
            return None, f"'{path}': no '..' in a SharePoint path."
        if remote not in known_remotes():
            return None, f"No library '{remote}' (sharepoint status --json lists them)."
        return remote, norm(path)
    import sp_projects
    p = os.path.realpath(local)
    if not os.path.isdir(p):
        return None, f"{target}: not a folder (allow a folder, not a file)."
    loc = sp_projects.locate(p)
    if loc is None:
        return None, f"{target}: not in a SharePoint library, offline copy or drafts folder."
    return loc["remote"], loc["rel"]


def refuse_agents(verb):
    if from_user():
        return None
    print(f"{verb} is for you, from a terminal or the launcher, not for agents", file=sys.stderr)
    return 4


def save(items):
    path = config_file()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    core.write_atomic(path, json.dumps(items, indent=1, ensure_ascii=False) + "\n")


def locked():
    os.makedirs(os.path.dirname(config_file()), exist_ok=True)
    f = open(config_file() + ".lock", "w")
    fcntl.flock(f, fcntl.LOCK_EX)
    return f


def after_change():
    import sp_projects
    sp_projects.project_sync()  # AGENTS.md lists the folders


def cmd_allow(a):
    rc = refuse_agents("allow-write")
    if rc:
        return rc
    remote, path = resolve(a.target)
    if remote is None:
        print(path, file=sys.stderr)
        return 2
    by_nix = [x["path"] for x in nix_entries() if x["remote"] == remote and covers(x["path"], segs(path))]
    if by_nix:
        print(f"Agents may write in {remote}:{path} already: the host config allows {remote}:{by_nix[0]}.")
        return 0
    with locked():
        items = load_file()
        if not any(x["remote"] == remote and norm(x.get("path")).casefold() == path.casefold() for x in items):
            items.append({"remote": remote, "path": path, "added": core.now_iso()})
            save(items)
    after_change()
    print(f"Agents may write in {remote}:{path} (through sharepoint edit, then sharepoint send).")
    return 0


def cmd_deny(a):
    rc = refuse_agents("deny-write")
    if rc:
        return rc
    remote, path = resolve(a.target)
    if remote is None:
        print(path, file=sys.stderr)
        return 2
    if any(x["remote"] == remote and x["path"].casefold() == path.casefold() for x in nix_entries()):
        print(f"{remote}:{path} comes from the host config (preferences.sharepoint.writable): "
              "remove it there and deploy.", file=sys.stderr)
        return 1
    if not any(x["remote"] == remote and norm(x.get("path")).casefold() == path.casefold() for x in load_file()):
        ok, via = allowed(remote, path, is_dir=True)
        if ok:
            print(f"{remote}:{path} is allowed through {remote}:{via}; deny that instead.", file=sys.stderr)
            return 1
        print(f"Agents may not write in {remote}:{path} already.")
        return 0
    with locked():
        items = [x for x in load_file()
                 if not (x["remote"] == remote and norm(x.get("path")).casefold() == path.casefold())]
        save(items)
    after_change()
    print(f"Agents may no longer write in {remote}:{path}.")
    return 0


def check(remote, rel, is_dir=False):
    """The launcher's question, answered here: may agents write remote:rel,
    through which entry, is that entry this folder itself (a file: its
    folder), and if not, why."""
    ok, via = allowed(remote, rel, is_dir=is_dir)
    entry = None
    if ok:
        entry = next((x for x in entries() if x["remote"] == remote and x["path"].casefold() == via.casefold()), None)
    folder = segs(rel) if is_dir else segs(rel)[:-1]
    exact = ok and [s.casefold() for s in segs(via)] == [s.casefold() for s in folder]
    return {"allowed": ok, "entry": entry, "nix": bool(entry and entry["nix"]), "exact": exact,
            "why": None if ok else refusal(remote, rel, is_dir=is_dir)}


def check_target(target):
    """(remote, path) of `remote:path` or a local path (file or folder), or (None, error)."""
    m = REMOTE_RE.match(target)
    local = os.path.expanduser(target)
    if m and not os.path.lexists(local) and not target.startswith(("/", ".", "~")):
        if m.group(1) not in known_remotes():
            return None, f"No library '{m.group(1)}' (sharepoint status --json lists them)."
        return m.group(1), norm(m.group(2))
    import sp_projects
    loc = sp_projects.locate(os.path.realpath(local))
    if loc is None:
        return None, f"{target}: not in a SharePoint library, offline copy or drafts folder."
    return loc["remote"], loc["rel"]


def cmd_writable(a):
    if a.signed_in:
        ok = write_signed_in()
        print("the write sign-in is there" if ok else "no write sign-in: sharepoint login --write (you, not agents)")
        return 0 if ok else 6
    if a.check is not None:
        remote, path = check_target(a.check)
        if remote is None:
            print(path, file=sys.stderr)
            return 2
        is_dir = a.dir or os.path.isdir(os.path.expanduser(a.check))
        res = check(remote, path, is_dir=is_dir)
        if a.json:
            print(json.dumps(res, ensure_ascii=False))
        else:
            print("yes" if res["allowed"] else res["why"])
        return 0
    es = entries()
    if a.json:
        print(json.dumps(es, ensure_ascii=False, indent=1))
        return 0
    if not es:
        print("Agents may write nowhere yet (sharepoint allow-write <folder> allows one).")
    for x in es:
        print(f"{x['remote']}:{x['path']}  " + ("(host config)" if x["nix"] else f"added {x['added'] or '?'}"))
    return 0


def register(sub):
    q = sub.add_parser("allow-write", help="let agents write in a folder (you only, not agents)")
    q.add_argument("target", metavar="<path|remote:path>")
    q.set_defaults(fn=cmd_allow)
    q = sub.add_parser("deny-write", help="stop agents writing in a folder (you only, not agents)")
    q.add_argument("target", metavar="<path|remote:path>")
    q.set_defaults(fn=cmd_deny)
    q = sub.add_parser("writable", help="folders agents may write in")
    q.add_argument("--json", action="store_true")
    g = q.add_mutually_exclusive_group()
    g.add_argument("--check", metavar="<remote:path|path>", help="may agents write there (and through what)")
    g.add_argument("--signed-in", action="store_true", help="exit 0 when the write sign-in exists, else 6")
    q.add_argument("--dir", action="store_true", help="with --check: the path is a folder")
    q.set_defaults(fn=cmd_writable)
