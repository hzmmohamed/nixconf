"""Projects (11A): one folder per SharePoint site under projectsDir.

    <projectsDir>/<slug>/                  .sharepoint-project.json marks it ours
      <Library>/                           the library's read-only mount
      offline/<copy> -> ~/data/sharepoint/<copy>   offline copies (symlinks)
      drafts/<Library>/<path in drive>     working copies (Task 4)
      AGENTS.md, CLAUDE.md -> AGENTS.md    for agents; rewritten only on change. A
                                           hand-edited one (its sha256 isn't the
                                           marker's agents_md_sha256) is first moved
                                           to AGENTS.md.local-<stamp>

A remote gets its project (slug) in remotes.json when `remember` first sees
it (with projectsDir set) or at `migrate-projects`; it keeps it, no renames.
A slug never takes over an existing entry of projectsDir that isn't our
marker for the same site: `-2`, `-3`, ... instead. Without a project a
remote stays at the legacy <mountDir>/<remote>, drafts in <draftsDir>/<remote>.
The legacy mount path becomes a relative symlink to the project mount, only
when it is missing or an empty directory.

Every path comparison works on realpath, so old and new paths both resolve.
"""
import fcntl
import hashlib
import html
import json
import os
import re
import subprocess
import sys
from datetime import datetime

import sharepoint_core as core

MARKER = ".sharepoint-project.json"
RESERVED = ("offline", "drafts", "agents.md", "claude.md")
SITE_RE = re.compile(r"^(https?://[^/]+/(?:sites|teams|personal)/[^/?#]+)", re.I)


# --- settings -------------------------------------------------------------------

def projects_dir():
    return os.environ.get("SHAREPOINT_PROJECTS_DIR") or None


def drafts_dir():
    return os.environ.get("SHAREPOINT_DRAFTS_DIR") or os.path.join(os.environ.get("HOME", "."), "sharepoint-drafts")


# --- names ------------------------------------------------------------------------

def slugify(text):
    return re.sub(r"[^a-z0-9]+", "-", (text or "").lower()).strip("-")


def library_dirname(name):
    """A library's folder name in its project: `/` -> `-`, no leading dots,
    and ` (library)` after a name the project folder uses itself."""
    d = (name or "").replace("/", "-").lstrip(".") or "library"
    return f"{d} (library)" if d.casefold() in RESERVED else d


def site_url_of(e):
    """The site's address: site_url, else web_url up to /sites|teams|personal/<x>."""
    if e.get("site_url"):
        return e["site_url"].rstrip("/")
    m = SITE_RE.match(e.get("web_url") or "")
    return m.group(1) if m else None


def same_site(a_url, a_name, b_url, b_name):
    if a_url or b_url:
        return bool(a_url and b_url) and a_url.rstrip("/").casefold() == b_url.rstrip("/").casefold()
    return bool(a_name) and a_name == b_name


def read_marker(d):
    try:
        with open(os.path.join(d, MARKER), encoding="utf-8") as f:
            m = json.load(f)
    except (OSError, ValueError):
        return None
    return m if isinstance(m, dict) else None


def write_marker(slug, site_url, site_name, **extra):
    """The marker's site fields (and `extra`); other keys it holds (the
    AGENTS.md hash) stay."""
    d = os.path.join(projects_dir(), slug)
    os.makedirs(d, exist_ok=True)
    old = read_marker(d) or {}
    m = dict(old, slug=slug, site_url=site_url, site_name=site_name, **extra)
    if old != m:
        core.write_atomic(os.path.join(d, MARKER), json.dumps(m, indent=1, ensure_ascii=False) + "\n")


def assign(remote, remotes, create=True):
    """The project slug of `remote` (picked, or reused from a library of the
    same site), stored in remotes[remote]; None without projectsDir. With
    `create`, the project folder and its marker are made."""
    e = remotes.get(remote)
    pd = projects_dir()
    if not isinstance(e, dict) or not pd:
        return None
    if e.get("project"):
        return e["project"]
    url, name = site_url_of(e), e.get("site")
    if url and not e.get("site_url"):
        e["site_url"] = url
    slug = None
    for r, o in remotes.items():
        if r != remote and isinstance(o, dict) and o.get("project") and \
                same_site(url, name, site_url_of(o), o.get("site")):
            slug = o["project"]
            break
    if slug is None:
        base = slugify(name) or slugify((url or "").rsplit("/", 1)[-1]) or "project"
        taken = {o["project"]: o for r, o in remotes.items()
                 if r != remote and isinstance(o, dict) and o.get("project")}
        i = 1
        while True:
            cand = base if i == 1 else f"{base}-{i}"
            i += 1
            if cand in taken:
                continue  # another site's (its folder may not exist yet)
            p = os.path.join(pd, cand)
            if not os.path.lexists(p):
                break
            m = read_marker(p) if os.path.isdir(p) and not os.path.islink(p) else None
            if m and same_site(url, name, m.get("site_url"), m.get("site_name")):
                break
        slug = cand
    e["project"] = slug
    if create:
        write_marker(slug, url, name)
    return slug


