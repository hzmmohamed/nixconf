"""First-run setup for the media server (media-server.nix), idempotent.

Two subcommands, each run by its own oneshot unit:

  arr-jellyfin  Sonarr/Radarr root folders; Jellyfin's API key for Nixarr
                (app "nixarr-py", the file nixarr-py clients read) and the
                Movies/Shows libraries.
  seerr         Seerr: Jellyfin sign-in as the admin, external URL, library
                selection, Radarr/Sonarr default servers, "initialized".
                Never fails: logs a warning and exits 0.

Every step adopts what exists: it only creates what is missing and never
deletes, renames or duplicates anything set up by hand. Stdlib only.
"""

import argparse
import json
import logging
import pathlib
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


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(f"HTTP {status}: {message}")
        self.status = status


def http(method, url, headers=None, body=None, timeout=30):
    """One JSON request; returns the decoded body (None when empty)."""
    data = None
    hdrs = {"Accept": "application/json"}
    hdrs.update(headers or {})
    if body is not None:
        data = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
    except urllib.error.HTTPError as e:
        raise ApiError(e.code, e.read().decode(errors="replace")[:300]) from None
    except (urllib.error.URLError, OSError) as e:
        raise ApiError(0, str(e)) from None
    return json.loads(raw) if raw.strip() else None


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


# --- Sonarr / Radarr -------------------------------------------------------


def ensure_root_folder(arr, name, path):
    folders = arr.get("/api/v3/rootfolder") or []
    if any(norm(f.get("path", "")) == norm(path) for f in folders):
        log.info("%s: root folder %s already there", name, path)
        return False
    arr.post("/api/v3/rootfolder", {"path": path})
    log.info("%s: added root folder %s", name, path)
    return True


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
            wait_until(lambda: arr.get("/api/v3/system/status"), name)
            ensure_root_folder(arr, name, arr_cfg["root_folder"])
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


def ensure_seerr_arr(seerr, kind, arr_cfg, state_dir):
    """Add `kind` as Seerr's default server if Seerr has none. When the
    preferred (Recyclarr) profile isn't there yet, use another one and leave
    a marker; a later run switches to the preferred profile then."""
    marker = pathlib.Path(state_dir) / f"seerr-{kind}-profile-fallback"
    api_key = read_secret(arr_cfg["api_key_file"])
    servers = seerr.get(f"/api/v1/settings/{kind}") or []
    if servers and not marker.is_file():
        log.info("seerr: %s server already set up", kind)
        return
    test = seerr.post(
        f"/api/v1/settings/{kind}/test",
        {
            "hostname": arr_cfg["hostname"],
            "port": arr_cfg["port"],
            "apiKey": api_key,
            "useSsl": False,
            "baseUrl": "",
        },
    )
    profiles = test.get("profiles") or []
    pid, pname, fallback = pick_profile(profiles, arr_cfg["profile"])

    if servers:
        server_id = int(marker.read_text(encoding="utf-8").strip() or -1)
        server = next((s for s in servers if s.get("id") == server_id), None)
        if server is None:
            marker.unlink()
            return
        if fallback:
            log.warning("seerr: %s profile '%s' still missing; keeping '%s'", kind, arr_cfg["profile"], server.get("activeProfileName"))
            return
        updated = dict(server, activeProfileId=pid, activeProfileName=pname)
        if kind == "sonarr" and server.get("activeAnimeProfileName") == server.get("activeProfileName"):
            updated.update(activeAnimeProfileId=pid, activeAnimeProfileName=pname)
        updated.pop("id", None)
        seerr.put(f"/api/v1/settings/{kind}/{server_id}", updated)
        marker.unlink()
        log.info("seerr: %s now uses profile '%s'", kind, pname)
        return

    roots = {norm(r.get("path", "")) for r in test.get("rootFolders") or []}
    if norm(arr_cfg["root_folder"]) not in roots:
        raise ApiError(0, f"{kind} has no root folder {arr_cfg['root_folder']} yet")
    if pid is None:
        raise ApiError(0, f"{kind} has no quality profiles")
    created = seerr.post(
        f"/api/v1/settings/{kind}",
        arr_server_settings(kind, arr_cfg, api_key, pid, pname),
    )
    if fallback:
        marker.parent.mkdir(parents=True, exist_ok=True)
        marker.write_text(str((created or {}).get("id", 0)), encoding="utf-8")
        log.warning("seerr: %s profile '%s' missing (Recyclarr not run yet?); using '%s' for now", kind, arr_cfg["profile"], pname)
    log.info("seerr: added %s as default server (profile '%s')", kind, pname)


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
                    [lib["path"] for lib in jf_cfg["libraries"]],
                )
            except (ApiError, ValueError) as e:
                log.info("seerr: can't ask Jellyfin for library ids (%s); matching by name", e)
        names = {lib["name"] for lib in s["libraries"]}
        ensure_seerr_libraries(seerr, ids, names)

    step("external URL", external_url)
    step("libraries", libraries)
    for kind in ("radarr", "sonarr"):
        if kind in s:
            step(kind, lambda kind=kind: ensure_seerr_arr(seerr, kind, s[kind], s["state_dir"]))

    def initialize():
        if seerr.get("/api/v1/settings/public").get("initialized"):
            return
        seerr.post("/api/v1/settings/initialize")
        log.info("seerr: marked initialized")

    if not steps:
        step("initialize", initialize)
    if steps:
        log.warning("seerr: incomplete (%s); the next run retries", ", ".join(steps))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=["arr-jellyfin", "seerr"])
    parser.add_argument("--config", required=True, type=pathlib.Path)
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    cfg = json.loads(args.config.read_text(encoding="utf-8"))

    if args.command == "arr-jellyfin":
        failed = run_arr_jellyfin(cfg)
        if failed:
            log.error("failed: %s", ", ".join(failed))
            return 1
        return 0

    # Seerr: never fail the unit (and so never the deploy).
    try:
        run_seerr(cfg)
    except Exception as e:  # noqa: BLE001
        log.warning("seerr: setup skipped (retried next run): %s", e)
    return 0


if __name__ == "__main__":
    sys.exit(main())
