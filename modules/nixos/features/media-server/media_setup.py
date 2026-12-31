"""First-run setup for the media server (media-server.nix), idempotent.

Subcommands, each run by its own oneshot unit:

  arr-jellyfin  Sonarr/Radarr/Lidarr root folders (Lidarr's: albums
                monitored by hand); Jellyfin's API key for Nixarr (app
                "nixarr-py", the file nixarr-py clients read) and the
                Movies/Shows/Music libraries.
  seerr         Seerr: Jellyfin sign-in as the admin, external URL, library
                selection, Radarr/Sonarr default servers (on the Recyclarr
                profiles), ntfy on "request failed", "initialized".
                Never fails: logs a warning, exits 0.
  settings      Everything else once set in the web UIs: arr logins and
                AllowedHosts, Import Extra Files, Jellyfin and ntfy
                notifications in Sonarr/Radarr/Lidarr, Transmission in
                Lidarr and Prowlarr; Bazarr (Sonarr/Radarr connection, language
                profile, providers, login); Jellyfin library/user options.
                Never fails: logs a warning, exits 0.
  branding      Greenhouse (media-server-branding.nix): Jellyfin's server name,
                Custom CSS and login disclaimer, set to what Nix built. Never
                fails: logs a warning, exits 0.
  profiles      Quota guard: every movie/series and import list on the
                Recyclarr profile, Seerr's Radarr/Sonarr servers too, every
                artist on Lidarr's lossy profile (no upgrades), then the
                arrs' unused built-in profiles deleted so nothing can pick
                them again. Never fails: logs a warning, exits 0.
  sizes         Checks that the size caps Recyclarr was given are what
                Radarr/Sonarr hold: Radarr's quality definitions, Sonarr 5's
                sizes on the quality profile. Run after every Recyclarr
                sync (its ExecStartPost); exits 1 on any mismatch, so a cap
                that didn't land is a failed unit. Changes nothing.
  prowlarr-import  What Prowlarr's search page grabbed (no arr tracks it):
                each finished download in its folder, hardlinked into the
                video (Concerts) or music library by the files it holds,
                once. Exits 1 only on a filing error.
  pinchflat     The YouTube downloader's media profiles (resolution, files,
                Shorts): added when missing, the fields set here put back;
                the rest stays as edited in its UI. Never fails.
  jellyfin-public  Hardening before Tailscale Funnel exposes Jellyfin:
                known proxies (real client addresses), remote bitrate cap,
                admins local-only, a guest user. Exits 1 while incomplete:
                the funnel unit then keeps Funnel closed.

Every step adopts what exists and never duplicates anything. The only things
changed or removed by design are the quality profile choices (`profiles`, and
Seerr's servers in `seerr`): the size caps depend on them.
"""

import argparse
import errno
import hashlib
import json
import logging
import os
import pathlib
import shutil
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

log = logging.getLogger("media-setup")

# Jellyfin device id for this script's own admin session (Nixarr's
# jellyfin-api unit uses its own; one session per user+device).
JELLYFIN_AUTH = 'MediaBrowser Client="media-server-setup", Device="media-server-setup", DeviceId="media-server-setup", Version="1"'
JELLYFIN_KEY_APP = "nixarr-py"
SEERR_JELLYFIN = 2
SEERR_NOT_CONFIGURED = 4
# Jellyfin library types Seerr requests into (not music).
SEERR_COLLECTIONS = ("movies", "tvshows")


class ApiError(Exception):
    def __init__(self, status, message, location=None):
        super().__init__(f"HTTP {status}: {message}")
        self.status = status
        self.location = location


class Form(list):
    """A form-encoded request body: [(key, value), ...], keys may repeat
    (Bazarr's settings API and the arrs' /login read form data, not JSON)."""


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


# No API here answers with a redirect; the arrs' /login does, and where it
# points says whether the password was right.
_OPENER = urllib.request.build_opener(_NoRedirect)


def http(method, url, headers=None, body=None, timeout=30):
    """One JSON (or Form) request; returns the decoded body (None when empty)."""
    data = None
    hdrs = {"Accept": "application/json"}
    hdrs.update(headers or {})
    if isinstance(body, Form):
        data = urllib.parse.urlencode(list(body)).encode()
        hdrs["Content-Type"] = "application/x-www-form-urlencoded"
    elif body is not None:
        data = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with _OPENER.open(req, timeout=timeout) as resp:
            raw = resp.read()
    except urllib.error.HTTPError as e:
        if 300 <= e.code < 400:
            loc = e.headers.get("Location", "")
            raise ApiError(e.code, f"redirect to {loc}", location=loc) from None
        raise ApiError(e.code, e.read().decode(errors="replace")[:300]) from None
    except (urllib.error.URLError, OSError) as e:
        raise ApiError(0, str(e)) from None
    if not raw.strip():
        return None
    try:
        return json.loads(raw)
    except ValueError:
        return raw.decode(errors="replace")


class Api:
    """A base URL plus fixed headers; `transport` is swappable for tests."""

    def __init__(self, base, headers=None, transport=http):
        self.base = base.rstrip("/")
        self.headers = dict(headers or {})
        self.transport = transport

    def call(self, method, path, body=None, query=None):
        url = self.base + path
        if query:
            url += "?" + urllib.parse.urlencode(query)
        return self.transport(method, url, self.headers, body)

    def get(self, path, query=None):
        return self.call("GET", path, query=query)

    def post(self, path, body=None, query=None):
        return self.call("POST", path, body, query)

    def put(self, path, body=None):
        return self.call("PUT", path, body)

    def delete(self, path):
        return self.call("DELETE", path)


def read_secret(path):
    text = pathlib.Path(path).read_text(encoding="utf-8").strip()
    if not text:
        raise ValueError(f"{path} is empty")
    return text


def norm(path):
    return path.rstrip("/") or "/"


def wait_until(probe, what, attempts=60, delay=5, sleep=time.sleep):
    """Call `probe` until it doesn't raise ApiError; return its result."""
    for i in range(attempts):
        try:
            return probe()
        except ApiError as e:
            if i == attempts - 1:
                raise
            log.info("waiting for %s (%s)", what, e)
            sleep(delay)
    return None


# --- Sonarr / Radarr / Lidarr ----------------------------------------------

# Sonarr/Radarr speak API v3, Lidarr v1 (same shapes where both have them).
V3 = "/api/v3"


def ensure_root_folder(arr, name, path):
    folders = arr.get("/api/v3/rootfolder") or []
    if any(norm(f.get("path", "")) == norm(path) for f in folders):
        log.info("%s: root folder %s already there", name, path)
        return False
    arr.post("/api/v3/rootfolder", {"path": path})
    log.info("%s: added root folder %s", name, path)
    return True


def ensure_lidarr_root_folder(arr, path, profile, metadata_profile, api="/api/v1"):
    """Lidarr's root folder needs default profiles. Artists added there
    monitor no album (a whole discography is many GB): each album is
    monitored by hand. An existing folder is adopted as it is."""
    folders = arr.get(f"{api}/rootfolder") or []
    if any(norm(f.get("path", "")) == norm(path) for f in folders):
        log.info("lidarr: root folder %s already there", path)
        return False
    qid = arr_profile_id(arr, profile, api)
    mid = next((p["id"] for p in arr.get(f"{api}/metadataprofile") or [] if p.get("name") == metadata_profile), None)
    if qid is None or mid is None:
        raise ApiError(0, f"no quality profile '{profile}' or metadata profile '{metadata_profile}' yet")
    arr.post(
        f"{api}/rootfolder",
        {
            "name": "Music",
            "path": path,
            "defaultQualityProfileId": qid,
            "defaultMetadataProfileId": mid,
            "defaultMonitorOption": "none",
            "defaultNewItemMonitorOption": "none",
            "defaultTags": [],
        },
    )
    log.info("lidarr: added root folder %s (profile '%s', albums monitored by hand)", path, profile)
    return True


# Profiles each arr creates on a fresh install. Only these are ever deleted,
# and only when nothing uses them.
ARR_BUILTIN_PROFILES = frozenset({"Any", "SD", "HD-720p", "HD-1080p", "Ultra-HD", "HD - 720p/1080p"})
BUILTIN_PROFILES = {"lidarr": frozenset({"Any", "Lossless", "Standard"})}
# kind -> (library endpoint, editor id field)
ARR_ITEMS = {
    "radarr": ("/api/v3/movie", "movieIds"),
    "sonarr": ("/api/v3/series", "seriesIds"),
    "lidarr": ("/api/v1/artist", "artistIds"),
}


def arr_profile_id(arr, name, api=V3):
    """Id of the quality profile called `name`, or None."""
    return next((p["id"] for p in arr.get(f"{api}/qualityprofile") or [] if p.get("name") == name), None)


