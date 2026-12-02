"""Link resolution: `open` (a pasted SharePoint link, a local path or a
name -> the local file) and `search` (Graph search by name).

Exit codes: 0 found; 1 other failure; 2 bad input or not a SharePoint link;
3 the library isn't connected (the JSON names it); 4 no access through this
link; 6 the read sign-in is missing or expired.
"""
import json
import os
import re
import subprocess
import sys
from urllib.parse import parse_qs, quote, unquote, urlsplit

import sharepoint_core as core
import sp_graph

SELECT = ("$select=id,name,webUrl,file,folder,size,lastModifiedDateTime,lastModifiedBy,"
          "parentReference,sharepointIds")
NO_ACCESS = ("No access through this link with the read-only sign-in. Paste the address-bar link of the "
             "folder, or search by name (sharepoint search <name>).")
LINK_FORM = re.compile(r"^/:[a-z]+:/([a-z])(/.*)?$", re.I)


# --- parsing -----------------------------------------------------------------

def _segs(path):
    return [s for s in path.split("/") if s]


def known_hosts():
    out = set()
    for r in core.load_remotes().values():
        if not isinstance(r, dict):
            continue
        for k in ("web_url", "site_url"):
            if r.get(k):
                out.add((urlsplit(r[k]).hostname or "").lower())
    out.discard("")
    return out


def is_sharepoint_host(host):
    host = (host or "").lower()
    return host.endswith(".sharepoint.com") or host in known_hosts()


def looks_local(text):
    return text.startswith(("/", "~", "./", "../")) or os.path.exists(text)


def parse(text):
    """What a pasted text points at, or None when it isn't a SharePoint link
    (nor a local path)."""
    text = (text or "").strip()
    if not text:
        return None
    if "://" not in text:
        return {"kind": "local", "path": text} if looks_local(text) else None
    u = urlsplit(text)
    if u.scheme.lower() not in ("http", "https") or not is_sharepoint_host(u.hostname):
        return None
    host = u.hostname.lower()
    m = LINK_FORM.match(u.path)
    if m:
        if m.group(1).lower() != "r":
            return {"kind": "share", "url": text}
        raw = m.group(2) or "/"
    else:
        raw = u.path
    ids = parse_qs(u.query).get("id")
    if ids and ids[0].startswith("/"):
        return {"kind": "path", "host": host, "path": ids[0]}
    if "/_layouts/" in raw.lower():
        return {"kind": "share", "url": text}
    path = unquote(raw)
    # A library's own view (…/Forms/AllItems.aspx) is the library root.
    path = re.sub(r"/Forms/[^/]+\.aspx$", "", path, flags=re.I)
    return {"kind": "path", "host": host, "path": path or "/"}


def match_local(host, path):
    """(remote, rel) of the connected library whose web_url holds host+path:
    the longest segment-wise, case-insensitive prefix, or None."""
    want = _segs(path)
    best = None
    for remote, r in core.load_remotes().items():
        if remote == core.account_remote() or not isinstance(r, dict) or not r.get("web_url"):
            continue
        u = urlsplit(r["web_url"])
        if (u.hostname or "").lower() != (host or "").lower():
            continue
        base = _segs(unquote(u.path))
        if len(base) > len(want) or [s.lower() for s in want[:len(base)]] != [s.lower() for s in base]:
            continue
        if best is None or len(base) > best[0]:
            best = (len(base), remote, "/".join(want[len(base):]))
    return (best[1], best[2]) if best else None


# --- local paths ---------------------------------------------------------------

def rel_under(rel, base):
    """rel inside base (segment-wise, case-insensitive) -> the rest, else None."""
    r, b = _segs(rel), _segs(base)
    if len(b) > len(r) or [s.lower() for s in r[:len(b)]] != [s.lower() for s in b]:
        return None
    return "/".join(r[len(b):])


