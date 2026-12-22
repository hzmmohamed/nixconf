"""agent-guard: Claude Code hooks that stop agents waiting blind.

    agent-guard pre     PreToolUse on Bash: blocks the clear-cut waits (exit 2,
                        the message names the replacement), warns on the rest
                        (additionalContext, the call goes ahead)
    agent-guard post    PostToolUse on Bash/Write/Edit/MultiEdit: a slow
                        command against its usual duration; fixed waits written
                        into scripts and harnesses

Block (D1): a foreground `sleep` over 5 s; `pgrep -f` in an until/while loop
(it matches its own command line); `gh pr checks --watch`, `gh run watch`,
`glab ci status --live` and CI polling loops.
Warn: other foreground until/while … sleep loops (a short one under
`timeout` passes); the same full test command again within RERUN_MIN minutes
with no edit since; build-then-test chains; a heavy command outside `heavy`
while slots are busy; the old single `flock …heavy.lock`.

Never fails the tool call on its own error: any exception exits 0 silently.
Per-session state: $XDG_RUNTIME_DIR/agent-guard/. Events (no command text):
~/.local/state/agent-time/hooks.jsonl, read by `agent-time scan`.
"""
import json
import os
import re
import sys
import time

import speedlib as sl

SLEEP_MAX = 5.0
RERUN_MIN = float(os.environ.get("AGENT_GUARD_RERUN_MIN", "10"))
SLOW_FACTOR = 3.0
SLOW_UNKNOWN = 60.0

# --- reading the command -------------------------------------------------------

HEREDOC_RE = re.compile(r"<<-?[ \t]*(['\"]?)(\w+)\1[^\n]*\n(.*?)(?:\n[ \t]*\2[ \t]*(?=\n|$)|\Z)", re.S)
# Arguments of these commands are text (messages, patterns, bodies), not code.
TEXT_HEADS = {"echo", "printf", "grep", "rg", "jq", "sed", "awk", "agent-notify", "notify-send", "cat", "tee"}
# …and for these only the value of a message flag is text.
MESSAGE_HEADS = {"git", "gh", "glab", "agent-push"}
MESSAGE_FLAGS = {"-m", "--message", "--body", "--title", "-t", "-b", "--description", "--notes"}
WRAPPERS = {"timeout", "env", "nice", "ionice", "heavy", "command", "exec", "time",
            "nohup", "!", "then", "do", "else", "{", "xargs", "stdbuf"}
SEPARATORS = ";&|\n()`"


def _strip_heredocs(cmd):
    def sub(m):
        line_start = cmd.rfind("\n", 0, m.start()) + 1
        lead = cmd[line_start:m.start()]
        # a heredoc fed to a shell is code; one fed to cat/python/a file is not
        if re.search(r"\b(bash|sh|zsh|ssh)\b", lead) and not re.search(r"\bcat\b", lead):
            return m.group(0)
        return "<<HEREDOC\n"
    return HEREDOC_RE.sub(sub, cmd)


def _head(seg):
    for w in seg.split():
        if "=" in w and not w.startswith(("-", "/")):
            continue  # FOO=bar
        if w in WRAPPERS or re.fullmatch(r"-\S*|\d+[smhd]?", w):
            continue
        return os.path.basename(w)
    return ""


def scrub(cmd):
    """The command minus what is not run as shell: heredoc bodies written to
    files, and quoted text arguments (commit messages, grep patterns)."""
    cmd = _strip_heredocs(cmd)
    out = []
    seg = []  # current segment, quotes already folded
    i, n = 0, len(cmd)
    while i < n:
        ch = cmd[i]
        if ch in "'\"":
            if ch == "'":
                j = cmd.find("'", i + 1)
            else:
                j = i + 1
                while j < n and cmd[j] != '"':
                    j += 2 if cmd[j] == "\\" else 1
                j = j if j < n else -1
            j = n - 1 if j < 0 else j
            q = cmd[i:j + 1]
            piece = q
            before = "".join(seg)
            head = _head(before)
            if head in TEXT_HEADS:
                piece = "Q"
            elif head in MESSAGE_HEADS:
                words = before.split()
                last = words[-1] if words else ""
                if last in MESSAGE_FLAGS or (last.endswith("=") and last[:-1] in MESSAGE_FLAGS):
                    piece = "Q"
            out.append(piece)
            seg.append(piece)
            i = j + 1
            continue
        out.append(ch)
        if ch in SEPARATORS:
            seg = []
        elif len(seg) < 400:
            seg.append(ch)
        i += 1
    return "".join(out)