def move_to_profile(arr, kind, profile_id, api=V3):
    """Put every movie/series/artist and import list on `profile_id`;
    returns the titles moved."""
    path, ids_field = ARR_ITEMS[kind]
    wrong = [i for i in arr.get(path) or [] if i.get("qualityProfileId") != profile_id]
    if wrong:
        arr.put(f"{path}/editor", {ids_field: [i["id"] for i in wrong], "qualityProfileId": profile_id})
        log.info(
            "%s: moved %d title(s) to profile %s: %s",
            kind,
            len(wrong),
            profile_id,
            ", ".join(str(i.get("title") or i.get("artistName")) for i in wrong),
        )
    else:
        log.info("%s: every title already on profile %s", kind, profile_id)
    for il in arr.get(f"{api}/importlist") or []:
        if "qualityProfileId" in il and il["qualityProfileId"] != profile_id:
            arr.put(f"{api}/importlist/{il['id']}", dict(il, qualityProfileId=profile_id))
            log.info("%s: import list '%s' now on profile %s", kind, il.get("name"), profile_id)
    return [i.get("title") or i.get("artistName") for i in wrong]


def ensure_no_upgrades(arr, kind, profile_id, api=V3):
    """Upgrades off on `profile_id` (each one is a second download). For
    Lidarr: Recyclarr owns Sonarr/Radarr's profiles."""
    p = arr.get(f"{api}/qualityprofile/{profile_id}") or {}
    if not p.get("upgradeAllowed"):
        log.info("%s: profile '%s' already without upgrades", kind, p.get("name"))
        return False
    arr.put(f"{api}/qualityprofile/{profile_id}", dict(p, upgradeAllowed=False))
    log.info("%s: profile '%s': upgrades off", kind, p.get("name"))
    return True


def delete_builtin_profiles(arr, kind, keep_id, keep_ids=(), api=V3):
    """Delete the built-in profiles (BUILTIN_PROFILES, else
    ARR_BUILTIN_PROFILES) other than `keep_id`/`keep_ids`. The arr refuses to
    delete a profile still in use (titles, import lists, collections): that
    one is logged and kept."""
    builtins = BUILTIN_PROFILES.get(kind, ARR_BUILTIN_PROFILES)
    deleted = []
    for p in arr.get(f"{api}/qualityprofile") or []:
        if p.get("name") not in builtins or p["id"] == keep_id or p["id"] in keep_ids:
            continue
        try:
            arr.delete(f"{api}/qualityprofile/{p['id']}")
        except ApiError as e:
            log.info("%s: kept built-in profile '%s' (%s)", kind, p.get("name"), e)
            continue
        log.info("%s: deleted unused built-in profile '%s' (id %s)", kind, p.get("name"), p["id"])
        deleted.append(p.get("name"))
    return deleted


# --- Jellyfin --------------------------------------------------------------


def jellyfin_ready(jf):
    def probe():
        info = jf.get("/System/Info/Public")
        if not (info or {}).get("StartupWizardCompleted"):
            # Nixarr's jellyfin-api unit runs the wizard; wait for it.
            raise ApiError(0, "startup wizard not completed yet")
        return info

    return wait_until(probe, "Jellyfin")


def jellyfin_admin_token(jf, username, password):
    auth = jf.call(
        "POST",
        "/Users/AuthenticateByName",
        {"Username": username, "Pw": password},
    )
    return auth["AccessToken"]


def ensure_jellyfin_api_key(jf, username, password, key_file, app=JELLYFIN_KEY_APP):
    """Make sure an API key named `app` exists and `key_file` holds it.

    Reuses the first existing key with that name (Nixarr's own helper would
    add a new one on every run once the file matches).
    """
    key_file = pathlib.Path(key_file)
    current = key_file.read_text(encoding="utf-8").strip() if key_file.is_file() else ""
    token = jellyfin_admin_token(jf, username, password)
    admin = Api(jf.base, {"Authorization": f'{JELLYFIN_AUTH}, Token="{token}"'}, jf.transport)

    def existing():
        items = (admin.get("/Auth/Keys") or {}).get("Items") or []
        return [i["AccessToken"] for i in items if i.get("AppName") == app and i.get("AccessToken")]

    keys = existing()
    if current and current in keys:
        log.info("jellyfin: API key '%s' already in place", app)
        return current
    if not keys:
        admin.post("/Auth/Keys", query={"app": app})
        keys = existing()
        if not keys:
            raise ApiError(0, f"created API key '{app}' but it isn't listed")
        log.info("jellyfin: created API key '%s'", app)
    key_file.write_text(keys[0], encoding="utf-8")
    log.info("jellyfin: wrote API key '%s' to %s", app, key_file)
    return keys[0]


def jellyfin_key_api(base, key, transport=http):
    return Api(base, {"Authorization": f'MediaBrowser Token="{key}"'}, transport)


def ensure_jellyfin_libraries(jf, libraries):
    """Add each {name, collection_type, path} unless its path is already a
    location of some library, or a library of that name exists."""
    folders = jf.get("/Library/VirtualFolders") or []
    added = []
    for lib in libraries:
        path = norm(lib["path"])
        owner = next(
            (f for f in folders if path in {norm(p) for p in f.get("Locations") or []}),
            None,
        )
        if owner is not None:
            log.info("jellyfin: %s already in library '%s'", path, owner.get("Name"))
            continue
        if any(f.get("Name") == lib["name"] for f in folders):
            log.warning(
                "jellyfin: a library named '%s' exists without %s; leaving it alone",
                lib["name"],
                path,
            )
            continue
        jf.post(
            "/Library/VirtualFolders",
            {"LibraryOptions": {"PathInfos": [{"Path": path}]}},
            query={
                "name": lib["name"],
                "collectionType": lib["collection_type"],
                "refreshLibrary": "true",
            },
        )
        log.info("jellyfin: added library '%s' -> %s", lib["name"], path)
        added.append(lib["name"])
    return added


def jellyfin_library_ids(jf, paths):
    """Ids of the Jellyfin libraries that hold any of `paths`."""
    wanted = {norm(p) for p in paths}
    ids = set()
    for f in jf.get("/Library/VirtualFolders") or []:
        if wanted & {norm(p) for p in f.get("Locations") or []} and f.get("ItemId"):
            ids.add(f["ItemId"])
    return ids


def run_arr_jellyfin(cfg, transport=http):
    failed = []
    for name, arr_cfg in (cfg.get("arr") or {}).items():
        try:
            arr = Api(
                arr_cfg["url"],
                {"X-Api-Key": read_secret(arr_cfg["api_key_file"])},
                transport,
            )
            api = arr_cfg.get("api", V3)
            wait_until(lambda: arr.get(f"{api}/system/status"), name)
            if name == "lidarr":
                ensure_lidarr_root_folder(arr, arr_cfg["root_folder"], arr_cfg["profile"], arr_cfg["metadata_profile"], api)
            else:
                for path in [arr_cfg["root_folder"], *arr_cfg.get("extra_root_folders", [])]:
                    ensure_root_folder(arr, name, path)
        except (ApiError, OSError, ValueError) as e:
            log.error("%s: root folder step failed: %s", name, e)
            failed.append(name)

    jf_cfg = cfg.get("jellyfin")
    if jf_cfg:
        try:
            jf = Api(jf_cfg["url"], {"Authorization": JELLYFIN_AUTH}, transport)
            jellyfin_ready(jf)
            key = ensure_jellyfin_api_key(
                jf,
                jf_cfg["admin_username"],
                read_secret(jf_cfg["admin_password_file"]),
                jf_cfg["api_key_file"],
            )
            ensure_jellyfin_libraries(jellyfin_key_api(jf_cfg["url"], key, transport), jf_cfg["libraries"])
        except (ApiError, OSError, ValueError, KeyError) as e:
            log.error("jellyfin: setup failed: %s", e)
            failed.append("jellyfin")
    else:
        log.info("jellyfin: no admin password configured; skipping")
    return failed


# --- Seerr -----------------------------------------------------------------


def pick_profile(profiles, preferred):
    """(id, name, is_fallback): the preferred profile, else the first one."""
    for p in profiles:
        if p.get("name") == preferred:
            return p["id"], p["name"], False
    if not profiles:
        return None, None, True
    p = sorted(profiles, key=lambda p: p["id"])[0]
    return p["id"], p["name"], True


