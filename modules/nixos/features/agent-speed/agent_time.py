"""agent-time: where agents' time goes, from Claude Code transcripts.

    agent-time scan [DAYS=21]        read both accounts' transcripts, write state
    agent-time report                patterns, ranking, slow commands
    agent-time report --patterns     top transcripts per pattern, session roll-up
    agent-time report --detail ID    one transcript (path or session-id fragment)
    agent-time usual '<command>'     the command's usual duration
    agent-time dashboard             path of the Grafana dashboard JSON

State (~/.local/state/agent-time/, private):
    sessions.jsonl          one record per transcript, holds command text
    daily.jsonl             per day: pattern rows, top sessions, heavy-slot queue
                            time, hook blocks/warnings (no command text)
    usual-durations.json    median/p75 per repo + normalised command, and across
                            repos ("*"); agent-guard reads it
    hooks.jsonl, heavy.jsonl, services.jsonl  written by agent-guard, heavy, agent-svc

With AGENT_TIME_GREPTIME_URL set (e.g. http://127.0.0.1:4000) and reachable,
`scan` pushes the daily rows to GreptimeDB's InfluxDB line-protocol endpoint
(db AGENT_TIME_GREPTIME_DB, default public); unreachable = skipped quietly.
Command text never leaves the machine: only the daily rows are pushed.

Ported from routelab's research_notes/Agent time waste/{analyze,report}.py
(rules unchanged; findings.md there documents them).
"""
import collections
import glob
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
import multiprocessing

import speedlib as sl
from speedlib import classify, norm, repo_wide_typecheck, short, test_scope

ROOTS = [os.path.expanduser("~/.claude/projects"), os.path.expanduser("~/.claude-work/projects")]
CUTOFF = 0.0  # set by scan()


def ts(s):
    try:
        return datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp()
    except Exception:
        return None


# ============================================================ scan (analyze.py)

# Tools whose foreground time is waiting on a human, another agent or thread: out of scope.
HUMAN_OR_AGENT = re.compile(r"^(AskUserQuestion|ExitPlanMode|EnterPlanMode|Agent|Task|SendMessage|"
                            r"mcp__t3-code__(t3_thread_wait|request_secret|delegate_task|t3_pending_request|task_status)|"
                            r"mcp__.*question.*)$")
TN_RE = re.compile(r"<task-id>([^<]+)</task-id>.*?<status>([^<]+)</status>", re.S)
BGID_RE = re.compile(r"running in background with ID: (\w+)")
SLEEP_RE = re.compile(r"(?<![\w.-])sleep\s+(\d+(?:\.\d+)?)")
LOOP_RE = re.compile(r"\b(until|while)\b.*\bsleep\b", re.S)
SCRIPT_TOKENS = [
    ("waitForTimeout", re.compile(r"waitForTimeout\(\s*(\d+)")),
    ("setTimeout", re.compile(r"setTimeout\([^;]{0,200}?,\s*(\d+)\s*\)")),
    ("time.sleep", re.compile(r"time\.sleep\(\s*(\d+(?:\.\d+)?)")),
    ("shell sleep", re.compile(r"(?<![\w.-])sleep\s+(\d+(?:\.\d+)?)")),
    ("Effect.sleep", re.compile(r"Effect\.sleep\(\s*[\"']?(\d+)")),
]
NETIDLE_RE = re.compile(r"networkidle")
SCRIPT_RUN_RE = re.compile(r"(?:\bnode|\btsx|\bbun|\bdeno run|\bpython3?|\bbash|\bsh)\s+(?:-\S+\s+)*([^\s;&|'\"]+\.(?:m?js|cjs|ts|mts|py|sh))")


def result_text(b):
    c = b.get("content")
    if isinstance(c, str):
        return c
    if isinstance(c, list):
        return "\n".join(x.get("text", "") for x in c if isinstance(x, dict))
    return ""


def _blank(**kw):
    rec = dict(bg=False, bgid=None, timeout=None, exit=None, timedout=False, interrupted=False,
               sleeps=[], loop=False, scripts=[], repo_tc=False)
    rec.update(kw)
    return rec


