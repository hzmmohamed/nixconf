"""Read-side aggregation shared by the CLI and the report page."""
import subprocess
from datetime import date, datetime, timedelta
from pathlib import Path

from store import GB

NIX_VIA = "nix (via nix-daemon)"
DOCKER_EST = "docker build (estimated)"
CI_UNITS = {"docker", "containerd", "gitlab-runner"}
CATEGORIES = ("agents", "ci", "nix", "desktop")
CATEGORY_LABEL = {"agents": "agents", "ci": "CI jobs", "nix": "nix", "desktop": "other", "untraced": "not traced"}


def category(kind: str, name: str, program: str) -> str:
    if program == NIX_VIA:
        return "nix"
    if program == DOCKER_EST:
        return "ci"
    if kind == "thread":
        return "agents"
    if kind == "container" or (kind == "unit" and name in CI_UNITS):
        return "ci"
    if kind == "unit" and name == "nix-daemon":
        return "nix"
    return "desktop"


def bounds(start: date, end_inclusive: date):
    lo = int(datetime.combine(start, datetime.min.time()).timestamp())
    hi = int(datetime.combine(end_inclusive + timedelta(days=1), datetime.min.time()).timestamp())
    return lo, hi


def iface_split(store, lo, hi):
    return store.quota_split(lo, hi)


def by_category(store, lo, hi):
    """Quota bytes per category, plus 'untraced' = interface − attributed."""
    out = dict.fromkeys(CATEGORIES, 0)
    for kind, name, program, n in store.db.execute(
            "SELECT c.kind, c.name, t.program, sum(t.tx + t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
            "WHERE t.quota = 1 AND t.ts >= ? AND t.ts < ? GROUP BY 1, 2, 3", (lo, hi)):
        out[category(kind, name, program)] += n
    tx, rx = iface_split(store, lo, hi)
    out["untraced"] = max(tx + rx - sum(out[c] for c in CATEGORIES), 0)
    return out


def per_day_categories(store, start: date, end: date):
    days, d = [], start
    while d <= end:
        lo, hi = bounds(d, d)
        days.append((d, by_category(store, lo, hi)))
        d += timedelta(days=1)
    return days


def tailnet_bytes(store, lo, hi):
    return store.db.execute("SELECT coalesce(sum(tx + rx), 0) FROM traffic WHERE rclass = 'tailnet' "
                            "AND ts >= ? AND ts < ?", (lo, hi)).fetchone()[0]


def tailnet_by_peer(store, lo, hi):
    return dict(store.db.execute("SELECT peer, sum(tx + rx) FROM traffic WHERE rclass = 'tailnet' "
                                 "AND ts >= ? AND ts < ? GROUP BY peer ORDER BY 2 DESC", (lo, hi)).fetchall())


def ci_jobs(store, lo, hi):
    return store.db.execute("SELECT count(DISTINCT c.ci_job) FROM traffic t JOIN consumers c ON c.id = t.consumer "
                            "WHERE c.ci_job IS NOT NULL AND t.ts >= ? AND t.ts < ?", (lo, hi)).fetchone()[0]


def programs(store, lo, hi, limit=40):
    """Quota bytes per consumer name and program (Programs tab)."""
    rows = store.db.execute(
        "SELECT c.kind, c.name, t.program, sum(t.tx), sum(t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
        "WHERE t.quota = 1 AND t.ts >= ? AND t.ts < ? AND c.kind != 'thread' GROUP BY 1, 2, 3 "
        "ORDER BY sum(t.tx + t.rx) DESC LIMIT ?", (lo, hi, limit)).fetchall()
    return [{"kind": k, "name": n, "program": p, "tx": tx, "rx": rx, "category": category(k, n, p)} for k, n, p, tx, rx in rows]


def _git_branch(cwd):
    if not cwd or not Path(cwd).is_dir():
        return None
    try:
        p = subprocess.run(["git", "-C", cwd, "rev-parse", "--abbrev-ref", "HEAD"], capture_output=True, text=True, timeout=3)
        return p.stdout.strip() or None if p.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        return None