def arr_server_settings(kind, arr_cfg, api_key, profile_id, profile_name):
    s = {
        "name": kind.capitalize(),
        "hostname": arr_cfg["hostname"],
        "port": arr_cfg["port"],
        "apiKey": api_key,
        "useSsl": False,
        "baseUrl": "",
        "activeProfileId": profile_id,
        "activeProfileName": profile_name,
        "activeDirectory": arr_cfg["root_folder"],
        "is4k": False,
        "isDefault": True,
        "externalUrl": "",
        "syncEnabled": True,
        "preventSearch": False,
        "tags": [],
        "tagRequests": False,
    }
    if kind == "radarr":
        s["minimumAvailability"] = "released"
    else:
        s.update(
            {
                "activeAnimeProfileId": profile_id,
                "activeAnimeProfileName": profile_name,
                "activeAnimeDirectory": arr_cfg["root_folder"],
                "animeTags": [],
                "enableSeasonFolders": True,
                "seriesType": "standard",
                "animeSeriesType": "anime",
                "monitorNewItems": "all",
            }
        )
    return s


def seerr_test(seerr, server):
    """Seerr's connection test for `server`: the arr's profiles + root folders."""
    keys = ("hostname", "port", "apiKey", "useSsl", "baseUrl")
    return seerr.post(f"/api/v1/settings/{server['_kind']}/test", {k: server.get(k) for k in keys}) or {}


def ensure_seerr_profiles(seerr, kind, preferred):
    """Every non-4K `kind` server in Seerr uses the arr's `preferred` profile
    (anime profile too, for Sonarr), and exactly one of them is the default.
    Servers are never deleted. Returns the profile ids Seerr still points at
    that aren't `preferred` (servers whose arr lacks it), for the caller to
    keep."""
    servers = [s for s in seerr.get(f"/api/v1/settings/{kind}") or [] if not s.get("is4k")]
    still_used = set()
    for server in servers:
        test = seerr_test(seerr, dict(server, _kind=kind))
        pid, pname, fallback = pick_profile(test.get("profiles") or [], preferred)
        if fallback:
            log.warning(
                "seerr: %s server '%s' has no profile '%s' (Recyclarr not run yet?); keeping '%s'",
                kind,
                server.get("name"),
                preferred,
                server.get("activeProfileName"),
            )
            still_used.add(server.get("activeProfileId"))
            if kind == "sonarr":
                still_used.add(server.get("activeAnimeProfileId"))
            continue
        want = {"activeProfileId": pid, "activeProfileName": pname}
        if kind == "sonarr":
            want.update(activeAnimeProfileId=pid, activeAnimeProfileName=pname)
        if all(server.get(k) == v for k, v in want.items()):
            log.info("seerr: %s server '%s' already on profile '%s'", kind, server.get("name"), pname)
            continue
        old = server.get("activeProfileName")
        server.update(want)
        body = {k: v for k, v in server.items() if k != "id"}
        seerr.put(f"/api/v1/settings/{kind}/{server['id']}", body)
        log.info("seerr: %s server '%s': profile '%s' -> '%s'", kind, server.get("name"), old, pname)

    defaults = [s for s in servers if s.get("isDefault")]
    if servers and not defaults:
        first = min(servers, key=lambda s: s["id"])
        first["isDefault"] = True
        seerr.put(f"/api/v1/settings/{kind}/{first['id']}", {k: v for k, v in first.items() if k != "id"})
        log.info("seerr: %s server '%s' is now the default", kind, first.get("name"))
    elif len(defaults) > 1:
        log.warning(
            "seerr: %d default %s servers (%s); all on profile '%s', fix in Seerr's settings if unintended",
            len(defaults),
            kind,
            ", ".join(str(s.get("name")) for s in defaults),
            preferred,
        )
    return still_used - {None}


def ensure_seerr_arr(seerr, kind, arr_cfg):
    """Add `kind` as Seerr's default server if Seerr has none (non-4K); then
    put every server on the preferred (Recyclarr) profile. When that profile
    isn't there yet, a new server gets the arr's first profile and a later
    run switches it."""
    api_key = read_secret(arr_cfg["api_key_file"])
    servers = [s for s in seerr.get(f"/api/v1/settings/{kind}") or [] if not s.get("is4k")]
    if servers:
        log.info("seerr: %s server already set up", kind)
    else:
        test = seerr_test(
            seerr,
            {"_kind": kind, "hostname": arr_cfg["hostname"], "port": arr_cfg["port"], "apiKey": api_key, "useSsl": False, "baseUrl": ""},
        )
        roots = {norm(r.get("path", "")) for r in test.get("rootFolders") or []}
        if norm(arr_cfg["root_folder"]) not in roots:
            raise ApiError(0, f"{kind} has no root folder {arr_cfg['root_folder']} yet")
        pid, pname, fallback = pick_profile(test.get("profiles") or [], arr_cfg["profile"])
        if pid is None:
            raise ApiError(0, f"{kind} has no quality profiles")
        seerr.post(
            f"/api/v1/settings/{kind}",
            arr_server_settings(kind, arr_cfg, api_key, pid, pname),
        )
        log.info("seerr: added %s as default server (profile '%s')", kind, pname)
        if fallback:
            log.warning("seerr: %s profile '%s' missing (Recyclarr not run yet?); using '%s' for now", kind, arr_cfg["profile"], pname)
            return
    ensure_seerr_profiles(seerr, kind, arr_cfg["profile"])


def ensure_seerr_libraries(seerr, wanted_ids, wanted_names):
    libs = seerr.get("/api/v1/settings/jellyfin/library") or []
    if any(lib.get("enabled") for lib in libs):
        log.info("seerr: libraries already selected")
        return []
    libs = seerr.post("/api/v1/settings/jellyfin/library/sync") or []
    enabled = []
    for lib in libs:
        if lib.get("id") in wanted_ids or (not wanted_ids and lib.get("name") in wanted_names):
            seerr.put(f"/api/v1/settings/jellyfin/library/{lib['id']}", {"enabled": True})
            enabled.append(lib.get("name"))
    if enabled:
        log.info("seerr: enabled libraries %s", ", ".join(enabled))
    else:
        log.warning("seerr: none of the Movies/Shows libraries found in Jellyfin yet")
    return enabled


def run_seerr(cfg, transport=http):
    s = cfg["seerr"]
    public_api = Api(s["url"], transport=transport)
    public = wait_until(lambda: public_api.get("/api/v1/settings/public"), "Seerr")

    if public.get("mediaServerType") == SEERR_NOT_CONFIGURED:
        jf_cfg = cfg.get("jellyfin")
        if not jf_cfg:
            log.warning("seerr: not signed in to Jellyfin and no admin password configured; skipping")
            return
        public_api.post(
            "/api/v1/auth/jellyfin",
            {
                "username": jf_cfg["admin_username"],
                "password": read_secret(jf_cfg["admin_password_file"]),
                "hostname": s["jellyfin_host"],
                "port": s["jellyfin_port"],
                "useSsl": False,
                "urlBase": "",
                "serverType": SEERR_JELLYFIN,
            },
        )
        log.info("seerr: signed in to Jellyfin as '%s'", jf_cfg["admin_username"])
    elif public.get("mediaServerType") != SEERR_JELLYFIN:
        log.warning("seerr: media server type %s isn't Jellyfin; skipping", public.get("mediaServerType"))
        return

    seerr = Api(s["url"], {"X-Api-Key": read_secret(s["api_key_file"])}, transport)

    steps = []

    def step(name, fn):
        try:
            fn()
        except (ApiError, OSError, ValueError, KeyError, TypeError) as e:
            log.warning("seerr: %s step failed (retried next run): %s", name, e)
            steps.append(name)

    def external_url():
        jf = seerr.get("/api/v1/settings/jellyfin") or {}
        if jf.get("externalHostname"):
            log.info("seerr: Jellyfin external URL already set (%s)", jf["externalHostname"])
            return
        seerr.post("/api/v1/settings/jellyfin", {"externalHostname": s["external_url"]})
        log.info("seerr: Jellyfin external URL -> %s", s["external_url"])

    def libraries():
        ids = set()
        jf_cfg = cfg.get("jellyfin")
        if jf_cfg and pathlib.Path(jf_cfg["api_key_file"]).is_file():
            try:
                key = read_secret(jf_cfg["api_key_file"])
                ids = jellyfin_library_ids(
                    jellyfin_key_api(jf_cfg["url"], key, transport),
                    [lib["path"] for lib in jf_cfg["libraries"] if lib["collection_type"] in SEERR_COLLECTIONS],
                )
            except (ApiError, ValueError) as e:
                log.info("seerr: can't ask Jellyfin for library ids (%s); matching by name", e)
        names = {lib["name"] for lib in s["libraries"]}
        ensure_seerr_libraries(seerr, ids, names)

    if s.get("ntfy"):
        step("ntfy", lambda: ensure_seerr_ntfy(seerr, s["ntfy"]["url"], s["ntfy"]["topic"]))
    step("external URL", external_url)
    step("libraries", libraries)
    for kind in ("radarr", "sonarr"):
        if kind in s:
            step(kind, lambda kind=kind: ensure_seerr_arr(seerr, kind, s[kind]))

    def initialize():
        if seerr.get("/api/v1/settings/public").get("initialized"):
            return
        seerr.post("/api/v1/settings/initialize")
        log.info("seerr: marked initialized")

    if not steps:
        step("initialize", initialize)
    if steps:
        log.warning("seerr: incomplete (%s); the next run retries", ", ".join(steps))