def copies_of(remote, rel):
    """Local paths in offline copies whose source holds remote:rel (that exist)."""
    out = []
    s = core.load_status()
    syncs, adhoc = core.nix_syncs(), core.adhoc_copies()
    for name, c in sorted(s["copies"].items()):
        if not c.get("dir") or not c.get("source") or not core.known_copy(name, syncs, adhoc):
            continue
        cr, cbase = core.split_source(c["source"])
        if cr != remote:
            continue
        rest = rel_under(rel, cbase)
        if rest is None:
            continue
        p = os.path.join(c["dir"], *_segs(rest))
        if os.path.lexists(p):
            out.append(p)
    return out


def connected_remotes():
    acct = core.account_remote()
    return [r for r in core.load_remotes() if r != acct]


def locate_local(path):
    """(remote, rel) of a local path in a copy or a mount, else None."""
    path = os.path.realpath(os.path.expanduser(path))
    best = None
    for name, c in core.load_status()["copies"].items():
        d = c.get("dir")
        if d and c.get("source") and core.under(path, os.path.realpath(d)):
            if best is None or len(d) > best[0]:
                remote, base = core.split_source(c["source"])
                rest = os.path.relpath(path, os.path.realpath(d))
                rest = "" if rest == "." else rest.replace(os.sep, "/")
                best = (len(d), remote, "/".join(x for x in (base.strip("/"), rest) if x))
    if best:
        return best[1], best[2]
    for remote in connected_remotes() + os.environ.get("SHAREPOINT_NIX_MOUNTS", "").split():
        d = os.path.realpath(core.remote_mount_dir(remote))
        if core.under(path, d):
            rest = os.path.relpath(path, d)
            return remote, "" if rest == "." else rest.replace(os.sep, "/")
    root = os.path.realpath(core.mount_root())
    if core.under(path, root) and path != root:
        parts = os.path.relpath(path, root).split(os.sep)
        return parts[0], "/".join(parts[1:])
    return None


# --- info ------------------------------------------------------------------------

def blank_info():
    return {k: None for k in ("kind", "name", "remote", "rel", "local", "web_url", "versions_url", "modified",
                              "modified_by", "size", "site", "library", "drive_id", "site_id")} | {
        "copies": [], "connected": False}


def guess_kind(rel, copies):
    if copies:
        return "folder" if os.path.isdir(copies[0]) else "file"
    last = (_segs(rel) or [""])[-1]
    return "file" if re.search(r"\.[A-Za-z0-9]{1,6}$", last) else "folder"


def offline_info(remote, rel):
    """What remotes.json and status.json know of remote:rel (no network)."""
    r = core.load_remotes().get(remote) or {}
    info = blank_info()
    copies = copies_of(remote, rel)
    segs = _segs(rel)
    info.update(
        kind=guess_kind(rel, copies), name=segs[-1] if segs else r.get("library"), remote=remote, rel=rel,
        local=os.path.join(core.remote_mount_dir(remote), *segs), copies=copies,
        web_url=core.web_link(r["web_url"], rel) if r.get("web_url") else None,
        site=r.get("site"), library=r.get("library"), connected=True,
        drive_id=r.get("drive_id"), site_id=r.get("site_id"))
    return info


def remote_for_drive(did):
    for remote in connected_remotes():
        if sp_graph.drive_id(remote) == did:
            return remote
    return None


def item_rel(item):
    parent = (item.get("parentReference") or {}).get("path")
    if parent is None:
        return ""  # the drive's root
    _, _, after = parent.partition("root:")
    # Unverified on the tenant whether Graph percent-encodes this path (doctor / user check).
    return "/".join(_segs(unquote(after)) + [item.get("name") or ""]).strip("/")


