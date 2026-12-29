"""Read-side aggregation shared by the CLI and the report page."""
import subprocess
from datetime import date, datetime, timedelta
from pathlib import Path

from store import GB, scope_label, scope_sql  # noqa: F401 - scope_label re-exported

NIX_VIA = "nix (via nix-daemon)"
DOCKER_EST = "docker build (estimated)"
CI_UNITS = {"docker", "containerd", "gitlab-runner"}
# The media server (features/media-server*.nix, droppedneedle, music-assistant):
# its units, matched by name or by the part before the first "-" (sonarr-api,
# media-settings, ...).
MEDIA_UNITS = {"media", "jellyfin", "sonarr", "radarr", "lidarr", "prowlarr", "bazarr", "seerr",
               "transmission", "pinchflat", "recyclarr", "slskd", "droppedneedle", "music-assistant"}
CATEGORIES = ("agents", "ci", "nix", "media", "desktop")
CATEGORY_LABEL = {"agents": "agents", "ci": "CI jobs", "nix": "nix", "media": "media", "desktop": "other", "untraced": "not traced"}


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
    if kind == "unit" and (name in MEDIA_UNITS or name.split("-", 1)[0] in MEDIA_UNITS):
        return "media"
    return "desktop"


def bounds(start: date, end_inclusive: date):
    lo = int(datetime.combine(start, datetime.min.time()).timestamp())
    hi = int(datetime.combine(end_inclusive + timedelta(days=1), datetime.min.time()).timestamp())
    return lo, hi


def iface_split(store, lo, hi, scope="quota"):
    return store.split(lo, hi, scope)


def by_category(store, lo, hi, scope="quota"):
    """Internet bytes in `scope` per category, plus 'untraced' = interface − attributed."""
    out = dict.fromkeys(CATEGORIES, 0)
    where, args = scope_sql(scope, traffic=True, alias="t")
    for kind, name, program, n in store.db.execute(
            "SELECT c.kind, c.name, t.program, sum(t.tx + t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
            f"WHERE {where} AND t.ts >= ? AND t.ts < ? GROUP BY 1, 2, 3", (*args, lo, hi)):
        out[category(kind, name, program)] += n
    tx, rx = iface_split(store, lo, hi, scope)
    out["untraced"] = max(tx + rx - sum(out[c] for c in CATEGORIES), 0)
    return out


def per_day_categories(store, start: date, end: date, scope="quota"):
    days, d = [], start
    while d <= end:
        lo, hi = bounds(d, d)
        days.append((d, by_category(store, lo, hi, scope)))
        d += timedelta(days=1)
    return days


def tailnet_bytes(store, lo, hi):
    return store.db.execute("SELECT coalesce(sum(tx + rx), 0) FROM traffic WHERE rclass = 'tailnet' "
                            "AND ts >= ? AND ts < ?", (lo, hi)).fetchone()[0]


def tailnet_by_peer(store, lo, hi):
    return dict(store.db.execute("SELECT peer, sum(tx + rx) FROM traffic WHERE rclass = 'tailnet' "
                                 "AND ts >= ? AND ts < ? GROUP BY peer ORDER BY 2 DESC", (lo, hi)).fetchall())


def ci_jobs(store, lo, hi, scope="all"):
    where, args = scope_sql(scope, traffic=True, alias="t")
    return store.db.execute("SELECT count(DISTINCT c.ci_job) FROM traffic t JOIN consumers c ON c.id = t.consumer "
                            f"WHERE c.ci_job IS NOT NULL AND {where} AND t.ts >= ? AND t.ts < ?",
                            (*args, lo, hi)).fetchone()[0]


def programs(store, lo, hi, limit=40, scope="quota"):
    """Internet bytes in `scope` per consumer name and program (Programs tab)."""
    where, args = scope_sql(scope, traffic=True, alias="t")
    rows = store.db.execute(
        "SELECT c.kind, c.name, t.program, sum(t.tx), sum(t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
        f"WHERE {where} AND t.ts >= ? AND t.ts < ? AND c.kind != 'thread' GROUP BY 1, 2, 3 "
        "ORDER BY sum(t.tx + t.rx) DESC LIMIT ?", (*args, lo, hi, limit)).fetchall()
    return [{"kind": k, "name": n, "program": p, "tx": tx, "rx": rx, "category": category(k, n, p)} for k, n, p, tx, rx in rows]