SLEEP_RE = re.compile(r"(?<![\w.-])sleep\s+(?:(\d+(?:\.\d+)?)([smhd]?)(?![\w.])|(infinity)\b)")
UNIT = {"": 1, "s": 1, "m": 60, "h": 3600, "d": 86400}
LOOP_RE = re.compile(r"\b(until|while)\b[\s\S]*?\bdo\b")
PGREP_F_RE = re.compile(r"\bpgrep\s+(?:-\w+\s+)*(?:-[a-zA-Z]*f[a-zA-Z]*\b|--full\b)")
CI_WATCH_RE = re.compile(
    r"\bgh\s+pr\s+checks\b[^;&|\n]*--watch"
    r"|\bgh\s+run\s+watch\b"
    r"|\bglab\s+ci\s+(?:status|view)\b[^;&|\n]*(?:--live\b|\s-l\b)"
    r"|(?:^|[;&|(]\s*)watch\s[^;&|\n]*\b(?:gh|glab)\s")
CI_POLL_RE = re.compile(r"\bgh\s+(?:pr\s+checks|run\s+(?:view|list))\b|\bglab\s+(?:ci|pipeline)\b|\bglab\s+api\b[^;&|\n]*(?:pipelines|jobs)")
FLOCK_LOCK_RE = re.compile(r"\bflock\b[^;&|\n]*(?:heavy|tsc)\.lock")
# `for x in <literal list>; do ls|test -e|[ -f|cat|stat …`: probing hand-typed paths.
FOR_LIST_RE = re.compile(r"\bfor\s+\w+\s+in\s+([^;\n]*?)\s*(?:;|\n)\s*do\b([\s\S]*?)\bdone\b")
PROBE_RE = re.compile(r"(?:^|[\s;&|(])(?:ls|stat|cat|head|wc|test\s+-[efdsr])\b|\[\[?\s+-[efdsr]\s")
ENUM_MIN = 8
CHANGE_RE = re.compile(r"\bgit\s+(?:pull|rebase|checkout|switch|merge|reset|cherry-pick|am|restore|stash\s+(?:pop|apply))\b")


def sleeps(s):
    out = []
    for m in SLEEP_RE.finditer(s):
        out.append(float("inf") if m.group(3) else float(m.group(1)) * UNIT[m.group(2)])
    return out


# --- messages ------------------------------------------------------------------

