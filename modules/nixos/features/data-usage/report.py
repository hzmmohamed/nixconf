"""`data-usage refresh`: tokens, T3 thread metadata, the report page, warnings.

The page is static (decision 3A/4A in design/data-usage): data embedded as
JSON, charts drawn by inline script, colours from the desktop palette files
`data-usage.json` the theme module renders per mode. No server, no CDN.
"""
import json
import os
import subprocess
import sys
from datetime import date, datetime, timedelta
from pathlib import Path

import core
import userdb
import views
from store import GB

SERIES = ["agents", "ci", "nix", "desktop", "untraced"]
SERIES_LABEL = {"agents": "Agents", "ci": "CI and containers", "nix": "Nix", "desktop": "Desktop apps",
                "untraced": "Not traced"}
PALETTE_KEYS = ["surface", "surfaceLow", "fg", "fgMuted", "fgFaint", "hairline", "hairlineSoft", "accent",
                "warning", "error", "success", "series1", "series2", "series3", "series4", "seriesOther"]
TEMPLATE = Path(__file__).resolve().parent / "report.html.tmpl"
PERIOD_DAYS = 30  # what the non-quota views look back over
TYPICAL_DAYS = 60  # what "a typical thread" is learned from
LEVEL_TEXT = {
    "over_pace": "Data: over pace",
    "80": "Data: 80% of {host}'s share used",
    "95": "Data: 95% of {host}'s share used",
}


# ---------------------------------------------------------------- data

def build_report_data(store, udb, today: date, day_fraction: float, s: core.Settings, host: str = "") -> dict:
    daily = store.daily_quota_gb(today, 70)
    f = core.forecast(daily, today, day_fraction, s)
    lo, hi = views.bounds(today, today)
    tx, rx = views.iface_split(store, lo, hi)
    prof = core.weekday_profile(daily, today)

    if f.cycle_start:
        start, end = f.cycle_start, f.cycle_end
    else:
        start, end = today - timedelta(days=13), today + timedelta(days=1)
    plo, phi = views.bounds(start, today)

    actual, cum, d = [], 0.0, start
    while d <= today:
        cum += daily.get(d, 0.0)
        actual.append({"date": d.isoformat(), "gb": round(cum, 3)})
        d += timedelta(days=1)
    projected = []
    if f.budget_gb is not None:
        fill = [v for v in prof.values() if v is not None]
        avg = sum(fill) / len(fill) if fill else 0
        c, d = cum + (prof[today.weekday()] or avg) * (1 - day_fraction), today
        projected.append({"date": today.isoformat(), "gb": round(cum, 3)})
        while d < end - timedelta(days=1) and c < f.budget_gb * 1.05:
            d += timedelta(days=1)
            c += prof[d.weekday()] if prof[d.weekday()] is not None else avg
            projected.append({"date": d.isoformat(), "gb": round(min(c, f.budget_gb * 1.05), 3)})

    tokens = udb.db.execute("SELECT coalesce(sum(input + cache_read + cache_write + output), 0) FROM tokens "
                            "WHERE day >= ? AND day <= ?", (start.isoformat(), today.isoformat())).fetchone()[0]
    l30, h30 = views.bounds(today - timedelta(days=PERIOD_DAYS - 1), today)
    networks = [{"scope": n["scope"], "label": n["label"], "quota": n["quota"], "gb": (n["tx"] + n["rx"]) / GB,
                 "up_gb": n["tx"] / GB} for n in store.networks(l30, h30)]
    # Decision 10A: every view of the page exists per network; the page
    # switches between them. The quota keeps its cycle; the rest look back 30 days.
    scopes = ["all", "quota"] + [n["scope"] for n in networks if not n["quota"]]
    out_views = {}
    for sc in scopes:
        period = (start, today) if sc == "quota" else (today - timedelta(days=PERIOD_DAYS - 1), today)
        out_views[sc] = scope_view(store, udb, today, sc, period, daily if sc == "quota" else None)
    l60, h60 = views.bounds(today - timedelta(days=TYPICAL_DAYS - 1), today)
    typical = views.typical_cost(views.threads(store, udb, l60, h60, today - timedelta(days=TYPICAL_DAYS - 1), today, "all"))
    return {
        "generated": datetime.now().strftime("%H:%M"),
        "host": host or __import__("socket").gethostname(),
        "today": today.isoformat(),
        "tiles": {
            "today_gb": (tx + rx) / GB, "up_gb": tx / GB, "down_gb": rx / GB,
            "usual_gb": prof[today.weekday()], "weekday": today.strftime("%A"),
            "cycle_gb": f.used_gb, "budget_gb": f.budget_gb, "verdict": f.verdict,
            "runout": f.runout.isoformat() if f.runout else None,
            "days_early": (f.cycle_end - f.runout).days if f.runout and f.cycle_end else None,
            "per_working_day_gb": f.per_working_day_gb, "learning": f.learning, "tokens": tokens,
        },
        "burnup": {"start": start.isoformat(), "end": end.isoformat(), "budget_gb": f.budget_gb,
                   "actual": actual, "forecast": projected},
        "series": [{"key": k, "label": SERIES_LABEL[k]} for k in SERIES],
        "scopes": [{"key": sc, "label": views.scope_label(sc)} for sc in scopes],
        "views": out_views,
        "networks": networks,
        "typical": {**typical, "days": TYPICAL_DAYS},
        "tailnet": [{"peer": k, "gb": v / GB} for k, v in views.tailnet_by_peer(store, plo, phi).items()],
    }