def run_profiles(cfg, transport=http):
    """The quota guard: titles, import lists and Seerr's servers on the
    Recyclarr profiles; then unused built-in profiles deleted (only when
    Seerr was checked, so none of its servers is left on a deleted one)."""
    s = cfg.get("seerr") or {}
    seerr_keep = None  # kind -> ids Seerr still uses; None: Seerr unchecked
    try:
        seerr = Api(s["url"], {"X-Api-Key": read_secret(s["api_key_file"])}, transport)
        seerr.get("/api/v1/settings/public")
        seerr_keep = {}
        for kind in ("radarr", "sonarr"):
            if kind in s:
                seerr_keep[kind] = ensure_seerr_profiles(seerr, kind, s[kind]["profile"])
    except (ApiError, OSError, ValueError, KeyError, TypeError) as e:
        log.warning("seerr: profile check skipped (built-in profiles kept this run): %s", e)
        seerr_keep = None

    for kind, arr_cfg in (cfg.get("arr") or {}).items():
        try:
            arr = Api(arr_cfg["url"], {"X-Api-Key": read_secret(arr_cfg["api_key_file"])}, transport)
            api = arr_cfg.get("api", V3)
            pid = arr_profile_id(arr, arr_cfg["profile"], api)
            if pid is None:
                log.warning("%s: profile '%s' missing (Recyclarr not run yet?); nothing moved", kind, arr_cfg["profile"])
                continue
            if arr_cfg.get("no_upgrades"):
                ensure_no_upgrades(arr, kind, pid, api)
            move_to_profile(arr, kind, pid, api)
            # Seerr only holds Radarr/Sonarr profiles.
            if seerr_keep is not None or kind not in s:
                delete_builtin_profiles(arr, kind, pid, (seerr_keep or {}).get(kind, set()), api)
        except (ApiError, OSError, ValueError, KeyError, TypeError) as e:
            log.warning("%s: profile step failed (retried next run): %s", kind, e)


# --- sizes: did Recyclarr's size caps land? ---------------------------------

# Radarr/Sonarr store MB per minute with one decimal; a little slack for floats.
SIZE_SLACK = 0.05


def held_sizes(arr, size_cfg):
    """quality name -> (min, max, preferred) as the arr holds them: Radarr's
    (and Sonarr 4's) global quality definitions, or with `profile_api` the
    items of quality profile `profile` (Sonarr 5 stores sizes per profile).
    None stands for unlimited."""

    def triple(x):
        return (x.get("minSize"), x.get("maxSize"), x.get("preferredSize"))

    if "profile_api" not in size_cfg:
        return {(d.get("quality") or {}).get("name"): triple(d) for d in arr.get(f"{V3}/qualitydefinition") or []}
    api = size_cfg["profile_api"]
    profile = next((p for p in arr.get(f"{api}/qualityprofile") or [] if p.get("name") == size_cfg["profile"]), None)
    if profile is None:
        raise ApiError(0, f"quality profile '{size_cfg['profile']}' missing")
    held = {}

    def walk(items):
        for i in items or []:
            if i.get("quality"):
                held[i["quality"].get("name")] = triple(i)
            walk(i.get("items"))

    walk(profile.get("items"))
    return held


def size_mismatches(held, wanted):
    """What differs between `wanted` ([{name, min, max, preferred}]) and
    `held` (held_sizes): one line each."""
    bad = []
    for q in wanted:
        have = held.get(q["name"])
        if have is None:
            bad.append(f"{q['name']}: no size held")
            continue
        for field, got in zip(("min", "max", "preferred"), have):
            if got is None or abs(got - q[field]) > SIZE_SLACK:
                bad.append(f"{q['name']}: {field} {'unlimited' if got is None else got}, want {q[field]}")
    return bad


def run_sizes(cfg, transport=http, environ=os.environ):
    """Every configured arr's sizes checked; returns the mismatches (and
    unreachable arrs) as lines, empty when every cap is in place."""
    failed = []
    for kind, c in (cfg.get("sizes") or {}).items():
        try:
            arr = Api(c["url"], {"X-Api-Key": environ[c["api_key_env"]]}, transport)
            bad = size_mismatches(held_sizes(arr, c), c["qualities"])
        except (ApiError, OSError, ValueError, KeyError, TypeError) as e:
            failed.append(f"{kind}: sizes unreadable: {e}")
            continue
        if bad:
            failed += [f"{kind}: {b}" for b in bad]
        else:
            log.info("%s: sizes in place (%s)", kind, ", ".join(f"{q['name']} max {q['max']}" for q in c["qualities"]))
    return failed


# --- settings: what used to be clicked in the web UIs -----------------------

# What the arrs return instead of a stored secret (Sonarr 5 masks passwords
# and API-key fields; sending it back means "unchanged").
MASK = "********"


def split_list(text):
    return [x.strip() for x in (text or "").split(",") if x.strip()]


def arr_password_ok(arr, username, password):
    """Whether `username`/`password` signs in to the arr's web UI: /login
    redirects to ...loginFailed=true when it doesn't (no session is kept)."""
    try:
        arr.post("/login", Form([("username", username), ("password", password)]))
    except ApiError as e:
        if e.location is not None:
            return "loginFailed" not in e.location
        raise
    return True


def ensure_arr_auth(arr, kind, api, username, allowed_hosts, password=None):
    """Forms login as `username` (password from sops, when given) and exactly
    `allowed_hosts`. Without a password only AllowedHosts is managed: the
    login set by hand stays. Returns the changed keys."""
    host = arr.get(f"{api}/config/host") or {}
    changes = {}
    if sorted(set(split_list(host.get("allowedHosts")))) != sorted(set(allowed_hosts)):
        changes["allowedHosts"] = ", ".join(allowed_hosts)
    if password:
        if (host.get("authenticationMethod") or "").lower() != "forms":
            changes["authenticationMethod"] = "forms"
        if (host.get("username") or "").lower() != username.lower() or not arr_password_ok(arr, username, password):
            changes.update(username=username, password=password, passwordConfirmation=password)
    if not changes:
        log.info("%s: login and AllowedHosts already in place", kind)
        return []
    # The rest exactly as read (as the UI does: a masked/hashed password
    # sent back unchanged keeps the stored one).
    arr.put(f"{api}/config/host/{host.get('id', 1)}", dict(host, **changes))
    log.info("%s: updated %s", kind, ", ".join(k for k in changes if k != "passwordConfirmation"))
    return sorted(changes)


ARR_VIDEO = ("radarr", "sonarr")


def ensure_media_management(arr, kind, extensions):
    """Import Extra Files (subtitles next to the video) on, hardlinks kept."""
    mm = arr.get("/api/v3/config/mediamanagement") or {}
    want = {"importExtraFiles": True, "copyUsingHardlinks": True}
    changes = {k: v for k, v in want.items() if mm.get(k) != v}
    if split_list(mm.get("extraFileExtensions")) != split_list(extensions):
        changes["extraFileExtensions"] = extensions
    if not changes:
        log.info("%s: media management already in place", kind)
        return []
    arr.put(f"/api/v3/config/mediamanagement/{mm.get('id', 1)}", dict(mm, **changes))
    log.info("%s: media management: %s", kind, ", ".join(f"{k}={v}" for k, v in changes.items()))
    return sorted(changes)


# Library-changing events (both arrs' names; each arr has its own subset).
NOTIFY_EVENTS = (
    "onDownload",
    "onUpgrade",
    "onImportComplete",
    "onRename",
    "onSeriesDelete",
    "onEpisodeFileDelete",
    "onEpisodeFileDeleteForUpgrade",
    "onMovieDelete",
    "onMovieFileDelete",
    "onMovieFileDeleteForUpgrade",
    "onReleaseImport",
    "onAlbumDelete",
    "onArtistDelete",
    "onTrackRetag",
)


