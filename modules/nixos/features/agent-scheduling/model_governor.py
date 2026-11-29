#!/usr/bin/env python3
"""model-governor: unload llama-swap's on-demand models when agents need the box.

Policy (docs/plans/2026-11-29-peacelily-agent-host.md, "Scheduling"):

  critical   MemAvailable below `criticalAvailableMiB`: unload every
             on-demand model now, busy or not (an OOM kill is worse).
  pressure   MemAvailable below `minAvailableMiB`, or memory PSI
             "some avg10" at or above `psiSomeAvg10`: unload on-demand
             models idle for `pressureIdleSeconds`.
  agents     the agent cgroups (user.slice, nix-daemon) averaged at least
             `busyCores` CPUs over `busyWindowSeconds`: unload the
             `busyModels` (default: every on-demand model; on peacelily the
             CPU/RAM-heavy MoE) idle for `idleSeconds`. A chat request
             reloads the model; it goes again once it has been idle that long.

Resident models (llama-swap's persistent group, ttl 0) are never touched.
"Idle" means llama-server's /metrics reports no request in flight and the
model is not starting. After an unload the governor waits `cooldownSeconds`.

Subcommands:
  run      the loop (systemd service)
  status   one observation and what `run` would do now (no action)
  unload   unload every on-demand model now (before a heavy build)

Stdlib only. Config: JSON file (`--config`, default /etc/model-governor.json).
"""
import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path

DEFAULT_CONFIG = "/etc/model-governor.json"

DEFAULTS = {
    "url": "http://127.0.0.1:9292",
    "resident": [],
    "busyModels": None,
    "proxies": {},
    "agentCgroups": ["user.slice", "system.slice/nix-daemon.service"],
    "cgroupRoot": "/sys/fs/cgroup",
    "procRoot": "/proc",
    "intervalSeconds": 5,
    "minAvailableMiB": 2048,
    "criticalAvailableMiB": 1024,
    "psiSomeAvg10": 15.0,
    "busyCores": 4.0,
    "busyWindowSeconds": 60,
    "idleSeconds": 120,
    "pressureIdleSeconds": 20,
    "cooldownSeconds": 30,
    "httpTimeoutSeconds": 3,
}


def load_config(path):
    cfg = dict(DEFAULTS)
    p = Path(path)
    if p.exists():
        cfg.update(json.loads(p.read_text()))
    return cfg


# --- readers (pure parsers + thin file/HTTP wrappers) ---


def parse_meminfo(text):
    """MemAvailable in MiB."""
    for line in text.splitlines():
        if line.startswith("MemAvailable:"):
            return int(line.split()[1]) / 1024
    raise ValueError("no MemAvailable in meminfo")


def parse_psi_some_avg10(text):
    for line in text.splitlines():
        if line.startswith("some "):
            for part in line.split()[1:]:
                k, _, v = part.partition("=")
                if k == "avg10":
                    return float(v)
    raise ValueError("no 'some avg10' in PSI")


def parse_cpu_usage_usec(text):
    for line in text.splitlines():
        k, _, v = line.partition(" ")
        if k == "usage_usec":
            return int(v)
    return 0


def parse_running(payload):
    """llama-swap GET /running -> {model id: state}."""
    data = json.loads(payload) if isinstance(payload, (str, bytes)) else payload
    items = data.get("running", []) if isinstance(data, dict) else data
    out = {}
    for item in items or []:
        if isinstance(item, dict) and item.get("model"):
            out[item["model"]] = item.get("state", "ready")
        elif isinstance(item, str):
            out[item] = "ready"
    return out


def parse_requests_processing(text):
    """llama-server /metrics -> requests in flight (None if absent)."""
    for line in text.splitlines():
        if line.startswith("llamacpp:requests_processing"):
            try:
                return int(float(line.split()[-1]))
            except ValueError:
                return None
    return None


def read_text(path):
    return Path(path).read_text()


def http_get(url, timeout):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return r.read().decode()


