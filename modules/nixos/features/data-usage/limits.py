"""Subscription limits: is a 1 % of the 5-hour limit worth the same tokens at
every hour and on every weekday?

Source: the account's own usage endpoint, the one Claude Code's /usage screen
reads (GET https://api.anthropic.com/api/oauth/usage, undocumented), with the
OAuth access token Claude Code keeps in `<config dir>/.credentials.json`.
Account-wide, so it sees T3 / Agent SDK sessions too (the statusline's
`rate_limits` only exists in the interactive CLI). Sampled by the user's
refresh timer (5 min). The token is read, sent in one header and dropped:
never logged, never stored, never refreshed (refreshing would rotate Claude
Code's own login); an expired token just means no sample until Claude Code
next refreshes it.

Analysis: a window is bounded by its reset time (`resets_at`); within it,
each UTC hour's tokens (tokens.py, per model) are set against the rise of the
utilization between the samples nearest the hour's ends. Ratios are sums over
hours (tokens / % points), grouped by weekday and hour of day.
"""
import json
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

URL = "https://api.anthropic.com/api/oauth/usage"
MIN_GAP = 240  # seconds between samples of one account
SKEW = 300  # a sample counts for an hour boundary if within this many seconds
LENGTH = {"five_hour": 5 * 3600, "seven_day": 7 * 86400}
KINDS = ("input", "cache_read", "cache_write", "output")
DAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]

# API list prices, $ per million tokens: (input, cache read, output), from the
# Claude API model table (2026-11). Cache writes taken as 1.25 x input (the
# 5-minute rate; 1-hour writes cost 2 x). Only an assumption for weighting
# token kinds and models against each other: the subscription bills nothing
# per token and its real weights are what this measures.
PRICES = {
    "claude-fable-5-2": (8, 0.20, 40), "claude-mythos-5-2": (8, 0.20, 40),
    "claude-fable-5-1": (10, 1.0, 50), "claude-fable-5": (10, 1.0, 50),
    "claude-opus-5-5": (4, 0.20, 20), "claude-opus-5": (5, 0.50, 25), "claude-opus-4": (5, 0.50, 25),
    "claude-sonnet-5-5": (2, 0.10, 10), "claude-sonnet-5": (2, 0.20, 10), "claude-sonnet-4": (3, 0.30, 15),
    "claude-haiku-5-5": (0.10, 0.01, 0.50), "claude-haiku-4": (1, 0.10, 5),
}
FALLBACK = "claude-opus-5-5"


def price(model: str):
    """($/MTok input, cache read, cache write, output) for the longest
    matching prefix; unknown models at the default model's rates."""
    key = max((k for k in PRICES if model.startswith(k)), key=len, default=FALLBACK)
    i, cr, o = PRICES[key]
    return i, cr, i * 1.25, o


def cost(model: str, toks) -> float:
    return sum(t * p for t, p in zip(toks, price(model))) / 1e6


# ---------------------------------------------------------------- sampling

def read_token(config_dir: Path, now: float):
    """The access token, or None when missing, unreadable or expired."""
    try:
        oauth = json.loads((Path(config_dir) / ".credentials.json").read_text()).get("claudeAiOauth")
        token, expires = oauth["accessToken"], oauth.get("expiresAt")
    except (OSError, ValueError, AttributeError, KeyError, TypeError):
        return None
    if not isinstance(token, str) or not token:
        return None
    if isinstance(expires, (int, float)) and expires / 1000 <= now + 60:
        return None
    return token


def fetch(token: str, opener=urllib.request.urlopen):
    req = urllib.request.Request(URL, headers={
        "Authorization": f"Bearer {token}", "anthropic-beta": "oauth-2025-04-20",
        "Accept": "application/json", "User-Agent": "data-usage"})
    with opener(req, timeout=15) as r:
        return json.loads(r.read(1 << 20))


def _epoch(v):
    if isinstance(v, (int, float)) and not isinstance(v, bool):
        return int(v)
    try:
        return int(datetime.fromisoformat(v.replace("Z", "+00:00")).timestamp())
    except (AttributeError, ValueError, TypeError):
        return None


def parse(resp):
    """[(kind, utilization %, resets_at epoch or None)] for every limit in the
    response that carries a numeric utilization."""
    out = []
    for kind, v in (resp.items() if isinstance(resp, dict) else ()):
        u = v.get("utilization") if isinstance(v, dict) else None
        if isinstance(u, (int, float)) and not isinstance(u, bool):
            out.append((kind, float(u), _epoch(v.get("resets_at"))))
    return out