def ensure_jellyfin_notification(arr, kind, host, port, api_key, name="Jellyfin", api=V3):
    """An Emby/Jellyfin connection (MediaBrowser) that refreshes the library
    on every import/rename/delete. Adopts the first existing one."""
    existing = [n for n in arr.get(f"{api}/notification") or [] if n.get("implementation") == "MediaBrowser"]
    if existing:
        n, new = existing[0], False
    else:
        schema = next(
            (s for s in arr.get(f"{api}/notification/schema") or [] if s.get("implementation") == "MediaBrowser"),
            None,
        )
        if schema is None:
            raise ApiError(0, "no MediaBrowser (Emby/Jellyfin) notification in the schema")
        n, new = dict(schema, name=name), True
    want = {"host": host, "port": port, "useSsl": False, "apiKey": api_key, "updateLibrary": True}
    changed = []
    for f in n.get("fields") or []:
        k = f.get("name")
        if k not in want or f.get("value") == want[k] or (k == "apiKey" and f.get("value") == MASK):
            continue
        f["value"] = want[k]
        changed.append(k)
    for ev in NOTIFY_EVENTS:
        if n.get("supports" + ev[0].upper() + ev[1:]) and not n.get(ev):
            n[ev] = True
            changed.append(ev)
    if new:
        arr.post(f"{api}/notification", n)
        log.info("%s: added Jellyfin notification (%s:%s)", kind, host, port)
        return ["added"]
    if changed:
        arr.put(f"{api}/notification/{n['id']}", n)
        log.info("%s: Jellyfin notification '%s': %s", kind, n.get("name"), ", ".join(changed))
    else:
        log.info("%s: Jellyfin notification '%s' already in place", kind, n.get("name"))
    return changed


# Phone pushes (ntfy): "ready to watch/listen" and failures only (Lidarr:
# onReleaseImport = album imported, onImportFailure = needs manual import).
NTFY_EVENTS = ("onDownload", "onUpgrade", "onHealthIssue", "onManualInteractionRequired", "onReleaseImport", "onImportFailure")


def ensure_arr_ntfy(arr, kind, server_url, topic, click_url=None, name="ntfy", api=V3):
    """An ntfy connection on `topic`: file imported/upgraded, health errors
    (not warnings) and imports needing manual action; every other event off
    (no grabs). Adopts an ntfy connection already on the topic (else the
    first ntfy one)."""
    ntfys = [n for n in arr.get(f"{api}/notification") or [] if n.get("implementation") == "Ntfy"]
    on_topic = [n for n in ntfys if topic in (next((f.get("value") for f in n.get("fields") or [] if f.get("name") == "topics"), None) or [])]
    if on_topic or ntfys:
        n, new = (on_topic or ntfys)[0], False
    else:
        schema = next((x for x in arr.get(f"{api}/notification/schema") or [] if x.get("implementation") == "Ntfy"), None)
        if schema is None:
            raise ApiError(0, "no Ntfy notification in the schema")
        n, new = dict(schema, name=name), True
    want = {"serverUrl": server_url, "topics": [topic]}
    if click_url:
        want["clickUrl"] = click_url
    changed = []
    for f in n.get("fields") or []:
        k = f.get("name")
        if k in want and f.get("value") != want[k]:
            f["value"] = want[k]
            changed.append(k)
    for key in [k for k in n if k.startswith("supportsOn")]:
        ev = "on" + key.removeprefix("supportsOn")
        value = bool(n[key]) and ev in NTFY_EVENTS
        if n.get(ev, False) != value:
            n[ev] = value
            changed.append(ev)
    if n.get("includeHealthWarnings"):
        n["includeHealthWarnings"] = False
        changed.append("includeHealthWarnings")
    if new:
        arr.post(f"{api}/notification", n)
        log.info("%s: added ntfy notification (%s/%s)", kind, server_url, topic)
        return ["added"]
    if changed:
        arr.put(f"{api}/notification/{n['id']}", n)
        log.info("%s: ntfy notification '%s': %s", kind, n.get("name"), ", ".join(changed))
    else:
        log.info("%s: ntfy notification '%s' already in place", kind, n.get("name"))
    return changed


def ensure_download_client(arr, kind, implementation, fields, name=None, api=V3):
    """A download client of `implementation` (e.g. Transmission) with
    `fields`, enabled. Adopts the first existing one of that kind; other
    fields stay as they are."""
    existing = [c for c in arr.get(f"{api}/downloadclient") or [] if c.get("implementation") == implementation]
    if existing:
        c, new = existing[0], False
    else:
        schema = next((x for x in arr.get(f"{api}/downloadclient/schema") or [] if x.get("implementation") == implementation), None)
        if schema is None:
            raise ApiError(0, f"no {implementation} download client in the schema")
        c, new = dict(schema, name=name or implementation), True
    changed = [] if c.get("enable") else ["enable"]
    c["enable"] = True
    for f in c.get("fields") or []:
        k = f.get("name")
        if k in fields and f.get("value") != fields[k]:
            f["value"] = fields[k]
            changed.append(k)
    if new:
        arr.post(f"{api}/downloadclient", c)
        log.info("%s: added %s download client", kind, implementation)
        return ["added"]
    if changed:
        arr.put(f"{api}/downloadclient/{c['id']}", c)
        log.info("%s: %s download client '%s': %s", kind, implementation, c.get("name"), ", ".join(changed))
    else:
        log.info("%s: %s download client '%s' already in place", kind, implementation, c.get("name"))
    return changed


SEERR_MEDIA_FAILED = 16


def ensure_seerr_ntfy(seerr, server_url, topic):
    """Seerr's ntfy agent on, posting to `topic`, with "request failed"
    (adding to Radarr/Sonarr failed) among its types; other types chosen
    by hand stay."""
    cur = seerr.get("/api/v1/settings/notifications/ntfy") or {}
    opts = dict(cur.get("options") or {})
    want = dict(cur)
    want["enabled"] = True
    want["types"] = (cur.get("types") or 0) | SEERR_MEDIA_FAILED
    opts.update(url=server_url, topic=topic)
    want["options"] = opts
    if want == cur:
        log.info("seerr: ntfy already in place")
        return False
    seerr.post("/api/v1/settings/notifications/ntfy", want)
    log.info("seerr: ntfy -> %s/%s (request failed)", server_url, topic)
    return True


# Bazarr ---------------------------------------------------------------------

BAZARR_MANAGED_PROVIDERS = ("embeddedsubtitles", "yifysubtitles", "subtitlecat", "opensubtitlescom", "subdl")


def bazarr_post(bz, pairs):
    if pairs:
        bz.post("/api/system/settings", Form(pairs))


def bazarr_arr_pairs(current, kind, arr_cfg, api_key):
    """Form pairs connecting Bazarr to Sonarr/Radarr, only what differs."""
    sect = current.get(kind) or {}
    want = {"ip": arr_cfg["ip"], "port": arr_cfg["port"], "base_url": "/", "ssl": False, "apikey": api_key}
    pairs = [(f"settings-{kind}-{k}", str(v).lower() if isinstance(v, bool) else str(v)) for k, v in want.items() if sect.get(k) != v]
    if not (current.get("general") or {}).get(f"use_{kind}"):
        pairs.append((f"settings-general-use_{kind}", "true"))
    return pairs


def ensure_bazarr_languages(bz, codes):
    """`codes` (ISO 639-1) enabled, on top of whatever is enabled already
    (Bazarr's post replaces the enabled set)."""
    langs = bz.get("/api/system/languages") or []
    enabled = {lang["code2"] for lang in langs if lang.get("enabled")}
    if set(codes) <= enabled:
        return []
    bz.post("/api/system/settings", Form([("languages-enabled", c) for c in sorted(enabled | set(codes))]))
    log.info("bazarr: enabled languages %s", ", ".join(sorted(set(codes) - enabled)))
    return sorted(set(codes) - enabled)


def bazarr_profile_item(i, code):
    return {"id": i, "language": code, "forced": "False", "hi": "False", "audio_exclude": "False", "audio_only_include": "False"}


def ensure_bazarr_profile(bz, name, codes):
    """The language profile `name` (adopted by name, never rewritten);
    returns its id. Bazarr's post deletes every profile it isn't sent, so
    the existing ones go back with it."""
    profiles = bz.get("/api/system/languages/profiles") or []
    for p in profiles:
        if p.get("name") == name:
            log.info("bazarr: language profile '%s' already there (id %s)", name, p["profileId"])
            return p["profileId"]
    pid = max((p["profileId"] for p in profiles), default=0) + 1
    new = {
        "profileId": pid,
        "name": name,
        "cutoff": None,
        "items": [bazarr_profile_item(i, c) for i, c in enumerate(codes, 1)],
        "mustContain": [],
        "mustNotContain": [],
        "originalFormat": False,
        "tag": None,
    }
    bz.post("/api/system/settings", Form([("languages-profiles", json.dumps(profiles + [new]))]))
    log.info("bazarr: added language profile '%s' (%s), id %s", name, ", ".join(codes), pid)
    return pid


