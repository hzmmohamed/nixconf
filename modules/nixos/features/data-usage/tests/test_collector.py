import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import collector  # noqa: E402
from collector import Collector, Sample  # noqa: E402
from store import Store  # noqa: E402

T3 = ("/user.slice/user-1000.slice/user@1000.service/app.slice/app-t3code.slice/"
      "app-t3code-agents.slice/app-t3code-agents-7be0cd1392d5.slice/t3code-claude-77bcd3e0.scope")


class FakeSystem:
    """Stands in for /proc, cgroupfs, NetworkManager and docker."""

    def __init__(self):
        self.paths = {}        # cgroup id -> path
        self.procs = {}        # pid -> dict(cmdline, environ, cwd, ppid, cgroup)
        self.docker = {}       # container id -> {name, image, labels}
        self.conn = ("meadow", "wlo1")
        self.iface = (0, 0)
        self.peers = {}
        self.subnets = ["192.168.100.0/24"]

    # collector's system interface
    def cgroup_path(self, cg):
        return self.paths.get(cg)

    def cgroup_id_of_pid(self, pid):
        p = self.procs.get(pid)
        return p and p["cgroup"]

    def pids_in(self, cg):
        return [pid for pid, p in self.procs.items() if p["cgroup"] == cg]

    def cmdline(self, pid):
        return self.procs.get(pid, {}).get("cmdline", [])

    def environ(self, pid):
        return self.procs.get(pid, {}).get("environ", {})

    def cwd(self, pid):
        return self.procs.get(pid, {}).get("cwd")

    def ppid(self, pid):
        return self.procs.get(pid, {}).get("ppid", 0)

    def docker_info(self, cid):
        return self.docker.get(cid)

    def active_connection(self):
        return self.conn

    def iface_counters(self, dev):
        return self.iface

    def tailnet_peers(self):
        return self.peers

    def device_subnets(self, dev):
        return self.subnets

    def add(self, pid, cg, cmdline, environ=None, cwd=None, ppid=1):
        self.procs[pid] = dict(cgroup=cg, cmdline=cmdline, environ=environ or {}, cwd=cwd, ppid=ppid)


class Parse(unittest.TestCase):
    def test_parse_probe_line(self):
        s = collector.parse_probe_line("@b[tx, 1234, 567, 160.79.104.10, claude]: 9999")
        self.assertEqual(s, Sample(1234, 567, "claude", "tx", "160.79.104.10", 9999))
        s6 = collector.parse_probe_line("@b[rx, 9, 1, 2606:4700::1, Web Content, x]: 5")
        self.assertEqual((s6.addr, s6.comm, s6.dir), ("2606:4700::1", "Web Content, x", "rx"))

    def test_parse_garbage(self):
        for line in ["", "garbage", "@b[tx, x, 1, 1.2.3.4, a]: 3", "--flush"]:
            self.assertIsNone(collector.parse_probe_line(line))


