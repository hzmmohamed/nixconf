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
                "state_dir": str(self.dir / "state"),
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

        def put(kind):
            def f(body, q):
                servers[kind][0].update(body)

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
            routes[("PUT", f"/api/v1/settings/{kind}/0")] = put(kind)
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
        hand = [{"id": 0, "name": "My Sonarr", "activeProfileName": "Any", "activeProfileId": 1}]
        fake, state, servers, libs, _ = self.world(server_type=2, sonarr_servers=hand)
        state["jf"]["externalHostname"] = "https://mine"
        libs[0]["enabled"] = True
        ms.run_seerr(self.config(), fake)
        self.assertEqual(fake.made("POST", "/api/v1/auth/jellyfin"), [])
        self.assertEqual(state["jf"]["externalHostname"], "https://mine")
        self.assertEqual([lib["enabled"] for lib in libs], [True, False, False])
        self.assertEqual(servers["sonarr"], hand)  # untouched
        self.assertEqual(len(servers["radarr"]), 1)

    def test_profile_fallback_then_switch(self):
        rp = [{"id": 1, "name": "Any"}]
        fake, state, servers, _, profiles = self.world(radarr_profiles=rp)
        ms.run_seerr(self.config(), fake)
        self.assertEqual(servers["radarr"][0]["activeProfileName"], "Any")
        self.assertTrue((self.dir / "state" / "seerr-radarr-profile-fallback").is_file())
        rp.append({"id": 9, "name": "HD Bluray + WEB"})
        ms.run_seerr(self.config(), fake)
        self.assertEqual(servers["radarr"][0]["activeProfileName"], "HD Bluray + WEB")
        self.assertEqual(servers["radarr"][0]["activeProfileId"], 9)
        self.assertFalse((self.dir / "state" / "seerr-radarr-profile-fallback").exists())

    def test_main_never_fails_for_seerr(self):
        cfg = self.dir / "c.json"
        cfg.write_text('{"seerr": {"url": "http://127.0.0.1:1"}}')
        orig = ms.wait_until
        ms.wait_until = lambda probe, what, **kw: probe()
        try:
            self.assertEqual(ms.main(["seerr", "--config", str(cfg)]), 0)
        finally:
            ms.wait_until = orig


if __name__ == "__main__":
    unittest.main()