def bazarr_general_pairs(current, profile_id, providers, creds, auth):
    """Form pairs for defaults, providers, provider accounts and login;
    only what differs from `current` (GET /api/system/settings)."""
    general = current.get("general") or {}
    pairs = []
    for kind in ("serie", "movie"):
        if general.get(f"{kind}_default_enabled") is not True:
            pairs.append((f"settings-general-{kind}_default_enabled", "true"))
        if str(general.get(f"{kind}_default_profile")) != str(profile_id):
            pairs.append((f"settings-general-{kind}_default_profile", str(profile_id)))

    have = list(general.get("enabled_providers") or [])
    want = [p for p in have if p not in BAZARR_MANAGED_PROVIDERS] + list(providers)
    if sorted(have) != sorted(want):
        pairs += [("settings-general-enabled_providers", p) for p in want] or [("settings-general-enabled_providers", "")]

    for key, value in creds.items():  # "opensubtitlescom-username": "..."
        sect, field = key.split("-", 1)
        if (current.get(sect) or {}).get(field) != value:
            pairs.append((f"settings-{key}", value))

    if auth:
        cur = current.get("auth") or {}
        if cur.get("type") != "form":
            pairs.append(("settings-auth-type", "form"))
        if cur.get("username") != auth["username"]:
            pairs.append(("settings-auth-username", auth["username"]))
        # Bazarr stores md5(password) and hashes what it's sent.
        if cur.get("password") != hashlib.md5(auth["password"].encode()).hexdigest():
            pairs.append(("settings-auth-password", auth["password"]))
    return pairs


def apply_bazarr_profile(bz, kind, profile_id):
    """Titles Bazarr has with no language profile get `profile_id` (titles
    given another profile by hand keep it)."""
    path, id_key, form_key = {
        "series": ("/api/series", "sonarrSeriesId", "seriesid"),
        "movies": ("/api/movies", "radarrId", "radarrid"),
    }[kind]
    items = (bz.get(path, {"start": 0, "length": -1}) or {}).get("data") or []
    bare = [i[id_key] for i in items if i.get("profileId") in (None, 0) and i.get(id_key) is not None]
    if bare:
        bz.post(path, Form([(form_key, str(i)) for i in bare] + [("profileid", str(profile_id)) for _ in bare]))
        log.info("bazarr: %d %s now on language profile %s", len(bare), kind, profile_id)
    return bare


def run_bazarr(b, transport=http):
    """Languages, profile, defaults, providers and login first, then the
    Sonarr/Radarr connection: Bazarr's first sync then already gives every
    title the default profile; titles synced earlier without one get it."""
    bz = Api(b["url"], {"X-API-KEY": read_secret(b["api_key_file"])}, transport)
    wait_until(lambda: bz.get("/api/system/settings"), "Bazarr", attempts=12)

    ensure_bazarr_languages(bz, b["languages"])
    pid = ensure_bazarr_profile(bz, b["profile"], b["languages"])

    creds = {key: read_secret(path) for key, path in (b.get("credential_files") or {}).items()}
    auth = None
    if b.get("password_file"):
        auth = {"username": b["username"], "password": read_secret(b["password_file"])}
    current = bz.get("/api/system/settings") or {}
    pairs = bazarr_general_pairs(current, pid, b["providers"], creds, auth)
    if pairs:
        bazarr_post(bz, pairs)
        log.info("bazarr: updated %s", ", ".join(sorted({k for k, _ in pairs})))
    else:
        log.info("bazarr: defaults, providers and login already in place")

    for kind in ("sonarr", "radarr"):
        if kind in b:
            pairs = bazarr_arr_pairs(current, kind, b[kind], read_secret(b[kind]["api_key_file"]))
            if pairs:
                bazarr_post(bz, pairs)
                log.info("bazarr: %s connection: %s", kind, ", ".join(k.split("-")[-1] for k, _ in pairs))
            else:
                log.info("bazarr: %s connection already in place", kind)

    for kind in ("series", "movies"):
        apply_bazarr_profile(bz, kind, pid)


# Jellyfin options -----------------------------------------------------------


def ensure_jellyfin_library_options(jf, paths, subtitle_languages):
    """Real-time monitoring on the libraries holding `paths`; subtitle
    download languages there when none are set."""
    wanted = {norm(p) for p in paths}
    changed = []
    for f in jf.get("/Library/VirtualFolders") or []:
        if not wanted & {norm(p) for p in f.get("Locations") or []}:
            continue
        opts = dict(f.get("LibraryOptions") or {})
        diff = []
        if not opts.get("EnableRealtimeMonitor"):
            opts["EnableRealtimeMonitor"] = True
            diff.append("real-time monitoring")
        if not opts.get("SubtitleDownloadLanguages"):
            opts["SubtitleDownloadLanguages"] = list(subtitle_languages)
            diff.append("subtitle languages")
        if diff:
            jf.post("/Library/VirtualFolders/LibraryOptions", {"Id": f["ItemId"], "LibraryOptions": opts})
            log.info("jellyfin: library '%s': %s", f.get("Name"), ", ".join(diff))
            changed.append(f.get("Name"))
        else:
            log.info("jellyfin: library '%s' options already in place", f.get("Name"))
    return changed


def ensure_jellyfin_server_options(jf, metadata_language, metadata_country, subtitle_language):
    """Metadata language/country when unset; each user's preferred subtitle
    language when unset (a user's own choice stays)."""
    conf = jf.get("/System/Configuration") or {}
    want = {"PreferredMetadataLanguage": metadata_language, "MetadataCountryCode": metadata_country}
    diff = {k: v for k, v in want.items() if not conf.get(k)}
    if diff:
        jf.post("/System/Configuration", dict(conf, **diff))
        log.info("jellyfin: %s", ", ".join(f"{k}={v}" for k, v in diff.items()))
    users = []
    for u in jf.get("/Users") or []:
        uc = dict(u.get("Configuration") or {})
        if uc.get("SubtitleLanguagePreference"):
            continue
        uc["SubtitleLanguagePreference"] = subtitle_language
        jf.post(f"/Users/{u['Id']}/Configuration", uc)
        log.info("jellyfin: user '%s' prefers %s subtitles", u.get("Name"), subtitle_language)
        users.append(u.get("Name"))
    return sorted(diff), users


# --- jellyfin-public: hardening before Tailscale Funnel opens Jellyfin ------
#
# Funnel (like serve) reaches Jellyfin as an HTTP proxy on 127.0.0.1, and
# Jellyfin treats loopback as local: without KnownProxies every request from
# the internet would look local (no remote bitrate cap, admin remote block
# void). tailscaled sets X-Forwarded-For to the real source (the public
# client for Funnel, the 100.x/fd7a: address for tailnet clients), replacing
# any the client sent, so trusting 127.0.0.1 as a proxy is safe; the tailnet
# ranges go into LocalNetworkSubnets so tailnet clients stay local.
# Jellyfin reads KnownProxies only at startup: the live check below asks
# /System/Endpoint with a forged public X-Forwarded-For and restarts Jellyfin
# once when it still answers "local".

PUBLIC_TEST_IP = "203.0.113.7"  # TEST-NET-3: never local

# Guest policy: plays Movies/Shows from anywhere, nothing else.
GUEST_POLICY = {
    "IsAdministrator": False,
    "IsHidden": True,
    "EnableRemoteAccess": True,
    "EnableMediaPlayback": True,
    "EnableAudioPlaybackTranscoding": True,
    "EnableVideoPlaybackTranscoding": True,
    "EnablePlaybackRemuxing": True,
    "ForceRemoteSourceTranscoding": False,
    # A download is the whole file, past the bitrate cap.
    "EnableContentDownloading": False,
    "EnableContentDeletion": False,
    "EnableContentDeletionFromFolders": [],
    "EnableCollectionManagement": False,
    "EnableSubtitleManagement": False,
    "EnableLyricManagement": False,
    "EnableLiveTvManagement": False,
    "EnableLiveTvAccess": False,
    "EnableRemoteControlOfOtherUsers": False,
    "EnableSharedDeviceControl": False,
    "EnablePublicSharing": False,
    "EnableMediaConversion": False,
    "EnableSyncTranscoding": False,
    "EnableAllChannels": False,
    "EnabledChannels": [],
    "EnableAllFolders": False,
}


def guid(value):
    return str(value or "").replace("-", "").lower()