def sample(db, roots, now: float, get=fetch):
    """One sample per config dir that has a login, at most every MIN_GAP.
    Failures leave no row and print only the status, never the token."""
    for root in roots:
        account = Path(root).name
        last = db.execute("SELECT max(ts) FROM limit_samples WHERE account = ?", (account,)).fetchone()[0]
        if last is not None and now - last < MIN_GAP:
            continue
        token = read_token(root, now)
        if token is None:
            continue
        try:
            rows = parse(get(token))
        except urllib.error.HTTPError as e:
            print(f"data-usage: usage limits for {account}: HTTP {e.code}", flush=True)
            continue
        except (OSError, ValueError) as e:
            print(f"data-usage: usage limits for {account}: {type(e).__name__}", flush=True)
            continue
        finally:
            token = None
        with db:
            db.executemany("INSERT OR REPLACE INTO limit_samples (ts, account, kind, utilization, resets_at) "
                           "VALUES (?,?,?,?,?)", [(int(now), account, k, u, r) for k, u, r in rows])


# ---------------------------------------------------------------- analysis

def hourly_tokens(dbs_and_srcs):
    """{hour: {model: [input, cache_read, cache_write, output]}} from
    (sqlite connection, table, src LIKE pattern) triples; a missing table
    (collector not updated yet) counts as empty."""
    out = {}
    for db, table, pattern in dbs_and_srcs:
        try:
            rows = db.execute(f"SELECT hour, model, input, cache_read, cache_write, output FROM {table} "
                              "WHERE src LIKE ?", (pattern,)).fetchall()
        except Exception:  # noqa: BLE001 - sqlite3.OperationalError: no such table
            continue
        for hour, model, *toks in rows:
            acc = out.setdefault(hour, {}).setdefault(model, [0, 0, 0, 0])
            for i, t in enumerate(toks):
                acc[i] += t
    return out


def _group(samples, length):
    """Samples with a reset time, grouped by window: [(start, end, [(ts, util)])].
    Reset times jitter by seconds between samples; within 10 min is one window."""
    wins = []
    for ts, util, resets in sorted(s for s in samples if s[2] is not None):
        if wins and abs(resets - wins[-1][1]) <= 600:
            wins[-1][2].append((ts, util))
        else:
            wins.append([resets - length, resets, [(ts, util)]])
    return [(s, e, pts) for s, e, pts in wins]


def _at(pts, b):
    """Utilization at boundary b: the sample nearest b within SKEW, or None."""
    best = min(pts, key=lambda p: abs(p[0] - b))
    return best[1] if abs(best[0] - b) <= SKEW else None


def _add(acc, models):
    for m, toks in models.items():
        a = acc.setdefault(m, [0, 0, 0, 0])
        for i, t in enumerate(toks):
            a[i] += t


