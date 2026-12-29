"""data-usage: this host's data use on every network, and its quota, for the bar, the terminal and the report.

    data-usage bar                      Waybar JSON (GB today, verdict tooltip)
    data-usage today [--json]           today by category
    data-usage report [--days N|--cycle] [--network all|quota|NAME] [--json]
    data-usage threads [--today|--cycle] [--network all|quota|NAME] [--json]
    data-usage set reset-day N | quota GB | share PCT
    data-usage topup GB [--date YYYY-MM-DD]
    data-usage limits [--account .claude] [--limit five_hour|seven_day] [--days N] [--with-agents] [--json]
                                        Claude tokens per 1 % of a subscription limit, by window,
                                        weekday and hour of day
    data-usage refresh                  tokens, usage limits, T3 threads, report page, warnings
    data-usage routes [--json]          tailnet route per peer (no usage figures)

Usage data never reaches an agent: inside an agent session every command
that prints figures exits 3. Everything is computed here, on this host.
"""
import argparse
import html
import json
import os
import sys
import time
from datetime import date, datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import core  # noqa: E402
import views  # noqa: E402
from store import GB, Store  # noqa: E402
from userdb import UserDB, state_dir  # noqa: E402

REFUSAL = "data-usage: usage data is not shown to agents"
NO_ACCESS = ("No access to the usage history (/var/lib/data-usage). A deploy grants it; "
             "if it persists: doas systemd-tmpfiles --create")
DAY_NAMES = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]
SPARK = "▁▂▃▄▅▆▇█"
FIGURES = {"bar", "today", "report", "threads", "refresh", "limits"}


class Ctx:
    def __init__(self, env):
        self.env = env
        now = int(env.get("DATA_USAGE_NOW") or time.time())
        self.now = datetime.fromtimestamp(now)
        self.today = self.now.date()
        self.day_fraction = (self.now - datetime.combine(self.today, datetime.min.time())).seconds / 86400
        cfg = env.get("XDG_CONFIG_HOME") or str(Path(env.get("HOME", str(Path.home()))) / ".config")
        self.settings_path = Path(cfg) / "data-usage" / "settings.json"
        st = env.get("XDG_STATE_HOME") or str(Path(env.get("HOME", str(Path.home()))) / ".local" / "state")
        self.state = Path(st) / "data-usage"
        self.db_path = Path(env.get("DATA_USAGE_DB") or "/var/lib/data-usage/usage.sqlite")
        import socket
        self.host = env.get("DATA_USAGE_HOST") or socket.gethostname()
        self._store = self._udb = None
        self._daily = {}

    def no_access(self) -> bool:
        """The store's directory exists but this session can't enter it."""
        d = self.db_path.parent
        return d.exists() and not os.access(d, os.X_OK)

    @property
    def settings(self):
        return core.load_settings(self.settings_path)

    @property
    def store(self):
        if self._store is None:
            self._store = Store(self.db_path, readonly=True)
        return self._store

    @property
    def udb(self):
        if self._udb is None:
            self._udb = UserDB(self.state / "user.sqlite")
        return self._udb

    def close(self):
        for db in (self._store, self._udb):
            if db is not None:
                db.close()

    def daily(self, days=70, scope="quota"):
        if (days, scope) not in self._daily:  # the bar asks several times per run
            self._daily[days, scope] = self.store.daily_gb(self.today, days, scope)
        return self._daily[days, scope]

    def forecast(self):
        return core.forecast(self.daily(), self.today, self.day_fraction, self.settings)


# ---------------------------------------------------------------- bar

def _gb(x):
    return f"{x:.1f} GB" if x < 100 else f"{x:.0f} GB"


