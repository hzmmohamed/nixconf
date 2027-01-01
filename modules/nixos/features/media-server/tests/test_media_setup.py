import hashlib
import json
import logging
import pathlib
import sys
import tempfile
import unittest
import urllib.parse

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import media_setup as ms  # noqa: E402

logging.disable(logging.CRITICAL)


class Fake:
    """Transport: routes[(method, path)] -> value or fn(body, query)."""

    def __init__(self, routes):
        self.routes = routes
        self.calls = []

    def __call__(self, method, url, headers, body):
        u = urllib.parse.urlsplit(url)
        query = dict(urllib.parse.parse_qsl(u.query))
        self.calls.append((method, u.path, body, query, dict(headers)))
        if (method, u.path) not in self.routes:
            raise ms.ApiError(404, f"{method} {u.path}")
        r = self.routes[(method, u.path)]
        return r(body, query) if callable(r) else r

    def made(self, method, path):
        return [c for c in self.calls if c[0] == method and c[1] == path]


class Tmp(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = pathlib.Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def secret(self, name, value):
        p = self.dir / name
        p.write_text(value + "\n")
        return str(p)


class RootFolders(unittest.TestCase):
    def test_adds_missing(self):
        fake = Fake({("GET", "/api/v3/rootfolder"): [{"path": "/other"}], ("POST", "/api/v3/rootfolder"): {}})
        self.assertTrue(ms.ensure_root_folder(ms.Api("http://x", transport=fake), "sonarr", "/srv/media/library/shows"))
        self.assertEqual(fake.made("POST", "/api/v3/rootfolder")[0][2], {"path": "/srv/media/library/shows"})

    def test_adopts_existing_with_trailing_slash(self):
        fake = Fake({("GET", "/api/v3/rootfolder"): [{"path": "/srv/media/library/shows/"}]})
        self.assertFalse(ms.ensure_root_folder(ms.Api("http://x", transport=fake), "sonarr", "/srv/media/library/shows"))
        self.assertEqual(fake.made("POST", "/api/v3/rootfolder"), [])


class ExtraRootFolders(Tmp):
    def test_adds_main_and_extra(self):
        folders = [{"path": "/srv/media/library/movies"}]
        fake = Fake(
            {
                ("GET", "/api/v3/system/status"): {},
                ("GET", "/api/v3/rootfolder"): lambda b, q: list(folders),
                ("POST", "/api/v3/rootfolder"): lambda b, q: folders.append(b),
            }
        )
        cfg = {"arr": {"radarr": {"url": "http://r", "api_key_file": self.secret("rk", "r"), "root_folder": "/srv/media/library/movies", "extra_root_folders": ["/srv/media/library/concerts"]}}}
        self.assertEqual(ms.run_arr_jellyfin(cfg, fake), [])
        self.assertEqual([f["path"] for f in folders], ["/srv/media/library/movies", "/srv/media/library/concerts"])


class JellyfinKey(Tmp):
    def routes(self, keys):
        def create(body, query):
            keys.append({"AppName": query["app"], "AccessToken": f"k{len(keys)}"})

        return {
            ("POST", "/Users/AuthenticateByName"): {"AccessToken": "tok"},
            ("GET", "/Auth/Keys"): lambda b, q: {"Items": list(keys)},
            ("POST", "/Auth/Keys"): create,
        }

    def test_creates_once_then_reuses(self):
        keys = []
        fake = Fake(self.routes(keys))
        jf = ms.Api("http://jf", transport=fake)
        key_file = self.dir / "key"
        k1 = ms.ensure_jellyfin_api_key(jf, "jellyfin", "pw", key_file)
        k2 = ms.ensure_jellyfin_api_key(jf, "jellyfin", "pw", key_file)
        self.assertEqual(k1, k2)
        self.assertEqual(len(fake.made("POST", "/Auth/Keys")), 1)
        self.assertEqual(key_file.read_text(), k1)
        self.assertEqual(fake.made("POST", "/Users/AuthenticateByName")[0][2], {"Username": "jellyfin", "Pw": "pw"})

    def test_adopts_existing_key_into_empty_file(self):
        keys = [{"AppName": "Seerr", "AccessToken": "s"}, {"AppName": "nixarr-py", "AccessToken": "n"}]
        fake = Fake(self.routes(keys))
        key_file = self.dir / "key"
        self.assertEqual(ms.ensure_jellyfin_api_key(ms.Api("http://jf", transport=fake), "u", "p", key_file), "n")
        self.assertEqual(fake.made("POST", "/Auth/Keys"), [])


LIBS = [
    {"name": "Movies", "collection_type": "movies", "path": "/srv/media/library/movies"},
    {"name": "Shows", "collection_type": "tvshows", "path": "/srv/media/library/shows"},
]


class JellyfinLibraries(unittest.TestCase):
    def test_adds_only_missing(self):
        fake = Fake(
            {
                ("GET", "/Library/VirtualFolders"): [{"Name": "Films", "Locations": ["/srv/media/library/movies/"]}],
                ("POST", "/Library/VirtualFolders"): None,
            }
        )
        added = ms.ensure_jellyfin_libraries(ms.Api("http://jf", transport=fake), LIBS)
        self.assertEqual(added, ["Shows"])
        call = fake.made("POST", "/Library/VirtualFolders")[0]
        self.assertEqual(call[3]["collectionType"], "tvshows")
        self.assertEqual(call[2]["LibraryOptions"]["PathInfos"], [{"Path": "/srv/media/library/shows"}])

    def test_same_name_elsewhere_left_alone(self):
        fake = Fake({("GET", "/Library/VirtualFolders"): [{"Name": "Shows", "Locations": ["/mnt/tv"]}, {"Name": "Movies", "Locations": ["/srv/media/library/movies"]}]})
        self.assertEqual(ms.ensure_jellyfin_libraries(ms.Api("http://jf", transport=fake), LIBS), [])


class Profiles(unittest.TestCase):
    def test_pick(self):
        ps = [{"id": 4, "name": "Any"}, {"id": 2, "name": "SD"}, {"id": 7, "name": "WEB-1080p"}]
        self.assertEqual(ms.pick_profile(ps, "WEB-1080p"), (7, "WEB-1080p", False))
        self.assertEqual(ms.pick_profile(ps, "missing"), (2, "SD", True))
        self.assertEqual(ms.pick_profile([], "x"), (None, None, True))


class Seerr(Tmp):
    def config(self):
        return {
            "jellyfin": {
                "url": "http://jf",
                "admin_username": "jellyfin",
                "admin_password_file": self.secret("jfpw", "pw"),
                "api_key_file": self.secret("jfkey", "jk"),
                "libraries": LIBS,
            },
            "seerr": {
                "url": "http://seerr",
                "api_key_file": self.secret("seerrkey", "sk"),
                "external_url": "https://host.ts.net:8446",
                "jellyfin_host": "127.0.0.1",
                "jellyfin_port": 8096,
                "libraries": [{"name": "Movies"}, {"name": "Shows"}],
                "radarr": {"hostname": "127.0.0.1", "port": 7878, "api_key_file": self.secret("rk", "r"), "root_folder": "/srv/media/library/movies", "profile": "HD Bluray + WEB"},
                "sonarr": {"hostname": "127.0.0.1", "port": 8989, "api_key_file": self.secret("sk2", "s"), "root_folder": "/srv/media/library/shows", "profile": "WEB-1080p"},
            },
        }

    def world(self, server_type=4, radarr_profiles=None, sonarr_servers=None):
        state = {"public": {"mediaServerType": server_type, "initialized": False}, "jf": {"externalHostname": ""}}
        servers = {"radarr": [], "sonarr": list(sonarr_servers or [])}
        libs = [{"id": "m1", "name": "Films", "enabled": False}, {"id": "s1", "name": "Shows", "enabled": False}, {"id": "x", "name": "Music", "enabled": False}]

        def login(body, q):
            state["public"]["mediaServerType"] = 2
            state["login"] = body

        def add(kind):
            def f(body, q):
                body = dict(body, id=len(servers[kind]))
                servers[kind].append(body)
                return body

            return f

        def put(kind, sid):
            def f(body, q):
                next(x for x in servers[kind] if x["id"] == sid).update(body)

            return f

        def lib_put(lib_id):
            def f(body, q):
                next(lib for lib in libs if lib["id"] == lib_id)["enabled"] = body["enabled"]

            return f

        routes = {
            ("GET", "/api/v1/settings/public"): lambda b, q: dict(state["public"]),
            ("POST", "/api/v1/auth/jellyfin"): login,
            ("GET", "/api/v1/settings/jellyfin"): lambda b, q: state["jf"],
            ("POST", "/api/v1/settings/jellyfin"): lambda b, q: state["jf"].update(b),
            ("GET", "/api/v1/settings/jellyfin/library"): lambda b, q: [dict(lib) for lib in libs],
            ("POST", "/api/v1/settings/jellyfin/library/sync"): lambda b, q: [dict(lib) for lib in libs],
            ("GET", "/Library/VirtualFolders"): [
                {"Name": "Films", "ItemId": "m1", "Locations": ["/srv/media/library/movies"]},
                {"Name": "Shows", "ItemId": "s1", "Locations": ["/srv/media/library/shows"]},
            ],
            ("POST", "/api/v1/settings/initialize"): lambda b, q: state["public"].update(initialized=True),
        }
        for lib in libs:
            routes[("PUT", f"/api/v1/settings/jellyfin/library/{lib['id']}")] = lib_put(lib["id"])
        profiles = {
            "radarr": radarr_profiles if radarr_profiles is not None else [{"id": 1, "name": "Any"}, {"id": 9, "name": "HD Bluray + WEB"}],
            "sonarr": [{"id": 1, "name": "Any"}, {"id": 5, "name": "WEB-1080p"}],
        }
        roots = {"radarr": "/srv/media/library/movies", "sonarr": "/srv/media/library/shows"}
        for kind in ("radarr", "sonarr"):
            routes[("GET", f"/api/v1/settings/{kind}")] = lambda b, q, k=kind: list(servers[k])
            routes[("POST", f"/api/v1/settings/{kind}/test")] = lambda b, q, k=kind: {"profiles": profiles[k], "rootFolders": [{"id": 1, "path": roots[k]}]}
            routes[("POST", f"/api/v1/settings/{kind}")] = add(kind)
            for sid in range(3):
                routes[("PUT", f"/api/v1/settings/{kind}/{sid}")] = put(kind, sid)
        return Fake(routes), state, servers, libs, profiles

    def test_fresh_setup_then_idempotent(self):
        fake, state, servers, libs, _ = self.world()
        ms.run_seerr(self.config(), fake)
        self.assertEqual(state["login"]["username"], "jellyfin")
        self.assertEqual(state["login"]["serverType"], 2)
        self.assertEqual(state["jf"]["externalHostname"], "https://host.ts.net:8446")
        self.assertEqual({lib["id"] for lib in libs if lib["enabled"]}, {"m1", "s1"})
        self.assertEqual(servers["radarr"][0]["activeProfileName"], "HD Bluray + WEB")
        self.assertEqual(servers["radarr"][0]["activeDirectory"], "/srv/media/library/movies")
        self.assertTrue(servers["radarr"][0]["isDefault"])
        self.assertTrue(servers["sonarr"][0]["enableSeasonFolders"])
        self.assertEqual(servers["sonarr"][0]["activeProfileId"], 5)
        self.assertTrue(state["public"]["initialized"])
        # API key on the settings calls, none on the login.
        self.assertNotIn("X-Api-Key", fake.made("POST", "/api/v1/auth/jellyfin")[0][4])
        self.assertEqual(fake.made("POST", "/api/v1/settings/radarr")[0][4]["X-Api-Key"], "sk")

        n = len(fake.calls)
        ms.run_seerr(self.config(), fake)
        writes = [c for c in fake.calls[n:] if c[0] in ("POST", "PUT") and not c[1].endswith("/test")]
        self.assertEqual(writes, [])
        self.assertEqual(len(servers["radarr"]), 1)

    def test_adopts_hand_setup(self):
        hand = [{"id": 0, "name": "My Sonarr", "isDefault": True, "activeProfileName": "Any", "activeProfileId": 1, "activeDirectory": "/tv"}]
        fake, state, servers, libs, _ = self.world(server_type=2, sonarr_servers=hand)
        state["jf"]["externalHostname"] = "https://mine"
        libs[0]["enabled"] = True
        ms.run_seerr(self.config(), fake)
        self.assertEqual(fake.made("POST", "/api/v1/auth/jellyfin"), [])
        self.assertEqual(state["jf"]["externalHostname"], "https://mine")
        self.assertEqual([lib["enabled"] for lib in libs], [True, False, False])
        # Kept (name, folder), only moved onto the Recyclarr profile.
        self.assertEqual(len(servers["sonarr"]), 1)
        self.assertEqual(servers["sonarr"][0]["name"], "My Sonarr")
        self.assertEqual(servers["sonarr"][0]["activeDirectory"], "/tv")
        self.assertEqual(servers["sonarr"][0]["activeProfileId"], 5)
        self.assertEqual(servers["sonarr"][0]["activeAnimeProfileName"], "WEB-1080p")
        self.assertEqual(len(servers["radarr"]), 1)

    def test_profile_fallback_then_switch(self):
        rp = [{"id": 1, "name": "Any"}]
        fake, state, servers, _, profiles = self.world(radarr_profiles=rp)
        ms.run_seerr(self.config(), fake)
        self.assertEqual(servers["radarr"][0]["activeProfileName"], "Any")
        rp.append({"id": 9, "name": "HD Bluray + WEB"})
        ms.run_seerr(self.config(), fake)
        self.assertEqual(servers["radarr"][0]["activeProfileName"], "HD Bluray + WEB")
        self.assertEqual(servers["radarr"][0]["activeProfileId"], 9)

    def test_second_server_kept_default_fixed(self):
        # A server added by hand on "HD - 720p/1080p" next to ours: both end
        # up on the Recyclarr profile, neither is deleted, one default.
        hand = [
            {"id": 0, "name": "Radarr", "isDefault": False, "activeProfileId": 6, "activeProfileName": "HD - 720p/1080p"},
            {"id": 1, "name": "Mine", "isDefault": False, "activeProfileId": 6, "activeProfileName": "HD - 720p/1080p"},
        ]
        fake, _, servers, _, _ = self.world(server_type=2)
        servers["radarr"].extend(hand)
        ms.run_seerr(self.config(), fake)
        self.assertEqual(len(servers["radarr"]), 2)
        self.assertEqual([x["activeProfileName"] for x in servers["radarr"]], ["HD Bluray + WEB"] * 2)
        self.assertEqual([x["isDefault"] for x in servers["radarr"]], [True, False])

    def test_4k_server_ignored(self):
        fake, _, servers, _, _ = self.world(server_type=2)
        servers["radarr"].append({"id": 0, "name": "4K", "is4k": True, "activeProfileId": 5, "activeProfileName": "Ultra-HD"})
        ms.run_seerr(self.config(), fake)
        self.assertEqual(servers["radarr"][0]["activeProfileName"], "Ultra-HD")
        self.assertEqual(len(servers["radarr"]), 2)  # a non-4K default added
        self.assertEqual(servers["radarr"][1]["activeProfileName"], "HD Bluray + WEB")

    def test_main_never_fails_for_seerr(self):
        cfg = self.dir / "c.json"
        cfg.write_text('{"seerr": {"url": "http://127.0.0.1:1"}}')
        orig = ms.wait_until
        ms.wait_until = lambda probe, what, **kw: probe()
        try:
            self.assertEqual(ms.main(["seerr", "--config", str(cfg)]), 0)
        finally:
            ms.wait_until = orig


BUILTINS = [{"id": i + 1, "name": n} for i, n in enumerate(["Any", "SD", "HD-720p", "HD-1080p", "Ultra-HD", "HD - 720p/1080p"])]


class ArrProfiles(Tmp):
    def arr_world(self, kind, items, in_use=(), lists=()):
        profiles = BUILTINS + [{"id": 7, "name": "HD Bluray + WEB"}, {"id": 8, "name": "Mine"}]
        items = [dict(i) for i in items]
        lists = [dict(x) for x in lists]
        path, ids_field = ms.ARR_ITEMS[kind]

        def editor(body, q):
            for i in items:
                if i["id"] in body[ids_field]:
                    i["qualityProfileId"] = body["qualityProfileId"]

        routes = {
            ("GET", "/api/v3/qualityprofile"): lambda b, q: [dict(p) for p in profiles],
            ("GET", path): lambda b, q: [dict(i) for i in items],
            ("PUT", f"{path}/editor"): editor,
            ("GET", "/api/v3/importlist"): lambda b, q: [dict(x) for x in lists],
        }
        for x in lists:
            routes[("PUT", f"/api/v3/importlist/{x['id']}")] = lambda b, q, x=x: x.update(b)
        for p in profiles:

            def delete(b, q, p=p):
                if p["id"] in in_use:
                    raise ms.ApiError(400, "Profile is in use")
                profiles.remove(p)

            routes[("DELETE", f"/api/v3/qualityprofile/{p['id']}")] = delete
        return Fake(routes), profiles, items, lists

    def test_move_and_delete(self):
        movies = [{"id": 1, "title": "A", "qualityProfileId": 6}, {"id": 2, "title": "B", "qualityProfileId": 7}, {"id": 3, "title": "C", "qualityProfileId": 8}]
        fake, profiles, items, lists = self.arr_world("radarr", movies, in_use={2}, lists=[{"id": 1, "name": "TMDb", "qualityProfileId": 4}])
        arr = ms.Api("http://r", transport=fake)
        pid = ms.arr_profile_id(arr, "HD Bluray + WEB")
        self.assertEqual(pid, 7)
        self.assertEqual(ms.move_to_profile(arr, "radarr", pid), ["A", "C"])
        self.assertEqual({i["qualityProfileId"] for i in items}, {7})
        self.assertEqual(fake.made("PUT", "/api/v3/movie/editor")[0][2], {"movieIds": [1, 3], "qualityProfileId": 7})
        self.assertEqual(lists[0]["qualityProfileId"], 7)
        deleted = ms.delete_builtin_profiles(arr, "radarr", pid, keep_ids={5})
        self.assertEqual(deleted, ["Any", "HD-720p", "HD-1080p", "HD - 720p/1080p"])
        # In use (SD), kept for Seerr (Ultra-HD), target and user-made stay.
        self.assertEqual({p["name"] for p in profiles}, {"SD", "Ultra-HD", "HD Bluray + WEB", "Mine"})

    def test_idempotent(self):
        fake, _, _, _ = self.arr_world("sonarr", [{"id": 1, "title": "S", "qualityProfileId": 7}])
        arr = ms.Api("http://s", transport=fake)
        self.assertEqual(ms.move_to_profile(arr, "sonarr", 7), [])
        self.assertEqual(fake.made("PUT", "/api/v3/series/editor"), [])

    def profiles_config(self, seerr_url="http://seerr"):
        return {
            "arr": {"radarr": {"url": "http://r", "api_key_file": self.secret("rk", "r"), "profile": "HD Bluray + WEB"}},
            "seerr": {
                "url": seerr_url,
                "api_key_file": self.secret("sk", "s"),
                "radarr": {"profile": "HD Bluray + WEB"},
            },
        }

    def test_run_profiles_keeps_builtins_when_seerr_down(self):
        fake, profiles, items, _ = self.arr_world("radarr", [{"id": 1, "title": "A", "qualityProfileId": 6}])
        ms.run_profiles(self.profiles_config(), fake)  # no Seerr routes: 404
        self.assertEqual(items[0]["qualityProfileId"], 7)
        self.assertEqual(len(profiles), 8)

    def test_run_profiles_with_seerr(self):
        fake, profiles, items, _ = self.arr_world("radarr", [{"id": 1, "title": "A", "qualityProfileId": 6}])
        server = {"id": 0, "name": "Radarr", "isDefault": True, "activeProfileId": 6, "activeProfileName": "HD - 720p/1080p", "hostname": "127.0.0.1", "port": 7878, "apiKey": "r"}
        fake.routes.update(
            {
                ("GET", "/api/v1/settings/public"): {},
                ("GET", "/api/v1/settings/radarr"): lambda b, q: [dict(server)],
                ("POST", "/api/v1/settings/radarr/test"): lambda b, q: {"profiles": [dict(p) for p in profiles]},
                ("PUT", "/api/v1/settings/radarr/0"): lambda b, q: server.update(b),
            }
        )
        ms.run_profiles(self.profiles_config(), fake)
        self.assertEqual(server["activeProfileId"], 7)
        self.assertEqual({p["name"] for p in profiles}, {"HD Bluray + WEB", "Mine"})
        n = len(fake.calls)
        ms.run_profiles(self.profiles_config(), fake)
        self.assertEqual([c for c in fake.calls[n:] if c[0] in ("PUT", "DELETE")], [])

    def test_missing_profile_changes_nothing(self):
        fake, profiles, items, _ = self.arr_world("radarr", [{"id": 1, "title": "A", "qualityProfileId": 6}])
        cfg = self.profiles_config()
        cfg["arr"]["radarr"]["profile"] = "Not there"
        ms.run_profiles(cfg, fake)
        self.assertEqual(items[0]["qualityProfileId"], 6)
        self.assertEqual(len(profiles), 8)


class Sizes(unittest.TestCase):
    WANT = [{"name": "WEBDL-1080p", "min": 8, "max": 22.7, "preferred": 13.6}, {"name": "WEBDL-720p", "min": 4, "max": 22.7, "preferred": 13.6}]

    @staticmethod
    def item(name, mn, mx, pref):
        return {"quality": {"name": name}, "minSize": mn, "maxSize": mx, "preferredSize": pref, "items": []}

    def sonarr(self, sizes_1080, sizes_720=(4, 22.7, 13.6)):
        # Sonarr 5: sizes on the profile's items, nested in groups.
        profile = {
            "name": "WEB-1080p",
            "items": [
                {"name": "1080p", "items": [self.item("WEBDL-1080p", *sizes_1080), self.item("WEBRip-1080p", 0, None, None)]},
                {"name": "720p", "items": [self.item("WEBDL-720p", *sizes_720)]},
            ],
        }
        return Fake({("GET", "/api/v5/qualityprofile"): [{"name": "Other", "items": []}, profile]})

    def cfg(self, **sonarr):
        return {"sizes": {"sonarr": dict({"url": "http://s", "api_key_env": "K", "profile": "WEB-1080p", "profile_api": "/api/v5", "qualities": self.WANT}, **sonarr)}}

    def test_profile_sizes_in_place(self):
        fake = self.sonarr((8, 22.7, 13.6))
        self.assertEqual(ms.run_sizes(self.cfg(), fake, {"K": "k"}), [])
        self.assertEqual(fake.calls[0][4], {"X-Api-Key": "k"})
        self.assertEqual([c for c in fake.calls if c[0] != "GET"], [])

    def test_guide_sizes_left_fail(self):
        # What Sonarr held when the caps were set only instance-wide.
        fake = self.sonarr((15, 1000, None))
        self.assertEqual(
            ms.run_sizes(self.cfg(), fake, {"K": "k"}),
            ["sonarr: WEBDL-1080p: min 15, want 8", "sonarr: WEBDL-1080p: max 1000, want 22.7", "sonarr: WEBDL-1080p: preferred unlimited, want 13.6"],
        )

    def test_missing_profile_or_quality_fails(self):
        self.assertEqual(ms.run_sizes(self.cfg(profile="Gone"), self.sonarr((8, 22.7, 13.6)), {"K": "k"}), ["sonarr: sizes unreadable: HTTP 0: quality profile 'Gone' missing"])
        cfg = self.cfg(qualities=self.WANT + [{"name": "Bluray-1080p", "min": 8, "max": 22.7, "preferred": 13.6}])
        self.assertEqual(ms.run_sizes(cfg, self.sonarr((8, 22.7, 13.6)), {"K": "k"}), ["sonarr: Bluray-1080p: no size held"])

    def test_unreachable_or_no_key_fails(self):
        self.assertEqual(len(ms.run_sizes(self.cfg(), Fake({}), {"K": "k"})), 1)
        self.assertEqual(len(ms.run_sizes(self.cfg(), self.sonarr((8, 22.7, 13.6)), {})), 1)

    def test_radarr_global_definitions(self):
        defs = [dict(self.item("WEBDL-1080p", 8, 34.1, 20.4), title="WEBDL-1080p"), dict(self.item("Remux-1080p", 0, None, None))]
        fake = Fake({("GET", "/api/v3/qualitydefinition"): defs})
        want = [{"name": "WEBDL-1080p", "min": 8, "max": 34.1, "preferred": 20.4}]
        cfg = {"sizes": {"radarr": {"url": "http://r", "api_key_env": "K", "qualities": want}}}
        self.assertEqual(ms.run_sizes(cfg, fake, {"K": "k"}), [])
        want[0]["max"] = 30
        self.assertEqual(ms.run_sizes(cfg, fake, {"K": "k"}), ["radarr: WEBDL-1080p: max 34.1, want 30"])

    def test_main_exit_status(self):
        with tempfile.TemporaryDirectory() as d:
            path = pathlib.Path(d) / "c.json"
            path.write_text(json.dumps({}))
            self.assertEqual(ms.main(["sizes", "--config", str(path)]), 0)


class Lidarr(Tmp):
    API = "/api/v1"

    def world(self, artists=(), upgrade=True):
        profiles = [
            {"id": 1, "name": "Any", "upgradeAllowed": True},
            {"id": 2, "name": "Lossless", "upgradeAllowed": True},
            {"id": 3, "name": "Standard", "upgradeAllowed": upgrade},
        ]
        artists = [dict(a) for a in artists]
        folders = []

        def editor(body, q):
            for a in artists:
                if a["id"] in body["artistIds"]:
                    a["qualityProfileId"] = body["qualityProfileId"]

        routes = {
            ("GET", f"{self.API}/rootfolder"): lambda b, q: [dict(f) for f in folders],
            ("POST", f"{self.API}/rootfolder"): lambda b, q: folders.append(b),
            ("GET", f"{self.API}/metadataprofile"): [{"id": 1, "name": "Standard"}, {"id": 2, "name": "None"}],
            ("GET", f"{self.API}/qualityprofile"): lambda b, q: [dict(p) for p in profiles],
            ("GET", f"{self.API}/artist"): lambda b, q: [dict(a) for a in artists],
            ("PUT", f"{self.API}/artist/editor"): editor,
            ("GET", f"{self.API}/importlist"): [],
        }
        for x in profiles:
            routes[("GET", f"{self.API}/qualityprofile/{x['id']}")] = lambda b, q, x=x: dict(x)
            routes[("PUT", f"{self.API}/qualityprofile/{x['id']}")] = lambda b, q, x=x: x.update(b)
            routes[("DELETE", f"{self.API}/qualityprofile/{x['id']}")] = lambda b, q, x=x: profiles.remove(x)
        return Fake(routes), profiles, artists, folders

    def test_root_folder_monitors_nothing_then_adopted(self):
        fake, _, _, folders = self.world()
        arr = ms.Api("http://l", transport=fake)
        self.assertTrue(ms.ensure_lidarr_root_folder(arr, "/srv/media/library/music", "Standard", "Standard"))
        f = folders[0]
        self.assertEqual((f["path"], f["defaultQualityProfileId"], f["defaultMetadataProfileId"]), ("/srv/media/library/music", 3, 1))
        self.assertEqual((f["defaultMonitorOption"], f["defaultNewItemMonitorOption"]), ("none", "none"))
        self.assertFalse(ms.ensure_lidarr_root_folder(arr, "/srv/media/library/music/", "Standard", "Standard"))
        self.assertEqual(len(folders), 1)

    def test_root_folder_needs_profiles(self):
        fake, _, _, folders = self.world()
        with self.assertRaises(ms.ApiError):
            ms.ensure_lidarr_root_folder(ms.Api("http://l", transport=fake), "/m", "Nope", "Standard")
        self.assertEqual(folders, [])

    def test_profiles_no_upgrades_move_and_delete(self):
        fake, profiles, artists, _ = self.world([{"id": 1, "artistName": "A", "qualityProfileId": 2}, {"id": 2, "artistName": "B", "qualityProfileId": 3}])
        cfg = {
            "arr": {"lidarr": {"url": "http://l", "api": self.API, "api_key_file": self.secret("lk", "l"), "profile": "Standard", "no_upgrades": True}},
            # Seerr down: Lidarr's built-ins go anyway (Seerr holds none).
            "seerr": {"url": "http://seerr", "api_key_file": self.secret("sk", "s"), "radarr": {"profile": "x"}},
        }
        ms.run_profiles(cfg, fake)
        self.assertEqual({a["qualityProfileId"] for a in artists}, {3})
        self.assertEqual([(p["name"], p["upgradeAllowed"]) for p in profiles], [("Standard", False)])
        n = len(fake.calls)
        ms.run_profiles(cfg, fake)
        self.assertEqual([c for c in fake.calls[n:] if c[0] in ("PUT", "DELETE", "POST")], [])


class DownloadClient(unittest.TestCase):
    FIELDS = {"host": "localhost", "port": 9091, "musicDirectory": "/srv/media/torrents/lidarr"}

    def schema(self):
        return {"implementation": "Transmission", "enable": False, "fields": [{"name": "host", "value": "localhost"}, {"name": "port", "value": 9091}, {"name": "musicDirectory", "value": None}, {"name": "addPaused", "value": False}]}

    def test_adds_from_schema(self):
        fake = Fake({("GET", "/api/v1/downloadclient"): [], ("GET", "/api/v1/downloadclient/schema"): [self.schema()], ("POST", "/api/v1/downloadclient"): {}})
        self.assertEqual(ms.ensure_download_client(ms.Api("http://l", transport=fake), "lidarr", "Transmission", self.FIELDS, api="/api/v1"), ["added"])
        body = fake.made("POST", "/api/v1/downloadclient")[0][2]
        self.assertTrue(body["enable"])
        self.assertEqual(body["name"], "Transmission")
        self.assertEqual({f["name"]: f["value"] for f in body["fields"]}["musicDirectory"], "/srv/media/torrents/lidarr")

    def test_run_settings_adds_each_client(self):
        with tempfile.TemporaryDirectory() as d:
            key = pathlib.Path(d, "k")
            key.write_text("K")
            routes = {}
            for app in ("lidarr", "prowlarr"):
                routes[("GET", f"/{app}/api/v1/downloadclient")] = []
                routes[("GET", f"/{app}/api/v1/downloadclient/schema")] = [self.schema()]
                routes[("POST", f"/{app}/api/v1/downloadclient")] = {}
            fake = Fake(routes)
            dcs = {app: {"url": f"http://x/{app}", "api": "/api/v1", "api_key_file": str(key), "implementation": "Transmission", "fields": {"host": "localhost"}} for app in ("lidarr", "prowlarr")}
            self.assertEqual(ms.run_settings({"settings": {"download_clients": dcs}}, fake), [])
            self.assertEqual(len(fake.made("POST", "/prowlarr/api/v1/downloadclient")), 1)

    def test_adopts_existing_keeps_other_fields(self):
        dc = dict(self.schema(), id=4, name="Mine", enable=True)
        dc["fields"] = [dict(f) for f in dc["fields"]]
        dc["fields"][3]["value"] = True
        fake = Fake({("GET", "/api/v1/downloadclient"): [dc], ("PUT", "/api/v1/downloadclient/4"): {}})
        self.assertEqual(ms.ensure_download_client(ms.Api("http://l", transport=fake), "lidarr", "Transmission", self.FIELDS, api="/api/v1"), ["musicDirectory"])
        body = fake.made("PUT", "/api/v1/downloadclient/4")[0][2]
        self.assertEqual(body["name"], "Mine")
        self.assertTrue({f["name"]: f["value"] for f in body["fields"]}["addPaused"])


class ProwlarrImport(Tmp):
    def tree(self):
        src, music, video = (self.dir / n for n in ("src", "music", "video"))
        for d in (src, music, video):
            d.mkdir()
        (src / "Karajan 9 DVDrip" / "VIDEO_TS").mkdir(parents=True)
        (src / "Karajan 9 DVDrip" / "VIDEO_TS" / "VTS_01_1.VOB").write_text("v")
        (src / "Album (1963)").mkdir()
        (src / "Album (1963)" / "01.flac").write_text("a")
        (src / "Album (1963)" / "cover.jpg").write_text("c")
        (src / "single.mp3").write_text("s")
        (src / "notes.txt").write_text("n")
        (src / ".partial").write_text("x")
        return src, music, video, self.dir / "done"

    def test_files_by_kind_as_hardlinks_once(self):
        src, music, video, done = self.tree()
        got = ms.import_downloads(src, music, video, done)
        self.assertEqual(got, {"Album (1963)": "music", "Karajan 9 DVDrip": "video", "single.mp3": "music"})
        vob = video / "Karajan 9 DVDrip" / "VIDEO_TS" / "VTS_01_1.VOB"
        self.assertTrue(vob.samefile(src / "Karajan 9 DVDrip" / "VIDEO_TS" / "VTS_01_1.VOB"))
        self.assertTrue((music / "Album (1963)" / "cover.jpg").exists())
        self.assertTrue((music / "single.mp3").exists())
        self.assertFalse((music / "notes.txt").exists() or (video / "notes.txt").exists())
        # Second run: nothing new, nothing redone (even after the library copy is gone).
        (music / "single.mp3").unlink()
        self.assertEqual(ms.import_downloads(src, music, video, done), {})
        self.assertFalse((music / "single.mp3").exists())

    def test_existing_destination_is_left_alone(self):
        src, music, video, done = self.tree()
        (music / "Album (1963)").mkdir()
        got = ms.import_downloads(src, music, video, done)
        self.assertNotIn("Album (1963)", got)
        self.assertFalse((music / "Album (1963)" / "01.flac").exists())


class PinchflatProfile(unittest.TestCase):
    WANT = {"name": "Concerts", "preferred_resolution": "1080p", "shorts_behaviour": "exclude", "output_path_template": "/{{ source_custom_name }}/{{ title }}.{{ ext }}"}

    def world(self, profiles):
        def create(body, q):
            profiles.append(dict(body["media_profile"], id=len(profiles) + 1))
            return {"data": profiles[-1]}

        routes = {("GET", "/api/media_profiles"): lambda b, q: {"data": [dict(x) for x in profiles]}, ("POST", "/api/media_profiles"): create}
        for x in profiles:
            routes[("PUT", f"/api/media_profiles/{x['id']}")] = lambda b, q, x=x: x.update(b["media_profile"])
        return Fake(routes)

    def test_creates_then_idempotent(self):
        profiles = []
        fake = self.world(profiles)
        pf = ms.Api("http://pf", transport=fake)
        self.assertEqual(ms.ensure_pinchflat_profile(pf, self.WANT), ["added"])
        self.assertEqual(ms.ensure_pinchflat_profile(pf, self.WANT), [])
        self.assertEqual(len(profiles), 1)

    def test_puts_back_only_managed_fields(self):
        profiles = [{"id": 3, "name": "Concerts", "preferred_resolution": "2160p", "shorts_behaviour": "exclude", "sub_langs": "ar", "output_path_template": self.WANT["output_path_template"]}]
        fake = self.world(profiles)
        self.assertEqual(ms.ensure_pinchflat_profile(ms.Api("http://pf", transport=fake), self.WANT), ["preferred_resolution"])
        self.assertEqual(fake.made("PUT", "/api/media_profiles/3")[0][2], {"media_profile": {"preferred_resolution": "1080p"}})
        self.assertEqual(profiles[0]["sub_langs"], "ar")


if __name__ == "__main__":
    unittest.main()


# --- settings ---------------------------------------------------------------

HOSTS = ["localhost", "127.0.0.1", "butternut", "100.105.41.75", "butternut.tail1a9f7c.ts.net"]


def login_route(good_password):
    def login(body, query):
        form = dict(body)
        ok = form.get("password") == good_password
        raise ms.ApiError(302, "redirect", location="/" if ok else "/login?returnUrl=&loginFailed=true")

    return login


class ArrAuth(unittest.TestCase):
    def host(self, **kw):
        h = {
            "id": 1,
            "authenticationMethod": "forms",
            "authenticationRequired": "disabledForLocalAddresses",
            "allowedHosts": ", ".join(HOSTS),
            "username": "sonarr",
            "password": "********",
            "passwordConfirmation": "",
            "bindAddress": "*",
        }
        h.update(kw)
        return h

    def test_in_place_with_matching_password_does_nothing(self):
        fake = Fake({("GET", "/api/v3/config/host"): self.host(), ("POST", "/login"): login_route("pw")})
        self.assertEqual(ms.ensure_arr_auth(ms.Api("http://x", transport=fake), "sonarr", "/api/v3", "sonarr", HOSTS, "pw"), [])
        self.assertEqual(fake.made("PUT", "/api/v3/config/host/1"), [])
        login = fake.made("POST", "/login")[0][2]
        self.assertIsInstance(login, ms.Form)

    def test_wrong_password_is_reset_rest_kept(self):
        fake = Fake({("GET", "/api/v3/config/host"): self.host(), ("POST", "/login"): login_route("old"), ("PUT", "/api/v3/config/host/1"): {}})
        changed = ms.ensure_arr_auth(ms.Api("http://x", transport=fake), "sonarr", "/api/v3", "sonarr", HOSTS, "new")
        self.assertEqual(changed, ["password", "passwordConfirmation", "username"])
        body = fake.made("PUT", "/api/v3/config/host/1")[0][2]
        self.assertEqual((body["password"], body["passwordConfirmation"], body["bindAddress"]), ("new", "new", "*"))

    def test_allowed_hosts_only_without_password_keeps_masked_password(self):
        fake = Fake({("GET", "/api/v1/config/host"): self.host(allowedHosts="localhost, 127.0.0.1"), ("PUT", "/api/v1/config/host/1"): {}})
        changed = ms.ensure_arr_auth(ms.Api("http://x", transport=fake), "prowlarr", "/api/v1", "prowlarr", HOSTS, None)
        self.assertEqual(changed, ["allowedHosts"])
        body = fake.made("PUT", "/api/v1/config/host/1")[0][2]
        self.assertEqual((body["password"], body["passwordConfirmation"]), ("********", ""))
        self.assertEqual(ms.split_list(body["allowedHosts"]), HOSTS)
        self.assertEqual(fake.made("POST", "/login"), [])

    def test_allowed_hosts_order_and_spacing_ignored(self):
        fake = Fake({("GET", "/api/v3/config/host"): self.host(allowedHosts=",".join(reversed(HOSTS)))})
        self.assertEqual(ms.ensure_arr_auth(ms.Api("http://x", transport=fake), "radarr", "/api/v3", "sonarr", HOSTS, None), [])

    def test_fresh_install_gets_forms_login(self):
        h = self.host(authenticationMethod="none", username="", password="", allowedHosts="")
        fake = Fake({("GET", "/api/v3/config/host"): h, ("POST", "/login"): login_route("x"), ("PUT", "/api/v3/config/host/1"): {}})
        changed = ms.ensure_arr_auth(ms.Api("http://x", transport=fake), "radarr", "/api/v3", "radarr", HOSTS, "pw")
        self.assertIn("authenticationMethod", changed)
        body = fake.made("PUT", "/api/v3/config/host/1")[0][2]
        self.assertEqual((body["authenticationMethod"], body["username"], body["password"]), ("forms", "radarr", "pw"))


class MediaManagement(unittest.TestCase):
    def test_turns_on_extra_files(self):
        mm = {"id": 1, "importExtraFiles": False, "extraFileExtensions": "srt", "copyUsingHardlinks": True, "other": 5}
        fake = Fake({("GET", "/api/v3/config/mediamanagement"): mm, ("PUT", "/api/v3/config/mediamanagement/1"): {}})
        changed = ms.ensure_media_management(ms.Api("http://x", transport=fake), "radarr", "srt,ass,ssa,sub,idx")
        self.assertEqual(changed, ["extraFileExtensions", "importExtraFiles"])
        body = fake.made("PUT", "/api/v3/config/mediamanagement/1")[0][2]
        self.assertEqual((body["importExtraFiles"], body["extraFileExtensions"], body["other"]), (True, "srt,ass,ssa,sub,idx", 5))

    def test_in_place(self):
        mm = {"id": 1, "importExtraFiles": True, "extraFileExtensions": "srt, ass,ssa,sub,idx", "copyUsingHardlinks": True}
        fake = Fake({("GET", "/api/v3/config/mediamanagement"): mm})
        self.assertEqual(ms.ensure_media_management(ms.Api("http://x", transport=fake), "radarr", "srt,ass,ssa,sub,idx"), [])


def mediabrowser(**kw):
    n = {
        "implementation": "MediaBrowser",
        "name": "",
        "supportsOnDownload": True,
        "supportsOnRename": True,
        "supportsOnGrab": True,
        "supportsOnMovieDelete": True,
        "fields": [
            {"name": "host", "value": None},
            {"name": "port", "value": 8096},
            {"name": "useSsl", "value": False},
            {"name": "apiKey", "value": None},
            {"name": "notify", "value": False},
            {"name": "updateLibrary", "value": True},
        ],
    }
    n.update(kw)
    return n


class JellyfinNotification(unittest.TestCase):
    def test_adds_from_schema(self):
        fake = Fake({("GET", "/api/v3/notification"): [], ("GET", "/api/v3/notification/schema"): [{"implementation": "Slack"}, mediabrowser()], ("POST", "/api/v3/notification"): {}})
        ms.ensure_jellyfin_notification(ms.Api("http://x", transport=fake), "radarr", "127.0.0.1", 8096, "KEY")
        body = fake.made("POST", "/api/v3/notification")[0][2]
        fields = {f["name"]: f["value"] for f in body["fields"]}
        self.assertEqual((body["name"], fields["host"], fields["apiKey"]), ("Jellyfin", "127.0.0.1", "KEY"))
        self.assertTrue(body["onDownload"] and body["onRename"] and body["onMovieDelete"])
        self.assertNotIn("onGrab", body)

    def test_adopts_existing_masked_key(self):
        n = mediabrowser(id=4, name="Emby", onDownload=True, onRename=True, onMovieDelete=True)
        n["fields"][0]["value"] = "127.0.0.1"
        n["fields"][3]["value"] = ms.MASK
        fake = Fake({("GET", "/api/v3/notification"): [n]})
        self.assertEqual(ms.ensure_jellyfin_notification(ms.Api("http://x", transport=fake), "radarr", "127.0.0.1", 8096, "KEY"), [])
        self.assertEqual(fake.made("POST", "/api/v3/notification"), [])

    def test_fixes_existing(self):
        n = mediabrowser(id=4, name="Emby", onDownload=True)
        fake = Fake({("GET", "/api/v3/notification"): [n], ("PUT", "/api/v3/notification/4"): {}})
        changed = ms.ensure_jellyfin_notification(ms.Api("http://x", transport=fake), "radarr", "127.0.0.1", 8096, "KEY")
        self.assertEqual(changed, ["host", "apiKey", "onRename", "onMovieDelete"])
        self.assertEqual(fake.made("PUT", "/api/v3/notification/4")[0][2]["name"], "Emby")


class FakeBazarr:
    """Just enough of Bazarr's form-data settings API."""

    def __init__(self, settings=None, profiles=None, enabled=(), series=(), movies=()):
        self.settings = settings or {
            "general": {"enabled_providers": [], "serie_default_enabled": False, "serie_default_profile": "", "movie_default_enabled": False, "movie_default_profile": "", "use_sonarr": False, "use_radarr": False},
            "sonarr": {"ip": "127.0.0.1", "port": 8989, "base_url": "/", "ssl": False, "apikey": ""},
            "radarr": {"ip": None, "port": None, "base_url": None, "ssl": None, "apikey": ""},
            "auth": {"type": None, "username": "", "password": ""},
            "opensubtitlescom": {"username": "", "password": ""},
            "subdl": {"api_key": ""},
        }
        self.profiles = list(profiles or [])
        self.langs = [{"code2": c, "enabled": c in enabled} for c in ("ar", "en", "fr")]
        self.series = [dict(s) for s in series]
        self.movies = [dict(m) for m in movies]
        self.posts = []

    def post_settings(self, body, query):
        self.posts.append(list(body))
        form = {}
        for k, v in body:
            form.setdefault(k, []).append(v)
        if "languages-enabled" in form:
            for lang in self.langs:
                lang["enabled"] = lang["code2"] in form["languages-enabled"]
        if "languages-profiles" in form:
            self.profiles = json.loads(form["languages-profiles"][0])
        for k, vs in form.items():
            parts = k.split("-")
            if parts[0] != "settings":
                continue
            v = vs if parts[-1] == "enabled_providers" else vs[0]
            if v == "true":
                v = True
            elif v == "false":
                v = False
            if parts[-1] == "password" and parts[1] == "auth":
                v = hashlib.md5(v.encode()).hexdigest()
            elif parts[-1] == "port" or parts[-1].endswith("_profile"):
                v = int(v)
            self.settings.setdefault(parts[1], {})[parts[2]] = v

    def assign(self, items, key, form_key):
        def post(body, query):
            ids = [int(v) for k, v in body if k == form_key]
            pids = [int(v) for k, v in body if k == "profileid"]
            for i, p in zip(ids, pids):
                for item in items:
                    if item[key] == i:
                        item["profileId"] = p

        return post

    def routes(self):
        return {
            ("GET", "/api/system/settings"): lambda b, q: json.loads(json.dumps(self.settings)),
            ("POST", "/api/system/settings"): self.post_settings,
            ("GET", "/api/system/languages"): lambda b, q: [dict(lang) for lang in self.langs],
            ("GET", "/api/system/languages/profiles"): lambda b, q: json.loads(json.dumps(self.profiles)),
            ("GET", "/api/series"): lambda b, q: {"data": self.series},
            ("POST", "/api/series"): self.assign(self.series, "sonarrSeriesId", "seriesid"),
            ("GET", "/api/movies"): lambda b, q: {"data": self.movies},
            ("POST", "/api/movies"): self.assign(self.movies, "radarrId", "radarrid"),
        }


class Bazarr(Tmp):
    def config(self, **kw):
        c = {
            "url": "http://bz",
            "api_key_file": self.secret("bazarr", "BZ"),
            "sonarr": {"ip": "127.0.0.1", "port": 8989, "api_key_file": self.secret("sonarr", "SK")},
            "radarr": {"ip": "127.0.0.1", "port": 7878, "api_key_file": self.secret("radarr", "RK")},
            "profile": "Arabic + English",
            "languages": ["ar", "en"],
            "providers": ["embeddedsubtitles"],
            "username": "bazarr",
        }
        c.update(kw)
        return c

    def sync(self, bz, cfg):
        fake = Fake(bz.routes())
        ms.run_bazarr(cfg, fake)
        return fake

    def test_fresh_then_idempotent(self):
        bz = FakeBazarr(enabled=["fr"], series=[{"sonarrSeriesId": 7, "profileId": None}], movies=[{"radarrId": 3, "profileId": None}, {"radarrId": 4, "profileId": 9}])
        bz.profiles = [{"profileId": 9, "name": "French", "cutoff": None, "items": [], "mustContain": [], "mustNotContain": [], "originalFormat": None, "tag": None}]
        cfg = self.config(password_file=self.secret("ui", "pw"))
        self.sync(bz, cfg)
        g = bz.settings["general"]
        self.assertTrue(g["use_sonarr"] and g["use_radarr"])
        self.assertEqual((bz.settings["sonarr"]["apikey"], bz.settings["radarr"]["apikey"], bz.settings["radarr"]["port"]), ("SK", "RK", 7878))
        self.assertEqual({lang["code2"] for lang in bz.langs if lang["enabled"]}, {"ar", "en", "fr"})
        self.assertEqual([p["name"] for p in bz.profiles], ["French", "Arabic + English"])
        new = bz.profiles[1]
        self.assertEqual((new["profileId"], [i["language"] for i in new["items"]]), (10, ["ar", "en"]))
        self.assertEqual((g["serie_default_enabled"], g["serie_default_profile"], g["movie_default_profile"]), (True, 10, 10))
        self.assertEqual(g["enabled_providers"], ["embeddedsubtitles"])
        self.assertEqual(bz.settings["auth"], {"type": "form", "username": "bazarr", "password": hashlib.md5(b"pw").hexdigest()})
        self.assertEqual([s["profileId"] for s in bz.series], [10])
        self.assertEqual([m["profileId"] for m in bz.movies], [10, 9])  # a hand-picked profile stays

        bz.posts.clear()
        fake = self.sync(bz, cfg)
        self.assertEqual(bz.posts, [])
        self.assertEqual(fake.made("POST", "/api/series") + fake.made("POST", "/api/movies"), [])

    def test_providers_keep_unmanaged_and_add_accounts(self):
        bz = FakeBazarr(enabled=["ar", "en"])
        bz.settings["general"]["enabled_providers"] = ["podnapisi", "opensubtitlescom"]
        cfg = self.config(
            providers=["embeddedsubtitles", "subdl"],
            credential_files={"subdl-api_key": self.secret("subdl", "SD")},
        )
        self.sync(bz, cfg)
        self.assertEqual(bz.settings["general"]["enabled_providers"], ["podnapisi", "embeddedsubtitles", "subdl"])
        self.assertEqual(bz.settings["subdl"]["api_key"], "SD")
        self.assertEqual(bz.settings["auth"]["type"], None)  # no password: login untouched

    def test_existing_profile_adopted_not_rewritten(self):
        prof = {"profileId": 2, "name": "Arabic + English", "cutoff": None, "items": [{"id": 1, "language": "ar"}], "mustContain": [], "mustNotContain": [], "originalFormat": None, "tag": None}
        bz = FakeBazarr(enabled=["ar", "en"], profiles=[prof])
        self.sync(bz, self.config())
        self.assertEqual(bz.profiles, [prof])
        self.assertEqual(bz.settings["general"]["serie_default_profile"], 2)
        self.assertFalse(any("languages-profiles" in dict(p) for p in bz.posts))


class JellyfinOptions(unittest.TestCase):
    def test_realtime_and_preferences(self):
        folders = [
            {"Name": "Movies", "ItemId": "m", "Locations": ["/srv/media/library/movies"], "LibraryOptions": {"EnableRealtimeMonitor": False, "SubtitleDownloadLanguages": [], "Keep": 1}},
            {"Name": "Shows", "ItemId": "s", "Locations": ["/srv/media/library/shows"], "LibraryOptions": {"EnableRealtimeMonitor": True, "SubtitleDownloadLanguages": ["eng"]}},
            {"Name": "Other", "ItemId": "o", "Locations": ["/elsewhere"], "LibraryOptions": {}},
        ]
        fake = Fake(
            {
                ("GET", "/Library/VirtualFolders"): folders,
                ("POST", "/Library/VirtualFolders/LibraryOptions"): {},
                ("GET", "/System/Configuration"): {"PreferredMetadataLanguage": "", "MetadataCountryCode": "US", "X": 1},
                ("POST", "/System/Configuration"): {},
                ("GET", "/Users"): [{"Id": "u1", "Name": "a", "Configuration": {"SubtitleLanguagePreference": ""}}, {"Id": "u2", "Name": "b", "Configuration": {"SubtitleLanguagePreference": "fre"}}],
                ("POST", "/Users/u1/Configuration"): {},
            }
        )
        jf = ms.Api("http://jf", transport=fake)
        self.assertEqual(ms.ensure_jellyfin_library_options(jf, ["/srv/media/library/movies", "/srv/media/library/shows"], ["ara", "eng"]), ["Movies"])
        body = fake.made("POST", "/Library/VirtualFolders/LibraryOptions")[0][2]
        self.assertEqual(body, {"Id": "m", "LibraryOptions": {"EnableRealtimeMonitor": True, "SubtitleDownloadLanguages": ["ara", "eng"], "Keep": 1}})
        diff, users = ms.ensure_jellyfin_server_options(jf, "en", "US", "ara")
        self.assertEqual((diff, users), (["PreferredMetadataLanguage"], ["a"]))
        self.assertEqual(fake.made("POST", "/System/Configuration")[0][2], {"PreferredMetadataLanguage": "en", "MetadataCountryCode": "US", "X": 1})
        self.assertEqual(fake.made("POST", "/Users/u1/Configuration")[0][2]["SubtitleLanguagePreference"], "ara")


class RunSettings(Tmp):
    def test_failures_are_warnings(self):
        cfg = {
            "arr": {"radarr": {"url": "http://r", "api_key_file": self.secret("r", "RK")}},
            "settings": {
                "auth": {"allowed_hosts": HOSTS, "apps": {"radarr": {"url": "http://r", "api": "/api/v3", "api_key_file": self.secret("r2", "RK"), "username": "radarr"}}},
                "extra_file_extensions": "srt",
                "jellyfin_notify": {"host": "127.0.0.1", "port": 8096, "api_key_file": str(self.dir / "missing")},
            },
        }
        failed = ms.run_settings(cfg, Fake({}))
        self.assertEqual(failed, ["radarr login", "radarr media management", "radarr Jellyfin notification"])

    def test_main_exits_zero(self):
        conf = self.dir / "c.json"
        conf.write_text(json.dumps({"settings": {}}))
        self.assertEqual(ms.main(["settings", "--config", str(conf)]), 0)


def ntfy_schema(**kw):
    n = {
        "implementation": "Ntfy",
        "name": "",
        "includeHealthWarnings": False,
        "supportsOnGrab": True,
        "supportsOnDownload": True,
        "supportsOnUpgrade": True,
        "supportsOnHealthIssue": True,
        "supportsOnManualInteractionRequired": True,
        "supportsOnMovieAdded": True,
        "fields": [
            {"name": "serverUrl", "value": None},
            {"name": "priority", "value": 3},
            {"name": "topics", "value": []},
            {"name": "clickUrl", "value": None},
        ],
    }
    n.update(kw)
    return n


class ArrNtfy(unittest.TestCase):
    def test_adds_ready_and_failures_only(self):
        fake = Fake({("GET", "/api/v3/notification"): [], ("GET", "/api/v3/notification/schema"): [ntfy_schema()], ("POST", "/api/v3/notification"): {}})
        ms.ensure_arr_ntfy(ms.Api("http://x", transport=fake), "radarr", "http://127.0.0.1:2586", "media", "https://jf")
        body = fake.made("POST", "/api/v3/notification")[0][2]
        fields = {f["name"]: f["value"] for f in body["fields"]}
        self.assertEqual((fields["serverUrl"], fields["topics"], fields["clickUrl"]), ("http://127.0.0.1:2586", ["media"], "https://jf"))
        on = sorted(k for k, v in body.items() if k.startswith("on") and v)
        self.assertEqual(on, ["onDownload", "onHealthIssue", "onManualInteractionRequired", "onUpgrade"])
        self.assertFalse(body.get("onGrab") or body["includeHealthWarnings"])

    def test_adopts_topic_and_turns_grab_off(self):
        other = ntfy_schema(id=1, name="agents")
        other["fields"][2]["value"] = ["agents"]
        mine = ntfy_schema(id=2, name="phone", onGrab=True, onDownload=True, onUpgrade=True, onHealthIssue=True, onManualInteractionRequired=True)
        mine["fields"][0]["value"] = "http://127.0.0.1:2586"
        mine["fields"][2]["value"] = ["media"]
        fake = Fake({("GET", "/api/v3/notification"): [other, mine], ("PUT", "/api/v3/notification/2"): {}})
        changed = ms.ensure_arr_ntfy(ms.Api("http://x", transport=fake), "sonarr", "http://127.0.0.1:2586", "media")
        self.assertEqual(changed, ["onGrab"])
        self.assertEqual(fake.made("PUT", "/api/v3/notification/1"), [])

    def test_in_place(self):
        mine = ntfy_schema(id=2, onDownload=True, onUpgrade=True, onHealthIssue=True, onManualInteractionRequired=True)
        mine["fields"][0]["value"] = "http://127.0.0.1:2586"
        mine["fields"][2]["value"] = ["media"]
        fake = Fake({("GET", "/api/v3/notification"): [mine]})
        self.assertEqual(ms.ensure_arr_ntfy(ms.Api("http://x", transport=fake), "sonarr", "http://127.0.0.1:2586", "media"), [])


class SeerrNtfy(unittest.TestCase):
    def test_enables_failed_keeps_other_types(self):
        cur = {"enabled": False, "embedPoster": True, "types": 8, "options": {"url": "", "topic": "", "tags": "", "priority": 3, "locale": "en"}}
        store = {"v": cur}

        def post(body, query):
            store["v"] = body

        fake = Fake({("GET", "/api/v1/settings/notifications/ntfy"): lambda b, q: json.loads(json.dumps(store["v"])), ("POST", "/api/v1/settings/notifications/ntfy"): post})
        seerr = ms.Api("http://s", transport=fake)
        self.assertTrue(ms.ensure_seerr_ntfy(seerr, "http://127.0.0.1:2586", "media"))
        self.assertEqual(store["v"]["types"], 8 | 16)
        self.assertEqual((store["v"]["enabled"], store["v"]["options"]["topic"], store["v"]["options"]["locale"]), (True, "media", "en"))
        self.assertFalse(ms.ensure_seerr_ntfy(seerr, "http://127.0.0.1:2586", "media"))


class FakeJellyfin:
    """Just enough Jellyfin for jellyfin-public: network config read at
    startup (KnownProxies live only after a restart), users and policies."""

    def __init__(self, users=None, network=None, live=False):
        self.network = dict(network or {"KnownProxies": [], "LocalNetworkSubnets": [], "EnableRemoteAccess": True})
        self.live_proxies = list(self.network["KnownProxies"]) if live else []
        self.conf = {"RemoteClientBitrateLimit": 0, "Other": 1}
        self.users = users if users is not None else [
            {"Id": "a1", "Name": "jellyfin", "Policy": {"IsAdministrator": True, "EnableRemoteAccess": True, "AuthenticationProviderId": "x"}},
        ]
        self.folders = [
            {"Name": "Movies", "ItemId": "f00d", "Locations": ["/srv/media/library/movies"]},
            {"Name": "Shows", "ItemId": "beef", "Locations": ["/srv/media/library/shows"]},
            {"Name": "Private", "ItemId": "dead", "Locations": ["/srv/media/library/private"]},
        ]
        self.restarts = 0
        self.passwords = {}
        self.calls = []

    def __call__(self, method, url, headers, body):
        u = urllib.parse.urlsplit(url)
        path, query = u.path, dict(urllib.parse.parse_qsl(u.query))
        self.calls.append((method, path, body, query, dict(headers)))
        if (method, path) == ("GET", "/System/Info/Public"):
            return {"StartupWizardCompleted": True}
        if (method, path) == ("GET", "/System/Configuration/network"):
            return dict(self.network)
        if (method, path) == ("POST", "/System/Configuration/network"):
            self.network = dict(body)
            return None
        if (method, path) == ("GET", "/System/Endpoint"):
            xff = headers.get("X-Forwarded-For")
            forwarded = bool(xff) and "127.0.0.1" in self.live_proxies
            return {"IsLocal": not forwarded, "IsInNetwork": not forwarded}
        if (method, path) == ("POST", "/System/Restart"):
            self.restarts += 1
            self.live_proxies = list(self.network["KnownProxies"])
            return None
        if (method, path) == ("GET", "/System/Configuration"):
            return dict(self.conf)
        if (method, path) == ("POST", "/System/Configuration"):
            self.conf = dict(body)
            return None
        if (method, path) == ("GET", "/Users"):
            return [json.loads(json.dumps(x)) for x in self.users]
        if (method, path) == ("POST", "/Users/New"):
            user = {"Id": f"u{len(self.users)}", "Name": body["Name"], "Policy": {"IsAdministrator": False, "EnableAllFolders": True, "EnableContentDownloading": True}}
            self.users.append(user)
            self.passwords[user["Id"]] = body["Password"]
            return json.loads(json.dumps(user))
        if (method, path) == ("POST", "/Users/Password"):
            self.passwords[query["userId"]] = body["NewPw"]
            return None
        if (method, path) == ("GET", "/Library/VirtualFolders"):
            return self.folders
        if method == "POST" and path.startswith("/Users/") and path.endswith("/Policy"):
            uid = path.split("/")[2]
            next(x for x in self.users if x["Id"] == uid)["Policy"] = dict(body)
            return None
        raise ms.ApiError(404, f"{method} {path}")

    def made(self, method, path):
        return [c for c in self.calls if c[0] == method and c[1] == path]

    def user(self, name):
        return next(x for x in self.users if x["Name"] == name)


class JellyfinPublic(Tmp):
    def cfg(self, guest_password="s3cret"):
        return {
            "jellyfin_public": {
                "url": "http://jf",
                "api_key_file": self.secret("key", "k"),
                "known_proxies": ["127.0.0.1"],
                "lan_subnets": ["10.0.0.0/8", "100.64.0.0/10"],
                "remote_bitrate": 4000000,
                "guest_username": "guest",
                "guest_password_file": self.secret("guest", guest_password) if guest_password else None,
                "guest_applied_file": str(self.dir / "guest.applied"),
                "library_paths": ["/srv/media/library/movies", "/srv/media/library/shows"],
                "login_attempts": 5,
                "max_sessions": 2,
            }
        }

    def public(self, jf, cfg=None):
        return ms.run_public(cfg or self.cfg(), transport=jf, sleep=lambda _: None)

    def test_fresh_server_hardened_in_one_run(self):
        jf = FakeJellyfin()
        self.assertEqual(self.public(jf), [])
        self.assertEqual(jf.network["KnownProxies"], ["127.0.0.1"])
        self.assertEqual(jf.network["LocalNetworkSubnets"], ["10.0.0.0/8", "100.64.0.0/10"])
        self.assertEqual(jf.restarts, 1)  # KnownProxies only applies after one
        self.assertEqual(jf.conf, {"RemoteClientBitrateLimit": 4000000, "Other": 1})
        admin = jf.user("jellyfin")["Policy"]
        self.assertFalse(admin["EnableRemoteAccess"])
        self.assertEqual(admin["AuthenticationProviderId"], "x")  # rest kept
        guest = jf.user("guest")["Policy"]
        self.assertEqual(jf.passwords[jf.user("guest")["Id"]], "s3cret")
        self.assertFalse(guest["IsAdministrator"])
        self.assertTrue(guest["IsHidden"])
        self.assertTrue(guest["EnableRemoteAccess"])
        self.assertFalse(guest["EnableAllFolders"])
        self.assertEqual(sorted(guest["EnabledFolders"]), ["beef", "f00d"])
        self.assertFalse(guest["EnableContentDownloading"])
        self.assertFalse(guest["EnableContentDeletion"])
        self.assertEqual(guest["RemoteClientBitrateLimit"], 4000000)
        self.assertEqual(guest["LoginAttemptsBeforeLockout"], 5)
        self.assertEqual(guest["MaxActiveSessions"], 2)
        # The live check forges a public client address.
        probe = jf.made("GET", "/System/Endpoint")[0][4]
        self.assertEqual(probe["X-Forwarded-For"], ms.PUBLIC_TEST_IP)

    def test_second_run_changes_nothing(self):
        jf = FakeJellyfin()
        self.public(jf)
        before = len([c for c in jf.calls if c[0] == "POST"])
        self.assertEqual(self.public(jf), [])
        self.assertEqual(len([c for c in jf.calls if c[0] == "POST"]), before)
        self.assertEqual(jf.restarts, 1)

    def test_keeps_existing_network_entries(self):
        jf = FakeJellyfin(network={"KnownProxies": ["10.1.1.1"], "LocalNetworkSubnets": ["10.0.0.0/8"], "EnableRemoteAccess": False}, live=True)
        self.assertEqual(self.public(jf), [])
        self.assertEqual(jf.network["KnownProxies"], ["10.1.1.1", "127.0.0.1"])
        self.assertEqual(jf.network["LocalNetworkSubnets"], ["10.0.0.0/8", "100.64.0.0/10"])
        self.assertTrue(jf.network["EnableRemoteAccess"])

    def test_fails_closed_when_proxies_never_go_live(self):
        jf = FakeJellyfin()
        jf.network["KnownProxies"] = ["127.0.0.1"]
        orig = jf.__call__

        def call(method, url, headers, body):
            r = orig(method, url, headers, body)
            jf.live_proxies = []  # restart never picks it up
            return r

        self.assertIn("forwarded headers", self.public(call))

    def test_password_reset_only_when_sops_changes(self):
        jf = FakeJellyfin()
        self.public(jf)
        self.public(jf)
        self.assertEqual(jf.made("POST", "/Users/Password"), [])  # created with it
        self.public(jf, self.cfg("n3w"))
        self.assertEqual(len(jf.made("POST", "/Users/Password")), 1)
        self.assertEqual(jf.passwords[jf.user("guest")["Id"]], "n3w")

    def test_adopts_hand_made_guest(self):
        users = FakeJellyfin().users + [{"Id": "g", "Name": "Guest", "Policy": {"IsAdministrator": False, "EnableAllFolders": True}}]
        jf = FakeJellyfin(users=users)
        self.assertEqual(self.public(jf), [])
        self.assertEqual(jf.made("POST", "/Users/New"), [])
        self.assertEqual(jf.passwords["g"], "s3cret")
        self.assertFalse(jf.user("Guest")["Policy"]["EnableAllFolders"])

    def test_refuses_admin_as_guest(self):
        jf = FakeJellyfin()
        cfg = self.cfg()
        cfg["jellyfin_public"]["guest_username"] = "jellyfin"
        self.assertIn("guest", self.public(jf, cfg))

    def test_no_guest_password_is_a_failure(self):
        jf = FakeJellyfin()
        self.assertEqual(self.public(jf, self.cfg(guest_password=None)), ["guest"])
        self.assertEqual(jf.made("POST", "/Users/New"), [])

    def test_no_libraries_is_a_failure(self):
        jf = FakeJellyfin()
        jf.folders = []
        self.assertEqual(self.public(jf), ["guest"])

    def test_main_exit_status_gates_funnel(self):
        cfg_file = self.dir / "cfg.json"
        cfg_file.write_text(json.dumps({"settings": {}}))  # no jellyfin_public
        self.assertEqual(ms.main(["jellyfin-public", "--config", str(cfg_file)]), 1)


class JellyfinBranding(Tmp):
    def routes(self, conf, brand):
        def post_conf(body, query):
            conf.clear()
            conf.update(body)

        def post_brand(body, query):
            brand.clear()
            brand.update(body)

        return {
            ("GET", "/System/Info/Public"): {"StartupWizardCompleted": True},
            ("GET", "/System/Configuration"): lambda b, q: dict(conf),
            ("POST", "/System/Configuration"): post_conf,
            ("GET", "/System/Configuration/branding"): lambda b, q: dict(brand),
            ("POST", "/System/Configuration/branding"): post_brand,
        }

    def test_sets_then_idempotent(self):
        conf = {"ServerName": "butternut", "X": 1}
        brand = {"CustomCss": "", "LoginDisclaimer": None, "SplashscreenEnabled": True}
        fake = Fake(self.routes(conf, brand))
        jf = ms.Api("http://jf", transport=fake)
        self.assertEqual(ms.ensure_jellyfin_branding(jf, "Greenhouse", "a{}", "hi"), ["server name", "custom CSS", "login disclaimer"])
        self.assertEqual(conf, {"ServerName": "Greenhouse", "X": 1})
        self.assertEqual(brand, {"CustomCss": "a{}", "LoginDisclaimer": "hi", "SplashscreenEnabled": True})
        self.assertEqual(ms.ensure_jellyfin_branding(jf, "Greenhouse", "a{}", "hi"), [])
        self.assertEqual(len(fake.made("POST", "/System/Configuration")), 1)
        self.assertEqual(len(fake.made("POST", "/System/Configuration/branding")), 1)

    def test_hand_edit_put_back_only_what_differs(self):
        conf = {"ServerName": "Greenhouse"}
        brand = {"CustomCss": "edited", "LoginDisclaimer": "hi"}
        fake = Fake(self.routes(conf, brand))
        jf = ms.Api("http://jf", transport=fake)
        self.assertEqual(ms.ensure_jellyfin_branding(jf, "Greenhouse", "a{}", "hi"), ["custom CSS"])
        self.assertEqual(fake.made("POST", "/System/Configuration"), [])

    def test_run_reads_css_file_and_key(self):
        conf, brand = {}, {}
        fake = Fake(self.routes(conf, brand))
        css = self.dir / "g.css"
        css.write_text("b{}")
        cfg = {"branding": {"url": "http://jf", "api_key_file": self.secret("k", "KEY"), "server_name": "Greenhouse", "custom_css_file": str(css), "login_disclaimer": "hi"}}
        ms.run_branding(cfg, fake)
        self.assertEqual(brand["CustomCss"], "b{}")
        self.assertIn('Token="KEY"', fake.calls[0][4]["Authorization"])

    def test_main_never_fails(self):
        conf = self.dir / "c.json"
        conf.write_text(json.dumps({"branding": {"url": "http://127.0.0.1:9", "api_key_file": str(self.dir / "missing"), "server_name": "G", "custom_css_file": "x", "login_disclaimer": ""}}))
        self.assertEqual(ms.main(["branding", "--config", str(conf)]), 0)