def _git_branch(cwd):
    if not cwd or not Path(cwd).is_dir():
        return None
    try:
        p = subprocess.run(["git", "-C", cwd, "rev-parse", "--abbrev-ref", "HEAD"], capture_output=True, text=True, timeout=3)
        return p.stdout.strip() or None if p.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        return None


def project_of(cwd):
    """The repository a thread worked in, from its directory: T3 worktrees
    live at …/worktrees/<repo>/<branch>, plain checkouts are the repo."""
    if not cwd:
        return None
    parts = Path(cwd).parts
    if "worktrees" in parts:
        i = len(parts) - 1 - parts[::-1].index("worktrees")
        if i + 1 < len(parts):
            return parts[i + 1]
    return Path(cwd).name or None


def threads(store, udb, lo, hi, day_lo: date, day_hi: date, scope="quota"):
    """Top-level threads with delegates (and CI jobs on their branch) rolled in.

    [{thread_id, title, project, gb, up_gb, quota_gb, tokens, api_gb, hours, parts, children: [{title, gb, tokens}]}],
    biggest first. Bytes are internet bytes in `scope` (quota_gb: the part on the quota); tokens are
    Claude tokens of the thread's sessions in the period; api_gb the Claude program's own bytes;
    hours the hours with traffic; parts bytes per category (agents, nix, ci)."""
    own = {}  # thread id -> [tx, rx, quota bytes, api bytes]
    cwd_of, sessions, parts_of, hours_of = {}, {}, {}, {}
    where, args = scope_sql(scope, traffic=True, alias="t")
    for tid, cwd, sid, name, program, hour, quota, tx, rx in store.db.execute(
            "SELECT c.thread_id, c.cwd, c.session_id, c.name, t.program, t.ts - t.ts % 3600, t.quota, sum(t.tx), sum(t.rx) "
            "FROM traffic t JOIN consumers c ON c.id = t.consumer "
            f"WHERE c.kind = 'thread' AND {where} AND t.ts >= ? AND t.ts < ? GROUP BY 1, 2, 3, 4, 5, 6, 7",
            (*args, lo, hi)):
        tid = tid or f"session {sid or '?'}"
        a = own.setdefault(tid, [0, 0, 0, 0])
        a[0] += tx
        a[1] += rx
        a[2] += (tx + rx) if quota else 0
        a[3] += (tx + rx) if (program or "").startswith("claude") else 0
        cat = category("thread", name, program)
        parts_of.setdefault(tid, {}).setdefault(cat, 0)
        parts_of[tid][cat] += tx + rx
        hours_of.setdefault(tid, set()).add(hour)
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
        return tops.setdefault(root, {"thread_id": root, "title": meta.get("title") or root,
                                      "project": project_of(cwd_of.get(root)),
                                      "branch": meta.get("branch") or _git_branch(cwd_of.get(root)),
                                      "bytes": 0, "up": 0, "quota": 0, "api": 0, "tokens": 0, "hours": set(),
                                      "parts": {}, "children": []})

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
        tx, rx, qb, api = own.get(tid, (0, 0, 0, 0))
        tok = tokens_of(tid)
        t["bytes"] += tx + rx
        t["up"] += tx
        t["quota"] += qb
        t["api"] += api
        t["tokens"] += tok
        t["hours"] |= hours_of.get(tid, set())
        if t["project"] is None:
            t["project"] = project_of(cwd_of.get(tid))
        for cat, n in parts_of.get(tid, {}).items():
            t["parts"][cat] = t["parts"].get(cat, 0) + n
        if tid != root and (tx + rx or tok):
            meta = udb.thread(tid) or {}
            t["children"].append({"title": meta.get("title") or tid, "bytes": tx + rx, "tokens": tok})

    by_branch = {t["branch"]: t for t in tops.values() if t["branch"]}
    for ref, quota, tx, rx in store.db.execute(
            "SELECT c.ci_ref, t.quota, sum(t.tx), sum(t.rx) FROM traffic t JOIN consumers c ON c.id = t.consumer "
            f"WHERE c.ci_ref IS NOT NULL AND {where} AND t.ts >= ? AND t.ts < ? GROUP BY 1, 2", (*args, lo, hi)):
        t = by_branch.get(ref)
        if t:
            t["bytes"] += tx + rx
            t["up"] += tx
            t["quota"] += (tx + rx) if quota else 0
            t["parts"]["ci"] = t["parts"].get("ci", 0) + tx + rx
            ci = next((c for c in t["children"] if c.get("ci")), None)
            if ci is None:
                ci = {"title": "CI jobs it started", "bytes": 0, "tokens": 0, "ci": True}
                t["children"].append(ci)
            ci["bytes"] += tx + rx

    out = []
    for t in tops.values():
        if not t["bytes"] and not t["tokens"]:
            continue
        t["children"].sort(key=lambda c: -c["bytes"])
        out.append({"thread_id": t["thread_id"], "title": t["title"], "project": t["project"],
                    "gb": t["bytes"] / GB, "up_gb": t["up"] / GB, "quota_gb": t["quota"] / GB, "tokens": t["tokens"],
                    "api_gb": t["api"] / GB, "hours": len(t["hours"]),
                    "parts": {k: v / GB for k, v in t["parts"].items() if v},
                    "children": [{"title": c["title"], "gb": c["bytes"] / GB, "tokens": c["tokens"]} for c in t["children"]]})
    out.sort(key=lambda t: -t["gb"])
    return out


