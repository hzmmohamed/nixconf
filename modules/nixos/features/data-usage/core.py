"""data-usage core: private settings, quota cycle, forecast, address classes.

Pure functions, stdlib only; shared by the root collector and the user CLI.
Nothing here talks to a model: the verdict is arithmetic on butternut.
"""
import calendar
import ipaddress
import json
import os
from dataclasses import dataclass, field
from datetime import date, timedelta
from pathlib import Path
from typing import Mapping, Optional

AGENT_ENV = ("T3CODE_THREAD_ID", "CLAUDECODE", "AGENT_DEVSHELL")
PROFILE_WEEKS = 8
MIN_SAMPLES = 2
WORKING_SHARE = 0.25  # a weekday is a working day at >= 25% of the busiest one

_LOCAL_NETS = [ipaddress.ip_network(n) for n in (
    "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16",
    "224.0.0.0/4", "255.255.255.255/32", "0.0.0.0/8",
    "::1/128", "::/128", "fe80::/10", "ff00::/8",
)]
_TAILNET_NETS = [ipaddress.ip_network(n) for n in ("100.64.0.0/10", "fd7a:115c:a1e0::/48")]
_ULA = ipaddress.ip_network("fc00::/7")


# ---------------------------------------------------------------- settings

@dataclass
class Settings:
    reset_day: Optional[int] = None
    quota_gb: float = 200
    share_pct: float = 60
    topups: list = field(default_factory=list)  # [(date, gb)]


def settings_path() -> Path:
    base = os.environ.get("XDG_CONFIG_HOME") or str(Path.home() / ".config")
    return Path(base) / "data-usage" / "settings.json"


def load_settings(path: Path) -> Settings:
    try:
        raw = json.loads(Path(path).read_text())
        rd = raw.get("reset_day")
        return Settings(
            reset_day=int(rd) if rd is not None and 1 <= int(rd) <= 31 else None,
            quota_gb=float(raw.get("quota_gb", 200)),
            share_pct=float(raw.get("share_pct", 60)),
            topups=[(date.fromisoformat(t["date"]), float(t["gb"])) for t in raw.get("topups", [])],
        )
    except (OSError, ValueError, TypeError, KeyError, AttributeError):
        return Settings()


def save_settings(path: Path, s: Settings) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    data = {
        "reset_day": s.reset_day,
        "quota_gb": s.quota_gb,
        "share_pct": s.share_pct,
        "topups": [{"date": d.isoformat(), "gb": gb} for d, gb in s.topups],
    }
    tmp = path.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(json.dumps(data, indent=2) + "\n")
    tmp.replace(path)


# ---------------------------------------------------------------- cycle

def _reset_in(year: int, month: int, reset_day: int) -> date:
    return date(year, month, min(reset_day, calendar.monthrange(year, month)[1]))


def _add_month(year: int, month: int, n: int):
    m = year * 12 + (month - 1) + n
    return m // 12, m % 12 + 1


def cycle_bounds(today: date, reset_day: int):
    """(start inclusive, next reset exclusive). A reset day past the month's
    end falls on its last day."""
    this = _reset_in(today.year, today.month, reset_day)
    if today >= this:
        y, m = _add_month(today.year, today.month, 1)
        return this, _reset_in(y, m, reset_day)
    y, m = _add_month(today.year, today.month, -1)
    return _reset_in(y, m, reset_day), this


def budget_gb(s: Settings, start: date, end: date) -> float:
    share = s.share_pct / 100
    return s.quota_gb * share + sum(gb * share for d, gb in s.topups if start <= d < end)


# ---------------------------------------------------------------- forecast

def weekday_profile(daily: Mapping[date, float], today: date, weeks: int = PROFILE_WEEKS):
    """Mean GB per weekday (Mon=0) over the `weeks` before today; None with
    fewer than MIN_SAMPLES days."""
    samples = {wd: [] for wd in range(7)}
    for d, gb in daily.items():
        if today - timedelta(days=weeks * 7) <= d < today:
            samples[d.weekday()].append(gb)
    return {wd: (sum(v) / len(v) if len(v) >= MIN_SAMPLES else None) for wd, v in samples.items()}


def working_weekdays(profile) -> set:
    known = {wd: v for wd, v in profile.items() if v is not None}
    if not known or max(known.values()) <= 0:
        return set(range(7))
    top = max(known.values())
    return {wd for wd, v in known.items() if v >= WORKING_SHARE * top}


@dataclass
class Forecast:
    verdict: str  # unset | on_track | over_pace | used_up
    used_gb: float
    budget_gb: Optional[float]
    runout: Optional[date]
    per_working_day_gb: Optional[float]
    learning: bool
    cycle_start: Optional[date] = None
    cycle_end: Optional[date] = None
    today_gb: float = 0.0


def forecast(daily: Mapping[date, float], today: date, day_fraction: float, s: Settings) -> Forecast:
    used_today = daily.get(today, 0.0)
    if s.reset_day is None:
        return Forecast("unset", used_today, None, None, None, True, today_gb=used_today)
    start, end = cycle_bounds(today, s.reset_day)
    budget = budget_gb(s, start, end)
    used = sum(gb for d, gb in daily.items() if start <= d <= today)

    profile = weekday_profile(daily, today)
    known = [v for v in profile.values() if v is not None]
    learning = len(known) < 7
    if known:
        fallback = sum(known) / len(known)
    else:  # no history at all: today's pace
        fallback = used_today / max(day_fraction, 0.05)

    def expected(d: date) -> float:
        v = profile[d.weekday()]
        return fallback if v is None else v

    frac = min(max(day_fraction, 0.0), 1.0)
    rest_today = expected(today) * (1 - frac)  # the rest of today, at the usual rate

    days = [today + timedelta(days=i) for i in range(1, (end - today).days)]
    work = working_weekdays({wd: (v if v is not None else fallback) for wd, v in profile.items()})
    quiet = sum(expected(d) for d in days if d.weekday() not in work)
    n_work = sum(1 for d in days if d.weekday() in work)
    per = max(budget - used - quiet, 0.0) / n_work if n_work else None

    base = dict(used_gb=used, budget_gb=budget, per_working_day_gb=per, learning=learning,
                cycle_start=start, cycle_end=end, today_gb=used_today)
    if used >= budget:
        return Forecast("used_up", runout=today, **base)
    cum = used + rest_today
    runout = today if cum >= budget else None
    for d in days:
        if runout:
            break
        cum += expected(d)
        if cum >= budget:
            runout = d
    return Forecast("over_pace" if runout else "on_track", runout=runout, **base)


# ---------------------------------------------------------------- misc

def classify(addr: str) -> str:
    """local (not quota: loopback, private, link-local, multicast, ULA),
    tailnet (100.64/10, Tailscale ULA), or public."""
    try:
        ip = ipaddress.ip_address(addr.split("%")[0])
    except ValueError:
        return "local"
    if getattr(ip, "ipv4_mapped", None):
        ip = ip.ipv4_mapped
    if any(ip in n for n in _TAILNET_NETS):
        return "tailnet"
    if any(ip in n for n in _LOCAL_NETS) or (ip.version == 6 and ip in _ULA):
        return "local"
    return "public"


def in_agent_session(env: Mapping[str, str]) -> bool:
    return any(env.get(k) for k in AGENT_ENV)


def fmt_gb(gb: float) -> str:
    return f"{gb:.0f}G" if gb >= 10 else f"{gb:.1f}G"