# --- paths --------------------------------------------------------------------------

def entry(remote):
    e = core.load_remotes().get(remote)
    return e if isinstance(e, dict) else {}


def project_of(e):
    return e.get("project") if projects_dir() else None


def legacy_mount_dir(remote):
    return os.path.join(core.mount_root(), remote)


def remote_mount_dir(remote, e=None):
    e = entry(remote) if e is None else e
    p = project_of(e)
    if p:
        return os.path.join(projects_dir(), p, library_dirname(e.get("library") or remote))
    return legacy_mount_dir(remote)


def drafts_root(remote, e=None):
    e = entry(remote) if e is None else e
    p = project_of(e)
    if p:
        return os.path.join(projects_dir(), p, "drafts", library_dirname(e.get("library") or remote))
    return os.path.join(drafts_dir(), remote)


def mounted_remotes(remotes=None):
    """Every remote that has (or may have) a mount: remotes.json's (not the
    account), the Nix-declared mounts and ad hoc mount instances."""
    remotes = core.load_remotes() if remotes is None else remotes
    acct = core.account_remote()
    out = [r for r in remotes if r != acct]
    for r in os.environ.get("SHAREPOINT_NIX_MOUNTS", "").split() + core.adhoc_mounts():
        if r not in out:
            out.append(r)
    return out


def local_roots():
    """[{"root", "remote", "kind", "base"(, "name")}] of every mount, legacy
    mount path, drafts folder and copy, realpath'd, longest root first."""
    remotes = core.load_remotes()
    out = []
    for r in mounted_remotes(remotes):
        e = remotes.get(r) if isinstance(remotes.get(r), dict) else {}
        for d in dict.fromkeys((remote_mount_dir(r, e), legacy_mount_dir(r))):
            out.append({"root": os.path.realpath(d), "remote": r, "kind": "mount", "base": ""})
        # Drafts made before migrate (or before projectsDir was set) stay where they were.
        for d in dict.fromkeys((drafts_root(r, e), os.path.join(drafts_dir(), r))):
            out.append({"root": os.path.realpath(d), "remote": r, "kind": "draft", "base": ""})
    s = core.load_status()
    syncs, adhoc = core.nix_syncs(), core.adhoc_copies()
    for name, c in s["copies"].items():
        if not c.get("dir") or not c.get("source") or not core.known_copy(name, syncs, adhoc):
            continue
        r, base = core.split_source(c["source"])
        out.append({"root": os.path.realpath(c["dir"]), "remote": r, "kind": "copy", "base": base.strip("/"),
                    "name": name})
    seen, uniq = set(), []
    for x in out:
        k = (x["root"], x["kind"])
        if k not in seen:
            seen.add(k)
            uniq.append(x)
    # Longest first; at equal length a copy before a mount (a copy inside a
    # mount path is the more specific answer).
    order = {"copy": 0, "draft": 1, "mount": 2}
    uniq.sort(key=lambda x: (-len(x["root"]), order[x["kind"]]))
    return uniq


def locate(path):
    """{"remote", "rel", "kind", "root"(, "name")} of a path under a root, else None."""
    path = os.path.realpath(os.path.expanduser(path))
    for x in local_roots():
        if core.under(path, x["root"]):
            rest = os.path.relpath(path, x["root"])
            rest = "" if rest == "." else rest.replace(os.sep, "/")
            out = {"remote": x["remote"], "rel": "/".join(p for p in (x["base"], rest) if p), "kind": x["kind"],
                   "root": x["root"]}
            if "name" in x:
                out["name"] = x["name"]
            return out
    return None


def locate_or_guess(path):
    """locate(), else a remote not known yet under the mount root (its first
    segment, as a mount)."""
    loc = locate(path)
    if loc is not None:
        return loc
    mroot = os.path.realpath(core.mount_root())
    rp = os.path.realpath(os.path.expanduser(path))
    if not core.under(rp, mroot) or rp == mroot:
        return None
    parts = os.path.relpath(rp, mroot).split(os.sep)
    return {"remote": parts[0], "rel": "/".join(parts[1:]), "kind": "mount", "root": os.path.join(mroot, parts[0])}


# --- mount-dir ------------------------------------------------------------------------