class Label(unittest.TestCase):
    def test_label_t3_scope(self):
        c = collector.label_cgroup(
            T3, {"T3CODE_THREAD_ID": "t1", "CLAUDE_CONFIG_DIR": "/home/u/.claude-work"},
            ["claude", "--output-format", "stream-json", "--resume=abc"], "/home/u/.t3/worktrees/x/y", None)
        self.assertEqual((c.kind, c.thread_id, c.session_id, c.config_dir, c.cwd),
                         ("thread", "t1", "abc", "/home/u/.claude-work", "/home/u/.t3/worktrees/x/y"))

    def test_label_session_id_flag_form(self):
        c = collector.label_cgroup(T3, {}, ["claude", "--session-id", "s9"], None, None)
        self.assertEqual(c.session_id, "s9")

    def test_label_isolated_agent(self):
        c = collector.label_cgroup("/agents.slice/agents-nixconf.slice/run-r1.scope",
                                   {"T3CODE_THREAD_ID": "t2"}, ["claude"], None, None)
        self.assertEqual((c.kind, c.name, c.thread_id), ("thread", "nixconf", "t2"))

    def test_label_docker_ci(self):
        info = {"name": "runner-abc-project-7-concurrent-0-123-build", "image": "registry/ci:1",
                "labels": {"com.gitlab.gitlab-runner.job.id": "123", "com.gitlab.gitlab-runner.job.ref": "feature-x",
                           "com.gitlab.gitlab-runner.project.id": "7", "com.gitlab.gitlab-runner.job.name": "test"}}
        c = collector.label_cgroup("/system.slice/docker-" + "a" * 64 + ".scope", {}, [], None, info)
        self.assertEqual((c.kind, c.ci_ref, c.ci_job, c.ci_project, c.image, c.name),
                         ("container", "feature-x", "123", "7", "registry/ci:1", "CI test"))

    def test_label_unit(self):
        c = collector.label_cgroup("/system.slice/nix-daemon.service", {}, [], None, None)
        self.assertEqual((c.kind, c.name), ("unit", "nix-daemon"))

    def test_label_app_scope(self):
        c = collector.label_cgroup(
            "/user.slice/user-1000.slice/user@1000.service/app.slice/app-sway-firefox-1234.scope", {}, [], None, None)
        self.assertEqual((c.kind, c.name), ("unit", "firefox"))

    def test_label_regexes_anchored(self):
        c = collector.label_cgroup("/user.slice/user-1000.slice/user@1000.service/app.slice/agents-evil.slice/x.scope",
                                   {"T3CODE_THREAD_ID": "t9"}, [], None, None)
        self.assertNotEqual(c.kind, "thread")
        c = collector.label_cgroup("/system.slice/docker-" + "a" * 64 + ".scope/t3code-claude-1234abcd.scope", {}, [], None, None)
        self.assertNotEqual(c.kind, "thread")

    def test_backfill_devices(self):
        self.assertEqual(collector.backfill_devices(["lo", "wlo1", "eno2", "tailscale0", "docker0", "br-1a2b", "veth9",
                                                     "virbr0", "wg0"]), ["wlo1", "eno2"])

    def test_nix_client_pid(self):
        self.assertEqual(collector.nix_client_pid(["nix-daemon", "253850"]), 253850)
        self.assertIsNone(collector.nix_client_pid(["nix-daemon", "--daemon"]))
        self.assertIsNone(collector.nix_client_pid(["curl", "1"]))

    def test_quota_minute(self):
        with tempfile.TemporaryDirectory() as t:
            td = Path(t)
            self.assertTrue(collector.is_quota_minute("meadow", "wlo1", td))
            self.assertFalse(collector.is_quota_minute("lan", "eno2", td))
            (td / "eno2").write_text("lan via 192.168.100.1")
            self.assertTrue(collector.is_quota_minute("lan", "eno2", td))
            self.assertFalse(collector.is_quota_minute("office", "wlo1", td))
            self.assertFalse(collector.is_quota_minute("orchard", "wlo1", td))
            self.assertFalse(collector.is_quota_minute(None, None, td))