def item_info(g, item):
    pr = item.get("parentReference") or {}
    spi = item.get("sharepointIds") or {}
    did = pr.get("driveId")
    rel = item_rel(item)
    remote = remote_for_drive(did) if did else None
    info = offline_info(remote, rel) if remote else blank_info()
    lm = (item.get("lastModifiedBy") or {}).get("user") or {}
    info.update(
        kind="folder" if "folder" in item else "file", name=item.get("name"), rel=rel,
        web_url=item.get("webUrl") or info["web_url"], modified=item.get("lastModifiedDateTime"),
        modified_by=lm.get("displayName") or lm.get("email"), size=item.get("size"), drive_id=did,
        site_id=pr.get("siteId") or spi.get("siteId") or info["site_id"])
    rinfo = (core.load_remotes().get(remote) or {}) if remote else {}
    site_url = spi.get("siteUrl") or rinfo.get("site_url")
    if not remote:
        st, _, d = g.get(f"/drives/{quote(did or '', safe='!')}?$select=name,webUrl")
        if st == 200 and isinstance(d, dict):
            info["library"] = d.get("name")
        if info["site_id"]:
            st, _, s = g.get(f"/sites/{quote(info['site_id'], safe=',!')}?$select=id,displayName,webUrl")
            if st == 200 and isinstance(s, dict):
                info["site"] = s.get("displayName")
                site_url = site_url or s.get("webUrl")
    if site_url and spi.get("listId") and spi.get("listItemId"):
        info["versions_url"] = (f"{site_url.rstrip('/')}/_layouts/15/Versions.aspx"
                                f"?list={spi['listId']}&ID={spi['listItemId']}")
    return info


# --- resolution -------------------------------------------------------------------

def fetch_share(g, url):
    st, _, d = g.get(f"/shares/{sp_graph.share_id(url)}/driveItem?{SELECT}")
    return (st, d) if st == 200 and isinstance(d, dict) else (st, None)


def fetch_by_path(g, host, path):
    """Plain address -> driveItem through the site and its drives."""
    segs = _segs(path)
    if len(segs) >= 2 and segs[0].lower() in ("sites", "teams", "personal"):
        site_path = "/" + "/".join(quote(s, safe="") for s in segs[:2])
        st, _, site = g.get(f"/sites/{host}:{site_path}?$select=id,displayName,webUrl")
    else:
        st, _, site = g.get(f"/sites/{host}?$select=id,displayName,webUrl")
    if st != 200 or not isinstance(site, dict) or not site.get("id"):
        return st, None
    st, _, drives = g.get(f"/sites/{quote(site['id'], safe=',!')}/drives?$select=id,name,webUrl")
    if st != 200 or not isinstance(drives, dict):
        return st, None
    best = None
    for d in drives.get("value") or []:
        base = _segs(unquote(urlsplit(d.get("webUrl") or "").path))
        if base and rel_under(path, "/".join(base)) is not None and (best is None or len(base) > best[0]):
            best = (len(base), d)
    if not best:
        return 404, None
    rel = rel_under(path, "/".join(_segs(unquote(urlsplit(best[1]["webUrl"]).path))))
    did = quote(best[1]["id"], safe="!")
    if rel:
        st, _, item = g.get(f"/drives/{did}/root:/{'/'.join(quote(s, safe='') for s in _segs(rel))}:?{SELECT}")
    else:
        st, _, item = g.get(f"/drives/{did}/root?{SELECT}")
    return (st, item) if st == 200 and isinstance(item, dict) else (st, None)