def analyse(path):
    sub = "/subagents/" in path
    rec = dict(path=path, sub=sub, project=path.split("/projects/")[1].split("/")[0],
               account="work" if "/.claude-work/" in path else "main")
    first = last = None
    model = 0.0
    think_ms = 0
    fg = 0.0
    svc_wait = 0.0  # foreground `agent-svc up`: readiness, not tool time
    fg_by = {}
    waits_excluded = 0.0
    pend = {}
    bash = []
    bg_launch = {}
    bg_done = {}
    last_t = None
    last_kind = None
    turn_end_t = None
    bg_turn_wait = 0.0
    human_idle = 0.0
    agent_msgs = 0
    scripts = {}  # path -> {token: [values]}
    first_prompt = None
    title = None
    edits = 0
    events = []  # (t, kind) for serial-streak detection: 'edit' or bash index
    cwd = ""
    try:
        fh = open(path, errors="replace")
    except Exception:
        return None
    for line in fh:
        if line.startswith('{"type":"api-request') or line.startswith('{"type":"data-flow'):
            continue
        try:
            e = json.loads(line)
        except Exception:
            continue
        if not isinstance(e, dict):
            continue
        t = ts(e.get("timestamp", "")) if e.get("timestamp") else None
        typ = e.get("type")
        if typ == "custom-title":
            title = e.get("customTitle") or e.get("title") or title
        if t is None or t < CUTOFF:
            continue
        # background completion notifications can arrive in several line types
        if "<task-notification>" in line:
            for m in TN_RE.finditer(line.replace("\\n", "\n")):
                tid, st = m.group(1), m.group(2)
                if tid not in bg_done:
                    bg_done[tid] = (t, st)
        first = first or t
        last = t
        msg = e.get("message") or {}
        c = msg.get("content") if isinstance(msg, dict) else None
        if typ == "assistant" and isinstance(c, list):
            cwd = e.get("cwd") or cwd
            agent_msgs += 1
            think_ms += e.get("thinkingDurationMs", 0) or 0
            if last_t is not None and last_kind in ("input", "assistant"):
                d = t - last_t
                if 0 < d < 900:
                    model += d
            last_t = t
            last_kind = "assistant"
            has_tool = False
            for b in c:
                if not isinstance(b, dict) or b.get("type") != "tool_use":
                    continue
                has_tool = True
                name = b.get("name", "")
                inp = b.get("input") or {}
                pend[b.get("id")] = (t, name, inp)
                if name in ("Write", "Edit", "MultiEdit", "NotebookEdit"):
                    edits += 1
                    events.append((t, "edit"))
                    fp = inp.get("file_path", "")
                    body = inp.get("content") or inp.get("new_string") or ""
                    if re.search(r"\.(m?js|cjs|ts|mts|py|sh)$", fp) and body:
                        toks = scripts.setdefault(fp, {})
                        for k, rx in SCRIPT_TOKENS:
                            v = [float(x) for x in rx.findall(body)]
                            if v:
                                toks.setdefault(k, []).extend(v)
                        if NETIDLE_RE.search(body):
                            toks.setdefault("networkidle", []).append(1)
            turn_end_t = None if has_tool else t
        elif typ in ("user", "queue-operation", "attachment"):
            is_result = isinstance(c, list) and any(isinstance(b, dict) and b.get("type") == "tool_result" for b in c)
            if is_result:
                for b in c:
                    if not isinstance(b, dict) or b.get("type") != "tool_result" or b.get("tool_use_id") not in pend:
                        continue
                    s, name, inp = pend.pop(b["tool_use_id"])
                    d = t - s
                    txt = result_text(b)
                    tur = e.get("toolUseResult") if isinstance(e.get("toolUseResult"), dict) else {}
                    if HUMAN_OR_AGENT.match(name):
                        waits_excluded += d
                    elif name == "Bash" and sl.SVC_UP_RE.search(inp.get("command", "") or ""):
                        svc_wait += d
                    else:
                        fg += d
                        fg_by[name] = fg_by.get(name, 0) + d
                    if name == "Bash":
                        cmd = inp.get("command", "") or ""
                        bm = BGID_RE.search(txt)
                        bgid = tur.get("backgroundTaskId") or (bm.group(1) if bm else None)
                        m = re.match(r"Exit code (\d+)", txt.strip())
                        rec_b = dict(t=s, d=round(d, 1), cmd=short(cmd, 300), norm=norm(cmd), tags=classify(cmd),
                                     bg=bool(inp.get("run_in_background")), bgid=bgid,
                                     timeout=inp.get("timeout"), exit=int(m.group(1)) if m else None,
                                     timedout=bool(re.search(r"timed out|Command timed out|exceeded.*timeout", txt[:400], re.I)) or bool(m and m.group(1) == "124"),
                                     interrupted=bool(tur.get("interrupted")),
                                     sleeps=[float(x) for x in SLEEP_RE.findall(cmd)],
                                     loop=bool(LOOP_RE.search(cmd)),
                                     scripts=SCRIPT_RUN_RE.findall(cmd))
                        rec_b["repo"] = sl.repo_of(cwd)
                        if sl.SVC_UP_RE.search(cmd):
                            rec_b["tags"].append("service-up")
                        elif rec_b["bg"] and ("devserver" in rec_b["tags"] or sl.SERVER_RE.search(cmd)):
                            rec_b["tags"].append("service")
                        if "test" in rec_b["tags"]:
                            rec_b["scope"] = test_scope(cmd)
                        rec_b["repo_tc"] = repo_wide_typecheck(cmd)
                        bash.append(rec_b)
                        events.append((s, "edit") if "edit-cmd" in rec_b["tags"] else (s, len(bash) - 1))
                        if bgid:
                            bg_launch[bgid] = len(bash) - 1
                    elif name in ("Monitor", "TaskOutput", "BashOutput") or name.endswith("t3_background_wait"):
                        bash.append(_blank(t=s, d=round(d, 1), cmd=f"<{name}> " + short(json.dumps(inp), 120), norm=f"<{name}>",
                                           tags=["wait-tool"], timeout=inp.get("timeout") or inp.get("timeout_ms"),
                                           timedout="timeout" in txt[:300].lower()))
                    elif name == "Read":
                        if len(txt) > 60000:
                            bash.append(_blank(t=s, d=round(d, 1), cmd=f"<Read huge {len(txt)//1000}k chars> " + short(inp.get("file_path", ""), 100),
                                               norm="<Read huge>", tags=["read-huge"]))
                last_t = t
                last_kind = "input"
            elif typ == "user" and not e.get("isMeta"):
                text = c if isinstance(c, str) else " ".join(b.get("text", "") for b in (c or []) if isinstance(b, dict))
                if not text:
                    continue
                if first_prompt is None and not text.startswith("<"):
                    first_prompt = re.sub(r"\s+", " ", text)[:200]
                gap = (t - turn_end_t) if turn_end_t else 0
                if "<task-notification>" in text:
                    # idle waiting on own background job; skip dev servers dying later and overnight gaps
                    m = TN_RE.search(text)
                    j = bash[bg_launch[m.group(1)]] if m and m.group(1) in bg_launch else None
                    if turn_end_t and 0 < gap < 7200 and not (j and "devserver" in j["tags"]):
                        bg_turn_wait += gap
                elif turn_end_t and 0 < gap:
                    human_idle += gap
                turn_end_t = None
                last_t = t
                last_kind = "input"
    fh.close()
    if first is None:
        return None
    bgtime = 0.0
    svctime = 0.0  # servers in the background: their own kind, not job time
    for tid, i in bg_launch.items():
        b = bash[i]
        if tid in bg_done:
            b["bg_d"] = round(bg_done[tid][0] - b["t"], 1)
            b["bg_status"] = bg_done[tid][1]
            if b["bg_status"] in ("killed", "failed"):
                b["bg_killed"] = b["bg_status"] == "killed"
            if "service" in b["tags"]:
                svctime += b["bg_d"]
            else:
                bgtime += b["bg_d"]
        else:
            b["bg_d"] = None
    # serial streaks: consecutive foreground bash >=20s with no edits between
    streaks = []
    cur = []
    for t, k in sorted(events, key=lambda x: x[0]):
        if k == "edit":
            if len(cur) > 1:
                streaks.append(cur)
            cur = []
            continue
        b = bash[k]
        if b["bg"] or b["d"] < 20 or "wait-tool" in b["tags"] or "read-huge" in b["tags"]:
            continue
        cur.append(k)
    if len(cur) > 1:
        streaks.append(cur)
    serial = []
    for s in streaks:
        s = [k for k in s if set(bash[k]["tags"]) & {"test", "build", "typecheck", "lint", "browser"}]
        if len(s) < 2:
            continue
        ds = [bash[k]["d"] for k in s]
        serial.append(dict(n=len(s), t=bash[s[0]]["t"], total=round(sum(ds), 1), saving=round(sum(ds) - max(ds), 1),
                           cmds=[bash[k]["cmd"][:80] for k in s[:6]]))
    rec.update(first=first, last=last, wall=round(last - first, 1), model=round(model, 1), think=round(think_ms / 1000, 1),
               fg=round(fg, 1), fg_by={k: round(v, 1) for k, v in sorted(fg_by.items(), key=lambda x: -x[1])[:8]},
               excluded_waits=round(waits_excluded, 1), human_idle=round(human_idle, 1), bg=round(bgtime, 1),
               svc=round(svctime, 1), svc_wait=round(svc_wait, 1),
               bg_turn_wait=round(bg_turn_wait, 1), agent_msgs=agent_msgs, edits=edits, title=title,
               first_prompt=first_prompt, bash=bash, scripts=scripts, serial=serial)
    if sub:
        meta = path[:-6] + ".meta.json"
        try:
            with open(meta) as f:
                rec["meta"] = json.load(f)
        except Exception:
            pass
        rec["parent"] = path.split("/subagents/")[0]
    return rec