class Flush(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.trusted = Path(self.tmp.name) / "trusted"
        self.trusted.mkdir()
        self.store = Store(Path(self.tmp.name) / "u.sqlite")
        self.sys = FakeSystem()
        self.c = Collector(self.store, self.sys, trusted_dir=self.trusted, boot="b")

    def tearDown(self):
        self.store.close()
        self.tmp.cleanup()

    def rows(self):
        return self.store.db.execute(
            "SELECT c.kind, c.name, c.thread_id, t.program, t.rclass, t.peer, t.quota, t.conn, t.tx, t.rx "
            "FROM traffic t JOIN consumers c ON c.id = t.consumer ORDER BY t.tx").fetchall()

    def test_thread_traffic(self):
        self.sys.paths[10] = T3
        self.sys.add(100, 10, ["claude", "--resume=s1"], {"T3CODE_THREAD_ID": "t1"})
        self.c.flush([Sample(10, 100, "claude", "tx", "160.79.104.10", 500)], now=120)
        self.assertEqual(self.rows(), [("thread", "claude", "t1", "claude", "public", "", 1, "meadow", 500, 0)])

    def test_local_traffic_dropped(self):
        self.sys.paths[10] = "/system.slice/syncthing.service"
        self.c.flush([Sample(10, 1, "syncthing", "tx", "192.168.100.8", 500)], now=120)
        self.assertEqual(self.rows(), [])

    def test_tailnet_counted_not_quota(self):
        self.sys.paths[11] = "/system.slice/sshd.service"
        self.sys.peers = {"100.88.1.2": "phone"}
        self.c.flush([Sample(11, 1, "sshd", "tx", "100.88.1.2", 700)], now=120)
        self.assertEqual(self.rows(), [("unit", "sshd", None, "sshd", "tailnet", "phone", 0, "meadow", 700, 0)])

    def test_vanished_cgroup_keeps_bytes(self):
        self.c.flush([Sample(999, 5, "curl", "rx", "1.1.1.1", 42)], now=120)
        self.assertEqual(self.rows(), [("unknown", "cgroup 999", None, "curl", "public", "", 1, "meadow", 0, 42)])

    def test_label_cached_after_cgroup_vanishes(self):
        self.sys.paths[12] = "/system.slice/docker-" + "b" * 64 + ".scope"
        self.sys.docker["b" * 64] = {"name": "web", "image": "nginx", "labels": {}}
        self.c.flush([Sample(12, 5, "nginx", "rx", "1.1.1.1", 1)], now=60)
        del self.sys.paths[12]
        self.c.flush([Sample(12, 5, "nginx", "rx", "1.1.1.1", 2)], now=120)
        self.assertEqual({r[1] for r in self.rows()}, {"web"})

    def test_minute_gate_uses_flush_connection(self):
        self.sys.paths[10] = "/system.slice/x.service"
        self.sys.conn = ("office", "wlo1")
        self.c.flush([Sample(10, 1, "x", "tx", "1.1.1.1", 10)], now=120)
        self.assertEqual(self.rows()[0][6:8], (0, "office"))

    def test_nix_worker_attributed_to_client(self):
        self.sys.paths[20] = "/system.slice/nix-daemon.service"
        self.sys.paths[10] = T3
        self.sys.add(300, 10, ["nix", "build"], {"T3CODE_THREAD_ID": "t1"})
        self.sys.add(400, 20, ["nix-daemon", "300"])
        self.sys.add(401, 20, ["curl"], ppid=400)  # a fetcher under the worker
        self.c.flush([Sample(20, 401, "curl", "rx", "1.1.1.1", 9000)], now=120)
        self.assertEqual(self.rows()[0][:4], ("thread", "claude", "t1", "nix (via nix-daemon)"))

    def test_docker_build_split_between_threads(self):
        self.sys.paths[30] = "/system.slice/docker.service"
        self.sys.paths[10] = T3
        self.sys.add(500, 10, ["docker", "build", "."], {"T3CODE_THREAD_ID": "t1"})
        self.c.flush([Sample(10, 500, "docker", "tx", "1.1.1.1", 1)], now=60)  # thread seen
        self.c.flush([Sample(30, 2, "dockerd", "rx", "1.1.1.1", 1000)], now=120)
        got = [r for r in self.rows() if r[3] == "docker build (estimated)"]
        self.assertEqual([(r[2], r[9]) for r in got], [("t1", 1000)])

    def test_lan_bytes_recorded_for_subtraction(self):
        self.sys.paths[10] = "/system.slice/nix-serve.service"
        self.c.flush([Sample(10, 1, "nix-serve", "tx", "192.168.100.8", 3000),
                      Sample(10, 1, "nix-serve", "tx", "10.42.0.2", 500),  # cable: another device, not wlo1
                      Sample(10, 1, "x", "rx", "127.0.0.1", 99)], now=120)
        self.assertEqual(self.store.db.execute("SELECT ts, conn, dev, quota, tx, rx FROM lan").fetchall(),
                         [(120, "meadow", "wlo1", 1, round(3000 * collector.LAN_OVERHEAD), 0)])
        self.assertEqual(self.rows(), [])

    def test_onlink_global_ipv6_is_lan(self):
        self.sys.paths[10] = "/system.slice/nix-serve.service"
        self.sys.subnets = ["2a02:1:2:3::5/64"]
        self.c.flush([Sample(10, 1, "nix-serve", "tx", "2a02:1:2:3::8", 3000)], now=120)
        self.assertEqual(self.rows(), [])
        self.assertEqual(self.store.db.execute("SELECT tx FROM lan").fetchall(), [(round(3000 * collector.LAN_OVERHEAD),)])

    def test_programs_capped_per_consumer(self):
        self.sys.paths[10] = "/system.slice/x.service"
        samples = [Sample(10, 1, f"p{i}", "tx", "1.1.1.1", 100 + i) for i in range(collector.MAX_PROGRAMS + 10)]
        self.c.flush(samples, now=120)
        progs = [r[3] for r in self.rows()]
        self.assertEqual(len(progs), collector.MAX_PROGRAMS + 1)
        self.assertIn("other", progs)
        self.assertEqual(sum(r[8] for r in self.rows()), sum(s.bytes for s in samples))  # nothing lost

    def test_prefixes_capped_per_consumer(self):
        self.sys.paths[10] = "/system.slice/x.service"
        samples = [Sample(10, 1, "x", "rx", f"{i + 40}.2.3.4", 10) for i in range(collector.MAX_PREFIXES + 20)]
        self.c.flush(samples, now=120)
        rows = self.store.db.execute("SELECT prefix, rx FROM remotes").fetchall()
        self.assertEqual(len(rows), collector.MAX_PREFIXES + 1)
        self.assertEqual(sum(r[1] for r in rows), 10 * len(samples))

    def test_lan_overhead_applied(self):
        self.sys.paths[10] = "/system.slice/nix-serve.service"
        self.c.flush([Sample(10, 1, "nix-serve", "tx", "192.168.100.8", 10000)], now=120)
        self.assertEqual(self.store.db.execute("SELECT tx FROM lan").fetchone(), (round(10000 * collector.LAN_OVERHEAD),))

    def test_prune_forgets_idle_cgroups(self):
        self.sys.paths[10] = "/system.slice/x.service"
        self.c.flush([Sample(10, 1, "x", "tx", "1.1.1.1", 1)], now=120)
        self.c.prune(now=120 + 3600)
        self.assertIn(10, self.c.labels)
        self.c.prune(now=120 + 2 * 86400)
        self.assertNotIn(10, self.c.labels)
        self.assertEqual(self.c.ids, {})

    def test_flush_survives_db_error(self):
        self.sys.paths[10] = "/system.slice/x.service"
        self.store.db.execute("DROP TABLE traffic")
        self.c.flush([Sample(10, 1, "x", "tx", "1.1.1.1", 10)], now=120)  # logged, not raised


    def test_remote_prefixes(self):
        self.sys.paths[10] = "/system.slice/x.service"
        self.c.flush([Sample(10, 1, "x", "rx", "140.82.112.3", 10), Sample(10, 1, "x", "rx", "140.82.112.9", 5)], now=7200 + 60)
        self.assertEqual(self.store.db.execute("SELECT hour, prefix, rx FROM remotes").fetchall(),
                         [(7200, "140.82.112.0/24", 15)])


class Sampler(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.trusted = Path(self.tmp.name)
        self.path = Path(self.tmp.name) / "u.sqlite"
        self.store = Store(self.path)
        self.sys = FakeSystem()

    def tearDown(self):
        self.store.close()
        self.tmp.cleanup()

    def iface(self):
        return self.store.db.execute("SELECT ts, conn, dev, quota, tx, rx FROM iface ORDER BY ts").fetchall()

    def test_iface_minute(self):
        s = collector.IfaceSampler(self.store, self.sys, self.trusted, boot="b")
        self.sys.iface = (1000, 5000)
        s.sample(now=60)
        self.sys.iface = (1500, 9000)
        s.sample(now=120)
        self.assertEqual(self.iface(), [(120, "meadow", "wlo1", 1, 500, 4000)])

    def test_restart_keeps_baseline(self):
        self.sys.iface = (100, 100)
        collector.IfaceSampler(self.store, self.sys, self.trusted, boot="b").sample(now=60)
        self.sys.iface = (300, 500)
        collector.IfaceSampler(self.store, self.sys, self.trusted, boot="b").sample(now=600)
        self.assertEqual(self.iface(), [(600, "meadow", "wlo1", 1, 200, 400)])

    def test_new_boot_rebaselines(self):
        self.sys.iface = (100, 100)
        collector.IfaceSampler(self.store, self.sys, self.trusted, boot="b1").sample(now=60)
        self.sys.iface = (50, 50)
        collector.IfaceSampler(self.store, self.sys, self.trusted, boot="b2").sample(now=120)
        self.assertEqual(self.iface(), [])

    def test_counter_reset_ignored(self):
        s = collector.IfaceSampler(self.store, self.sys, self.trusted, boot="b")
        self.sys.iface = (1000, 5000)
        s.sample(now=60)
        self.sys.iface = (10, 10)
        s.sample(now=120)
        self.assertEqual(self.iface(), [])


class SamplerThread(unittest.TestCase):
    def test_run_sampler_in_its_own_thread(self):
        import threading
        with tempfile.TemporaryDirectory() as t:
            path = Path(t) / "u.sqlite"
            Store(path).close()
            fake = FakeSystem()
            ticks = iter([(100, 100), (300, 700)])
            fake.iface_counters = lambda dev: next(ticks)
            th = threading.Thread(target=collector.run_sampler, args=(path, fake, "b"),
                                  kwargs={"trusted_dir": Path(t), "every": 0, "iterations": 2})
            th.start()
            th.join(10)
            st = Store(path)
            self.addCleanup(st.close)
            self.assertEqual(st.db.execute("SELECT conn, dev, tx, rx FROM iface").fetchall(), [("meadow", "wlo1", 200, 600)])


class RealSystemPaths(unittest.TestCase):
    def test_vanished_cgroup_path_remembered(self):
        with tempfile.TemporaryDirectory() as t:
            rs = collector.RealSystem()
            rs.CGROOT = Path(t)
            d = Path(t) / "system.slice" / ("docker-" + "c" * 64 + ".scope")
            d.mkdir(parents=True)
            ino = d.stat().st_ino
            rs._walk()
            d.rmdir()
            rs._walk()
            self.assertEqual(rs.cgroup_path(ino), "/system.slice/docker-" + "c" * 64 + ".scope")

    def test_docker_start_registers_cgroup(self):
        with tempfile.TemporaryDirectory() as t:
            rs = collector.RealSystem()
            rs.CGROOT = Path(t)
            cid = "d" * 64
            d = Path(t) / "system.slice" / f"docker-{cid}.scope"
            d.mkdir(parents=True)
            ino = d.stat().st_ino
            rs.on_docker_start({"id": cid, "Actor": {"Attributes": {
                "name": "runner-x", "image": "ci:1", "com.gitlab.gitlab-runner.job.ref": "feature-x"}}})
            d.rmdir()
            self.assertEqual(rs.cgroup_path(ino), f"/system.slice/docker-{cid}.scope")
            self.assertEqual(rs.docker_info(cid)["labels"]["com.gitlab.gitlab-runner.job.ref"], "feature-x")


if __name__ == "__main__":
    unittest.main()
