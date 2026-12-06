"""data-usage-collector: per-cgroup socket accounting for the quota.

Runs as root. Reads the bpftrace probe's per-minute map dumps, labels each
cgroup (T3 thread, container / CI job, unit), attributes work done on
someone's behalf (nix-daemon workers, docker builds), keeps only traffic
to public and tailnet addresses, and writes the SQLite store. The
interface counters of the default-route device are the minute's ground
truth (`iface`). Nothing is logged about usage itself.
"""
import ipaddress
import json
import os
import re
import sqlite3
import subprocess
import sys
import threading
import time
from dataclasses import replace
from pathlib import Path
from typing import NamedTuple, Optional

sys.path.insert(0, str(Path(__file__).resolve().parent))

from core import classify  # noqa: E402
from store import Consumer, Store  # noqa: E402

LINE = re.compile(r"^@b\[(tx|rx), (\d+), (\d+), ([0-9A-Fa-f:.]+), (.*)\]: (\d+)$")
# Anchored on the full path: a process with a delegated cgroup subtree can
# mkdir any name below it, but not above.
T3_SCOPE = re.compile(r"^/user\.slice/user-\d+\.slice/user@\d+\.service/app\.slice/app-t3code\.slice/"
                      r"(?:[^/]+/)*t3code-([a-z]+)-[0-9a-f]+\.scope$")
AGENTS_SLICE = re.compile(r"^/agents\.slice/agents-([^/]+)\.slice(?:/|$)")
DOCKER_SCOPE = re.compile(r"^/system\.slice/docker-([0-9a-f]{12,})\.scope$")
APP_SCOPE = re.compile(r"/app-(?:sway-|gnome-|niri-)?(.+?)(?:@[^/]*)?-[0-9a-f]+\.scope$")
GITLAB = "com.gitlab.gitlab-runner."
NIX_VIA = "nix (via nix-daemon)"
DOCKER_EST = "docker build (estimated)"
DOCKER_UNITS = {"docker", "containerd"}
# Per consumer per flush: a process spraying addresses or rotating names
# can't make the store grow without bound; the rest folds into "other".
MAX_PROGRAMS = 24
MAX_PREFIXES = 16
# LAN bytes are socket payload; the interface counts the wire (TCP/IP
# headers, ACKs). Scaled up before subtracting so LAN copies don't leak
# ~5 % into the quota.
LAN_OVERHEAD = 1.05
IDLE_FORGET = 86400  # cgroups unseen this long leave the in-memory caches


class Sample(NamedTuple):
    cg: int
    pid: int
    comm: str
    dir: str
    addr: str
    bytes: int


def parse_probe_line(line: str) -> Optional[Sample]:
    m = LINE.match(line.strip())
    if not m:
        return None
    d, cg, pid, addr, comm, n = m.groups()
    return Sample(int(cg), int(pid), comm, d, addr, int(n))


def _session_of(cmdline):
    for i, a in enumerate(cmdline):
        for flag in ("--session-id", "--resume"):
            if a.startswith(flag + "="):
                return a.split("=", 1)[1]
            if a == flag and i + 1 < len(cmdline):
                return cmdline[i + 1]
    return None


def label_cgroup(path: str, environ: dict, cmdline: list, cwd: Optional[str], docker: Optional[dict]) -> Consumer:
    """What a cgroup is, from its path and one of its processes."""
    def thread(name):
        return Consumer(0, "thread", name, thread_id=environ.get("T3CODE_THREAD_ID"),
                        session_id=_session_of(cmdline), cwd=cwd, config_dir=environ.get("CLAUDE_CONFIG_DIR"))

    if m := T3_SCOPE.search(path):
        return thread(m.group(1))
    if m := AGENTS_SLICE.search(path):
        return thread(m.group(1))
    if m := DOCKER_SCOPE.search(path):
        info = docker or {}
        labels = info.get("labels") or {}
        job = labels.get(GITLAB + "job.name")
        return Consumer(0, "container", f"CI {job}" if job else info.get("name") or f"container {m.group(1)[:12]}",
                        ci_job=labels.get(GITLAB + "job.id"), ci_ref=labels.get(GITLAB + "job.ref"),
                        ci_project=labels.get(GITLAB + "project.id"), image=info.get("image"))
    base = path.rstrip("/").rsplit("/", 1)[-1]
    if base.endswith(".service"):
        return Consumer(0, "unit", base[: -len(".service")])
    if m := APP_SCOPE.search(path):
        return Consumer(0, "unit", m.group(1))
    if re.fullmatch(r"session-\d+\.scope", base):
        return Consumer(0, "unit", "login session")
    return Consumer(0, "unknown", base or "root")