def resolve(text, connect=False):
    """(exit code, info). info carries "error" when there is nothing to show."""
    text = (text or "").strip()
    p = parse(text)
    if p is None and "://" not in text and text:
        return resolve_name(text, connect)
    if p is None:
        return 2, {"error": "Not a SharePoint link (or a path in a SharePoint mount or copy)."}
    if p["kind"] == "local":
        loc = locate_local(p["path"])
        if not loc:
            return 2, {"error": "Not under a SharePoint mount or copy."}
        info = offline_info(*loc)
        return 0, info
    if p["kind"] == "path":
        m = match_local(p["host"], p["path"])
        if m:
            return 0, offline_info(*m)
    g = sp_graph.Graph("read")
    try:
        if p["kind"] == "share":
            st, item = fetch_share(g, p["url"])
        else:
            canon = f"https://{p['host']}" + "/".join(quote(s, safe="") for s in [""] + _segs(p["path"]))
            st, item = fetch_share(g, canon)
            if item is None:
                st2, item = fetch_by_path(g, p["host"], p["path"])
                st = 401 if 401 in (st, st2) else st2
        if item is None:
            if st == 401:
                raise sp_graph.SignInError("read")
            if st in (400, 403, 404):
                return 4, {"error": NO_ACCESS, "status": st}
            return 1, {"error": f"SharePoint answered HTTP {st}; try again later.", "status": st}
        info = item_info(g, item)
    except sp_graph.SignInError as e:
        return 6, {"error": str(e)}
    except sp_graph.GraphError as e:
        return 1, {"error": f"SharePoint unreachable: {e}"}
    if info["connected"]:
        return 0, info
    if connect:
        rc, msg = connect_library(info)
        if rc:
            return rc, dict(info, error=msg)
        return resolve(text, connect=False)
    return 3, info


def resolve_name(text, connect):
    try:
        hits = search_hits(text, 25)
    except sp_graph.SignInError as e:
        return 6, {"error": str(e)}
    except sp_graph.GraphError as e:
        return 1, {"error": f"SharePoint unreachable: {e}"}
    except RuntimeError as e:
        return 1, {"error": str(e)}
    exact = [h for h in hits if (h["name"] or "").lower() == text.lower()]
    pick = exact if exact else hits
    if len(pick) != 1:
        names = "\n".join(f"  {h['name']}  {h['web_url']}" for h in pick[:10])
        return 2, {"error": f"{len(pick)} matches for '{text}'; paste a link or a path instead."
                            + (f"\n{names}" if names else "")}
    return resolve(pick[0]["web_url"], connect)


def connect_library(info):
    """`sharepoint add "" <site_id> <library>` then `sharepoint mount <remote>`."""
    cli = os.environ.get("SHAREPOINT_CLI") or "sharepoint"
    if not info.get("site_id") or not info.get("library"):
        return 1, "Can't connect: the site or library is unknown."
    try:
        r = subprocess.run([cli, "add", "", info["site_id"], info["library"]], capture_output=True, text=True,
                           stdin=subprocess.DEVNULL, timeout=300)
    except (OSError, subprocess.SubprocessError) as e:
        return 1, f"sharepoint add failed: {e}"
    first = (r.stdout.splitlines() or [""])[0]
    m = re.match(r"^(\S+) → ", first)
    if r.returncode != 0 or not m:
        return (6 if r.returncode == 3 else 1), (r.stderr.strip() or first or "sharepoint add failed")
    try:
        subprocess.run([cli, "mount", m.group(1)], capture_output=True, text=True,
                       stdin=subprocess.DEVNULL, timeout=120)
    except (OSError, subprocess.SubprocessError):
        pass  # the mount is a convenience; the library is connected either way
    return 0, None


# --- commands ----------------------------------------------------------------------

def human_info(info):
    where = (info["copies"] or [None])[0] or info["local"]
    lines = [f"{info['name'] or ''}  ({info['kind'] or '?'})"]
    if where:
        lines.append(f"  local:    {where}")
    if info.get("site") or info.get("library"):
        lines.append(f"  library:  {info.get('site') or '?'} / {info.get('library') or '?'}"
                     + (f"  ({info['remote']})" if info.get("remote") else ""))
    if info.get("modified"):
        lines.append(f"  modified: {info['modified']}" + (f" by {info['modified_by']}" if info.get("modified_by") else ""))
    if info.get("web_url"):
        lines.append(f"  web:      {info['web_url']}")
    return "\n".join(lines)