def tooltip(ctx: Ctx) -> tuple:
    f = ctx.forecast()
    lo, hi = views.bounds(ctx.today, ctx.today)
    # Decision 9A: the number is today on every network; the colour and the
    # verdict below stay about the quota.
    tx, rx = views.iface_split(ctx.store, lo, hi, "all")
    lines = [f"<b>Data today   {_gb((tx + rx) / GB)}</b>   every network ↑{tx / GB:.1f}  ↓{rx / GB:.1f}"]
    nets = ctx.store.networks(lo, hi)
    if any(not n["quota"] for n in nets):
        for n in nets:
            label = html.escape(n["label"][:12])
            lines.append(f"  {label:<12}{_gb((n['tx'] + n['rx']) / GB):>8}   {'quota' if n['quota'] else 'not quota'}")
    lines.append("")
    learning = " (learning your week)" if f.learning and f.verdict != "unset" else ""
    if f.verdict == "unset":
        lines += ["No quota cycle yet. Set the reset day:", "  data-usage set reset-day N"]
    elif f.verdict == "used_up":
        lines += [f"<b>Used up.</b> {ctx.host.capitalize()}'s share of {f.budget_gb:.0f} GB is spent.{learning}"]
    elif f.verdict == "over_pace":
        early = (f.cycle_end - f.runout).days
        lines += [f"<b>Over pace.</b> At this rate {ctx.host}'s share",
                  f"runs out <b>{f.runout:%a %-d %b}</b>, {early} days before the reset.{learning}"]
        if f.per_working_day_gb is not None:
            lines.append(f"To last: up to {f.per_working_day_gb:.1f} GB of quota a working day.")
    else:
        left = f.budget_gb - f.used_gb
        lines += [f"<b>Quota on track.</b> {left:.0f} GB left of {ctx.host}'s {f.budget_gb:.0f},{learning}"]
        if f.per_working_day_gb is not None:
            lines.append(f"about {f.per_working_day_gb:.0f} GB a working day until the reset.")
    if f.verdict != "unset":
        pct = min(f.used_gb / f.budget_gb, 1.0) if f.budget_gb else 0
        filled = round(pct * 22)
        lines += ["", f"Cycle  {f.used_gb:.0f} / {f.budget_gb:.0f} GB  {'━' * filled}{'─' * (22 - filled)} {pct * 100:.0f}%"]
    daily = ctx.daily(14, "all")
    vals = [daily.get(ctx.today - timedelta(days=13 - i), 0.0) for i in range(14)]
    top = max(vals) or 1
    spark = "".join(SPARK[min(7, int(v / top * 7.999))] for v in vals)
    quiet = sorted(set(range(7)) - core.working_weekdays(core.weekday_profile(ctx.daily(70, "all"), ctx.today)))
    quiet_s = f"  {'–'.join(DAY_NAMES[d] for d in quiet)} quiet" if 0 < len(quiet) <= 3 else ""
    if quiet == [4, 5]:
        quiet_s = "  Fri–Sat quiet"
    lines.append(f"14 days {spark}{quiet_s}")

    cats = views.by_category(ctx.store, lo, hi, "all")
    ths = views.threads(ctx.store, ctx.udb, lo, hi, ctx.today, ctx.today, "all")
    notes = {
        "agents": f"{html.escape(ths[0]['title'][:28])} {ths[0]['gb']:.1f}" if ths else "",
        "ci": f"{views.ci_jobs(ctx.store, lo, hi, 'all')} jobs",
        "nix": "",
        "media": "",
        "desktop": f"{cats['untraced'] / GB:.1f} not traced" if cats["untraced"] else "",
    }
    lines += ["", "Today"]
    for c in views.CATEGORIES:
        n = cats[c] + (cats["untraced"] if c == "desktop" else 0)
        lines.append(f"  {views.CATEGORY_LABEL[c]:<12}{_gb(n / GB):>8}   {notes[c]}".rstrip())
    lines += ["", "Click: report · right-click: today by thread"]
    return f.verdict, "\n".join(lines), (tx + rx) / GB


def cmd_bar(ctx, args):
    if ctx.no_access():
        print(json.dumps({"text": "?", "tooltip": NO_ACCESS, "class": ["noaccess"], "alt": "noaccess"}))
        return 0
    try:
        verdict, tip, today = tooltip(ctx)
    except Exception as e:  # noqa: BLE001 - the bar must always get JSON
        print(json.dumps({"text": "?", "tooltip": f"data-usage: {html.escape(str(e))}", "class": ["error"], "alt": "error"}))
        return 0
    print(json.dumps({"text": core.fmt_gb(today), "tooltip": tip, "class": [verdict], "alt": verdict}, ensure_ascii=False))
    return 0


# ---------------------------------------------------------------- text views