def scope_view(store, udb, today: date, scope: str, period, daily=None) -> dict:
    """One network's (or every network's) days, programs, threads and tiles."""
    start, end = period
    plo, phi = views.bounds(start, end)
    daily = daily if daily is not None else store.daily_gb(today, 70, scope)
    backfilled = store.backfill_days()
    days = []
    for d, cats in views.per_day_categories(store, today - timedelta(days=13), today, scope):
        gb = {k: round(cats[k] / GB, 3) for k in SERIES}
        before = sum(gb.values()) == 0 and d in daily and d in backfilled  # before tracking: vnstat's total only
        if before:
            gb["untraced"] = round(daily[d], 3)
        days.append({"date": d.isoformat(), "gb": gb, "before_tracking": before})
    lo, hi = views.bounds(today, today)
    tx, rx = store.split(lo, hi, scope)
    ptx, prx = store.split(plo, phi, scope)
    cat = views.by_category(store, plo, phi, scope)
    total = sum(cat.values())
    return {
        "period": {"start": start.isoformat(), "end": end.isoformat(), "days": (end - start).days + 1},
        "today_gb": (tx + rx) / GB, "up_gb": tx / GB, "down_gb": rx / GB,
        "period_gb": (ptx + prx) / GB,
        "usual_gb": core.weekday_profile(daily, today)[today.weekday()],
        "days": days,
        "programs": [{**p, "gb": (p["tx"] + p["rx"]) / GB} for p in views.programs(store, plo, phi, scope=scope)],
        "threads": views.threads(store, udb, plo, phi, start, end, scope),
        "counted_pct": round(100 * (1 - cat["untraced"] / total)) if total else None,
    }


# ---------------------------------------------------------------- page

def _palette_css(light, dark) -> str:
    def block(p):
        return "".join(f"--{k}:{p[k]};" for k in PALETTE_KEYS if k in p)
    if not light or not dark:
        return ":root{--surface:Canvas;--surfaceLow:Canvas;--fg:CanvasText;--fgMuted:GrayText;--fgFaint:GrayText;" \
               "--hairline:GrayText;--hairlineSoft:GrayText;--accent:LinkText;--warning:CanvasText;--error:CanvasText;" \
               "--success:CanvasText;--series1:LinkText;--series2:VisitedText;--series3:CanvasText;" \
               "--series4:GrayText;--seriesOther:GrayText}"
    return (f":root{{{block(light)}}}@media (prefers-color-scheme: dark){{:root{{{block(dark)}}}}}")


def render_report(data: dict, light, dark) -> str:
    page = TEMPLATE.read_text()
    blob = json.dumps(data).replace("<", "\\u003c")  # no </script>, no <!-- inside the script
    css = "/*palette:start*/" + _palette_css(light, dark) + "/*palette:end*/"
    if "prefers-color-scheme: dark" not in css:
        css += "@media (prefers-color-scheme: dark){}"
    return page.replace("/*__PALETTE__*/", css).replace("__DATA__", blob)


def load_palette(mode: str):
    base = os.environ.get("XDG_STATE_HOME") or str(Path.home() / ".local" / "state")
    try:
        return json.loads((Path(base) / "theme" / mode / "data-usage.json").read_text())
    except (OSError, ValueError):
        return None


# ---------------------------------------------------------------- warnings