def transcripts():
    out = []
    for r in ROOTS:
        for p in glob.glob(os.path.join(r, "*", "*.jsonl")) + glob.glob(os.path.join(r, "*", "*", "subagents", "*.jsonl")):
            try:
                if os.path.getmtime(p) >= CUTOFF:
                    out.append(p)
            except OSError:
                pass
    return sorted(out, key=lambda p: -os.path.getsize(p))


def _init(cutoff):
    global CUTOFF
    CUTOFF = cutoff


# ============================================================ rules (report.py)

RULES = """
avoidable-time rules (estimates, deliberately conservative):
  fixed sleep      foreground `sleep N` outside a loop: min(sum N, duration)
  polling loop     foreground until/while…sleep: interval/2 quantisation per loop, or the whole
                   duration when the loop ran into its timeout; blocked time reported separately
  CI watch         loops/sleeps on gh/glab pipelines or `pr checks --watch`: whole blocked time
                   (owner rule: link the MR and hand back); not counted for other threads' locks
  timeout hit      a non-loop command that ran into its tool timeout / printed timed out: duration
  full-suite rerun full test runs beyond the first two in a transcript: 70% of their duration
  rebuild          builds beyond the first in a transcript: 50% of their duration
  repo typecheck   repo-wide typechecks beyond the first two: 70% of their duration
  serial           streaks of >=2 slow (>=20 s) test/build/typecheck/lint/browser commands with no
                   edit between: 50% of (sum - longest)
  service start    `agent-svc up` waiting for readiness: only the part beyond that command's usual
                   start time; background servers count as services, neither waste nor job time
  script waits     waitForTimeout/setTimeout/time.sleep constants in scripts the agent wrote and
                   ran: 50% of (static budget x runs), capped at the runs' duration
Out of scope (excluded): human idle, question/approval tools, Agent/Task waits, t3_thread_wait,
other threads' stack locks (mkdir *.lock, pgrep 'alchemy dev' by another thread).
"""