def threads(store, udb, lo, hi, day_lo: date, day_hi: date):
    """Top-level threads with delegates (and CI jobs on their branch) rolled in.

    [{thread_id, title, project, gb, up_gb, tokens, children: [{title, gb, tokens}]}], biggest first.
    Bytes are quota bytes; tokens are Claude tokens of the thread's sessions in the period."""
    own = {}  # thread id -> [tx, rx]
    cwd_of, sessions = {}, {}
    for tid, cwd, sid, tx, rx in store.db.execute(
            "SELECT c.thread_id, c.cwd, c.session_id, sum(t.tx), sum(t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
            "WHERE c.kind = 'thread' AND t.quota = 1 AND t.ts >= ? AND t.ts < ? GROUP BY 1, 2, 3", (lo, hi)):
        tid = tid or f"session {sid or '?'}"
        a = own.setdefault(tid, [0, 0])
        a[0] += tx
        a[1] += rx
        if cwd:
            cwd_of.setdefault(tid, cwd)
    for tid, sid in store.db.execute("SELECT DISTINCT thread_id, session_id FROM consumers WHERE kind = 'thread' "
                                     "AND session_id IS NOT NULL"):
        sessions.setdefault(tid or f"session {sid}", set()).add(sid)  # same key as `own`

    def tokens_of(tid):
        sids = sessions.get(tid, set())
        if not sids:
            return 0
        q = ",".join("?" * len(sids))
        args = (*sids, day_lo.isoformat(), day_hi.isoformat())
        total = 0
        for table in ("tokens",):
            total += udb.db.execute(f"SELECT coalesce(sum(input + cache_read + cache_write + output), 0) FROM {table} "
                                    f"WHERE session_id IN ({q}) AND day >= ? AND day <= ?", args).fetchone()[0]
        try:
            total += store.db.execute(f"SELECT coalesce(sum(input + cache_read + cache_write + output), 0) FROM tokens_root "
                                      f"WHERE session_id IN ({q}) AND day >= ? AND day <= ?", args).fetchone()[0]
        except Exception:  # noqa: BLE001 - older store without the table
            pass
        return total

    tops = {}

    def top(root):
        meta = udb.thread(root) or {}
        return tops.setdefault(root, {"thread_id": root, "title": meta.get("title") or root, "project": meta.get("project"),
                                      "branch": meta.get("branch") or _git_branch(cwd_of.get(root)),
                                      "bytes": 0, "up": 0, "tokens": 0, "children": []})

    # Only threads with traffic, or with tokens in the period: the bar runs this
    # every minute and `sessions` holds every thread ever seen.
    lo_d, hi_d = day_lo.isoformat(), day_hi.isoformat()
    active = {r[0] for r in udb.db.execute("SELECT DISTINCT session_id FROM tokens WHERE day >= ? AND day <= ?",
                                           (lo_d, hi_d))}
    try:
        active |= {r[0] for r in store.db.execute("SELECT DISTINCT session_id FROM tokens_root WHERE day >= ? AND day <= ?",
                                                  (lo_d, hi_d))}
    except Exception:  # noqa: BLE001 - older store without the table
        pass
    all_tids = set(own) | {tid for tid, sids in sessions.items() if sids & active}
    for tid in all_tids:
        root = udb.root_of(tid)
        t = top(root)
        tx, rx = own.get(tid, (0, 0))
        tok = tokens_of(tid)
        t["bytes"] += tx + rx
        t["up"] += tx
        t["tokens"] += tok
        if tid != root and (tx + rx or tok):
            meta = udb.thread(tid) or {}
            t["children"].append({"title": meta.get("title") or tid, "bytes": tx + rx, "tokens": tok})

    by_branch = {t["branch"]: t for t in tops.values() if t["branch"]}
    for ref, tx, rx in store.db.execute(
            "SELECT c.ci_ref, sum(t.tx), sum(t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
            "WHERE c.ci_ref IS NOT NULL AND t.quota = 1 AND t.ts >= ? AND t.ts < ? GROUP BY 1", (lo, hi)):
        t = by_branch.get(ref)
        if t:
            t["bytes"] += tx + rx
            t["up"] += tx
            t["children"].append({"title": "CI jobs it started", "bytes": tx + rx, "tokens": 0})

    out = []
    for t in tops.values():
        if not t["bytes"] and not t["tokens"]:
            continue
        t["children"].sort(key=lambda c: -c["bytes"])
        out.append({"thread_id": t["thread_id"], "title": t["title"], "project": t["project"],
                    "gb": t["bytes"] / GB, "up_gb": t["up"] / GB, "tokens": t["tokens"],
                    "children": [{"title": c["title"], "gb": c["bytes"] / GB, "tokens": c["tokens"]} for c in t["children"]]})
    out.sort(key=lambda t: -t["gb"])
    return out