MSG = {
    "ci-watch": "Don't watch CI from a tool call. Push (agent-push), link the PR/MR "
                "and hand back. If the task really asks you to wait on checks, use "
                "T3's watch_pull_request, which wakes you when they finish.",
    "pgrep-loop": "`pgrep -f` inside a loop matches the loop's own command line, so it "
                  "never sees the job end and runs to the timeout. Keep the PID instead "
                  "(`cmd & pid=$!; wait $pid`, or `tail --pid=$pid -f /dev/null`), or "
                  "run the job in the background and end the turn: you are woken when it ends.",
    "sleep": "A foreground `sleep` over 5 s waits blind. Wait on the event itself: the "
             "process (`wait $pid`, `tail --pid=$pid -f /dev/null`), the file "
             "(`inotifywait`), the port (`timeout 30 bash -c 'until nc -z HOST PORT; do "
             "sleep 0.5; done'`) or the app's ready signal. Waiting on your own "
             "background job? End the turn: you are woken when it finishes.",
    "poll-loop": "This is a polling loop with `sleep`. If it waits on your own background "
                 "job, end the turn instead (you are woken when it ends); otherwise wait "
                 "on the event (PID, file, port), or bound the loop with `timeout` and an "
                 "interval of a second or two.",
    "rerun": "The same full test command ran {m:.0f} min ago and nothing was edited "
             "since. While iterating, run only the affected files (`vitest run <file> "
             "-t <name>`, `vitest related <changed files>`); run the full suite once at the end.",
    "build-test": "This builds before it tests. If the tests can read source (a `source` "
                  "export condition, a Vite alias), drop the build; keep builds for the "
                  "dist checks at the end.",
    "heavy": "{k} of {n} heavy slots are busy right now. Run test suites, builds and "
             "typechecks as `heavy <cmd>` (or `heavy -c '<shell>'`), so they queue for "
             "a slot instead of slowing every agent on the machine.",
    "server-bg": "This starts a server as a background command. Start supporting servers "
                 "as services instead: `agent-svc up <name> --ready http://127.0.0.1:PORT/ -- "
                 "<command>` (or `agent-svc up <name>` when .agent/services.toml defines it). It "
                 "blocks until ready, keeps the logs (`agent-svc logs <name>`), and stops when "
                 "your session ends or it has been idle 30 min. Run work against it with "
                 "`agent-svc with <name> -- <job>`.",
    "enumerate": "Search instead of listing paths by hand: `find <root> -name <file>` or "
                 "`rg --files -g '<glob>'` is shorter to write and can't miss a directory you "
                 "didn't list.",
    "flock": "`flock …heavy.lock` / `…tsc.lock` runs one heavy command at a time "
             "machine-wide; `heavy <cmd>` gives {n} slots and logs the queue time.",
}


def check(cmd, background=False, state=None, now=None):
    """-> (blocks, warns): lists of (rule, message). `state` is the session's
    dict (mutated: tests run, last change)."""
    now = now or time.time()
    s = scrub(cmd)
    blocks, warns = [], []
    loop = bool(LOOP_RE.search(s))
    if CI_WATCH_RE.search(s) or (loop and CI_POLL_RE.search(s)):
        blocks.append(("ci-watch", MSG["ci-watch"]))
    if loop and PGREP_F_RE.search(s):
        blocks.append(("pgrep-loop", MSG["pgrep-loop"]))
    sl_ = sleeps(s)
    if not background and sl_ and max(sl_) > SLEEP_MAX:
        blocks.append(("sleep", MSG["sleep"]))
    if blocks:
        return blocks, warns
    if not background and loop and sl_:
        bounded = re.search(r"\btimeout\s+\d", s) and max(sl_) <= 2
        if not bounded:
            warns.append(("poll-loop", MSG["poll-loop"]))
    for m in FOR_LIST_RE.finditer(s):
        items = m.group(1)
        if "$" in items or "`" in items:
            continue  # a computed list ($(find …), "$@", $files) is not hand-written
        if len(items.split()) >= ENUM_MIN and PROBE_RE.search(m.group(2)):
            warns.append(("enumerate", MSG["enumerate"]))
            break
    tags = set(sl.classify(cmd))
    detached = background or re.search(r"(?:^|[;&|]\s*)(?:nohup|setsid)\b|[^&]&\s*(?:$|;|\n|disown)", s)
    if detached and sl.SERVER_RE.search(s) and "agent-svc" not in s:
        warns.append(("server-bg", MSG["server-bg"]))
    if state is not None:
        if "edit-cmd" in tags or CHANGE_RE.search(s):
            state["last_change"] = now
        if "test" in tags and not background and sl.test_scope(cmd) == "full":
            key = sl.norm(cmd)
            tests = state.setdefault("tests", {})
            t0 = tests.get(key)
            if t0 and now - t0 < RERUN_MIN * 60 and state.get("last_change", 0) < t0:
                warns.append(("rerun", MSG["rerun"].format(m=(now - t0) / 60)))
            tests[key] = now
            if len(tests) > 50:
                for k in sorted(tests, key=tests.get)[:-50]:
                    del tests[k]
    b, t = sl.BUILD_RE.search(s), sl.TEST_RE.search(s)
    if b and t and b.start() < t.start() and "nix build" not in b.group(0):
        warns.append(("build-test", MSG["build-test"]))
    if FLOCK_LOCK_RE.search(s):
        warns.append(("flock", MSG["flock"].format(n=sl.heavy_slots())))
    elif tags & {"test", "build", "typecheck"} and not background and not re.match(r"\s*(cd \S+\s*&&\s*)?heavy\s", cmd):
        n = sl.heavy_slots()
        k = sl.slots_busy(n)
        if k:
            warns.append(("heavy", MSG["heavy"].format(k=k, n=n)))
    return blocks, warns


