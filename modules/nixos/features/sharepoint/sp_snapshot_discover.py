"""Discovery and list export for `sharepoint snapshot` (Graph side). Stdlib only.

Every Graph call here is a GET; the one POST is the app token request to
the login endpoint. The app secret is revealed by `rclone reveal` into
memory and sent only in that POST body: never in argv of a long-running
process, a log or an exception.
"""
import csv
import io
import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import sharepoint_core as core
import sp_graph

LOGIN_BASE = "https://login.microsoftonline.com"
SCOPE = "https://graph.microsoft.com/.default"
REFRESH_MARGIN = 300  # renew the app token when under 5 minutes are left
MAX_TRIES = 8
DEFAULT_WAIT = 10
MAX_WAIT = 120
HOLD_LIBRARY = "preservation hold library"


def app_remote():
    return os.environ.get("SHAREPOINT_APP_REMOTE") or "sharepoint-app"


class AppGraph(sp_graph.Graph):
    """Graph with an app-only token (client credentials) from the app remote."""

    def __init__(self):
        super().__init__("app")
        self._expires = 0.0

    def ensure_token(self, timeout=60, deadline=None):
        if self._token is None or time.monotonic() > self._expires - REFRESH_MARGIN:
            self._token, self._expires = self._fetch(timeout, deadline)
        return self._token

    @staticmethod
    def _secret(obscured, timeout, deadline):
        try:
            r = subprocess.run(["rclone", "reveal", obscured], capture_output=True, text=True,
                               timeout=sp_graph.time_left(timeout, deadline))
        except subprocess.TimeoutExpired as e:
            raise sp_graph.GraphError("rclone reveal: timed out") from e
        except OSError as e:
            raise sp_graph.GraphError(f"rclone reveal: {e}") from e
        if r.returncode != 0 or not r.stdout.strip():
            raise sp_graph.SignInError("app")
        return r.stdout.strip()

    def _fetch(self, timeout, deadline):
        try:
            conf = sp_graph.rclone_dump(sp_graph.time_left(timeout, deadline)).get(app_remote())
        except subprocess.TimeoutExpired as e:
            raise sp_graph.GraphError("rclone config dump: timed out") from e
        except (OSError, ValueError, subprocess.SubprocessError) as e:
            raise sp_graph.GraphError(f"rclone config dump: {e}") from e
        if not isinstance(conf, dict) or not all(conf.get(k) for k in ("tenant", "client_id", "client_secret")):
            raise sp_graph.SignInError("app")
        form = urllib.parse.urlencode({
            "grant_type": "client_credentials", "scope": SCOPE, "client_id": conf["client_id"],
            "client_secret": self._secret(conf["client_secret"], timeout, deadline)}).encode()
        base = (os.environ.get("SHAREPOINT_LOGIN_URL") or LOGIN_BASE).rstrip("/")
        url = f"{base}/{urllib.parse.quote(conf['tenant'], safe='')}/oauth2/v2.0/token"
        req = urllib.request.Request(url, data=form, method="POST",
                                     headers={"Content-Type": "application/x-www-form-urlencoded"})
        try:
            with urllib.request.urlopen(req, timeout=sp_graph.time_left(timeout, deadline)) as resp:
                status, raw = resp.status, resp.read()
        except urllib.error.HTTPError as e:
            status, raw = e.code, b""
        except (urllib.error.URLError, OSError, ValueError) as e:
            raise sp_graph.GraphError(f"token request: {getattr(e, 'reason', e)}") from e
        if status in (400, 401):
            raise sp_graph.SignInError("app")
        try:
            body = json.loads(raw)
            tok, left = body["access_token"], float(body.get("expires_in") or 3600)
        except (ValueError, KeyError, TypeError) as e:
            raise sp_graph.GraphError(f"token request: unexpected answer (HTTP {status})") from e
        if status != 200 or not isinstance(tok, str) or not tok:
            raise sp_graph.GraphError(f"token request: HTTP {status}")
        return tok, time.monotonic() + left


def graph_for(auth):
    if auth == "user":
        return sp_graph.Graph("read")
    if auth == "app":
        return AppGraph()
    raise ValueError(f"unknown auth mode: {auth}")


def _wait_of(headers):
    try:
        n = float(headers.get("retry-after", ""))
    except ValueError:
        return DEFAULT_WAIT
    return min(max(n, 0), MAX_WAIT)


THROTTLED = (429, 503)  # wait Retry-After, else DEFAULT_WAIT
SERVER_ERRORS = (500, 502, 504)  # back off: Retry-After, else 10 s doubling up to MAX_WAIT


def _backoff(tries):
    return min(DEFAULT_WAIT * 2 ** (tries - 1), MAX_WAIT)


def _get_retrying(g, url, sleep):
    tries, renewed = 0, False
    while True:
        try:
            status, headers, body = g.get(url)
        except sp_graph.GraphError:  # no answer at all (offline, DNS, reset): transient too
            tries += 1
            if tries == MAX_TRIES:
                raise
            sleep(_backoff(tries))
            continue
        if status == 401:
            if renewed:  # a fresh token was refused too: the sign-in is really gone
                raise sp_graph.SignInError(g.kind)
            g.refresh()  # the cached token expired (a run lasts days); not a try
            renewed = True
            continue
        tries += 1
        if status not in THROTTLED + SERVER_ERRORS or tries == MAX_TRIES:
            return status, body
        if status in THROTTLED or headers.get("retry-after"):
            sleep(_wait_of(headers))
        else:
            sleep(_backoff(tries))


def _sleep(seconds):
    time.sleep(seconds)  # a seam: tests replace it


