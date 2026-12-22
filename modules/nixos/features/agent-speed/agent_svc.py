"""agent-svc: supporting servers (dev stacks, databases, preview servers) as
services, not background commands that never end.

    agent-svc up <name> [--ready URL|tcp:[HOST:]PORT ...] [--ready-log REGEX]
                        [--ready-cmd CMD] [--timeout 120] [--idle 30m] [--heavy]
                        [--cwd DIR] [--as NAME] [--json] [-- <command…>]
        start it as a transient user unit (or reuse the running one), block
        until ready, print URL/ports. Without a command, <name> comes from
        .agent/services.toml (searched from the cwd up to the repo root).
    agent-svc with <name> -- <job…>     lease the service for one job (starting a
                                        defined service that is down), run it
    agent-svc lease <name>              lease for this session, across turns
    agent-svc release <name>            drop this session's lease
    agent-svc ls [--json]               state, uptime, owner, leases, CPU, memory, ports
    agent-svc logs <name> [--since 5m] [--grep PAT] [-n 200]
    agent-svc down <name>… | --all-mine
    agent-svc reap                      idle/orphan reaper (user timer, every 5 min)
    agent-svc hook session-end          Claude SessionEnd hook (payload on stdin)

Lifetime: a service stops when its owner session ends (SessionEnd hook, or
the owner process died) and nothing else leases it, when it has had no lease
for its idle time (default 30 min), or on `down`. Readiness waits on events:
a journal follow for --ready-log, otherwise an HTTP/TCP/command probe every
250 ms up to --timeout; never a fixed sleep. On failure: the last 40 log lines.

Heavy services (--heavy, or `heavy = true` in services.toml) are capped at
AGENT_SVC_HEAVY_CAP (default 3) per user, separately from `heavy`'s slots.

State (stable, version 1, read by the T3 Services strip): see
docs/plans/2026-12-22-agent-svc.md. $XDG_RUNTIME_DIR/agent-svc/:
    services/<name>.json      one file per service (written atomically)
    leases/<name>/<id>.json   one file per lease
    events.jsonl              append-only: up, ready, failed, lease, release, job, down, reap
"""
import argparse
import fcntl
import hashlib
import json
import os
import re
import secrets
import select
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

import speedlib as sl

VERSION = 1
NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,62}$")
DEFAULT_IDLE = 30 * 60
DEFAULT_TIMEOUT = 120
PROBE_EVERY = 0.25
# Not passed into the unit: shell bookkeeping, and the caller's terminal.
ENV_SKIP = {"_", "SHLVL", "PWD", "OLDPWD", "PS1", "PS2", "TERM_SESSION_ID", "COLUMNS", "LINES"}


class Fail(Exception):
    def __init__(self, msg, code=1):
        super().__init__(msg)
        self.code = code


# ------------------------------------------------------------------ state


def root():
    if os.environ.get("AGENT_SVC_DIR"):
        return os.environ["AGENT_SVC_DIR"]
    base = os.environ.get("XDG_RUNTIME_DIR") or "/run/user/%d" % os.getuid()
    return os.path.join(base, "agent-svc")


def _p(*parts):
    return os.path.join(root(), *parts)


def unit_of(name):
    return "agent-svc-%s.service" % name