# --- post: slow commands, fixed waits in scripts ----------------------------------

SCRIPT_EXT = re.compile(r"\.(m?[jt]sx?|c[jt]s|py|sh|bash)$")
SCRIPTISH = re.compile(r"(^|/)(scripts?|harness|e2e|bench|tools|bin|tests?|__tests__|spec|research_notes)/|\.(test|spec)\.\w+$|\.(mjs|cjs|sh|bash|py)$")
WAITS = [
    ("waitForTimeout", re.compile(r"waitForTimeout\(\s*([\d_]*)"), False,
     "wait for the condition instead: `await expect(locator).toBeVisible()`, "
     "`locator.waitFor()`, `page.waitForFunction()` on the app's ready signal, or "
     "`el.getAnimations()` all finished"),
    ("networkidle", re.compile(r"networkidle"), False,
     "pages with an open connection never go idle, so this waits the full timeout "
     "(and a `.catch` hides it); wait for the app's ready signal "
     "(`document.documentElement.dataset.ready`) or a locator"),
    ("time.sleep", re.compile(r"time\.sleep\(\s*(\d+(?:\.\d+)?)"), True,
     "wait on the event: `proc.wait()`, the file or socket you need, or a short poll "
     "of the real condition with a deadline"),
    ("setTimeout", re.compile(r"setTimeout\([^;]{0,200}?,\s*([\d_]+)\s*\)"), True,
     "wait on the event (a promise, `child.on('exit')`, the element or ready signal), "
     "not a fixed delay"),
]


def fixed_waits(path, new_text):
    """Fixed waits in the text an edit wrote -> list of (line, token, hint)."""
    if not path or not SCRIPT_EXT.search(path) or not new_text:
        return []
    scriptish = bool(SCRIPTISH.search(path))
    hits = []
    for name, rx, script_only, hint in WAITS:
        if script_only and not scriptish:
            continue
        for m in rx.finditer(new_text):
            if name == "setTimeout" and float(m.group(1).replace("_", "") or 0) < 1000:
                continue
            if name == "time.sleep" and float(m.group(1)) < 1:
                continue
            hits.append((name, new_text[new_text.rfind("\n", 0, m.start()) + 1:].split("\n", 1)[0].strip(), hint))
    if not hits:
        return []
    try:
        with open(path, errors="replace") as f:
            lines = f.read().splitlines()
    except OSError:
        lines = []
    out = []
    for name, text, hint in hits:
        ln = next((i + 1 for i, l in enumerate(lines) if l.strip() == text), None)
        out.append((ln, name, hint))
    return out[:5]


def slow_message(cmd, d, cwd="", usual=None):
    if d < 10:
        return None
    usual = sl.load_usual() if usual is None else usual
    u, _ = sl.lookup_usual(usual, cmd, cwd)
    n = sl.heavy_slots()
    k = sl.slots_busy(n)
    busy = " (%d of %d heavy slots busy)" % (k, n) if k else ""
    if u and u.get("n", 0) >= 3:
        med = u["median"]
        if d > SLOW_FACTOR * med and d - med > 10:
            return ("This took %.0f s (usual %.0f s over %d runs). Is something else "
                    "running%s, or is it waiting on something? Find out before you run "
                    "it again." % (d, med, u["n"], busy))
        return None
    if d > SLOW_UNKNOWN:
        return ("This took %.0f s, and there is no usual time on record for it%s. If "
                "you need it again, narrow it or background it from the start." % (d, busy))
    return None


# --- hook plumbing -------------------------------------------------------------------


def _sid(ev):
    return re.sub(r"[^A-Za-z0-9_.-]", "", str(ev.get("session_id") or ""))[:80]