def analyse(samples, hours, length=LENGTH["five_hour"], min_pct=5.0):
    """samples: [(ts, utilization, resets_at)] of one account and limit;
    hours: hourly_tokens(). Returns {"windows": [...], "cells": [...]}.

    An hour bucket belongs to the window holding its midpoint. A cell is one
    hour whose both ends have a sample (the window's start counts as 0 %);
    hours without fall out of the cells but stay in their window's totals."""
    first = min((s[0] for s in samples), default=None)
    windows, cells = [], []
    for start, end, pts in _group(samples, length):
        models, tail = {}, False
        last_ts = max(p[0] for p in pts)
        used = max(p[1] for p in pts)
        first_hour = -(-(start - 1800) // 3600) * 3600  # first bucket whose midpoint is >= start
        for hour in range(first_hour, end - 1800, 3600):
            m = hours.get(hour, {})
            _add(models, m)
            if m and hour >= last_ts // 3600 * 3600 + 3600:
                tail = True  # tokens after the last sample: % not seen
            lo = 0.0 if hour <= start else _at(pts, hour)
            hi = _at(pts, min(hour + 3600, end))
            if lo is not None and hi is not None and (m or hi > lo):
                cells.append({"hour": hour, "pct": max(hi - lo, 0.0), "models": m})
        flags = []
        if first is not None and start < first - SKEW:
            flags.append("partial")  # collection began inside it
        if tail:
            flags.append("tail")
        if used < min_pct:
            flags.append("low")
        if len(pts) < 6:
            flags.append("few-samples")
        windows.append({"start": start, "end": end, "samples": len(pts), "last_sample": last_ts,
                        "pct": used, "models": models, "flags": flags})
    return {"windows": windows, "cells": cells}


def per_pct(models, pct):
    """Tokens of each kind and list-price $ per 1 % (None when no % rose)."""
    tot = [sum(t[i] for t in models.values()) for i in range(4)]
    usd = sum(cost(m, t) for m, t in models.items())
    if pct <= 0:
        return {**dict(zip(KINDS, tot)), "usd": usd, "per_pct": None}
    return {**dict(zip(KINDS, tot)), "usd": usd,
            "per_pct": {**{k: v / pct for k, v in zip(KINDS, tot)}, "usd": usd / pct}}


def grouped(cells, key, min_pct=10.0):
    """[{key, hours, pct, ..., per_pct, thin}] over cells grouped by key(hour epoch)."""
    groups = {}
    for c in cells:
        g = groups.setdefault(key(c["hour"]), {"hours": 0, "pct": 0.0, "models": {}})
        g["hours"] += 1
        g["pct"] += c["pct"]
        _add(g["models"], c["models"])
    out = []
    for k in sorted(groups):
        g = groups[k]
        out.append({"key": k, "hours": g["hours"], "pct": g["pct"], **per_pct(g["models"], g["pct"]),
                    "thin": g["pct"] < min_pct or g["hours"] < 3})
    return out


def weekday_local(h):
    return datetime.fromtimestamp(h).weekday()


def hour_local(h):
    return datetime.fromtimestamp(h).hour


def hour_utc(h):
    return datetime.fromtimestamp(h, timezone.utc).hour


def report(samples, hours, length=LENGTH["five_hour"]):
    a = analyse(samples, hours, length)
    clean = [w for w in a["windows"] if "partial" not in w["flags"]]
    wins = [{**w, **per_pct(w["models"], w["pct"]),
             "by_model": {m: {**dict(zip(KINDS, t)), "usd": cost(m, t)} for m, t in w["models"].items()}}
            for w in clean]
    for w in wins:
        del w["models"]
    return {"windows": wins,
            "weekday": grouped(a["cells"], weekday_local),
            "hour_local": grouped(a["cells"], hour_local),
            "hour_utc": grouped(a["cells"], hour_utc)}


# ---------------------------------------------------------------- text

def _k(n):
    if n is None:
        return "–"
    return f"{n / 1e6:.1f}M" if n >= 1e6 else f"{n / 1e3:.0f}k" if n >= 1e3 else f"{n:.0f}"


def _row(label, g, extra=""):
    p = g["per_pct"]
    if p is None:
        return f"{label:<16}{extra}{g['pct']:>6.1f}  (no rise)"
    flag = "  thin" if g.get("thin") else ""
    return (f"{label:<16}{extra}{g['pct']:>6.1f}" + "".join(f"{_k(p[k]):>10}" for k in KINDS)
            + f"{p['usd']:>10.2f}{flag}")


def text(rep, limit="five_hour"):
    head = f"{'':<16}{'%':>6}" + "".join(f"{k:>10}" for k in ("in", "cache rd", "cache wr", "out")) + f"{'API $':>10}"
    lines = [f"{limit} limit: tokens per 1 % of it, by kind; API $ per 1 %",
             "API $ weighs kinds and models by API list price: an assumption, not what the plan counts.",
             "flags: low = under 5 % used, few-samples = under 6, tail = tokens after the last sample,",
             "thin = under 10 % or 3 hours in the group (too little to compare)", "",
             "windows (local start; each ends at its reset)", f"  {head}"]
    for w in rep["windows"]:
        start = datetime.fromtimestamp(w["start"])
        mix = max(w["by_model"].items(), key=lambda kv: kv[1]["usd"], default=(None, None))[0]
        lines.append(_row(f"{start:%a %d %b %H:%M}", w, "  ")
                     + (f"  {mix}" if mix else "") + ("  [" + ",".join(w["flags"]) + "]" if w["flags"] else ""))
    for title, key, fmt in (("by weekday (local)", "weekday", lambda k: DAYS[k]),
                            ("by hour of day (local)", "hour_local", lambda k: f"{k:02d}:00"),
                            ("by hour of day (UTC)", "hour_utc", lambda k: f"{k:02d}:00Z")):
        lines += ["", title + f"   ({sum(g['hours'] for g in rep[key])} hours)", head]
        lines += [_row(fmt(g["key"]), g) for g in rep[key]]
    return "\n".join(lines)
