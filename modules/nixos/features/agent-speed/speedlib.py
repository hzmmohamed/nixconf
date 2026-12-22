"""Shared pieces of the agent-speed tools (agent-guard, heavy, agent-time):
command classification and normalisation, and where state lives.

Stdlib only, imported by every hook call: keep it small and import-cheap.
Docs: docs/plans/2026-12-22-agent-speed.md.
"""
import fcntl
import json
import os
import re
import time

# --- where things live -------------------------------------------------------


def state_dir():
    """~/.local/state/agent-time: durable, per user (sessions, daily rows,
    usual durations, the hook and heavy event logs)."""
    base = os.environ.get("XDG_STATE_HOME") or os.path.expanduser("~/.local/state")
    return os.path.join(base, "agent-time")


def runtime_dir():
    """$XDG_RUNTIME_DIR/agent-guard: per-session hook state, gone at logout."""
    base = os.environ.get("XDG_RUNTIME_DIR") or "/run/user/%d" % os.getuid()
    return os.path.join(base, "agent-guard")


def heavy_dir():
    """Slot files shared by every user on the machine (tmpfiles makes
    /run/agent-heavy 1777); HEAVY_DIR overrides it (tests)."""
    d = os.environ.get("HEAVY_DIR")
    if d:
        return d
    if os.path.isdir("/run/agent-heavy"):
        return "/run/agent-heavy"
    return os.path.join(os.environ.get("XDG_RUNTIME_DIR") or "/tmp", "agent-heavy")