def dur(b):
    return b["bg_d"] if b.get("bg") and b.get("bg_d") else b["d"]


CI_RE = re.compile(r"\bgh (pr checks|run (watch|view))|glab (ci|api[^|;]*(pipelines|jobs))|pipelines\?|/jobs/")
LOCK_RE = re.compile(r"mkdir [^;]*\.lock|routelab-stack\.lock|pgrep -f ['\"]?alchemy dev|heavy\.lock")
SERVER_RE = re.compile(r"curl|ss -ltn|nc -z|pg_isready|wget|lsof -i|:\d{4}")
DEPLOY_RE = re.compile(r"deploy|alchemy|cdk|terraform|tofu")


def loop_target(cmd):
    if CI_RE.search(cmd):
        return "CI"
    if LOCK_RE.search(cmd) and not re.search(r"flock", cmd):
        return "other-thread lock"
    if DEPLOY_RE.search(cmd):
        return "deploy"
    if SERVER_RE.search(cmd):
        return "server/port ready"
    if re.search(r"grep -q|wc -l|\[ -[sf] |tail|pgrep", cmd):
        return "own job/log"
    return "other"


def record_scripts(r):
    """script path -> static wait budget (s) and tokens; prefer the file on disk."""
    out = {}
    runs = collections.Counter()
    rundur = collections.Counter()
    last_run = {}
    for b in r["bash"]:
        for sp in b.get("scripts") or []:
            base = os.path.basename(sp)
            runs[base] += 1
            rundur[base] += dur(b)
            last_run[base] = b["t"]
    for fp, toks in r["scripts"].items():
        base = os.path.basename(fp)
        if base not in runs:
            continue
        budget = 0.0
        detail = {}
        body = None
        try:
            if os.path.getsize(fp) < 2_000_000:
                with open(fp, errors="replace") as f:
                    body = f.read()
        except OSError:
            pass
        if body is not None:
            src = "disk"
            toks = {}
            for k, rx in SCRIPT_TOKENS:
                v = [float(x) for x in rx.findall(body)]
                if v:
                    toks[k] = v
            toks["networkidle"] = [1] * body.count("networkidle")
        else:
            src = "transcript"
        for k, v in toks.items():
            if k == "networkidle":
                detail[k] = len(v)
                continue
            ms = k in ("waitForTimeout", "setTimeout", "Effect.sleep")
            s = sum(x / 1000 if ms else x for x in v)
            budget += s
            detail[k] = (len(v), round(s, 1))
        if budget or detail.get("networkidle"):
            out[fp] = dict(src=src, budget=round(budget, 1), detail=detail, runs=runs[base],
                           rundur=round(rundur[base], 1), t=last_run[base])
    return out