def notify_level(f: core.Forecast, used_pct: float):
    """The highest warning that applies now: 95, 80, over_pace, or None."""
    if f.verdict == "unset":
        return None
    if used_pct >= 95 or f.verdict == "used_up":
        return "95"
    if used_pct >= 80:
        return "80"
    if f.verdict == "over_pace":
        return "over_pace"
    return None


ORDER = ["over_pace", "80", "95"]


def maybe_notify(db: userdb.UserDB, cycle_start: date, level, body: str, send):
    """Send `level` once per cycle; lower levels count as sent with it."""
    if not level:
        return
    key = cycle_start.isoformat()
    done = {r[0] for r in db.db.execute("SELECT level FROM notified WHERE cycle_start = ?", (key,))}
    if level in done:
        return
    if not send(level, body):
        return  # not shown: try again on the next refresh
    for lv in ORDER[: ORDER.index(level) + 1]:
        db.db.execute("INSERT OR IGNORE INTO notified (cycle_start, level) VALUES (?, ?)", (key, lv))
    db.db.commit()


def notify_send(report_path: Path, host: str):
    def send(level, body) -> bool:
        """Shown in a transient user unit: the refresh oneshot's cgroup would
        be killed when it exits, taking notify-send (and its actions) along."""
        url = report_path.as_uri()
        script = ('a=$(notify-send -a "Data usage" -i network-transmit-receive '
                  '-h string:x-canonical-private-synchronous:data-usage '
                  '-A open="Open report" -A threads="Today by thread" "$1" "$2"); '
                  'case "$a" in open) xdg-open "$3" ;; threads) xdg-open "$3#threads" ;; esac')
        try:
            p = subprocess.run(["systemd-run", "--user", "--collect", "--quiet", "--unit", f"data-usage-notify-{level}",
                                "--", "sh", "-c", script, "notify", LEVEL_TEXT[level].format(host=host), body, url],
                               capture_output=True, timeout=10)
            return p.returncode == 0
        except (OSError, subprocess.TimeoutExpired):
            return False
    return send


def warning_body(f: core.Forecast, today_gb: float, top: str, host: str) -> str:
    if f.runout and f.verdict == "over_pace":
        s = (f"At this rate {host}'s share runs out {f.runout:%a %-d %b}, "
             f"{(f.cycle_end - f.runout).days} days before the reset.")
    else:
        s = f"{f.used_gb:.0f} of {f.budget_gb:.0f} GB used this cycle."
    return s + f" Today {today_gb:.1f} GB" + (f"; {top}." if top else ".")


# ---------------------------------------------------------------- refresh

def refresh(ctx) -> int:
    udb = ctx.udb
    userdb.scan_transcripts(udb, userdb.claude_roots())
    if not ctx.db_path.exists():
        print("data-usage: no data yet (is data-usage-collector running?)", file=sys.stderr)
        return 0
    # Titles for the threads the collector saw in the last 30 days; those
    # with traffic today are re-read (renames) at most hourly.
    since = int(ctx.now.timestamp()) - 30 * 86400
    seen = [r[0] for r in ctx.store.db.execute(
        "SELECT DISTINCT thread_id FROM consumers WHERE kind = 'thread' AND thread_id IS NOT NULL AND first_seen >= ?",
        (since,))]
    lo, hi = views.bounds(ctx.today, ctx.today)
    active = [r[0] for r in ctx.store.db.execute(
        "SELECT DISTINCT c.thread_id FROM traffic t JOIN consumers c ON c.id = t.consumer "
        "WHERE c.thread_id IS NOT NULL AND t.ts >= ? AND t.ts < ?", (lo, hi))]
    userdb.sync_threads(udb, seen, refresh=active)
    s = ctx.settings
    data = build_report_data(ctx.store, udb, ctx.today, ctx.day_fraction, s, ctx.host)
    out = ctx.state / "report.html"
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)  # never world-readable, even briefly
    with os.fdopen(fd, "w") as f:
        f.write(render_report(data, load_palette("light"), load_palette("dark")))
    tmp.replace(out)

    f = ctx.forecast()
    if f.budget_gb:
        lo, hi = views.bounds(ctx.today, ctx.today)
        cats = views.by_category(ctx.store, lo, hi)
        big = max(views.CATEGORIES, key=lambda c: cats[c])
        top = f"{views.CATEGORY_LABEL[big]} used {cats[big] / GB:.1f} of it" if cats[big] else ""
        level = notify_level(f, 100 * f.used_gb / f.budget_gb)
        maybe_notify(udb, f.cycle_start, level, warning_body(f, data["tiles"]["today_gb"], top, ctx.host),
                     notify_send(out, ctx.host))
    return 0