def cmd_today(ctx, args):
    lo, hi = views.bounds(ctx.today, ctx.today)
    tx, rx = views.iface_split(ctx.store, lo, hi, "all")
    qtx, qrx = views.iface_split(ctx.store, lo, hi, "quota")
    cats = views.by_category(ctx.store, lo, hi, "all")
    f = ctx.forecast()
    data = {"date": ctx.today.isoformat(), "today_gb": (tx + rx) / GB, "up_gb": tx / GB, "down_gb": rx / GB,
            "quota_gb": (qtx + qrx) / GB,
            "networks": {n["label"]: (n["tx"] + n["rx"]) / GB for n in ctx.store.networks(lo, hi)},
            "categories": {k: v / GB for k, v in cats.items()}, "tailnet_gb": views.tailnet_bytes(ctx.store, lo, hi) / GB,
            "verdict": f.verdict, "cycle_used_gb": f.used_gb, "budget_gb": f.budget_gb,
            "runout": f.runout.isoformat() if f.runout else None, "per_working_day_gb": f.per_working_day_gb}
    if args.json:
        print(json.dumps(data, indent=2))
        return 0
    print(f"{ctx.today}  {data['today_gb']:.2f} GB every network (↑{data['up_gb']:.2f} ↓{data['down_gb']:.2f})  "
          f"quota {data['quota_gb']:.2f} GB, {f.verdict.replace('_', ' ')}")
    for k, v in data["networks"].items():
        print(f"  {k:<16}{v:8.2f} GB")
    print("by what used it:")
    for k, v in data["categories"].items():
        print(f"  {views.CATEGORY_LABEL[k]:<12}{v:8.2f} GB")
    print(f"  tailnet     {data['tailnet_gb']:8.2f} GB (not quota)")
    return 0


def _period(ctx, args):
    if getattr(args, "today", False):
        return ctx.today, ctx.today
    s = ctx.settings
    if getattr(args, "cycle", False) and s.reset_day:
        return core.cycle_bounds(ctx.today, s.reset_day)[0], ctx.today
    return ctx.today - timedelta(days=(getattr(args, "days", None) or 14) - 1), ctx.today


def _scope(args):
    n = getattr(args, "network", None) or "all"
    return n if n in ("all", "quota") else f"net:{n}"


def cmd_threads(ctx, args):
    start, end = _period(ctx, args)
    lo, hi = views.bounds(start, end)
    rows = views.threads(ctx.store, ctx.udb, lo, hi, start, end, _scope(args))
    if args.json:
        print(json.dumps(rows, indent=2))
        return 0
    print(f"threads {start} … {end}, {views.scope_label(_scope(args))}")
    print(f"{'thread':<44}{'GB':>10}{'tokens':>10}")
    for t in rows:
        print(f"{t['title'][:43]:<44}{t['gb']:>7.2f} GB{t['tokens'] / 1e6:>8.1f} M")
        for c in t["children"]:
            print(f"  {c['title'][:41]:<42}{c['gb']:>7.2f} GB{c['tokens'] / 1e6:>8.1f} M")
    return 0


def cmd_report(ctx, args):
    start, end = _period(ctx, args)
    days = views.per_day_categories(ctx.store, start, end, _scope(args))
    if args.json:
        print(json.dumps([{"date": d.isoformat(), **{k: v / GB for k, v in c.items()}} for d, c in days], indent=2))
        return 0
    f = ctx.forecast()
    print(f"{ctx.host} · {f.verdict.replace('_', ' ')} · {f.used_gb:.1f} / {f.budget_gb or 0:.0f} GB"
          + (f" · runs out {f.runout:%a %-d %b}" if f.runout else ""))
    print(f"{'day':<12}{'total':>7}" + "".join(f"{views.CATEGORY_LABEL[c]:>12}" for c in (*views.CATEGORIES, "untraced")))
    for d, c in days:
        print(f"{d:%a %d %b}  {sum(c.values()) / GB:>6.1f}" + "".join(f"{c[k] / GB:>12.1f}" for k in (*views.CATEGORIES, "untraced")))
    return 0