def evaluate(r, sink=None):
    """-> (avoidable, counts, blocked, scripts) per pattern for one transcript.
    `sink(t, key, avoid, blocked, count)` gets every contribution with the
    time it happened (for the daily rows)."""
    pat = collections.defaultdict(float)
    cnt = collections.Counter()
    blocked = collections.defaultdict(float)

    def add(t, k, a=0.0, bl=0.0, c=0):
        if a:
            pat[k] += a
        if bl:
            blocked[k] += bl
        if c:
            cnt[k] += c
        if sink:
            sink(t, k, a, bl, c)

    full_tests = []
    builds = []
    repo_tc = []
    for b in r["bash"]:
        d = dur(b)
        cmd = b["cmd"]
        tags = set(b["tags"])
        t = b["t"]
        if "service-up" in tags:
            # readiness counts only beyond the service's usual start time
            u = SVC_USUAL.get(sl.usual_key(cmd))
            add(t, "service start wait", a=max(0.0, d - u) if u else 0.0, bl=d, c=1)
            continue
        if "service" in tags:
            add(t, "services (background servers)", bl=d, c=1)
            continue
        if b["loop"]:
            tgt = loop_target(cmd)
            if tgt == "other-thread lock":
                add(t, "lock wait (excluded)", bl=d, c=1)
                continue
            if tgt == "CI":
                add(t, "CI watch", a=0 if b["bg"] else d, bl=d, c=1)
                continue
            key = f"polling loop: {tgt}"
            a = 0.0
            if not b["bg"]:
                hit = b["timedout"] or (b["timeout"] and b["d"] >= b["timeout"] / 1000 * 0.97)
                iv = max(b["sleeps"] or [0])
                a = d if hit else min(d, iv / 2)
            add(t, key, a=a, bl=d, c=1)
            continue
        if b["sleeps"] and not b["bg"]:
            if CI_RE.search(cmd):
                add(t, "CI watch", a=d, bl=d, c=1)
            else:
                s = min(sum(b["sleeps"]), d)
                add(t, "fixed sleep", a=s, bl=s, c=1)
        elif CI_RE.search(cmd) and "--watch" in cmd and not b["bg"]:
            add(t, "CI watch", a=d, bl=d, c=1)
        if not b["bg"] and (b["timedout"] or (b["timeout"] and b["d"] >= b["timeout"] / 1000 * 0.97)):
            add(t, "timeout hit", a=d, c=1)
        if "test" in tags and b.get("scope") == "full":
            full_tests.append((t, d))
        if "build" in tags:
            builds.append((t, d))
        if b.get("repo_tc"):
            repo_tc.append((t, d))
        if "browser" in tags:
            add(t, "browser automation", bl=d, c=1)
        if "devserver" in tags:
            add(t, "dev server starts", bl=d, c=1)
        if "install/devshell" in tags and re.search(r"\b(pnpm|npm) (i|install)\b", cmd):
            add(t, "dependency installs", bl=d, c=1)
        if "read-huge" in tags:
            add(t, "huge Read", c=1)
    for t, d in full_tests[2:]:
        add(t, "full-suite rerun", a=0.7 * d, c=1)
    for t, d in full_tests:
        add(t, "full test-suite runs", bl=d, c=1)
    for t, d in builds[1:]:
        add(t, "rebuild", a=0.5 * d, c=1)
    for t, d in builds:
        add(t, "builds", c=1)
    for t, d in repo_tc[2:]:
        add(t, "repo typecheck", a=0.7 * d, c=1)
    for s in r["serial"]:  # analyze keeps only slow kinds (test/build/typecheck/lint/browser)
        add(s.get("t", r["first"]), "serial", a=0.5 * s["saving"] if s["n"] >= 2 else 0, c=1)
    sc = record_scripts(r)
    for fp, v in sc.items():
        add(v["t"], "script waits", a=min(0.5 * v["budget"] * v["runs"], v["rundur"]), c=v["runs"])
    return pat, cnt, blocked, sc


SVC_USUAL = {}