def heavy_slots():
    """D2: half the cores, HEAVY_SLOTS overrides."""
    try:
        n = int(os.environ.get("HEAVY_SLOTS", "0"))
    except ValueError:
        n = 0
    return n if n > 0 else max(1, (os.cpu_count() or 2) // 2)


def slots_busy(n=None):
    """How many heavy slots are held right now (non-blocking probes)."""
    n = n or heavy_slots()
    d = heavy_dir()
    busy = 0
    for i in range(n):
        try:
            fd = os.open(os.path.join(d, "slot-%d" % i), os.O_RDONLY)
        except OSError:
            continue
        try:
            fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
        except OSError:
            busy += 1
        finally:
            os.close(fd)
    return busy


def log_event(name, rec):
    """Append one JSON line to <state>/<name>.jsonl (no command text)."""
    d = state_dir()
    os.makedirs(d, exist_ok=True)
    rec.setdefault("t", round(time.time(), 1))
    fd = os.open(os.path.join(d, name + ".jsonl"), os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o600)
    try:
        os.write(fd, (json.dumps(rec, separators=(",", ":")) + "\n").encode())
    finally:
        os.close(fd)


# --- command classification (shared with agent-time's scan) ------------------

EDIT_CMD_RE = re.compile(r"^\s*(cd \S+\s*(&&|;)\s*)?(python3? -[^\n]*<<|sed -i|perl -[a-z]*i|cat >|tee )")
TEST_RE = re.compile(r"vitest|\bjest\b|playwright test|\bpnpm\b[^;&|]*\btest\b|\bnpm (run )?test|node --test|\bpytest\b|\bturbo\b[^;&|]*\btest")
BUILD_RE = re.compile(r"\b(pnpm|npm|turbo|yarn)\b[^;&|]*\bbuild\b|\btsup\b|vite build|\bnix build\b|tsc -b|tsc --build")
TYPECHECK_RE = re.compile(r"\btsc\b|\btsgo\b|typecheck|type-check")


# A command that starts a supporting server (dev server, stack, compose up).
SERVER_RE = re.compile(
    r"\b(?:pnpm|npm|yarn|bun)\b[^;&|\n]*?\s(?:run\s+)?(?:dev|serve|start|preview|watch)(?::[\w:-]+)?(?=\s|$|[;&|>])"
    r"|\bdev:stack\b|\bvite(?:\s+(?!build\b)[\w-]+|\s*$)|\bnext\s+(?:dev|start)\b"
    r"|\bdocker[- ]compose\b[^;&|\n]*\bup\b|\bhttp\.server\b|\buvicorn\b|\balchemy\s+dev\b"
    r"|\bstorybook\s+dev\b|\bwrangler\s+dev\b")
SVC_UP_RE = re.compile(r"^\s*(?:cd \S+\s*&&\s*)?(?:\w+=\S*\s+)*agent-svc\s+up\b")


def classify(cmd):
    c = cmd
    tags = []
    if EDIT_CMD_RE.search(c):
        tags.append("edit-cmd")
        # classify only what runs after the heredoc(s)
        parts = re.split(r"\n(?:EOF|PY|PYEOF|END)\s*\n", c)
        c = parts[-1] if len(parts) > 1 else ""
    if re.search(r"playwright|chromium|puppeteer|measure\.mjs|probe-\S*\.mjs|harness/|screenshot|shoot|capture|shots?\.mjs", c):
        tags.append("browser")
    if TEST_RE.search(c):
        tags.append("test")
    if BUILD_RE.search(c):
        tags.append("build")
    if TYPECHECK_RE.search(c):
        tags.append("typecheck")
    if re.search(r"eslint|oxlint|biome|\blint\b|prettier", c):
        tags.append("lint")
    if re.search(r"\b(pnpm|npm|yarn) (i|install|add)\b|\bnix develop\b|direnv exec", c):
        tags.append("install/devshell")
    if re.search(r"\bpnpm( -\S+)* dev\b|vite( |$)(?!build)|next dev|\bserve\b|preview|alchemy dev|docker compose up|docker-compose up", c):
        tags.append("devserver")
    if re.search(r"\bgit\b|\bgh\b|agent-push", c):
        tags.append("git")
    if re.search(r"(^|[;&|]\s*)(cat|sed -n|head|tail|grep|rg|find|ls|wc|jq)\b", c.strip()):
        tags.append("read")
    return tags


def test_scope(cmd):
    """'targeted' if the test command names files/patterns, 'package' if it
    is scoped to one package, else 'full'."""
    if re.search(r"\.(test|spec)\.\w+|\s-t\s|--testNamePattern|\s--grep\s|-k\s|::|\ssrc/\S+|\stest/\S+|\s\S+/\S+\.ts\b", cmd):
        return "targeted"
    if re.search(r"--filter|-F\s|\s-C\s|--dir\s|\bcd (packages|apps|examples)/", cmd):
        return "package"
    return "full"


def repo_wide_typecheck(cmd):
    if "typecheck" not in cmd and "tsc" not in cmd and "tsgo" not in cmd:
        return False
    if re.search(r"--filter|-F\s|-C\s|--dir|-p\s|--project|packages/|apps/", cmd):
        return False
    return bool(re.search(r"(pnpm|turbo)[^;&|]*typecheck|(^|\s)tsc( --noEmit)?\s*$", cmd.strip()))


def norm(cmd):
    """The command with paths, quoted text and numbers folded: the key for
    usual durations and for "same command again"."""
    c = re.sub(r"^\s*cd\s+\S+\s*(&&|;)\s*", "", cmd.strip())
    c = re.sub(r"^heavy\s+(-c\s+)?", "", c)
    c = re.sub(r"'[^']*'|\"[^\"]*\"", "Q", c)
    c = re.sub(r"(/[\w.@+-]+)+", "P", c)
    c = re.sub(r"\d+", "N", c)
    c = re.sub(r"\s+", " ", c)
    return c[:160]


def usual_key(cmd):
    """norm() minus output plumbing (`2>&1`, `| tail -40`, `| grep x`): the
    key for usual durations, so `pnpm test 2>&1 | tail` counts as `pnpm test`."""
    c = norm(cmd)
    c = re.sub(r"\s*N?>&N|\s*N?>\s*P", "", c)
    c = re.sub(r"(\s*\|\s*(?:tail|head|grep|rg|tee|cat|sed|awk|cut|wc|less)\b[^|]*)+$", "", c)
    return c.strip()


_REPOS = {}


def repo_of(cwd):
    """A checkout's repo name: T3 worktrees (~/.t3/worktrees/<repo>/<branch>)
    by their parent, otherwise the nearest dir holding .git, else the cwd's
    name."""
    if not cwd:
        return ""
    if cwd in _REPOS:
        return _REPOS[cwd]
    m = re.search(r"/\.t3/worktrees/([^/]+)/", cwd + "/")
    r = m.group(1) if m else None
    d = cwd
    for _ in range(8 if r is None else 0):
        if os.path.exists(os.path.join(d, ".git")):
            r = os.path.basename(d)
            break
        if os.path.dirname(d) == d:
            break
        d = os.path.dirname(d)
    _REPOS[cwd] = r = r or os.path.basename(cwd.rstrip("/"))
    return r


def lookup_usual(usual, cmd, cwd):
    """The repo's own record of the command, else the cross-repo one."""
    k = usual_key(cmd)
    return usual.get(repo_of(cwd) + "\t" + k) or usual.get("*\t" + k), k


def short(cmd, n=160):
    c = re.sub(r"^\s*cd\s+\S+\s*(&&|;)\s*", "", cmd.strip())
    c = re.sub(r"postgres(ql)?://\S+", "postgres://…", c)
    c = re.sub(r"(?i)(token|secret|password|key)=\S+", r"\1=…", c)
    c = re.sub(r"\s+", " ", c)
    return c[:n]


def load_usual():
    try:
        with open(os.path.join(state_dir(), "usual-durations.json")) as f:
            return json.load(f).get("commands", {})
    except (OSError, ValueError, AttributeError):
        return {}