def cmd_limits(ctx, args):
    import limits
    home = Path(ctx.env.get("HOME", str(Path.home())))
    since = int(ctx.now.timestamp()) - args.days * 86400
    samples = ctx.udb.db.execute(
        "SELECT ts, utilization, resets_at FROM limit_samples WHERE account = ? AND kind = ? AND ts >= ?",
        (args.account, args.limit, since)).fetchall()
    sources = [(ctx.udb.db, "tokens_hourly", str(home / args.account))]
    if args.with_agents and ctx.db_path.exists():
        sources.append((ctx.store.db, "tokens_root_hourly", "%"))
    rep = limits.report(samples, limits.hourly_tokens(sources), limits.LENGTH[args.limit])
    if args.json:
        print(json.dumps(rep, indent=2))
        return 0
    if not samples:
        print(f"data-usage: no {args.limit} samples for {args.account} yet: `data-usage refresh` takes them "
              "every 5 minutes while Claude Code is logged in there", file=sys.stderr)
        return 0
    print(limits.text(rep, args.limit))
    return 0


# ---------------------------------------------------------------- settings

def cmd_set(ctx, args):
    s = ctx.settings
    try:
        if args.key == "reset-day":
            v = int(args.value)
            if not 1 <= v <= 31:
                raise ValueError
            s.reset_day = v
        elif args.key == "quota":
            v = float(args.value)
            if not 0 < v < float("inf"):  # also rejects nan
                raise ValueError
            s.quota_gb = v
        elif args.key == "share":
            v = float(args.value)
            if not 0 < v <= 100:
                raise ValueError
            s.share_pct = v
    except ValueError:
        print(f"data-usage: bad value for {args.key}: {args.value}", file=sys.stderr)
        return 2
    core.save_settings(ctx.settings_path, s)
    return 0


def cmd_topup(ctx, args):
    s = ctx.settings
    try:
        d = date.fromisoformat(args.date) if args.date else ctx.today
        s.topups.append((d, float(args.gb)))
    except ValueError:
        print("data-usage: topup GB [--date YYYY-MM-DD]", file=sys.stderr)
        return 2
    core.save_settings(ctx.settings_path, s)
    return 0


# ---------------------------------------------------------------- main

def parser():
    ap = argparse.ArgumentParser(prog="data-usage", description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("bar")
    p = sub.add_parser("today")
    p.add_argument("--json", action="store_true")
    for name in ("report", "threads"):
        p = sub.add_parser(name)
        g = p.add_mutually_exclusive_group()
        g.add_argument("--today", action="store_true")
        g.add_argument("--cycle", action="store_true")
        g.add_argument("--days", type=int)
        p.add_argument("--json", action="store_true")
        p.add_argument("--network", metavar="all|quota|NAME", help="every network (default), the quota, or one connection")
    p = sub.add_parser("set")
    p.add_argument("key", choices=["reset-day", "quota", "share"])
    p.add_argument("value")
    p = sub.add_parser("topup")
    p.add_argument("gb")
    p.add_argument("--date")
    p = sub.add_parser("limits")
    p.add_argument("--account", default=".claude", help="Claude config dir under $HOME whose login is sampled")
    p.add_argument("--limit", choices=["five_hour", "seven_day"], default="five_hour")
    p.add_argument("--days", type=int, default=28)
    p.add_argument("--with-agents", action="store_true",
                   help="also count isolation agents' tokens (only if they log in to the same account)")
    p.add_argument("--json", action="store_true")
    sub.add_parser("refresh")
    p = sub.add_parser("routes")
    p.add_argument("--json", action="store_true")
    return ap


COMMANDS = {"bar": cmd_bar, "today": cmd_today, "report": cmd_report, "threads": cmd_threads,
            "set": cmd_set, "topup": cmd_topup, "limits": cmd_limits}


def main(argv=None, env=None) -> int:
    env = dict(os.environ if env is None else env)
    args = parser().parse_args(argv)
    if args.cmd in FIGURES and core.in_agent_session(env):
        print(REFUSAL, file=sys.stderr)
        return 3
    if args.cmd == "routes":
        import routes
        return routes.cli(args)
    ctx = Ctx(env)
    try:
        if args.cmd == "refresh":
            if ctx.no_access():
                print(f"data-usage: {NO_ACCESS}", file=sys.stderr)
                return 4
            import report
            return report.refresh(ctx)
        return COMMANDS[args.cmd](ctx, args)
    finally:
        ctx.close()


if __name__ == "__main__":
    sys.exit(main())