def prepare(R):
    """Usual `agent-svc up` wait per command, for the service-start rule."""
    g = collections.defaultdict(list)
    for r in R:
        for b in r["bash"]:
            if "service-up" in b["tags"] and not b["bg"]:
                g[sl.usual_key(b["cmd"])].append(b["d"])
    SVC_USUAL.clear()
    for k, v in g.items():
        if len(v) >= 3:
            v.sort()
            SVC_USUAL[k] = v[len(v) // 2]


def label(r):
    t = r.get("title") or (r.get("meta") or {}).get("description") or r.get("first_prompt") or ""
    return re.sub(r"\s+", " ", t)[:70]


def when(t):
    return datetime.fromtimestamp(t, timezone.utc).strftime("%m-%d %H:%M")


def day(t):
    return datetime.fromtimestamp(t).strftime("%Y-%m-%d")


def session_key(r):
    return r.get("parent") or r["path"][:-6]


# ============================================================ state


def _path(name):
    return os.path.join(sl.state_dir(), name)


def _write_private(name, text):
    os.makedirs(sl.state_dir(), exist_ok=True)
    tmp = _path("." + name + ".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(text)
    os.replace(tmp, _path(name))


def load_sessions():
    try:
        with open(_path("sessions.jsonl")) as f:
            return [json.loads(l) for l in f if l.strip()]
    except OSError:
        sys.exit("agent-time: no scan yet (%s); run `agent-time scan`" % _path("sessions.jsonl"))


def _read_jsonl(name):
    try:
        with open(_path(name)) as f:
            for l in f:
                try:
                    yield json.loads(l)
                except ValueError:
                    continue
    except OSError:
        return


def usual_durations(R):
    """median/p75 per normalised command over clean foreground runs."""
    g = collections.defaultdict(list)
    for r in R:
        for b in r["bash"]:
            if b["bg"] or b["timedout"] or b.get("interrupted") or b["norm"].startswith("<") or b["d"] <= 0:
                continue
            if "edit-cmd" in b["tags"] or b["loop"] or b["sleeps"]:
                continue
            k = sl.usual_key(b["cmd"])
            g[(b.get("repo") or "?") + "\t" + k].append(b["d"])
            g["*\t" + k].append(b["d"])
    out = {}
    for k, v in g.items():
        if len(v) < 3:
            continue
        v.sort()
        med = v[len(v) // 2] if len(v) % 2 else (v[len(v) // 2 - 1] + v[len(v) // 2]) / 2
        if med < 2:
            continue
        out[k] = {"median": round(med, 1), "p75": round(v[(3 * len(v)) // 4], 1), "n": len(v)}
    return out


def daily_rows(R, since):
    """Rows for days >= `since` (YYYY-MM-DD): patterns, top sessions, heavy, hooks."""
    acc = collections.defaultdict(lambda: [0.0, 0.0, 0])
    sessions = collections.defaultdict(lambda: [0.0, 0, "", ""])

    for r in R:
        def sink(t, k, a, bl, c):
            x = acc[(day(t), k)]
            x[0] += a
            x[1] += bl
            x[2] += c
        pat, _, _, _ = evaluate(r, sink)
        s = sessions[(day(r["first"]), session_key(r))]
        s[0] += sum(pat.values())
        s[1] += 1
        s[2] = s[2] or r["project"]
        if not r["sub"]:
            s[3] = (r.get("title") or "")[:60]
    rows = []
    for (d, k), (a, bl, c) in sorted(acc.items()):
        if d >= since:
            rows.append(dict(date=d, kind="pattern", pattern=k, avoidable_s=round(a, 1), blocked_s=round(bl, 1), count=c))
    per_day = collections.defaultdict(list)
    for (d, key), (a, n, proj, title) in sessions.items():
        if d >= since and a > 0:
            per_day[d].append((a, key, n, proj, title))
    for d, items in sorted(per_day.items()):
        for a, key, n, proj, title in sorted(items, reverse=True)[:20]:
            rows.append(dict(date=d, kind="session", session=os.path.basename(key)[:8], project=proj[-40:],
                             title=title, avoidable_s=round(a, 1), transcripts=n))
    heavy = collections.defaultdict(lambda: [0, 0.0, 0.0, 0.0])
    for e in _read_jsonl("heavy.jsonl"):
        d = day(e.get("t", 0))
        if d >= since:
            h = heavy[d]
            h[0] += 1
            h[1] += e.get("queue_s", 0)
            h[2] = max(h[2], e.get("queue_s", 0))
            h[3] += e.get("run_s", 0)
    for d, (n, q, qmax, run) in sorted(heavy.items()):
        rows.append(dict(date=d, kind="heavy", runs=n, queue_s=round(q, 1), queue_max_s=round(qmax, 1), run_s=round(run, 1)))
    svc = collections.defaultdict(lambda: [0, 0.0])
    for e in _read_jsonl("services.jsonl"):
        d = day(e.get("t", 0))
        if d >= since:
            ev = e.get("event", "?")
            if ev == "down":
                ev = "down:" + str(e.get("why", "?"))
            x = svc[(d, ev)]
            x[0] += 1
            x[1] += e.get("wait_s", 0) or 0
    for (d, ev), (n, w) in sorted(svc.items()):
        rows.append(dict(date=d, kind="service", event=ev, count=n, wait_s=round(w, 1)))
    hooks = collections.Counter()
    for e in _read_jsonl("hooks.jsonl"):
        d = day(e.get("t", 0))
        if d >= since:
            hooks[(d, e.get("kind", "?"), e.get("rule", "?"))] += 1
    for (d, k, rule), n in sorted(hooks.items()):
        rows.append(dict(date=d, kind="hook", event=k, rule=rule, count=n))
    return rows


def merge_daily(rows, since, first_day):
    """Replace days the scan covered fully (> first_day); keep the rest."""
    old = list(_read_jsonl("daily.jsonl"))
    have = {r["date"] for r in old}
    fresh = {r["date"] for r in rows if r["date"] > first_day or r["date"] not in have}
    kept = [r for r in old if r["date"] not in fresh]
    new = [r for r in rows if r["date"] in fresh]
    return sorted(kept + new, key=lambda r: (r["date"], r["kind"])), new


# ============================================================ GreptimeDB push


def _esc(v):
    return re.sub(r"([,= ])", r"\\\1", str(v).replace("\n", " ")) or "-"


def line_protocol(rows):
    out = []
    for r in rows:
        t = int(datetime.strptime(r["date"], "%Y-%m-%d").timestamp())

        def pt(measure, value, **tags):
            tg = "".join(",%s=%s" % (k, _esc(v)) for k, v in sorted(tags.items()))
            out.append("%s%s value=%s %d" % (measure, tg, float(value), t))
        k = r["kind"]
        if k == "pattern":
            pt("agent_time_avoidable_seconds", r["avoidable_s"], pattern=r["pattern"])
            pt("agent_time_blocked_seconds", r["blocked_s"], pattern=r["pattern"])
            pt("agent_time_occurrences", r["count"], pattern=r["pattern"])
        elif k == "session":
            pt("agent_time_session_avoidable_seconds", r["avoidable_s"], session=r["session"],
               project=r["project"], title=r["title"] or "-")
        elif k == "heavy":
            pt("agent_time_heavy_runs", r["runs"])
            pt("agent_time_heavy_queue_seconds", r["queue_s"])
            pt("agent_time_heavy_queue_max_seconds", r["queue_max_s"])
            pt("agent_time_heavy_run_seconds", r["run_s"])
        elif k == "service":
            pt("agent_time_service_events", r["count"], event=r["event"])
            if r["event"] == "ready":
                pt("agent_time_service_ready_wait_seconds", r["wait_s"])
        elif k == "hook":
            pt("agent_time_hook_events", r["count"], kind=r["event"], rule=r["rule"])
    return "\n".join(out)


def push(rows):
    base = os.environ.get("AGENT_TIME_GREPTIME_URL", "").rstrip("/")
    if not base or not rows:
        return None
    db = os.environ.get("AGENT_TIME_GREPTIME_DB", "public")
    url = "%s/v1/influxdb/write?%s" % (base, urllib.parse.urlencode({"db": db, "precision": "s"}))
    req = urllib.request.Request(url, data=line_protocol(rows).encode(), method="POST",
                                 headers={"Content-Type": "text/plain; charset=utf-8"})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status
    except (urllib.error.URLError, OSError, ValueError):
        return None  # stack down: skip quietly


# ============================================================ commands


def scan(days):
    cutoff = time.time() - days * 86400
    _init(cutoff)
    fs = transcripts()
    sys.stderr.write(f"{len(fs)} transcripts\n")
    R = []
    # fork: workers inherit the loaded modules (3.14's default forkserver
    # would re-import the entry script)
    ctx = multiprocessing.get_context("fork")
    with ctx.Pool(min(6, os.cpu_count() or 2), initializer=_init, initargs=(cutoff,)) as pool:
        for r in pool.imap_unordered(analyse, fs, chunksize=4):
            if r:
                R.append(r)
    _write_private("sessions.jsonl", "".join(json.dumps(r) + "\n" for r in R))
    usual = usual_durations(R)
    _write_private("usual-durations.json", json.dumps({"version": 1, "generated": round(time.time()), "days": days, "commands": usual}))
    first_day = day(cutoff)
    prepare(R)
    rows = daily_rows(R, first_day)
    allrows, new = merge_daily(rows, first_day, first_day)
    _write_private("daily.jsonl", "".join(json.dumps(r) + "\n" for r in allrows))
    status = push(new)
    sys.stderr.write(f"wrote {len(R)} records, {len(usual)} usual durations, {len(new)} daily rows"
                     + (f", pushed to GreptimeDB ({status})" if status else "") + "\n")
    return 0


def report(R):
    print(RULES)
    tot = collections.Counter()
    for r in R:
        for k in ["wall", "model", "fg", "bg", "svc", "svc_wait", "bg_turn_wait", "human_idle", "excluded_waits"]:
            tot[k] += r.get(k, 0)
    print(f"{len(R)} transcripts ({sum(r['sub'] for r in R)} native sub-agents); hours:",
          {k: round(v / 3600, 1) for k, v in tot.items()})
    P = collections.defaultdict(float)
    C = collections.Counter()
    BL = collections.defaultdict(float)
    S = collections.Counter()
    rows = []
    for r in R:
        pat, cnt, bl, sc = evaluate(r)
        for k, v in pat.items():
            P[k] += v
            S[k] += 1 if v > 0 else 0
        for k, v in cnt.items():
            C[k] += v
        for k, v in bl.items():
            BL[k] += v
        rows.append((sum(pat.values()), r, pat, sc))
    print("\n== patterns by estimated avoidable minutes (count = occurrences, sessions = transcripts affected)")
    for k, v in sorted(P.items(), key=lambda x: -x[1]):
        print(f"  {k:32} avoidable≈{v/60:7.1f} min  blocked={BL.get(k,0)/60:7.1f} min  count={C[k]:5}  transcripts={S[k]}")
    print("\n== time blocked in other categories (not all avoidable)")
    for k in sorted(BL, key=lambda k: -BL[k]):
        if k not in P:
            print(f"  {k:32} {BL[k]/60:7.1f} min  count={C[k]}")
    print(f"  background jobs (sum of durations) {tot['bg']/60:.1f} min; agent idle waiting on them {tot['bg_turn_wait']/60:.1f} min")
    print(f"  services (background servers, own kind) {tot['svc']/60:.1f} min up; agent-svc readiness waits {tot['svc_wait']/60:.1f} min")
    print("\n== top 25 transcripts by estimated avoidable time")
    rows.sort(key=lambda x: -x[0])
    for a, r, pat, sc in rows[:25]:
        top = ", ".join(f"{k} {v/60:.0f}m" for k, v in sorted(pat.items(), key=lambda x: -x[1])[:4] if v >= 30)
        print(f"  {a/60:6.1f}m avoid | wall {r['wall']/60:6.0f}m fg {r['fg']/60:5.0f}m bg {r['bg']/60:5.0f}m | {'SUB' if r['sub'] else 'top'} {r['account']} {when(r['first'])} "
              f"{r['project'][-38:]}/{os.path.basename(r['path'])[:14]} | {label(r)[:50]} | {top}")
    print("\n== scripts with fixed waits that agents ran (static budget per run)")
    allsc = [(fp, v, r) for a, r, pat, sc in rows for fp, v in sc.items()]
    for fp, v, r in sorted(allsc, key=lambda x: -x[1]["budget"] * x[1]["runs"])[:20]:
        print(f"  {v['budget']:7.1f}s x{v['runs']:3} runs (ran {v['rundur']/60:5.1f}m) {v['src']:10} {fp[-80:]} {v['detail']}")
    print("\n== most time spent in repeated near-identical commands (>=5 runs within one transcript)")
    rep = []
    for r in R:
        g = collections.defaultdict(list)
        for b in r["bash"]:
            g[b["norm"]].append(dur(b))
        for k, v in g.items():
            if len(v) >= 5 and sum(v) > 300:
                rep.append((sum(v), len(v), k, r))
    for s, n, k, r in sorted(rep, key=lambda x: -x[0])[:20]:
        print(f"  {s/60:6.1f}m x{n:3} {r['project'][-30:]}/{os.path.basename(r['path'])[:10]} {k[:100]}")
    print("\n== slowest single foreground commands (top 25, excluding lock waits)")
    allb = [(b, r) for r in R for b in r["bash"] if not b["bg"] and loop_target(b["cmd"]) != "other-thread lock"]
    for b, r in sorted(allb, key=lambda x: -x[0]["d"])[:25]:
        print(f"  {b['d']:6.0f}s {r['project'][-26:]}/{os.path.basename(r['path'])[:10]} {b['tags'][:3]} {b['cmd'][:110]}")


def detail(r):
    pat, cnt, bl, sc = evaluate(r)
    print(f"# {r['path']}\n  {label(r)}\n  {when(r['first'])} → {when(r['last'])} wall {r['wall']/60:.1f}m model {r['model']/60:.1f}m "
          f"fg {r['fg']/60:.1f}m bg {r['bg']/60:.1f}m idle-on-bg {r['bg_turn_wait']/60:.1f}m human-idle {r['human_idle']/60:.1f}m")
    print("  avoidable:", {k: round(v / 60, 1) for k, v in pat.items()}, "counts:", dict(cnt))
    tags = collections.Counter()
    tagt = collections.defaultdict(float)
    for b in r["bash"]:
        for t in b["tags"] or ["other"]:
            tags[t] += 1
            tagt[t] += dur(b)
    print("  by tag:", {t: f"{tags[t]}/{tagt[t]/60:.1f}m" for t in sorted(tagt, key=lambda t: -tagt[t])})
    print("  scripts:", sc)
    print("  serial streaks:", [(s["n"], s["total"], s["saving"]) for s in r["serial"]][:8])
    print("  commands >= 30 s:")
    for b in r["bash"]:
        if dur(b) >= 30:
            print(f"    {when(b['t'])} {dur(b):6.0f}s {'BG' if b['bg'] else 'fg'} {b.get('bg_status') or ''} to={b['timeout']} {b['tags'][:3]} {b['cmd'][:150]}")


def by_pattern(R, n=6):
    """Top transcripts per pattern, and parent+sub-agent roll-up."""
    per = collections.defaultdict(list)
    roll = collections.defaultdict(lambda: [0.0, 0.0, 0, ""])
    for r in R:
        pat, cnt, bl, sc = evaluate(r)
        for k, v in pat.items():
            if v > 0:
                per[k].append((v, r))
        for k in ("browser automation", "dev server starts"):
            if bl.get(k):
                per["blocked: " + k].append((bl[k], r))
        x = roll[session_key(r)]
        x[0] += sum(pat.values())
        x[1] += r["fg"] + (r["bg_turn_wait"])
        x[2] += 1
        if not r["sub"]:
            x[3] = label(r)
    for k in sorted(per, key=lambda k: -sum(v for v, _ in per[k])):
        print(f"\n-- {k}: total {sum(v for v, _ in per[k])/60:.0f} min over {len(per[k])} transcripts")
        for v, r in sorted(per[k], key=lambda x: -x[0])[:n]:
            print(f"   {v/60:6.1f}m {'SUB' if r['sub'] else 'top'} {when(r['first'])} {r['project'][-34:]}/{os.path.basename(r['path'])[:14]} {label(r)[:60]}")
    print("\n== roll-up: session + its native sub-agents (avoidable, blocked fg+idle-on-bg, transcripts)")
    for key, (a, b, n_, lab) in sorted(roll.items(), key=lambda x: -x[1][0])[:20]:
        print(f"   {a/60:6.1f}m avoid {b/60:6.0f}m blocked n={n_:3} {key.split('/projects/')[1][-60:]} {lab[:50]}")


def usual(cmd):
    u, k = sl.lookup_usual(sl.load_usual(), cmd, os.getcwd())
    if not u:
        print(f"no usual duration on record for: {k}")
        return 1
    print(f"median {u['median']:.0f} s, p75 {u['p75']:.0f} s over {u['n']} runs  ({k})")
    return 0


def main(argv):
    a = argv[1:]
    if not a or a[0] in ("-h", "--help"):
        sys.stdout.write(__doc__)
        return 0 if a else 2
    if a[0] == "scan":
        return scan(float(a[1]) if len(a) > 1 else 21)
    if a[0] == "report":
        R = load_sessions()
        prepare(R)
        if "--detail" in a:
            key = a[a.index("--detail") + 1]
            for r in R:
                if key in r["path"]:
                    detail(r)
        elif "--patterns" in a:
            by_pattern(R)
        else:
            report(R)
        return 0
    if a[0] == "usual" and len(a) > 1:
        return usual(" ".join(a[1:]))
    if a[0] == "dashboard":
        print(os.environ.get("AGENT_TIME_DASHBOARD", "(not installed)"))
        return 0
    sys.stderr.write(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