def runtime_file(remote):
    rt = os.environ.get("XDG_RUNTIME_DIR")
    return os.path.join(rt, "sharepoint", f"mount-{remote}") if rt else None


def link_legacy(legacy, target):
    """legacy -> target (relative), only when legacy is missing, an empty
    directory or already a symlink. Returns a warning, or None."""
    rel = os.path.relpath(target, os.path.dirname(legacy))
    if os.path.islink(legacy):
        if os.readlink(legacy) == rel:
            return None
        os.unlink(legacy)
    elif os.path.isdir(legacy):
        try:
            if os.listdir(legacy):
                return f"{legacy} is not empty: left as it is (the mount is at {target})"
            os.rmdir(legacy)
        except OSError as err:  # a stale FUSE mount, say
            return f"{legacy}: {err}; left as it is (the mount is at {target})"
    elif os.path.lexists(legacy):
        return f"{legacy} is a file: left as it is (the mount is at {target})"
    os.makedirs(os.path.dirname(legacy), exist_ok=True)
    os.symlink(rel, legacy)
    return None


def cmd_mount_dir(a):
    remotes = core.load_remotes()
    e = remotes.get(a.remote) if isinstance(remotes.get(a.remote), dict) else {}
    d = remote_mount_dir(a.remote, e)
    if a.prepare:
        p = project_of(e)
        if p:
            write_marker(p, site_url_of(e), e.get("site"))
        os.makedirs(d, exist_ok=True)
        legacy = legacy_mount_dir(a.remote)
        if os.path.normpath(legacy) != os.path.normpath(d):
            warn = link_legacy(legacy, d)
            if warn:
                print(f"sharepoint: {warn}", file=sys.stderr)
        rf = runtime_file(a.remote)
        if rf:
            core.write_atomic(rf, d + "\n")
    print(d)
    return 0


# --- project-sync ------------------------------------------------------------------------

def projects(remotes=None):
    """{slug: {"site_url", "site_name", "remotes": [remote, ...]}}."""
    remotes = core.load_remotes() if remotes is None else remotes
    if not projects_dir():
        return {}
    acct = core.account_remote()
    out = {}
    for r, e in sorted(remotes.items()):
        if r == acct or not isinstance(e, dict) or not e.get("project"):
            continue
        p = out.setdefault(e["project"], {"site_url": None, "site_name": None, "remotes": []})
        p["site_url"] = p["site_url"] or site_url_of(e)
        p["site_name"] = p["site_name"] or e.get("site")
        p["remotes"].append(r)
    return out


def writable_entries():
    """(remote, path) pairs agents may write to (sp_write owns the list)."""
    import sp_write
    return [(x["remote"], x["path"]) for x in sp_write.entries()]


def project_copies(rs):
    """[(name, dir, remote, path, last_ok)] of known copies of these remotes."""
    s = core.load_status()
    syncs, adhoc = core.nix_syncs(), core.adhoc_copies()
    out = []
    for name, c in sorted(s["copies"].items()):
        r, path = core.split_source(c.get("source") or "")
        if r in rs and c.get("dir") and core.known_copy(name, syncs, adhoc):
            out.append((name, c["dir"], r, path.strip("/"), c.get("last_ok")))
    return out


def stamp(iso):
    try:
        return datetime.fromisoformat(iso).astimezone().strftime("%Y-%m-%d %H:%M")
    except (TypeError, ValueError):
        return "never"


def row(a, b, c):
    return f"{a:<11} {b:<13} {c}".rstrip()