def cmd_open(a):
    rc, info = resolve(a.target, connect=a.connect)
    if a.json:
        print(json.dumps(info if "kind" in info else {"error": info.get("error"), "exit": rc}, ensure_ascii=False))
    if rc == 3:
        print(f"Not connected: {info.get('site') or '?'} / {info.get('library') or '?'}. "
              f"Connect it: sharepoint open --connect '{a.target}'", file=sys.stderr)
        return rc
    if rc:
        print(info.get("error") or "failed", file=sys.stderr)
        return rc
    where = (info["copies"] or [None])[0] or info["local"]
    if a.print:
        print(where)
        return 0
    if a.json:
        return 0
    print(human_info(info))
    if where and os.path.exists(where):
        try:
            subprocess.Popen(["xdg-open", where], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                             stderr=subprocess.DEVNULL, start_new_session=True)
        except OSError:
            pass
    elif where:
        print(f"Not there yet (is it mounted? sharepoint mount {info['remote']})", file=sys.stderr)
        return 1
    return 0


def search_hits(text, limit):
    g = sp_graph.Graph("read")
    body = {"requests": [{"entityTypes": ["driveItem"], "query": {"queryString": text}, "from": 0, "size": limit}]}
    st, _, d = g.request("POST", "/search/query", body=body)
    if st == 401:
        raise sp_graph.SignInError("read")
    if st != 200 or not isinstance(d, dict):
        raise RuntimeError(f"Search failed (HTTP {st}).")
    drives = {}
    for remote in connected_remotes():
        did = (core.load_remotes().get(remote) or {}).get("drive_id")
        if did:
            drives[did] = remote
    out = []
    for v in d.get("value") or []:
        for hc in v.get("hitsContainers") or []:
            for h in hc.get("hits") or []:
                res = h.get("resource") or {}
                pr = res.get("parentReference") or {}
                lm = (res.get("lastModifiedBy") or {}).get("user") or {}
                hit = {"name": res.get("name"), "web_url": res.get("webUrl"),
                       "modified": res.get("lastModifiedDateTime"),
                       "modified_by": lm.get("displayName") or lm.get("email"),
                       "drive_id": pr.get("driveId"), "connected": False,
                       "remote": None, "rel": None, "local": None}
                p = parse(res.get("webUrl") or "")
                m = match_local(p["host"], p["path"]) if p and p["kind"] == "path" else None
                if m:
                    hit.update(connected=True, remote=m[0], rel=m[1],
                               local=os.path.join(core.remote_mount_dir(m[0]), *_segs(m[1])))
                elif hit["drive_id"] in drives:
                    hit.update(connected=True, remote=drives[hit["drive_id"]])
                out.append(hit)
    out.sort(key=lambda h: not h["connected"])  # stable: Graph's ranking within each group
    return out


def cmd_search(a):
    try:
        hits = search_hits(a.text, a.limit)
    except sp_graph.SignInError as e:
        print(e, file=sys.stderr)
        return 6
    except (sp_graph.GraphError, RuntimeError) as e:
        print(e, file=sys.stderr)
        return 1
    if a.json:
        print(json.dumps(hits, ensure_ascii=False))
        return 0
    for title, group in (("Connected", [h for h in hits if h["connected"]]),
                         ("Not connected", [h for h in hits if not h["connected"]])):
        if not group:
            continue
        print(f"{title}:")
        for h in group:
            print(f"  {h['name']}  {h['modified'] or ''}  {h['modified_by'] or ''}".rstrip())
            print(f"    {h['local'] or h['web_url']}")
    if not hits:
        print("No matches.", file=sys.stderr)
    return 0


def register(sub):
    q = sub.add_parser("open", help="the local file of a SharePoint link, path or name")
    q.add_argument("target", help="a SharePoint link, a path in a mount or copy, or a file name")
    g = q.add_mutually_exclusive_group()
    g.add_argument("--print", action="store_true", help="print only the local path (an offline copy first)")
    g.add_argument("--json", action="store_true")
    q.add_argument("--connect", action="store_true", help="connect and mount the library when it isn't")
    q.set_defaults(fn=cmd_open)
    q = sub.add_parser("search", help="find files by name across SharePoint")
    q.add_argument("text")
    q.add_argument("--json", action="store_true")
    q.add_argument("--limit", type=int, default=25)
    q.set_defaults(fn=cmd_search)