def nix_client_pid(cmdline: list) -> Optional[int]:
    """nix-daemon forks one worker per client, `nix-daemon <client pid>`."""
    if len(cmdline) == 2 and cmdline[0].endswith("nix-daemon") and cmdline[1].isdigit():
        return int(cmdline[1])
    return None


def is_quota_minute(conn: Optional[str], dev: Optional[str], trusted_dir: Path) -> bool:
    """The household quota: the `meadow` Wi-Fi (wifi-home), or wired `lan`
    behind its router (trusted-networks leaves /run/trusted-networks/<dev> only
    after its gateway IP+MAC check). `orchard` has a quota of its own, not
    this one."""
    if conn == "meadow":
        return True
    return conn == "lan" and bool(dev) and (Path(trusted_dir) / dev).exists()


def _prefix(addr: str) -> str:
    ip = ipaddress.ip_address(addr)
    return str(ipaddress.ip_network(f"{ip}/{24 if ip.version == 4 else 48}", strict=False))


def _is_docker_build(cmdline: list) -> bool:
    if not cmdline or not os.path.basename(cmdline[0]).startswith("docker"):
        return False
    args = set(cmdline[1:])
    return "build" in args or "buildx" in args or ("compose" in args and "build" in args)


class Collector:
    def __init__(self, store: Store, system, trusted_dir: Path = Path("/run/trusted-networks"), boot: str = ""):
        self.store, self.sys, self.trusted_dir, self.boot = store, system, Path(trusted_dir), boot
        self.labels = {}   # cgroup id -> Consumer
        self.ids = {}      # (cgroup id, kind, name, thread) -> consumer row id
        self.seen = {}     # cgroup id -> last flush it had traffic

    def prune(self, now: int):
        """Forget cgroups idle for IDLE_FORGET (their rows stay in the store)."""
        old = {cg for cg, t in self.seen.items() if now - t > IDLE_FORGET}
        for cg in old:
            self.seen.pop(cg, None)
            self.labels.pop(cg, None)
            forget = getattr(self.sys, "forget", None)
            if forget:
                forget(cg)
        self.ids = {k: v for k, v in self.ids.items() if k[0] not in old}

    # ------------------------------------------------------------ labelling
    def consumer(self, cg: int, pid: int) -> Consumer:
        if cg in self.labels:
            return self.labels[cg]
        path = self.sys.cgroup_path(cg)
        if path is None:
            return Consumer(cg, "unknown", f"cgroup {cg}")  # vanished before we looked: keep the bytes
        pids = self.sys.pids_in(cg) or [pid]
        rep = next((p for p in pids if self.sys.environ(p).get("T3CODE_THREAD_ID")), pids[0])
        m = DOCKER_SCOPE.search(path)
        c = label_cgroup(path, self.sys.environ(rep), self.sys.cmdline(rep), self.sys.cwd(rep),
                         self.sys.docker_info(m.group(1)) if m else None)
        c = replace(c, cgroup_id=cg)
        self.labels[cg] = c
        return c

    def consumer_row(self, c: Consumer, now: int) -> int:
        key = (c.cgroup_id, c.kind, c.name, c.thread_id)
        if key not in self.ids:
            self.ids[key] = self.store.consumer_id(c, self.boot, now)
        return self.ids[key]

    def find_nix_client(self, pid: int) -> Optional[int]:
        for _ in range(12):
            if not pid or pid <= 1:
                return None
            client = nix_client_pid(self.sys.cmdline(pid))
            if client:
                return client
            pid = self.sys.ppid(pid)
        return None

    def docker_build_threads(self):
        out = []
        for cg, c in list(self.labels.items()):
            if c.kind != "thread" or self.sys.cgroup_path(cg) is None:
                continue
            if any(_is_docker_build(self.sys.cmdline(p)) for p in self.sys.pids_in(cg)):
                out.append(c)
        return out

    def attribute(self, s: Sample, builders=None):
        """[(Consumer, program, share 0..1)] for one sample. `builders`: a
        per-flush cache of docker_build_threads()."""
        c = self.consumer(s.cg, s.pid)
        if c.kind == "unit" and c.name == "nix-daemon":
            client = self.find_nix_client(s.pid)
            ccg = client and self.sys.cgroup_id_of_pid(client)
            if ccg:
                return [(self.consumer(ccg, client), NIX_VIA, 1.0)]
        if c.kind == "unit" and c.name in DOCKER_UNITS:
            if builders is None:
                builders = self.docker_build_threads()
            if builders:
                return [(b, DOCKER_EST, 1.0 / len(builders)) for b in builders]
        return [(c, s.comm, 1.0)]

    # ------------------------------------------------------------ minute
    def flush(self, samples, now: int):
        try:
            self._flush(samples, now)
        except sqlite3.Error as e:  # a locked or broken DB loses this minute, not the collector
            print(f"data-usage-collector: flush failed: {e}", file=sys.stderr, flush=True)

    def _flush(self, samples, now: int):
        ts = now // 60 * 60
        hour = ts - ts % 3600
        conn, dev = self.sys.active_connection()
        quota_min = is_quota_minute(conn, dev, self.trusted_dir)
        subnets = None
        lan = [0, 0]

        peers = None
        rows, remotes = {}, {}
        builders = None
        for s in samples:
            # Bytes to the uplink's own subnets (global IPv6 on-link peers
            # too) cross the interface counters but not the quota: recorded
            # so they can be subtracted.
            if subnets is None:
                subnets = [ipaddress.ip_network(n, strict=False) for n in (self.sys.device_subnets(dev) if dev else [])]
            try:
                ip = ipaddress.ip_address(s.addr)
            except ValueError:
                continue
            if any(ip.version == n.version and ip in n for n in subnets):
                lan[0 if s.dir == "tx" else 1] += s.bytes
                continue
            self.seen[s.cg] = ts
            rclass = classify(s.addr)
            if rclass == "local":
                continue
            peer = ""
            if rclass == "tailnet":
                if peers is None:
                    peers = self.sys.tailnet_peers() or {}
                peer = peers.get(s.addr, s.addr)
            c0 = self.consumer(s.cg, s.pid)
            if builders is None and c0.kind == "unit" and c0.name in DOCKER_UNITS:
                builders = self.docker_build_threads()
            parts = self.attribute(s, builders)
            for i, (c, program, share) in enumerate(parts):
                n = int(s.bytes * share) + (s.bytes - sum(int(s.bytes * p[2]) for p in parts) if i == 0 else 0)
                cid = self.consumer_row(c, ts)
                quota = int(quota_min and rclass == "public")
                key = (ts, quota, conn or "", cid, program, rclass, peer)
                acc = rows.setdefault(key, [0, 0])
                acc[0 if s.dir == "tx" else 1] += n
                if rclass == "public":
                    racc = remotes.setdefault((hour, cid, _prefix(s.addr)), [0, 0])
                    racc[0 if s.dir == "tx" else 1] += n
        rows = _cap(rows, by=lambda k: k[3], limit=MAX_PROGRAMS, fold=lambda k: (*k[:4], "other", *k[5:]))
        remotes = _cap(remotes, by=lambda k: k[1], limit=MAX_PREFIXES, fold=lambda k: (k[0], k[1], "other"))
        if rows:
            self.store.upsert_traffic([(*k, tx, rx) for k, (tx, rx) in rows.items()])
        if remotes:
            self.store.upsert_remotes([(*k, tx, rx) for k, (tx, rx) in remotes.items()])
        if dev and (lan[0] or lan[1]):
            self.store.upsert_lan(ts, conn or "", dev, int(quota_min),
                                  round(lan[0] * LAN_OVERHEAD), round(lan[1] * LAN_OVERHEAD))