def agents_md(p, remotes, copies, writable):
    libs = {r: library_dirname((remotes.get(r) or {}).get("library") or r) for r in p["remotes"]}
    names = sorted(set(libs.values()), key=str.casefold)
    several = len(names) > 1

    def where(r, path):
        return "/".join(x for x in (libs[r] if several or not path else "", path) if x) or libs[r]

    lines = [f"# {p['site_name'] or p['slug']}: written by `sharepoint`, refreshed at each sign-in check. "
             "Do not edit.", "", f"{'Site':<11} {p['site_url'] or '?'}"]
    for n in names:
        lines.append(row(n, f"./{n}", "SharePoint's files, read-only, opened on demand"))
    if copies:
        lines.append(row("offline", "./offline", "full copies for bulk reading: " + ", ".join(
            f"{n} ({where(r, path)}, last copied {stamp(ok)})" for n, _, r, path, ok in copies)))
    lines.append(row("drafts", "./drafts", "your working copies. The only place to write."))
    allowed = [f"{libs[r]}/{path}" if path else libs[r] for r, path in writable if r in libs]
    never = ", ".join(f"./{n}" for n in names)
    first = copies[0][0] if copies else "<copy>"
    lines += [
        "",
        "To change a file: sharepoint edit <file>, then sharepoint send <working copy> -m \"what changed\"",
        "send exit 3: SharePoint's file changed meanwhile. Run sharepoint edit --refresh <file> and redo; never force.",
        "Agents may write: " + (", ".join(allowed) if allowed else "nowhere yet (only the user can allow a folder)"),
        f"Never: delete, rename, write under {never} or ./offline, run sharepoint login or sharepoint allow-write",
        "Given a link: sharepoint open <link> --print prints the local path",
        f"Check age first: sharepoint fresh {first} --within 2h",
    ]
    return "\n".join(lines) + "\n"


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def notify(title, body):
    """Best effort: no notification daemon (or notify-send) is fine."""
    try:
        subprocess.run(["notify-send", "-a", "SharePoint", html.escape(title, quote=False),
                        html.escape(body, quote=False)], capture_output=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        pass


def write_agents_md(pdir, slug, text):
    """AGENTS.md, written only on change. CLAUDE.md links to it, so agents
    (or the user) may have written notes in it: a file whose hash isn't the
    one the marker holds for the last generated text (or with no hash
    recorded, an older marker) is moved to AGENTS.md.local-<stamp> first."""
    path = os.path.join(pdir, "AGENTS.md")
    new = sha256(text.encode("utf-8"))
    stored = (read_marker(pdir) or {}).get("agents_md_sha256")
    try:
        with open(path, "rb") as f:
            have = sha256(f.read())
    except OSError:
        have = None
    if have != new:
        if have is not None and have != stored:
            aside = f"{path}.local-{datetime.now().strftime('%Y-%m-%dT%H%M%S')}"
            n = 2
            while os.path.lexists(aside):
                aside = f"{path}.local-{datetime.now().strftime('%Y-%m-%dT%H%M%S')}-{n}"
                n += 1
            os.rename(path, aside)
            print(f"sharepoint: {path} was edited by hand: kept as {aside}", file=sys.stderr)
            notify("AGENTS.md edited by hand: kept aside",
                   f"Your notes are in {aside}; AGENTS.md is regenerated by sharepoint.")
        core.write_atomic(path, text)
    if stored != new:
        p = read_marker(pdir) or {}
        write_marker(slug, p.get("site_url"), p.get("site_name"), agents_md_sha256=new)


def ours(link_target):
    """A symlink target we made under offline/: a copy dir, under the sync root."""
    sync = os.environ.get("SHAREPOINT_SYNC_DIR") or os.path.join(os.environ.get("HOME", "."), "data/sharepoint")
    dirs = {os.path.normpath(c.get("dir")) for c in core.load_status()["copies"].values() if c.get("dir")}
    t = os.path.normpath(link_target)
    return t in dirs or core.under(t, sync)


def sync_offline(pdir, copies):
    off = os.path.join(pdir, "offline")
    want = {n: d for n, d, *_ in copies}
    if want:
        os.makedirs(off, exist_ok=True)
    try:
        have = os.listdir(off)
    except OSError:
        have = []
    for n in have:
        p = os.path.join(off, n)
        if os.path.islink(p) and n not in want and ours(os.readlink(p)):
            os.unlink(p)
    for n, d in want.items():
        p = os.path.join(off, n)
        if os.path.islink(p):
            if os.readlink(p) == d:
                continue
            if not ours(os.readlink(p)):
                continue
            os.unlink(p)
        elif os.path.lexists(p):
            continue  # not ours: left alone
        os.symlink(d, p)
    try:
        os.rmdir(off)  # only when empty
    except OSError:
        pass


def sync_one(slug, p, remotes, writable):
    pdir = os.path.join(projects_dir(), slug)
    m = read_marker(pdir) if os.path.isdir(pdir) else None
    if os.path.lexists(pdir) and (m is None or m.get("slug") != slug):
        if not os.path.isdir(pdir) or os.listdir(pdir):
            print(f"sharepoint: {pdir} is not a SharePoint project folder; left as it is", file=sys.stderr)
            return
    p = dict(p, slug=slug)
    write_marker(slug, p["site_url"], p["site_name"])
    copies = project_copies(set(p["remotes"]))
    sync_offline(pdir, copies)
    write_agents_md(pdir, slug, agents_md(p, remotes, copies, writable))
    claude = os.path.join(pdir, "CLAUDE.md")
    if os.path.islink(claude) and os.readlink(claude) != "AGENTS.md":
        os.unlink(claude)
    if not os.path.lexists(claude):
        os.symlink("AGENTS.md", claude)


def project_sync():
    """Each project's folder, marker, offline/ links, AGENTS.md and CLAUDE.md."""
    if not projects_dir():
        return
    remotes = core.load_remotes()
    writable = writable_entries()
    for slug, p in projects(remotes).items():
        try:
            sync_one(slug, p, remotes, writable)
        except OSError as err:
            print(f"sharepoint: project {slug}: {err}", file=sys.stderr)


def cmd_project_sync(a):
    project_sync()
    return 0


# --- migrate-projects / projects --------------------------------------------------------

def cmd_migrate(a):
    if not projects_dir():
        print("No projects folder set (preferences.sharepoint.projectsDir).", file=sys.stderr)
        return 2
    os.makedirs(core.state_dir(), exist_ok=True)
    with open(os.path.join(core.state_dir(), "remotes.lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        remotes = core.load_remotes()
        acct = core.account_remote()
        moved = []
        for r in sorted(remotes):
            e = remotes[r]
            if r == acct or not isinstance(e, dict) or e.get("project"):
                continue
            assign(r, remotes, create=not a.dry_run)
            moved.append(r)
        if moved and not a.dry_run:
            core.write_atomic(os.path.join(core.state_dir(), "remotes.json"),
                              json.dumps(remotes, indent=1, ensure_ascii=False) + "\n")
    for r in moved:
        print(f"{r} → {remote_mount_dir(r, remotes[r])}")
    if not moved:
        print("Every library has its project already.")
    if not a.dry_run:
        project_sync()
    return 0


def project_list():
    remotes = core.load_remotes()
    writable = writable_entries()
    out = []
    for slug, p in sorted(projects(remotes).items()):
        libs = []
        for r in p["remotes"]:
            d = remote_mount_dir(r, remotes[r])
            libs.append({"remote": r, "dir": d, "mounted": os.path.ismount(d)})
        rs = set(p["remotes"])
        out.append({"slug": slug, "dir": os.path.join(projects_dir(), slug), "site_url": p["site_url"],
                    "site_name": p["site_name"], "libraries": libs,
                    "copies": [n for n, *_ in project_copies(rs)],
                    "writable": [f"{r}:{path}" for r, path in writable if r in rs]})
    return out


def project_plan(site_url, site_name):
    """Where add-project would put a site: assign's own answer for a
    library of that site, on a copy of remotes.json, creating nothing."""
    if not projects_dir():
        return {"slug": None, "dir": None, "exists": False}
    remotes = json.loads(json.dumps(core.load_remotes()))
    key = "\0plan"
    remotes[key] = {"site": site_name, "site_url": (site_url or "").rstrip("/") or None}
    slug = assign(key, remotes, create=False)
    d = os.path.join(projects_dir(), slug)
    return {"slug": slug, "dir": d, "exists": os.path.isdir(d)}


def cmd_project_plan(a):
    p = project_plan(a.site_url, a.site_name)
    if a.json:
        print(json.dumps(p, ensure_ascii=False))
    else:
        print(p["dir"] or "No projects folder set (preferences.sharepoint.projectsDir).")
    return 0


def cmd_projects(a):
    ps = project_list()
    if a.json:
        print(json.dumps(ps, ensure_ascii=False, indent=1))
        return 0
    if not projects_dir():
        print("No projects folder set (preferences.sharepoint.projectsDir).", file=sys.stderr)
    for p in ps:
        print(f"{p['site_name'] or p['slug']}  {p['dir']}")
        for x in p["libraries"]:
            print(f"  {x['remote']:<28} {'mounted' if x['mounted'] else 'not mounted'}  {x['dir']}")
        if p["copies"]:
            print("  offline: " + ", ".join(p["copies"]))
    return 0


def register(sub):
    q = sub.add_parser("mount-dir", help="where a library is mounted")
    q.add_argument("remote")
    q.add_argument("--prepare", action="store_true",
                   help="make the folder, link the legacy path, record it for the stop")
    q.set_defaults(fn=cmd_mount_dir)
    q = sub.add_parser("project-sync", help="refresh project folders, offline links and AGENTS.md")
    q.set_defaults(fn=cmd_project_sync)
    q = sub.add_parser("migrate-projects", help="give every library a project folder")
    q.add_argument("--dry-run", action="store_true")
    q.set_defaults(fn=cmd_migrate)
    q = sub.add_parser("project-plan", help="the folder add-project would use for a site (creates nothing)")
    q.add_argument("site_url")
    q.add_argument("--site-name")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_project_plan)
    q = sub.add_parser("projects", help="project folders and their libraries")
    q.add_argument("--json", action="store_true")
    q.set_defaults(fn=cmd_projects)
