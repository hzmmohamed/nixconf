import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import views  # noqa: E402


def row(tid, gb, project="nixconf", ci=0.0, hours=2, tokens=1_000_000, api=0.01):
    return {"thread_id": tid, "gb": gb, "project": project, "hours": hours, "tokens": tokens, "api_gb": api,
            "parts": {k: v for k, v in (("agents", gb - ci), ("ci", ci)) if v}}


class Typical(unittest.TestCase):
    def test_too_few(self):
        self.assertEqual(views.typical_cost([row("a", 1), row("b", 2)]), {"threads": 2, "enough": False})

    def test_medians_and_kinds(self):
        rows = [row(f"n{i}", gb) for i, gb in enumerate([1, 1, 2, 2, 3])]
        rows += [row(f"r{i}", gb, "routelab", ci=gb * 0.8) for i, gb in enumerate([6, 8, 10])]
        rows += [row("r-code", 1, "routelab"), row("session s9", 50)]  # no T3 id: left out
        t = views.typical_cost(rows)
        self.assertEqual(t["threads"], 9)
        self.assertEqual(t["median_gb"], 2)
        self.assertAlmostEqual(t["per_hour_gb"], 34 / 18)
        self.assertAlmostEqual(t["per_mtok_mb"], 10.0)  # 0.01 GB of API per million tokens
        labels = [(k["label"], k["threads"], k["median_gb"], k["mostly"]) for k in t["kinds"]]
        self.assertEqual(labels[0], ("routelab, with CI or docker", 3, 8, "CI jobs and docker builds"))
        self.assertIn(("nixconf", 5, 2, "agent traffic (API, git, fetches)"), labels)  # one kind: no suffix
        self.assertIn(("routelab, code only", 1, 1, "agent traffic (API, git, fetches)"), labels)


class Project(unittest.TestCase):
    def test_project_of(self):
        self.assertEqual(views.project_of("/home/u/.t3/worktrees/nixconf/data-usage-1bfb"), "nixconf")
        self.assertEqual(views.project_of("/home/u/.t3/worktrees/nixconf"), "nixconf")
        self.assertEqual(views.project_of("/home/u/routelab-monorepo"), "routelab-monorepo")
        self.assertIsNone(views.project_of(None))


if __name__ == "__main__":
    unittest.main()


class MediaCategory(unittest.TestCase):
    def test_media_server_units_are_media(self):
        for name in ("transmission", "pinchflat", "jellyfin", "sonarr-api", "media-settings", "music-assistant", "slskd"):
            self.assertEqual(views.category("unit", name, name), "media", name)

    def test_others_stay_put(self):
        self.assertEqual(views.category("unit", "nix-daemon", "nix"), "nix")
        self.assertEqual(views.category("unit", "firefox", "firefox"), "desktop")
        self.assertEqual(views.category("unit", "musicd", "musicd"), "desktop")
        self.assertEqual(views.category("thread", "jellyfin", "node"), "agents")