def get_all(g, path, sleep=None):
    """(status, values) of a collection, following @odata.nextLink. 429/503
    wait Retry-After (default 10 s, at most 120 s); 500/502/504 and network
    failures back off (10 s doubling, at most 120 s); 8 tries per page. A
    failing page gives (its status, []); a network failure on the last try
    raises GraphError. A 401 renews the token once (not a try)."""
    values, url = [], path
    while url:
        status, body = _get_retrying(g, url, sleep or _sleep)
        if not 200 <= status < 300:
            return status, []
        if not isinstance(body, dict):
            return status, []
        values.extend(body.get("value") or [])
        url = body.get("@odata.nextLink")
    return 200, values


class HttpError(sp_graph.GraphError):
    """Graph answered, but not 200: `status` tells 403/404 from the rest."""

    def __init__(self, status, what):
        self.status = status
        super().__init__(f"{what}: HTTP {status}")


def _must(status, what):
    if status != 200:
        raise HttpError(status, what)


def _is_personal(s):
    """OneDrives (/personal/) and Loop workspaces (/contentstorage/, shown as
    "My workspace"): not sites, and their drives refuse the site API."""
    url = s.get("webUrl") or ""
    return "/personal/" in url or "/contentstorage/" in url


def _site(raw, parent_id):
    return {"id": raw["id"], "name": raw.get("displayName") or raw["id"], "web_url": raw.get("webUrl") or "",
            "parent_id": parent_id, "access": "ok", "lists_access": "ok", "subsites_access": "ok",
            "error_class": None, "drives": [], "lists": []}


def _drives(raw):
    out = []
    for d in raw:
        if (d.get("name") or "").strip().lower() == HOLD_LIBRARY:
            continue
        out.append({"id": d["id"], "name": d.get("name") or d["id"], "web_url": d.get("webUrl") or "",
                    "bytes": int((d.get("quota") or {}).get("used") or 0)})
    return out


def _lists(raw):
    out = []
    for x in raw:
        info = x.get("list") or {}
        if info.get("hidden") or info.get("template") == "documentLibrary":
            continue
        out.append({"id": x["id"], "name": x.get("displayName") or x["id"], "web_url": x.get("webUrl") or ""})
    return out


def discover(g, auth, sleep=None, progress=None):
    """Every non-personal site (and, recursively, its subsites) with its
    libraries and lists. A site whose drives answer 403/404 is
    "not-accessible" with no libraries or lists; unreadable lists or
    subsites of an otherwise accessible site show as lists_access /
    subsites_access "not-accessible". Any other failure on one site
    (after the retries) makes that site access "failed" (error_class
    "network" or "other"); only failing to list the sites raises.
    `progress(done, total)` is called after each site (total grows as
    subsites turn up)."""
    sel = "$select=id,displayName,webUrl"
    path = f"/sites/getAllSites?{sel}" if auth == "app" else f"/sites?search=*&{sel}"
    status, top = get_all(g, path, sleep)
    _must(status, "list sites")
    sites = {}
    for raw in top:
        if raw.get("id") and not _is_personal(raw):
            sites.setdefault(raw["id"], _site(raw, None))
    queue = list(sites)
    while queue:
        sid = queue.pop(0)
        s = sites[sid]
        try:
            _fill_site(g, s, sites, queue, sel, sleep)
        except sp_graph.GraphError as e:
            s.update(access="failed", error_class="other" if isinstance(e, HttpError) else "network",
                     drives=[], lists=[])
        if progress:
            progress(len(sites) - len(queue), len(sites))
    return list(sites.values())


def _fill_site(g, s, sites, queue, sel, sleep):
    sid = s["id"]
    status, subs = get_all(g, f"/sites/{sid}/sites?{sel}", sleep)
    if status in (403, 404):
        s["subsites_access"] = "not-accessible"
    else:
        _must(status, f"subsites of {sid}")
    for raw in subs if status == 200 else []:
        if not raw.get("id") or raw["id"] == sid or _is_personal(raw):
            continue
        if raw["id"] in sites:
            sites[raw["id"]]["parent_id"] = sites[raw["id"]]["parent_id"] or sid
        else:
            sites[raw["id"]] = _site(raw, sid)
            queue.append(raw["id"])
    status, drives = get_all(g, f"/sites/{sid}/drives?$select=id,name,webUrl,quota", sleep)
    if status in (403, 404):
        s["access"] = s["lists_access"] = "not-accessible"
        return
    _must(status, f"libraries of {sid}")
    s["drives"] = _drives(drives)
    status, lists = get_all(g, f"/sites/{sid}/lists?$select=id,displayName,webUrl,list", sleep)
    if status in (403, 404):
        s["lists_access"] = "not-accessible"
    else:
        _must(status, f"lists of {sid}")
        s["lists"] = _lists(lists)


def _cell(v):
    if v is None:
        return ""
    return v if isinstance(v, str) else json.dumps(v, ensure_ascii=False)


def export_list(g, site_id, list_id, out_base):
    """Write a list's items as <out_base>.json (raw) and .csv; returns
    {"items": n, "attachments": bool}."""
    status, items = get_all(g, f"/sites/{site_id}/lists/{list_id}/items?$expand=fields")
    _must(status, f"items of list {list_id}")
    names = sorted({k for it in items for k in (it.get("fields") or {})} - {"id"})
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(["id", *names])
    for it in items:
        f = it.get("fields") or {}
        w.writerow([_cell(it.get("id")), *(_cell(f.get(n)) for n in names)])
    base = Path(out_base)  # appended, not with_suffix: a list may be called "v1.2 Plan"
    core.write_atomic(str(base.with_name(base.name + ".json")), json.dumps(items, indent=2, ensure_ascii=False) + "\n")
    core.write_atomic(str(base.with_name(base.name + ".csv")), buf.getvalue())
    return {"items": len(items), "attachments": any((it.get("fields") or {}).get("Attachments") for it in items)}