def http_post(url, timeout):
    req = urllib.request.Request(url, data=b"", method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status


def agent_usage_usec(cfg):
    total = 0
    for cg in cfg["agentCgroups"]:
        try:
            total += parse_cpu_usage_usec(read_text(Path(cfg["cgroupRoot"]) / cg / "cpu.stat"))
        except OSError:
            pass  # not there (no lingering user yet, no nix-daemon socket activation)
    return total


def unload_url(cfg, model):
    return cfg["url"].rstrip("/") + "/api/models/unload/" + urllib.parse.quote(model, safe=":")


# --- the decision (pure; tests drive it with observations) ---


@dataclass
class Observation:
    now: float
    mem_available_mib: float
    psi_some_avg10: float
    agent_usage_usec: int
    running: dict
    processing: dict = field(default_factory=dict)


class Governor:
    def __init__(self, cfg):
        self.cfg = cfg
        self.resident = set(cfg["resident"])
        busy = cfg.get("busyModels")
        self.busy_models = None if busy is None else set(busy)
        self.samples = deque()
        self.last_active = {}
        self.last_action = float("-inf")

    def agent_cores(self, now, usage):
        self.samples.append((now, usage))
        window = self.cfg["busyWindowSeconds"]
        while len(self.samples) > 2 and now - self.samples[1][0] >= window:
            self.samples.popleft()
        t0, u0 = self.samples[0]
        span = now - t0
        # Half a window at least, so a burst at start-up doesn't count.
        if span < window / 2:
            return 0.0
        return max(0, usage - u0) / (span * 1e6)

    def observe(self, obs):
        """Return [(model, reason)] to unload now; updates state as if done."""
        cfg = self.cfg
        cores = self.agent_cores(obs.now, obs.agent_usage_usec)
        self.cores = cores

        for m in list(self.last_active):
            if m not in obs.running:
                del self.last_active[m]
        for m, state in obs.running.items():
            busy = state != "ready" or (obs.processing.get(m) or 0) > 0
            if m not in self.last_active or busy:
                self.last_active[m] = obs.now

        candidates = sorted(m for m in obs.running if m not in self.resident)
        if not candidates or obs.now - self.last_action < cfg["cooldownSeconds"]:
            return []

        mem = obs.mem_available_mib
        if mem < cfg["criticalAvailableMiB"]:
            chosen = candidates
            reason = f"critical: MemAvailable {mem:.0f} MiB < {cfg['criticalAvailableMiB']}"
        else:
            if mem < cfg["minAvailableMiB"] or obs.psi_some_avg10 >= cfg["psiSomeAvg10"]:
                idle = cfg["pressureIdleSeconds"]
                reason = f"memory pressure: MemAvailable {mem:.0f} MiB, PSI some avg10 {obs.psi_some_avg10:.1f}"
            elif cores >= cfg["busyCores"]:
                idle = cfg["idleSeconds"]
                reason = f"agents busy: {cores:.1f} CPUs over {cfg['busyWindowSeconds']}s"
                if self.busy_models is not None:
                    candidates = [m for m in candidates if m in self.busy_models]
            else:
                return []
            chosen = [m for m in candidates if obs.now - self.last_active[m] >= idle]
            reason += f", idle >= {idle}s"

        if chosen:
            self.last_action = obs.now
            for m in chosen:
                self.last_active.pop(m, None)
        return [(m, reason) for m in chosen]


# --- I/O around it ---


def observe_now(cfg):
    timeout = cfg["httpTimeoutSeconds"]
    proc = Path(cfg["procRoot"])
    running = parse_running(http_get(cfg["url"].rstrip("/") + "/running", timeout))
    processing = {}
    for m in running:
        proxy = cfg["proxies"].get(m)
        if not proxy:
            continue
        try:
            processing[m] = parse_requests_processing(http_get(proxy.rstrip("/") + "/metrics", timeout))
        except (OSError, urllib.error.URLError):
            processing[m] = None
    return Observation(
        now=time.monotonic(),
        mem_available_mib=parse_meminfo(read_text(proc / "meminfo")),
        psi_some_avg10=parse_psi_some_avg10(read_text(proc / "pressure" / "memory")),
        agent_usage_usec=agent_usage_usec(cfg),
        running=running,
        processing=processing,
    )


def do_unload(cfg, model, reason):
    try:
        status = http_post(unload_url(cfg, model), cfg["httpTimeoutSeconds"])
        print(f"unloaded {model} ({reason}) -> HTTP {status}", flush=True)
        return True
    except (OSError, urllib.error.URLError) as e:
        print(f"unload {model} failed ({reason}): {e}", file=sys.stderr, flush=True)
        return False


def cmd_run(cfg):
    gov = Governor(cfg)
    down = False
    while True:
        try:
            obs = observe_now(cfg)
            if down:
                print("llama-swap answers again", flush=True)
                down = False
        except (OSError, urllib.error.URLError, ValueError) as e:
            if not down:
                print(f"llama-swap not answering ({e}); waiting", file=sys.stderr, flush=True)
                down = True
            time.sleep(cfg["intervalSeconds"])
            continue
        for model, reason in gov.observe(obs):
            do_unload(cfg, model, reason)
        time.sleep(cfg["intervalSeconds"])


def cmd_status(cfg):
    obs = observe_now(cfg)
    resident = set(cfg["resident"])
    usage = agent_usage_usec(cfg)
    time.sleep(1)
    cores = (agent_usage_usec(cfg) - usage) / 1e6
    print(f"MemAvailable   {obs.mem_available_mib:.0f} MiB (pressure < {cfg['minAvailableMiB']}, critical < {cfg['criticalAvailableMiB']})")
    print(f"PSI some avg10 {obs.psi_some_avg10:.1f} (pressure >= {cfg['psiSomeAvg10']})")
    print(f"agent CPUs     {cores:.1f} now (busy >= {cfg['busyCores']} over {cfg['busyWindowSeconds']}s)")
    for m, state in sorted(obs.running.items()):
        kind = "resident" if m in resident else "on-demand"
        print(f"model          {m}: {state}, {kind}, in flight: {obs.processing.get(m, '?')}")
    if not obs.running:
        print("model          (none loaded)")
    return 0


def cmd_unload(cfg):
    running = parse_running(http_get(cfg["url"].rstrip("/") + "/running", cfg["httpTimeoutSeconds"]))
    targets = sorted(m for m in running if m not in set(cfg["resident"]))
    if not targets:
        print("no on-demand model loaded")
        return 0
    ok = all([do_unload(cfg, m, "requested") for m in targets])
    return 0 if ok else 1


def main(argv=None):
    ap = argparse.ArgumentParser(prog="model-governor", description=__doc__.split("\n")[0])
    ap.add_argument("--config", default=DEFAULT_CONFIG)
    ap.add_argument("command", choices=["run", "status", "unload"])
    args = ap.parse_args(argv)
    cfg = load_config(args.config)
    try:
        if args.command == "run":
            cmd_run(cfg)
        elif args.command == "status":
            return cmd_status(cfg)
        else:
            return cmd_unload(cfg)
    except (OSError, urllib.error.URLError) as e:
        print(f"model-governor: llama-swap at {cfg['url']} not answering: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