def _load_state(sid):
    try:
        with open(os.path.join(sl.runtime_dir(), sid + ".json")) as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def _save_state(sid, st):
    d = sl.runtime_dir()
    os.makedirs(d, exist_ok=True)
    tmp = os.path.join(d, ".%s.%d" % (sid, os.getpid()))
    with open(tmp, "w") as f:
        json.dump(st, f)
    os.replace(tmp, os.path.join(d, sid + ".json"))


def _context(event, text):
    json.dump({"hookSpecificOutput": {"hookEventName": event, "additionalContext": text}}, sys.stdout)


def _log(kind, rules, sid):
    for r in rules:
        try:
            sl.log_event("hooks", {"kind": kind, "rule": r, "sid": sid[:8]})
        except OSError:
            pass


def pre(ev):
    if ev.get("tool_name") != "Bash":
        return 0
    inp = ev.get("tool_input") or {}
    cmd = inp.get("command") or ""
    sid = _sid(ev)
    tuid = re.sub(r"[^A-Za-z0-9_-]", "", str(ev.get("tool_use_id") or ""))
    if sid and tuid:  # start time, for a post without duration_ms
        try:
            d = os.path.join(sl.runtime_dir(), "start")
            os.makedirs(d, exist_ok=True)
            with open(os.path.join(d, tuid), "w") as f:
                f.write("%.3f" % time.time())
        except OSError:
            pass
    st = _load_state(sid) if sid else None
    before = json.dumps(st, sort_keys=True) if st is not None else None
    blocks, warns = check(cmd, bool(inp.get("run_in_background")), st)
    if sid and st is not None and json.dumps(st, sort_keys=True) != before:
        _save_state(sid, st)
    if blocks:
        _log("block", [r for r, _ in blocks], sid)
        sys.stderr.write("agent-guard blocked this command.\n" + "\n".join(m for _, m in blocks) + "\n")
        return 2
    if warns:
        _log("warn", [r for r, _ in warns], sid)
        _context("PreToolUse", "agent-guard: " + "\n".join(m for _, m in warns))
    return 0


def post(ev):
    name = ev.get("tool_name")
    inp = ev.get("tool_input") or {}
    sid = _sid(ev)
    if name in ("Write", "Edit", "MultiEdit", "NotebookEdit"):
        if sid:
            st = _load_state(sid)
            st["last_change"] = time.time()
            _save_state(sid, st)
        path = inp.get("file_path") or ""
        text = inp.get("content") or inp.get("new_string") or "\n".join(
            e.get("new_string", "") for e in inp.get("edits") or [] if isinstance(e, dict))
        hits = fixed_waits(path, text)
        if hits:
            _log("warn", ["script-wait:" + h[1] for h in hits], sid)
            lines = ["%s:%s uses `%s`: %s." % (path, ln or "?", tok, hint) for ln, tok, hint in hits]
            _context("PostToolUse", "agent-guard: fixed waits in a script.\n" + "\n".join(lines))
        return 0
    if name != "Bash":
        return 0
    tuid = re.sub(r"[^A-Za-z0-9_-]", "", str(ev.get("tool_use_id") or ""))
    start = None
    if tuid:
        p = os.path.join(sl.runtime_dir(), "start", tuid)
        try:
            with open(p) as f:
                start = float(f.read())
            os.unlink(p)
        except (OSError, ValueError):
            pass
    if inp.get("run_in_background"):
        return 0
    dms = ev.get("duration_ms")
    if isinstance(dms, (int, float)):
        d = dms / 1000.0
    elif start:
        d = time.time() - start
    else:
        return 0
    msg = slow_message(inp.get("command") or "", d, ev.get("cwd") or "")
    if msg:
        _log("slow", ["slow"], sid)
        _context("PostToolUse", "agent-guard: " + msg)
    return 0


def main(argv):
    if os.environ.get("CLAUDE_HOOK_JUDGE_MODE") == "true":
        return 0
    try:
        ev = json.load(sys.stdin)
        if not isinstance(ev, dict):
            return 0
        if argv[1:2] == ["pre"]:
            return pre(ev)
        if argv[1:2] == ["post"]:
            return post(ev)
    except Exception:  # never fail the tool call on our own error
        return 0
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