def ensure_jellyfin_network(jf, known_proxies, lan_subnets):
    """KnownProxies ⊇ `known_proxies`, LocalNetworkSubnets ⊇ `lan_subnets`
    (an empty list means "RFC 1918 + loopback" to Jellyfin; `lan_subnets`
    carries those, so nothing local turns remote), server-wide remote access
    on. Returns the changed keys."""
    net = jf.get("/System/Configuration/network") or {}
    changes = {}
    for key, want in (("KnownProxies", known_proxies), ("LocalNetworkSubnets", lan_subnets)):
        have = list(net.get(key) or [])
        missing = [x for x in want if x not in have]
        if missing:
            changes[key] = have + missing
    if net.get("EnableRemoteAccess") is False:
        changes["EnableRemoteAccess"] = True
    if changes:
        jf.post("/System/Configuration/network", dict(net, **changes))
        log.info("jellyfin: network: %s", ", ".join(f"{k}={v}" for k, v in changes.items()))
    else:
        log.info("jellyfin: network (known proxies, LAN subnets) already in place")
    return sorted(changes)


def jellyfin_sees_forwarded(jf):
    """Whether Jellyfin takes X-Forwarded-For from loopback: a forged public
    address must come out as neither local nor in-network."""
    probe = Api(jf.base, dict(jf.headers, **{"X-Forwarded-For": PUBLIC_TEST_IP}), jf.transport)
    ep = probe.get("/System/Endpoint") or {}
    return not ep.get("IsLocal") and not ep.get("IsInNetwork")


def ensure_forwarded_live(jf, sleep=time.sleep):
    """KnownProxies only applies after a restart: restart once if needed."""
    if jellyfin_sees_forwarded(jf):
        log.info("jellyfin: forwarded client addresses honoured")
        return False
    log.info("jellyfin: known proxies not live yet; restarting Jellyfin")
    try:
        jf.post("/System/Restart")
    except ApiError as e:
        if e.status != 0:  # 0: the connection dropped as it went down
            raise
    sleep(10)
    wait_until(lambda: jf.get("/System/Info/Public"), "Jellyfin restart", sleep=sleep)
    if not wait_until(lambda: jellyfin_sees_forwarded(jf), "Jellyfin restart", sleep=sleep):
        raise ApiError(0, "Jellyfin still treats proxied requests as local after a restart")
    log.info("jellyfin: restarted; forwarded client addresses honoured")
    return True


def ensure_jellyfin_remote_bitrate(jf, bps):
    conf = jf.get("/System/Configuration") or {}
    if conf.get("RemoteClientBitrateLimit") == bps:
        log.info("jellyfin: server remote bitrate limit already %s bit/s", bps)
        return False
    jf.post("/System/Configuration", dict(conf, RemoteClientBitrateLimit=bps))
    log.info("jellyfin: server remote bitrate limit -> %s bit/s", bps)
    return True


def set_policy(jf, user, want, sets=()):
    """POST the user's policy with `want` applied when anything differs
    (`sets`: list keys compared as unordered GUID sets). Returns the keys."""
    policy = dict(user.get("Policy") or {})
    diff = []
    for k, v in want.items():
        if k in sets:
            same = {guid(x) for x in policy.get(k) or []} == {guid(x) for x in v}
        else:
            same = policy.get(k) == v
        if not same:
            policy[k] = v
            diff.append(k)
    if diff:
        jf.post(f"/Users/{user['Id']}/Policy", policy)
        log.info("jellyfin: user '%s' policy: %s", user.get("Name"), ", ".join(diff))
    return diff


def ensure_admins_local_only(jf):
    """Every administrator signs in from loopback/LAN/tailnet only: Jellyfin
    answers "Forbidden" to a remote admin sign-in before counting the
    attempt, so the internet can neither guess nor lock out an admin."""
    changed = []
    for u in jf.get("/Users") or []:
        if (u.get("Policy") or {}).get("IsAdministrator") and set_policy(jf, u, {"EnableRemoteAccess": False}):
            changed.append(u.get("Name"))
    if not changed:
        log.info("jellyfin: administrators already local-only")
    return changed


def ensure_guest_user(jf, name, password, applied_file):
    """The guest user, created with `password`; the password is re-set only
    when it changed in sops (a reset signs the guest out everywhere), tracked
    by a hash in `applied_file`. Returns the user."""
    applied_file = pathlib.Path(applied_file)
    digest = hashlib.sha256(f"jellyfin-guest:{name}:{password}".encode()).hexdigest()
    user = next((u for u in jf.get("/Users") or [] if (u.get("Name") or "").lower() == name.lower()), None)
    if user is None:
        user = jf.post("/Users/New", {"Name": name, "Password": password})
        log.info("jellyfin: created guest user '%s'", name)
    elif (user.get("Policy") or {}).get("IsAdministrator"):
        raise ApiError(0, f"user '{name}' is an administrator; pick another guest name")
    elif not applied_file.is_file() or applied_file.read_text(encoding="utf-8").strip() != digest:
        jf.post("/Users/Password", {"NewPw": password}, query={"userId": user["Id"]})
        log.info("jellyfin: guest '%s' password set from sops", name)
    applied_file.write_text(digest, encoding="utf-8")
    if (user.get("Policy") or {}).get("IsDisabled"):
        log.warning("jellyfin: guest '%s' is disabled (locked out after failed sign-ins?); re-enable it in Dashboard → Users", name)
    return user


def ensure_guest_policy(jf, user, library_ids, bps, login_attempts, max_sessions):
    if not library_ids:
        raise ApiError(0, "no Movies/Shows library in Jellyfin yet; guest would see nothing")
    want = dict(
        GUEST_POLICY,
        EnabledFolders=sorted(library_ids),
        RemoteClientBitrateLimit=bps,
        LoginAttemptsBeforeLockout=login_attempts,
        MaxActiveSessions=max_sessions,
    )
    diff = set_policy(jf, user, want, sets=("EnabledFolders",))
    if not diff:
        log.info("jellyfin: guest '%s' policy already in place", user.get("Name"))
    return diff


def run_public(cfg, transport=http, sleep=time.sleep):
    """Every hardening step for a public (Funnel) Jellyfin; returns the failed
    ones. The funnel unit opens Funnel only when this returns nothing."""
    p = cfg["jellyfin_public"]
    failed = []
    try:
        jf = jellyfin_key_api(p["url"], read_secret(p["api_key_file"]), transport)
        wait_until(lambda: jf.get("/System/Info/Public"), "Jellyfin", attempts=12, sleep=sleep)
    except (ApiError, OSError, ValueError) as e:
        log.error("jellyfin-public: Jellyfin not reachable with the API key: %s", e)
        return ["jellyfin"]

    def step(name, fn):
        try:
            fn()
        except (ApiError, OSError, ValueError, KeyError, TypeError) as e:
            log.error("jellyfin-public: %s failed: %s", name, e)
            failed.append(name)

    step("network", lambda: ensure_jellyfin_network(jf, p["known_proxies"], p["lan_subnets"]))
    if not failed:
        step("forwarded headers", lambda: ensure_forwarded_live(jf, sleep))
    step("server bitrate", lambda: ensure_jellyfin_remote_bitrate(jf, p["remote_bitrate"]))
    step("admins local-only", lambda: ensure_admins_local_only(jf))

    def guest():
        if not p.get("guest_password_file"):
            raise ValueError("no jellyfin_guest_password in sops")
        user = ensure_guest_user(jf, p["guest_username"], read_secret(p["guest_password_file"]), p["guest_applied_file"])
        ids = jellyfin_library_ids(jf, p["library_paths"])
        ensure_guest_policy(jf, user, ids, p["remote_bitrate"], p["login_attempts"], p["max_sessions"])

    step("guest", guest)
    return failed