def _cap(acc: dict, by, limit: int, fold) -> dict:
    """Keep the `limit` biggest keys per group (`by(key)`); fold the rest
    into `fold(key)`, adding their bytes. Nothing is lost."""
    groups = {}
    for k, v in acc.items():
        groups.setdefault(by(k), []).append((k, v))
    out = {}
    for items in groups.values():
        items.sort(key=lambda kv: -(kv[1][0] + kv[1][1]))
        for k, v in items[:limit]:
            out[k] = list(v)
        for k, v in items[limit:]:
            o = out.setdefault(fold(k), [0, 0])
            o[0] += v[0]
            o[1] += v[1]
    return out


class IfaceSampler:
    """The minute's ground truth: the default-route device's counters,
    sampled on its own timer so quota totals don't depend on the probe. The
    last counters are kept per device and boot, so a collector restart
    doesn't lose the gap."""

    def __init__(self, store: Store, system, trusted_dir: Path = Path("/run/trusted-networks"), boot: str = ""):
        self.store, self.sys, self.trusted_dir, self.boot = store, system, Path(trusted_dir), boot

    def sample(self, now: int):
        conn, dev = self.sys.active_connection()
        if not dev:
            return
        cur = self.sys.iface_counters(dev)
        if cur is None:
            return
        prev = self.store.iface_last(dev, self.boot)
        self.store.set_iface_last(dev, self.boot, *cur)
        if prev is None:
            return
        dtx, drx = cur[0] - prev[0], cur[1] - prev[1]
        if dtx < 0 or drx < 0:  # counters reset (interface re-created)
            return
        quota = is_quota_minute(conn, dev, self.trusted_dir)
        self.store.upsert_iface(now // 60 * 60, conn or "", dev, int(quota), dtx, drx)

    def loop(self, every=60, iterations=None):
        n = 0
        while iterations is None or n < iterations:
            n += 1
            try:
                self.sample(int(time.time()))
            except sqlite3.Error as e:
                print(f"data-usage-collector: interface sample failed: {e}", file=sys.stderr, flush=True)
            if every:
                time.sleep(every - time.time() % every)


def run_sampler(db_path, system, boot, trusted_dir=Path("/run/trusted-networks"), every=60, iterations=None):
    """Thread target: the sampler's own SQLite connection, opened in this
    thread (sqlite3 objects can't cross threads)."""
    store = Store(Path(db_path))
    try:
        IfaceSampler(store, system, trusted_dir, boot).loop(every, iterations)
    finally:
        store.close()


# ================================================================ the real system

def _run(args, timeout=5):
    try:
        p = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
        return p.stdout if p.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        return None


class RealSystem:
    CGROOT = Path("/sys/fs/cgroup")

    def __init__(self):
        self.paths = {}    # cgroup id -> path; kept after the cgroup is gone (short CI jobs)
        self.docker = {}
        self.walked = 0.0

    def _rel(self, path) -> str:
        rel = os.path.relpath(path, self.CGROOT)
        return "/" if rel == "." else "/" + rel

    def _walk(self):
        for root, _, _ in os.walk(self.CGROOT):
            try:
                self.paths[os.stat(root).st_ino] = self._rel(root)
            except OSError:
                pass
        self.walked = time.monotonic()

    def cgroup_path(self, cg):
        if cg not in self.paths and time.monotonic() - self.walked > 10:  # at most one walk per 10 s
            self._walk()
        return self.paths.get(cg)

    def forget(self, cg):
        self.paths.pop(cg, None)

    def on_docker_start(self, ev: dict):
        attrs = ev.get("Actor", {}).get("Attributes", {})
        cid = ev.get("id") or ev.get("Actor", {}).get("ID")
        if not cid:
            return
        self.docker[cid] = {"name": attrs.get("name"), "image": attrs.get("image"),
                            "labels": {k: v for k, v in attrs.items() if k.startswith(GITLAB)}}
        while len(self.docker) > 2000:  # oldest first (insertion order)
            self.docker.pop(next(iter(self.docker)))
        scope = self.CGROOT / "system.slice" / f"docker-{cid}.scope"
        try:
            self.paths[os.stat(scope).st_ino] = self._rel(scope)
        except OSError:
            pass

    def cgroup_id_of_pid(self, pid):
        try:
            rel = Path(f"/proc/{pid}/cgroup").read_text().strip().split("::", 1)[1]
            return os.stat(self.CGROOT / rel.lstrip("/")).st_ino
        except (OSError, IndexError):
            return None

    def pids_in(self, cg):
        path = self.cgroup_path(cg)
        if path is None:
            return []
        try:
            return [int(x) for x in (self.CGROOT / path.lstrip("/") / "cgroup.procs").read_text().split()]
        except (OSError, ValueError):
            return []

    def cmdline(self, pid):
        try:
            return [a for a in Path(f"/proc/{pid}/cmdline").read_bytes().decode(errors="replace").split("\0") if a]
        except OSError:
            return []

    def environ(self, pid):
        try:
            raw = Path(f"/proc/{pid}/environ").read_bytes().decode(errors="replace")
        except OSError:
            return {}
        keep = ("T3CODE_THREAD_ID", "CLAUDE_CONFIG_DIR")
        return dict(kv.split("=", 1) for kv in raw.split("\0") if kv.split("=", 1)[0] in keep and "=" in kv)

    def cwd(self, pid):
        try:
            return os.readlink(f"/proc/{pid}/cwd")
        except OSError:
            return None

    def ppid(self, pid):
        try:
            return int(Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[1])
        except (OSError, IndexError, ValueError):
            return 0

    def docker_info(self, cid):
        if cid in self.docker:
            return self.docker[cid]
        out = _run(["docker", "inspect", "--format", "{{json .}}", cid])
        if not out:
            return None
        try:
            d = json.loads(out)
        except ValueError:
            return None
        info = {"name": d.get("Name", "").lstrip("/"), "image": d.get("Config", {}).get("Image"),
                "labels": d.get("Config", {}).get("Labels") or {}}
        self.docker[cid] = info
        return info

    def watch_docker(self):
        """Cache labels at container start: CI containers often exit before
        the next flush. Runs in a thread; restarts docker events on exit."""
        while True:
            try:
                p = subprocess.Popen(["docker", "events", "--filter", "type=container", "--filter", "event=start",
                                      "--format", "{{json .}}"], stdout=subprocess.PIPE, text=True)
                for line in p.stdout:
                    try:
                        self.on_docker_start(json.loads(line))
                    except ValueError:
                        continue
            except OSError:
                pass
            time.sleep(30)

    def active_connection(self):
        out = _run(["ip", "-j", "route", "show", "default"])
        try:
            routes = json.loads(out) if out else []
        except ValueError:
            routes = []
        if not routes:
            return (None, None)
        dev = min(routes, key=lambda r: r.get("metric", 0)).get("dev")
        conn = (_run(["nmcli", "-t", "-g", "GENERAL.CONNECTION", "device", "show", dev]) or "").strip() or None
        return (conn, dev)

    def iface_counters(self, dev):
        try:
            base = Path(f"/sys/class/net/{dev}/statistics")
            return (int((base / "tx_bytes").read_text()), int((base / "rx_bytes").read_text()))
        except (OSError, ValueError):
            return None

    def device_subnets(self, dev):
        out = _run(["ip", "-j", "addr", "show", "dev", dev])
        try:
            addrs = json.loads(out) if out else []
        except ValueError:
            return []
        return [f"{a['local']}/{a['prefixlen']}" for i in addrs for a in i.get("addr_info", [])
                if a.get("local") and a.get("prefixlen") is not None]

    def tailnet_peers(self):
        out = _run(["tailscale", "status", "--json"])
        try:
            st = json.loads(out) if out else {}
        except ValueError:
            return {}
        peers = {}
        for p in (st.get("Peer") or {}).values():
            name = (p.get("HostName") or p.get("DNSName", "").split(".")[0] or "?")
            for ip in p.get("TailscaleIPs") or []:
                peers[ip] = name
        return peers


VIRTUAL = re.compile(r"^(lo|tailscale\d*|docker\d*|br-.*|veth.*|virbr\d*|wg\d*|tun\d*|tap\d*|vnet\d*)$")


def backfill_devices(names):
    """The physical uplinks among vnstat's interfaces (no bridges, tunnels)."""
    return [n for n in names if not VIRTUAL.match(n)]


def vnstat_backfill(store: Store):
    if store.backfill_days():
        return
    out = _run(["vnstat", "--json", "d"], timeout=20)
    try:
        data = json.loads(out) if out else {}
    except ValueError:
        return
    devs = set(backfill_devices([i.get("name", "") for i in data.get("interfaces", [])]))
    for iface in data.get("interfaces", []):
        if iface.get("name") not in devs:
            continue
        for d in iface.get("traffic", {}).get("day", []):
            dt = d.get("date", {})
            day = f"{dt.get('year'):04d}-{dt.get('month'):02d}-{dt.get('day'):02d}"
            store.add_backfill(day, iface["name"], int(d.get("tx", 0)), int(d.get("rx", 0)))


def main():
    import argparse
    ap = argparse.ArgumentParser(prog="data-usage-collector")
    ap.add_argument("--db", default="/var/lib/data-usage/usage.sqlite")
    ap.add_argument("--probe", required=True)
    ap.add_argument("--bpftrace", default="bpftrace")
    args = ap.parse_args()

    store = Store(Path(args.db))
    system = RealSystem()
    boot = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
    col = Collector(store, system, boot=boot)
    vnstat_backfill(store)
    threading.Thread(target=run_sampler, args=(Path(args.db), system, boot), daemon=True).start()
    threading.Thread(target=system.watch_docker, daemon=True).start()
    try:
        import tokens
        tokens_thread = threading.Thread(target=tokens.root_loop, args=(Path(args.db),), daemon=True)
        tokens_thread.start()
    except ImportError:
        pass

    # errors="replace": a process name that isn't UTF-8 must not kill the loop.
    probe = subprocess.Popen([args.bpftrace, "-q", args.probe], stdout=subprocess.PIPE, text=True, errors="replace")
    # On stop (KillMode=mixed: SIGTERM reaches only us), ask bpftrace to end:
    # its END block prints the last partial minute, flushed below.
    import signal
    signal.signal(signal.SIGTERM, lambda *_: probe.send_signal(signal.SIGINT))
    batch, last_rollup = [], 0
    parsed = unparsed = 0  # health counts only: never log usage itself
    for line in probe.stdout:
        if line.startswith("--end"):
            now = int(time.time())
            col.flush(batch, now)
            batch = []
            if now - last_rollup > 3600:
                try:
                    store.rollup(now)
                except sqlite3.Error as e:
                    print(f"data-usage-collector: rollup failed: {e}", file=sys.stderr, flush=True)
                col.prune(now)
                print(f"data-usage-collector: last hour parsed {parsed} probe lines, {unparsed} unparsed",
                      flush=True)
                parsed = unparsed = 0
                last_rollup = now
            continue
        if line.startswith("--flush") or not line.strip():
            continue
        s = parse_probe_line(line)
        if s:
            batch.append(s)
            parsed += 1
        else:
            unparsed += 1
    if batch:
        col.flush(batch, int(time.time()))
    code = probe.wait()
    if code in (0, -signal.SIGINT, 130):  # stopped on request
        return
    sys.exit(f"data-usage-collector: probe exited ({code})")


if __name__ == "__main__":
    main()