def write_json(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = "%s.%d.tmp" % (path, os.getpid())
    with open(tmp, "w") as f:
        json.dump(obj, f, indent=1, sort_keys=True)
    os.replace(tmp, path)


def read_json(path):
    try:
        with open(path) as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def load(name):
    return read_json(_p("services", name + ".json"))


def save(svc):
    write_json(_p("services", svc["name"] + ".json"), svc)


def all_services():
    try:
        names = sorted(f[:-5] for f in os.listdir(_p("services")) if f.endswith(".json"))
    except OSError:
        return []
    return [s for s in (load(n) for n in names) if s]


class Lock:
    """Serialises state changes (start, stop, reap) across processes."""

    def __enter__(self):
        os.makedirs(root(), exist_ok=True)
        self.fd = os.open(_p("lock"), os.O_RDWR | os.O_CREAT | os.O_CLOEXEC, 0o600)
        fcntl.flock(self.fd, fcntl.LOCK_EX)
        return self

    def __exit__(self, *_):
        os.close(self.fd)


def event(name, ev, **kw):
    rec = dict(t=round(time.time(), 3), service=name, event=ev, **kw)
    try:
        os.makedirs(root(), exist_ok=True)
        with open(_p("events.jsonl"), "a") as f:
            f.write(json.dumps(rec, separators=(",", ":")) + "\n")
    except OSError:
        pass
    # durable copy for agent-time (no command text)
    try:
        sl.log_event("services", {k: v for k, v in rec.items() if k not in ("job",)})
    except OSError:
        pass


def owner():
    """Who is calling: the Claude session (env set in every Bash call), the
    T3 thread, and the process whose death ends the scope."""
    sid = os.environ.get("AGENT_SVC_SESSION") or os.environ.get("CLAUDE_CODE_SESSION_ID") or None
    pid = os.environ.get("AGENT_SVC_OWNER_PID") or os.environ.get("CLAUDE_PID")
    try:
        pid = int(pid) if pid else None
    except ValueError:
        pid = None
    return {"session": sid, "thread": os.environ.get("T3CODE_THREAD_ID") or None, "pid": pid}


def alive(pid):
    if not pid:
        return False
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True


# ------------------------------------------------------------------ leases


def leases(name):
    d = _p("leases", name)
    try:
        files = sorted(os.listdir(d))
    except OSError:
        return []
    out = []
    for f in files:
        if f.endswith(".json"):
            rec = read_json(os.path.join(d, f))
            if rec:
                out.append(rec)
    return out


def live_leases(name):
    """Leases still held; drops job leases whose process is gone."""
    out = []
    for le in leases(name):
        if le.get("pid") and not alive(le["pid"]):
            _drop_lease(name, le["id"], "holder gone")
            continue
        out.append(le)
    return out


def add_lease(name, kind, job=None):
    own = owner()
    if kind == "session":
        lid = "s-" + re.sub(r"[^A-Za-z0-9_-]", "", own["session"] or "anon")[:40]
        pid = own["pid"]
    else:
        lid = "j-%d-%s" % (os.getpid(), secrets.token_hex(3))
        pid = os.getpid()
    rec = dict(id=lid, service=name, kind=kind, session=own["session"], thread=own["thread"],
               pid=pid, since=round(time.time(), 3))
    if job:
        rec["job"] = sl.short(job, 120)
    write_json(_p("leases", name, lid + ".json"), rec)
    event(name, "lease", lease=lid, kind=kind, session=own["session"], **({"job": rec["job"]} if job else {}))
    return lid


def _drop_lease(name, lid, why="released"):
    try:
        os.unlink(_p("leases", name, lid + ".json"))
    except OSError:
        return False
    svc = load(name)
    if svc:
        svc["last_used_at"] = round(time.time(), 3)
        save(svc)
    event(name, "release", lease=lid, why=why)
    return True


# ------------------------------------------------------------------ systemd


def systemctl(*args, check=False):
    return subprocess.run(["systemctl", "--user", *args], capture_output=True, text=True, check=check)


PROPS = ["ActiveState", "SubState", "MainPID", "CPUUsageNSec", "MemoryCurrent", "ControlGroup",
         "ActiveEnterTimestamp", "Result"]


def unit_props(names):
    """unit name -> {prop: value} for every given unit (one systemctl call)."""
    if not names:
        return {}
    p = systemctl("show", "--timestamp=unix", "-p", ",".join(PROPS + ["Id"]), *names)
    out = {}
    for block in p.stdout.strip().split("\n\n"):
        d = dict(l.split("=", 1) for l in block.splitlines() if "=" in l)
        if d.get("Id"):
            out[d["Id"]] = d
    return out


def is_active(props):
    return props.get("ActiveState") in ("active", "activating", "reloading")


def listening_ports(props):
    """TCP ports the unit's processes listen on (cgroup → fds → /proc/net/tcp*)."""
    cg = props.get("ControlGroup")
    if not cg:
        return []
    pids = []
    base = "/sys/fs/cgroup" + cg
    for dirpath, _dirs, files in os.walk(base):
        if "cgroup.procs" in files:
            try:
                with open(os.path.join(dirpath, "cgroup.procs")) as f:
                    pids += [int(x) for x in f.read().split()]
            except OSError:
                pass
    inodes = set()
    for pid in pids:
        fd_dir = "/proc/%d/fd" % pid
        try:
            for fd in os.listdir(fd_dir):
                try:
                    link = os.readlink(os.path.join(fd_dir, fd))
                except OSError:
                    continue
                if link.startswith("socket:["):
                    inodes.add(link[8:-1])
        except OSError:
            pass
    ports = set()
    for table in ("/proc/net/tcp", "/proc/net/tcp6"):
        try:
            with open(table) as f:
                next(f)
                for line in f:
                    col = line.split()
                    if col[3] == "0A" and col[9] in inodes:
                        ports.add(int(col[1].rsplit(":", 1)[1], 16))
        except (OSError, StopIteration, IndexError, ValueError):
            pass
    return sorted(ports)


def last_logs(name, n=40, since=None):
    args = ["journalctl", "--user", "-u", unit_of(name), "-o", "cat", "--no-pager", "-n", str(n)]
    if since:
        args += ["--since", "@%d" % int(since)]
    p = subprocess.run(args, capture_output=True, text=True)
    return p.stdout.rstrip()


# ------------------------------------------------------------------ readiness


def parse_ready(values):
    """CLI/TOML readiness strings -> list of {kind: value} checks."""
    out = []
    for v in values or []:
        if isinstance(v, dict):
            out.append(v)
        elif re.match(r"^https?://", v):
            out.append({"http": v})
        elif v.startswith("tcp:"):
            hp = v[4:]
            out.append({"tcp": hp if ":" in hp else "127.0.0.1:" + hp})
        else:
            raise Fail("--ready takes http(s)://… or tcp:[HOST:]PORT, not %r" % v, 2)
    return out


def probe(check, cwd=None):
    """One attempt: (ok, error text)."""
    try:
        if "http" in check:
            req = urllib.request.Request(check["http"], method="GET")
            try:
                with urllib.request.urlopen(req, timeout=2) as r:
                    return r.status < 500, "HTTP %d" % r.status
            except urllib.error.HTTPError as e:
                return e.code < 500, "HTTP %d" % e.code
        if "tcp" in check:
            host, port = check["tcp"].rsplit(":", 1)
            with socket.create_connection((host, int(port)), timeout=1):
                return True, ""
        if "cmd" in check:
            p = subprocess.run(["bash", "-c", check["cmd"]], cwd=cwd, capture_output=True, timeout=10)
            return p.returncode == 0, "exit %d" % p.returncode
    except (OSError, ValueError, subprocess.TimeoutExpired, urllib.error.URLError) as e:
        return False, str(getattr(e, "reason", e))[:200]
    return True, ""


def first_url(svc):
    for c in svc.get("ready") or []:
        if "http" in c:
            return c["http"]
    return svc.get("url")


def wait_ready(svc, start_ts):
    """Block until every check passes, the unit dies, or the timeout."""
    name = svc["name"]
    unit = unit_of(name)
    deadline = time.monotonic() + svc["timeout_s"]
    checks = svc.get("ready") or []
    logs = [c["log"] for c in checks if "log" in c]
    others = [c for c in checks if "log" not in c]

    def dead():
        props = unit_props([unit]).get(unit, {})
        return not is_active(props)

    if logs:
        rx = [re.compile(r) for r in logs]
        seen = [False] * len(rx)
        j = subprocess.Popen(["journalctl", "--user", "-u", unit, "-o", "cat", "-f", "--no-tail",
                              "--since", "@%d" % int(start_ts)], stdout=subprocess.PIPE, text=True)
        try:
            last_check = time.monotonic()
            while not all(seen):
                left = deadline - time.monotonic()
                if left <= 0:
                    return False, "no log line matching %s within %d s" % (logs, svc["timeout_s"])
                r, _, _ = select.select([j.stdout], [], [], min(left, 1.0))
                if r:
                    line = j.stdout.readline()
                    for i, x in enumerate(rx):
                        if not seen[i] and x.search(line):
                            seen[i] = True
                if time.monotonic() - last_check > 1.0:
                    last_check = time.monotonic()
                    if dead():
                        return False, "the command exited before it was ready"
        finally:
            j.kill()
            j.wait()
    pending = list(others)
    err = ""
    n = 0
    while pending:
        pending = [c for c in pending if not probe(c, svc["cwd"])[0]]
        if not pending:
            break
        n += 1
        if n % 8 == 0 and dead():
            return False, "the command exited before it was ready"
        if time.monotonic() > deadline:
            err = probe(pending[0], svc["cwd"])[1]
            return False, "not ready within %d s (%s: %s)" % (svc["timeout_s"], list(pending[0].values())[0], err)
        time.sleep(PROBE_EVERY)
    if not checks and dead():
        return False, "the command exited at once"
    return True, ""


# ------------------------------------------------------------------ definitions


def duration(v, default):
    if v is None:
        return default
    if isinstance(v, (int, float)):
        return int(v)
    m = re.fullmatch(r"\s*(\d+(?:\.\d+)?)\s*([smh]?)\s*", str(v))
    if not m:
        raise Fail("bad duration %r (use 90, 90s, 30m, 2h)" % v, 2)
    return int(float(m.group(1)) * {"": 1, "s": 1, "m": 60, "h": 3600}[m.group(2)])


def find_defs(cwd):
    """(path, {name: def}) from the nearest .agent/services.toml up to the repo root."""
    import tomllib
    d = os.path.abspath(cwd)
    while True:
        p = os.path.join(d, ".agent", "services.toml")
        if os.path.isfile(p):
            with open(p, "rb") as f:
                return p, (tomllib.load(f).get("services") or {})
        if os.path.exists(os.path.join(d, ".git")) or os.path.dirname(d) == d:
            return None, {}
        d = os.path.dirname(d)


def spec_from_def(name, path, d):
    base = os.path.dirname(os.path.dirname(path))
    cmd = d.get("command")
    if not cmd:
        raise Fail("%s: services.%s has no command" % (path, name), 2)
    ready = parse_ready(d.get("ready") if isinstance(d.get("ready"), list) else ([d["ready"]] if d.get("ready") else []))
    for k in ("ready_log", "ready_cmd"):
        vs = d.get(k)
        for v in (vs if isinstance(vs, list) else [vs] if vs else []):
            ready.append({k[6:]: v})
    return dict(command=cmd if isinstance(cmd, list) else ["bash", "-c", cmd],
                cwd=os.path.normpath(os.path.join(base, d.get("cwd", "."))),
                env={k: str(v) for k, v in (d.get("env") or {}).items()},
                ready=ready, url=d.get("url"), ports=list(d.get("ports") or []),
                heavy=bool(d.get("heavy", False)), idle_s=duration(d.get("idle"), DEFAULT_IDLE),
                timeout_s=duration(d.get("timeout"), DEFAULT_TIMEOUT), source=path)


def config_hash(spec):
    key = {k: spec[k] for k in ("command", "cwd", "env", "ready")}
    return hashlib.sha256(json.dumps(key, sort_keys=True).encode()).hexdigest()[:16]


# ------------------------------------------------------------------ commands


def heavy_cap():
    try:
        return max(1, int(os.environ.get("AGENT_SVC_HEAVY_CAP", "3")))
    except ValueError:
        return 3


def describe(svc, props=None):
    url = first_url(svc)
    ports = svc.get("ports_seen") or svc.get("ports") or []
    bits = [svc["name"], svc["state"]]
    if url:
        bits.append(url)
    if ports:
        bits.append("ports " + ",".join(map(str, ports)))
    return " · ".join(bits)


def start(name, spec, quiet=False):
    """Start (or reuse) a service and wait for it. Returns the service record."""
    if not NAME_RE.match(name):
        raise Fail("bad service name %r (letters, digits, _ . -)" % name, 2)
    unit = unit_of(name)
    h = config_hash(spec)
    with Lock():
        cur = load(name)
        props = unit_props([unit]).get(unit, {})
        if cur and is_active(props):
            if cur.get("config") != h:
                raise Fail("%s is already running with a different command, cwd or readiness "
                           "(%s). Stop it first (`agent-svc down %s`) or use another name (--as)."
                           % (name, cur.get("cwd"), name), 3)
            reused = True
        else:
            reused = False
            if spec["heavy"]:
                actives = unit_props([unit_of(s["name"]) for s in all_services() if s.get("heavy") and s["name"] != name])
                holders = [n[len("agent-svc-"):-len(".service")] for n, pr in actives.items() if is_active(pr)]
                if len(holders) >= heavy_cap():
                    raise Fail("%d heavy services already run (%s); the cap is %d. Stop one "
                               "(`agent-svc down <name>`) or reuse it." % (len(holders), ", ".join(holders), heavy_cap()), 3)
            env = {k: v for k, v in os.environ.items() if k not in ENV_SKIP and "\n" not in v}
            env.update(spec["env"])
            args = ["systemd-run", "--user", "--quiet", "--collect", "--unit", unit,
                    "--working-directory", spec["cwd"], "-p", "CPUAccounting=yes", "-p", "MemoryAccounting=yes",
                    "-p", "TimeoutStopSec=20", "--description", "agent-svc %s" % name]
            for k, v in sorted(env.items()):
                args += ["--setenv", "%s=%s" % (k, v)]
            now = time.time()
            p = subprocess.run(args + ["--"] + spec["command"], capture_output=True, text=True)
            if p.returncode != 0:
                raise Fail("systemd-run failed: %s" % p.stderr.strip())
            cur = dict(version=VERSION, name=name, unit=unit, config=h, owner=owner(),
                       state="starting", started_at=round(now, 3), ready_at=None, stopped_at=None,
                       last_used_at=round(now, 3), last_probe_at=None, probe_error=None, **spec)
            save(cur)
            event(name, "up", session=cur["owner"]["session"], heavy=spec["heavy"])
    if cur["state"] in ("ready",) and reused:
        if not quiet:
            print("%s (reused, up %s)" % (describe(cur), _age(cur.get("started_at"))))
        return cur
    t0 = time.monotonic()
    ok, err = wait_ready(cur, cur["started_at"])
    with Lock():
        cur = load(name) or cur
        props = unit_props([unit]).get(unit, {})
        cur["last_probe_at"] = round(time.time(), 3)
        if ok:
            cur["state"] = "ready"
            cur["ready_at"] = cur.get("ready_at") or round(time.time(), 3)
            cur["probe_error"] = None
            cur["ports_seen"] = listening_ports(props)
            save(cur)
            event(name, "ready", wait_s=round(time.monotonic() - t0, 2), reused=reused)
        else:
            cur["probe_error"] = err
            save(cur)
    if not ok:
        logs = last_logs(name, 40, cur["started_at"])
        if not reused:
            systemctl("stop", unit)
            cur["state"] = "stopped"
            cur["stopped_at"] = round(time.time(), 3)
            save(cur)
        event(name, "failed", why=err)
        raise Fail("%s failed: %s\n--- last log lines (agent-svc logs %s) ---\n%s" % (name, err, name, logs or "(no output)"), 4)
    if not quiet:
        print("%s (ready in %.1f s)" % (describe(cur), time.monotonic() - t0))
    return cur


def spec_from_args(a):
    cwd = os.path.abspath(a.cwd or os.getcwd())
    if a.command:
        cmd = a.command
        if len(cmd) == 1 and re.search(r"[\s;&|<>$`]", cmd[0]):
            cmd = ["bash", "-c", cmd[0]]
        ready = parse_ready(a.ready)
        ready += [{"log": r} for r in a.ready_log or []] + [{"cmd": c} for c in a.ready_cmd or []]
        return dict(command=cmd, cwd=cwd, env={}, ready=ready, url=None, ports=[], heavy=a.heavy,
                    idle_s=duration(a.idle, DEFAULT_IDLE), timeout_s=duration(a.timeout, DEFAULT_TIMEOUT), source="cli")
    path, defs = find_defs(cwd)
    if a.name not in defs:
        where = path or "no .agent/services.toml above %s" % cwd
        raise Fail("%s is not defined (%s); give its command: agent-svc up %s --ready … -- <command>"
                   % (a.name, where, a.name), 2)
    spec = spec_from_def(a.name, path, defs[a.name])
    if a.idle:
        spec["idle_s"] = duration(a.idle, DEFAULT_IDLE)
    if a.timeout:
        spec["timeout_s"] = duration(a.timeout, DEFAULT_TIMEOUT)
    if a.heavy:
        spec["heavy"] = True
    return spec


def ensure(name, cwd):
    """The running service, started from its definition when it is down."""
    unit = unit_of(name)
    cur = load(name)
    if cur and is_active(unit_props([unit]).get(unit, {})):
        if cur["state"] == "starting":
            return start(name, {k: cur[k] for k in ("command", "cwd", "env", "ready", "url", "ports", "heavy", "idle_s", "timeout_s", "source")}, quiet=True)
        if cur["state"] == "ready":
            fast = [c for c in cur.get("ready") or [] if "http" in c or "tcp" in c]
            bad = next((probe(c)[1] for c in fast if not probe(c)[0]), None)
            if bad is not None:
                raise Fail("%s is running but not ready (%s); see `agent-svc logs %s`" % (name, bad, name), 4)
        return cur
    path, defs = find_defs(cwd)
    if name not in defs:
        raise Fail("%s is not running and not defined in .agent/services.toml; start it with `agent-svc up`" % name, 4)
    return start(name, spec_from_def(name, path, defs[name]), quiet=True)


def cmd_with(a):
    svc = ensure(a.name, os.getcwd())
    job = " ".join(a.command)
    lid = add_lease(a.name, "job", job=job)
    env = dict(os.environ)
    url = first_url(svc)
    if url:
        env["AGENT_SVC_URL"] = url
    t0 = time.monotonic()
    try:
        cmd = a.command
        if len(cmd) == 1 and re.search(r"[\s;&|<>$`]", cmd[0]):
            cmd = ["bash", "-c", cmd[0]]
        rc = subprocess.call(cmd, env=env)
    except OSError as e:
        sys.stderr.write("agent-svc: %s: %s\n" % (a.command[0], e.strerror))
        rc = 127
    except KeyboardInterrupt:
        rc = 130
    finally:
        _drop_lease(a.name, lid, "job done")
    event(a.name, "job", lease=lid, exit=rc, run_s=round(time.monotonic() - t0, 2), job=sl.short(job, 120))
    return rc


def stop(name, why):
    svc = load(name)
    systemctl("stop", unit_of(name))
    for le in leases(name):
        try:
            os.unlink(_p("leases", name, le["id"] + ".json"))
        except OSError:
            pass
    if svc:
        svc["state"] = "stopped"
        svc["stopped_at"] = round(time.time(), 3)
        save(svc)
    event(name, "down", why=why)


def cmd_down(a):
    own = owner()
    names = a.names
    if a.all_mine:
        if not own["session"]:
            raise Fail("--all-mine needs a session (CLAUDE_CODE_SESSION_ID or AGENT_SVC_SESSION)", 2)
        names = [s["name"] for s in all_services() if (s.get("owner") or {}).get("session") == own["session"] and s["state"] != "stopped"]
    if not names:
        print("nothing to stop")
        return 0
    with Lock():
        for n in names:
            if not load(n):
                sys.stderr.write("agent-svc: no service %s\n" % n)
                continue
            stop(n, "down")
            print("stopped %s" % n)
    return 0


def _age(t):
    if not t:
        return "-"
    s = int(time.time() - t)
    return "%dh%02dm" % (s // 3600, s % 3600 // 60) if s >= 3600 else "%dm%02ds" % (s // 60, s % 60) if s >= 60 else "%ds" % s


def status_rows():
    svcs = all_services()
    props = unit_props([unit_of(s["name"]) for s in svcs])
    rows = []
    for s in svcs:
        pr = props.get(unit_of(s["name"]), {})
        state = s["state"]
        if not is_active(pr):
            state = "stopped"
        elif state == "ready":
            fast = [c for c in s.get("ready") or [] if "http" in c or "tcp" in c]
            if any(not probe(c)[0] for c in fast):
                state = "unhealthy"
        ls = live_leases(s["name"]) if state != "stopped" else []

        def num(k):
            try:
                v = int(pr.get(k, ""))
                return v if v < 2 ** 63 else None
            except ValueError:
                return None
        rows.append(dict(name=s["name"], state=state, unit=s["unit"], cwd=s["cwd"], heavy=s.get("heavy", False),
                         owner=s.get("owner"), started_at=s.get("started_at"), ready_at=s.get("ready_at"),
                         stopped_at=s.get("stopped_at"), url=first_url(s),
                         ports=listening_ports(pr) if state != "stopped" else [],
                         leases=[{k: le.get(k) for k in ("id", "kind", "session", "thread", "job", "since")} for le in ls],
                         cpu_s=round(num("CPUUsageNSec") / 1e9, 1) if num("CPUUsageNSec") is not None else None,
                         memory_bytes=num("MemoryCurrent"), pid=num("MainPID") or None,
                         probe_error=s.get("probe_error"), idle_s=s.get("idle_s")))
    return rows


def cmd_ls(a):
    rows = status_rows()
    if a.json:
        print(json.dumps({"version": VERSION, "services": rows}, indent=1))
        return 0
    if not rows:
        print("no services")
        return 0
    print("%-22s %-10s %-8s %-10s %-6s %-8s %-7s %s" % ("NAME", "STATE", "UPTIME", "OWNER", "LEASES", "CPU", "MEM", "PORTS / URL"))
    for r in rows:
        own = (r["owner"] or {}).get("session") or "-"
        mem = "%dM" % (r["memory_bytes"] // 2 ** 20) if r["memory_bytes"] else "-"
        cpu = "%.0fs" % r["cpu_s"] if r["cpu_s"] is not None else "-"
        up = _age(r["started_at"]) if r["state"] != "stopped" else "-"
        tail = " ".join([",".join(map(str, r["ports"]))] + ([r["url"]] if r["url"] else [])).strip()
        print("%-22s %-10s %-8s %-10s %-6d %-8s %-7s %s" % (r["name"][:22], r["state"], up, own[:8], len(r["leases"]), cpu, mem, tail))
    return 0


def cmd_logs(a):
    if not load(a.name):
        raise Fail("no service %s" % a.name, 2)
    args = ["journalctl", "--user", "-u", unit_of(a.name), "-o", "short-iso", "--no-pager"]
    if a.since:
        args += ["--since", "-%ds" % duration(a.since, 300)]
    if a.grep:
        args += ["--grep", a.grep]
    args += ["-n", str(a.lines)]
    return subprocess.call(args)


def reap(now=None):
    """Stop idle and orphaned services, mark dead ones stopped, update health.
    Returns the names stopped."""
    now = now or time.time()
    stopped = []
    with Lock():
        svcs = all_services()
        props = unit_props([unit_of(s["name"]) for s in svcs])
        for s in svcs:
            name = s["name"]
            pr = props.get(unit_of(name), {})
            if s["state"] == "stopped":
                if (s.get("stopped_at") or 0) < now - 86400:  # keep a day for the UI
                    for f in (_p("services", name + ".json"),):
                        try:
                            os.unlink(f)
                        except OSError:
                            pass
                continue
            if not is_active(pr):
                s["state"] = "stopped"
                s["stopped_at"] = round(now, 3)
                save(s)
                event(name, "down", why="exited")
                continue
            ls = live_leases(name)
            own = s.get("owner") or {}
            if not ls and own.get("pid") and not alive(own["pid"]):
                stop(name, "owner gone")
                stopped.append(name)
                continue
            idle_from = max(s.get("ready_at") or s.get("started_at") or now, s.get("last_used_at") or 0)
            if not ls and now - idle_from > (s.get("idle_s") or DEFAULT_IDLE):
                stop(name, "idle")
                stopped.append(name)
                continue
            if s["state"] in ("ready", "unhealthy"):
                fast = [c for c in s.get("ready") or [] if "http" in c or "tcp" in c or "cmd" in c]
                bad = next((probe(c, s["cwd"])[1] for c in fast if not probe(c, s["cwd"])[0]), None)
                s["state"] = "unhealthy" if bad is not None else "ready"
                s["probe_error"] = bad
                s["last_probe_at"] = round(now, 3)
                save(s)
    return stopped


def session_end(sid):
    """Release the session's leases; stop what it owns that nobody else uses."""
    if not sid:
        return []
    stopped = []
    with Lock():
        for s in all_services():
            if s["state"] == "stopped":
                continue
            for le in leases(s["name"]):
                if le.get("session") == sid:
                    _drop_lease(s["name"], le["id"], "session ended")
            if (s.get("owner") or {}).get("session") == sid and not live_leases(s["name"]):
                stop(s["name"], "owner session ended")
                stopped.append(s["name"])
    return stopped


def main(argv):
    ap = argparse.ArgumentParser(prog="agent-svc", description=__doc__.split("\n")[0])
    sub = ap.add_subparsers(dest="cmd")
    up = sub.add_parser("up")
    up.add_argument("name")
    up.add_argument("--ready", action="append")
    up.add_argument("--ready-log", action="append")
    up.add_argument("--ready-cmd", action="append")
    up.add_argument("--timeout")
    up.add_argument("--idle")
    up.add_argument("--heavy", action="store_true")
    up.add_argument("--cwd")
    up.add_argument("--as", dest="alias")
    up.add_argument("--json", action="store_true")
    w = sub.add_parser("with")
    w.add_argument("name")
    for c in ("lease", "release"):
        sub.add_parser(c).add_argument("name")
    sub.add_parser("ls").add_argument("--json", action="store_true")
    lg = sub.add_parser("logs")
    lg.add_argument("name")
    lg.add_argument("--since")
    lg.add_argument("--grep")
    lg.add_argument("-n", dest="lines", type=int, default=200)
    dn = sub.add_parser("down")
    dn.add_argument("names", nargs="*")
    dn.add_argument("--all-mine", action="store_true")
    sub.add_parser("reap")
    hk = sub.add_parser("hook")
    hk.add_argument("what", choices=["session-end"])

    # The command is everything after `--` (for `with`, after the name too).
    args, command = argv[1:], []
    if "--" in args:
        i = args.index("--")
        args, command = args[:i], args[i + 1:]
    elif args[:1] == ["with"] and len(args) > 2:
        args, command = args[:2], args[2:]
    a = ap.parse_args(args)
    a.command = command
    try:
        if a.cmd == "up":
            spec = spec_from_args(a)
            svc = start(a.alias or a.name, spec, quiet=a.json)
            if a.json:
                print(json.dumps({"name": svc["name"], "state": svc["state"], "url": first_url(svc),
                                  "ports": svc.get("ports_seen") or svc.get("ports") or [], "unit": svc["unit"]}))
            return 0
        if a.cmd == "with":
            if not a.command:
                raise Fail("usage: agent-svc with <name> -- <job…>", 2)
            return cmd_with(a)
        if a.cmd == "lease":
            ensure(a.name, os.getcwd())
            print(add_lease(a.name, "session"))
            return 0
        if a.cmd == "release":
            own = owner()
            mine = [le for le in leases(a.name) if le.get("session") == own["session"] and le["kind"] == "session"]
            for le in mine:
                _drop_lease(a.name, le["id"])
            print("released %d lease(s) on %s" % (len(mine), a.name))
            return 0
        if a.cmd == "ls":
            return cmd_ls(a)
        if a.cmd == "logs":
            return cmd_logs(a)
        if a.cmd == "down":
            return cmd_down(a)
        if a.cmd == "reap":
            for n in reap():
                print("stopped %s" % n)
            return 0
        if a.cmd == "hook":
            try:
                ev = json.load(sys.stdin)
                session_end(str(ev.get("session_id") or ""))
            except Exception:  # a hook never fails the session
                pass
            return 0
        ap.print_help()
        return 2
    except Fail as e:
        sys.stderr.write("agent-svc: %s\n" % e)
        return e.code


if __name__ == "__main__":
    sys.exit(main(sys.argv))