def run_settings(cfg, transport=http):
    """Each step on its own; returns the failed ones (warnings, retried)."""
    s = cfg["settings"]
    failed = []

    def step(name, fn):
        try:
            fn()
        except (ApiError, OSError, ValueError, KeyError, TypeError, StopIteration) as e:
            log.warning("%s step failed (retried next run): %s", name, e)
            failed.append(name)

    def arr_api(a):
        return Api(a["url"], {"X-Api-Key": read_secret(a["api_key_file"])}, transport)

    auth = s.get("auth") or {}
    password = read_secret(auth["password_file"]) if auth.get("password_file") else None
    for kind, a in (auth.get("apps") or {}).items():
        step(f"{kind} login", lambda kind=kind, a=a: ensure_arr_auth(arr_api(a), kind, a["api"], a["username"], auth["allowed_hosts"], password))

    for kind, a in (cfg.get("arr") or {}).items():
        # Subtitle extensions: video arrs only.
        if kind in ARR_VIDEO:
            step(f"{kind} media management", lambda kind=kind, a=a: ensure_media_management(arr_api(a), kind, s["extra_file_extensions"]))

    for kind, dc in (s.get("download_clients") or {}).items():
        step(f"{kind} download client", lambda kind=kind, dc=dc: ensure_download_client(arr_api(dc), kind, dc["implementation"], dc["fields"], api=dc.get("api", V3)))

    notify = s.get("jellyfin_notify")
    if notify:
        for kind, a in (cfg.get("arr") or {}).items():
            step(
                f"{kind} Jellyfin notification",
                lambda kind=kind, a=a: ensure_jellyfin_notification(
                    arr_api(a), kind, notify["host"], notify["port"], read_secret(notify["api_key_file"]), api=a.get("api", V3)
                ),
            )

    ntfy = s.get("ntfy")
    if ntfy:
        for kind, a in (cfg.get("arr") or {}).items():
            step(f"{kind} ntfy", lambda kind=kind, a=a: ensure_arr_ntfy(arr_api(a), kind, ntfy["url"], ntfy["topic"], ntfy.get("click_url"), api=a.get("api", V3)))

    if s.get("bazarr"):
        step("bazarr", lambda: run_bazarr(s["bazarr"], transport))

    jo = s.get("jellyfin")
    if jo:

        def jellyfin_options():
            jf = jellyfin_key_api(jo["url"], read_secret(jo["api_key_file"]), transport)
            ensure_jellyfin_library_options(jf, jo["library_paths"], jo["subtitle_languages"])
            ensure_jellyfin_server_options(jf, jo["metadata_language"], jo["metadata_country"], jo["subtitle_languages"][0])

        step("jellyfin options", jellyfin_options)

    if failed:
        log.warning("settings: incomplete (%s); the next run retries", ", ".join(failed))
    return failed


# --- pinchflat ---------------------------------------------------------------


def ensure_pinchflat_profile(pf, want):
    """The media profile named want["name"] with want's fields; other fields
    (and other profiles) as they are. Returns the changed fields."""
    found = next((p for p in (pf.get("/api/media_profiles") or {}).get("data") or [] if p.get("name") == want["name"]), None)
    if found is None:
        pf.post("/api/media_profiles", {"media_profile": want})
        log.info("pinchflat: added media profile '%s'", want["name"])
        return ["added"]
    diff = {k: v for k, v in want.items() if found.get(k) != v}
    if diff:
        pf.put(f"/api/media_profiles/{found['id']}", {"media_profile": diff})
        log.info("pinchflat: media profile '%s': %s", want["name"], ", ".join(sorted(diff)))
    else:
        log.info("pinchflat: media profile '%s' already in place", want["name"])
    return sorted(diff)


def run_pinchflat(cfg, transport=http):
    c = cfg["pinchflat"]
    pf = Api(c["url"], transport=transport)
    wait_until(lambda: pf.get("/healthcheck"), "pinchflat")
    for profile in c["profiles"]:
        ensure_pinchflat_profile(pf, profile)


# --- prowlarr-import --------------------------------------------------------

VIDEO_EXT = frozenset({".mkv", ".mp4", ".m4v", ".avi", ".mov", ".ts", ".m2ts", ".vob", ".webm", ".mpg", ".mpeg", ".iso"})
AUDIO_EXT = frozenset({".flac", ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".alac", ".ape", ".wv", ".dsf"})


def download_kind(entry):
    """"video" if the download holds a video file, else "music" if it holds
    audio, else None (left where it is)."""
    files = [entry] if entry.is_file() else [f for f in entry.rglob("*") if f.is_file()]
    exts = {f.suffix.lower() for f in files}
    if exts & VIDEO_EXT:
        return "video"
    if exts & AUDIO_EXT:
        return "music"
    return None


def link_tree(src, dst):
    """`dst` as a copy of `src` made of hardlinks (same filesystem, no extra
    space; the seed keeps its file); a plain copy across filesystems."""

    def place(a, b):
        try:
            os.link(a, b)
        except OSError as e:
            if e.errno != errno.EXDEV:
                raise
            shutil.copy2(a, b)

    if src.is_file():
        place(src, dst)
        return
    for d, _, names in os.walk(src):
        out = dst / pathlib.Path(d).relative_to(src)
        out.mkdir(parents=True, exist_ok=True)
        for n in names:
            place(pathlib.Path(d) / n, out / n)


def import_downloads(src, music_dir, video_dir, done_file):
    """File each new top-level entry of `src` (Transmission moves a torrent
    there when it completes) into the music or video library, once: names
    filed or skipped are kept in `done_file`, so a title removed from the
    library isn't brought back. An existing destination is never touched.
    Returns {name: kind} for what was filed this run."""
    src, done_file = pathlib.Path(src), pathlib.Path(done_file)
    done = set(done_file.read_text(encoding="utf-8").splitlines()) if done_file.exists() else set()
    dirs = {"music": pathlib.Path(music_dir), "video": pathlib.Path(video_dir)}
    filed = {}
    for entry in sorted(src.iterdir()):
        name = entry.name
        if name.startswith(".") or name in done:
            continue
        kind = download_kind(entry)
        if kind is None:
            log.info("prowlarr-import: %s has no audio or video; left in %s", name, src)
        elif (dirs[kind] / name).exists():
            log.warning("prowlarr-import: %s already in the %s library; left alone", name, kind)
        else:
            link_tree(entry, dirs[kind] / name)
            log.info("prowlarr-import: %s -> %s", name, dirs[kind] / name)
            filed[name] = kind
        done.add(name)
        with done_file.open("a", encoding="utf-8") as f:
            f.write(name + "\n")
    return filed


# Jellyfin branding (Greenhouse) ------------------------------------------------


def ensure_jellyfin_branding(jf, server_name, custom_css, login_disclaimer):
    """Server name, Custom CSS and login disclaimer exactly as given (Nix owns
    them; a hand edit in the dashboard is put back). Other branding fields
    (splash screen) and server options are kept. Returns what changed."""
    changed = []
    conf = jf.get("/System/Configuration") or {}
    if conf.get("ServerName") != server_name:
        jf.post("/System/Configuration", dict(conf, ServerName=server_name))
        changed.append("server name")
    brand = jf.get("/System/Configuration/branding") or {}
    want = {"CustomCss": custom_css, "LoginDisclaimer": login_disclaimer}
    diff = {k: v for k, v in want.items() if (brand.get(k) or "") != v}
    if diff:
        jf.post("/System/Configuration/branding", dict(brand, **diff))
        changed += ["custom CSS" if k == "CustomCss" else "login disclaimer" for k in diff]
    if changed:
        log.info("jellyfin branding: %s", ", ".join(changed))
    else:
        log.info("jellyfin branding: already in place")
    return changed


def run_branding(cfg, transport=http):
    b = cfg["branding"]
    jf = jellyfin_key_api(b["url"], read_secret(b["api_key_file"]), transport)
    jellyfin_ready(jf)
    css = pathlib.Path(b["custom_css_file"]).read_text(encoding="utf-8")
    return ensure_jellyfin_branding(jf, b["server_name"], css, b["login_disclaimer"])


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=["arr-jellyfin", "seerr", "profiles", "sizes", "settings", "jellyfin-public", "branding", "prowlarr-import", "pinchflat"])
    parser.add_argument("--config", required=True, type=pathlib.Path)
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    cfg = json.loads(args.config.read_text(encoding="utf-8"))

    # Exit status is the gate for Funnel (the unit itself never fails).
    if args.command == "jellyfin-public":
        try:
            failed = run_public(cfg)
        except Exception as e:  # noqa: BLE001
            log.error("jellyfin-public: %s", e)
            return 1
        if failed:
            log.error("jellyfin-public: incomplete (%s); Funnel stays closed", ", ".join(failed))
            return 1
        return 0

    if args.command == "prowlarr-import":
        c = cfg["prowlarr_import"]
        try:
            import_downloads(c["src"], c["music"], c["video"], c["done_file"])
        except OSError as e:
            log.error("prowlarr-import: %s", e)
            return 1
        return 0

    if args.command == "sizes":
        failed = run_sizes(cfg)
        for f in failed:
            log.error("%s", f)
        return 1 if failed else 0

    if args.command == "arr-jellyfin":
        failed = run_arr_jellyfin(cfg)
        if failed:
            log.error("failed: %s", ", ".join(failed))
            return 1
        return 0

    # The rest never fails the unit (and so never the deploy).
    run = {"seerr": run_seerr, "profiles": run_profiles, "settings": run_settings, "branding": run_branding, "pinchflat": run_pinchflat}[args.command]
    try:
        run(cfg)
    except Exception as e:  # noqa: BLE001
        log.warning("%s: skipped (retried next run): %s", args.command, e)
    return 0


if __name__ == "__main__":
    sys.exit(main())