KIND_LABEL = {"agents": "agent traffic (API, git, fetches)", "ci": "CI jobs and docker builds", "nix": "nix substitutes"}
MIN_THREADS = 5


def _quantile(xs, q):
    xs = sorted(xs)
    if not xs:
        return None
    i = (len(xs) - 1) * q
    lo = int(i)
    return xs[lo] + (xs[min(lo + 1, len(xs) - 1)] - xs[lo]) * (i - lo)


def typical_cost(rows):
    """What a thread typically costs, from `threads()` rows over a long period
    (every network): medians and the 90th percentile, not means, as one
    runaway build would swamp a mean. None with too few threads to say."""
    rows = [r for r in rows if r["gb"] > 0 and not r["thread_id"].startswith("session ")]
    if len(rows) < MIN_THREADS:
        return {"threads": len(rows), "enough": False}
    hours = sum(r["hours"] for r in rows)
    tokens = sum(r["tokens"] for r in rows)
    api = sum(r["api_gb"] for r in rows)

    def kind(r):
        return "ci" if r["parts"].get("ci", 0) >= 0.2 * r["gb"] else "code"

    groups = {}
    for r in rows:
        groups.setdefault((r["project"] or "no project", kind(r)), []).append(r)
    by_project = {}
    for (proj, k), rs in groups.items():
        by_project.setdefault(proj, {})[k] = rs
    kinds = []
    for proj, ks in by_project.items():
        split = len(ks) > 1
        for k, rs in ks.items():
            parts = {}
            for r in rs:
                for c, v in r["parts"].items():
                    parts[c] = parts.get(c, 0) + v
            top = max(parts, key=parts.get) if parts else None
            label = proj + ((", with CI or docker" if k == "ci" else ", code only") if split else "")
            kinds.append({"label": label, "threads": len(rs), "median_gb": _quantile([r["gb"] for r in rs], 0.5),
                          "p90_gb": _quantile([r["gb"] for r in rs], 0.9), "mostly": KIND_LABEL.get(top, "")})
    kinds.sort(key=lambda k: -k["median_gb"])
    return {"threads": len(rows), "enough": True,
            "median_gb": _quantile([r["gb"] for r in rows], 0.5), "p90_gb": _quantile([r["gb"] for r in rows], 0.9),
            "per_hour_gb": sum(r["gb"] for r in rows) / hours if hours else None,
            "per_mtok_mb": api * 1000 / (tokens / 1e6) if tokens else None,
            "kinds": kinds}
