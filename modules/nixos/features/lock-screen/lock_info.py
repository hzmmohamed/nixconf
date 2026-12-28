#!/usr/bin/env python3
"""lock-info: what the lock screen's plates show (hyprlock labels, Pango markup).

  lock-info snapshot      at lock time (lock-screen): record the lock time and
                          the baselines the ledger compares against
  lock-info ledger K=V..  the ledger plate: since the lock, things waiting for
                          you first, then newest first; refreshes the state
  lock-info corner K=V..  the corner plate: battery, phone, now playing

K=V are the palette colours of the current mode (hex without '#', since the
hyprlock config treats '#' as a comment): fg, muted, faint, warning.

Every source is optional: a missing file, command or daemon shows nothing.
Sources (all reused from the desktop, nothing re-derived):
  agents  $AGENT_STATUS_DIR (default $XDG_RUNTIME_DIR/agent-status): one file
          per session, line 1 working|input|done, line 2 the project; the
          files agent-status (waybar) reads; the mtime is the state change
  mail    $LOCK_INFO_MAIL_CMD: mail-unread-status (tooltip "account: n")
  builds  $LOCK_INFO_BUILD_CMD: nix-build-status (class build, text = count)
  sync    $LOCK_INFO_SYNC_CMD: sync-status (class syncing, "Syncing: N item(s)")
  trusted $TRUSTED_NETWORKS_DIR (default /run/trusted-networks): names
          (projects, mail accounts) only while it holds a file
  battery $POWER_SUPPLY_DIR (default /sys/class/power_supply), BAT*
  phone   $LOCK_INFO_BUSCTL (busctl): kdeconnectd over the session bus
  music   $LOCK_INFO_PLAYERCTL (playerctl)
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import time
from html import escape
from pathlib import Path

LEDGER_ROWS = 6  # rows between the header and the footer
LINE_PX = 20  # every line, so the label's height matches the fixed plate
CORNER_CHARS = 35  # monospace columns in the 280 px corner plate
LEDGER_CHARS = 52  # text column of the ledger before it is cut with "…"
NBSP = "\u00a0"  # padding hyprlock's trim and Pango keep

GLYPH = {
    "warn": "\U000f0026",  # 󰀦
    "check": "\U000f012c",  # 󰄬
    "mail": "\U000f01ee",  # 󰇮
    "down": "\U000f01da",  # 󰇚
    "agent": "\U000f06a9",  # 󰚩
    "bat": "\U000f0079",  # 󰁹
    "phone": "\U000f011c",  # 󰄜
    "music": "\U000f0388",  # 󰎈
}


# ---------- environment ----------


def runtime_dir() -> Path:
    return Path(os.environ.get("XDG_RUNTIME_DIR") or f"/run/user/{os.getuid()}")


def state_path() -> Path:
    return Path(os.environ.get("LOCK_INFO_STATE") or runtime_dir() / "lock-screen" / "state.json")


def run(cmd_env: str, *args: str, default: str | None = None) -> str | None:
    """Output of the command named by $cmd_env (None when unset or failing)."""
    cmd = os.environ.get(cmd_env, default)
    if not cmd:
        return None
    try:
        out = subprocess.run([cmd, *args], capture_output=True, text=True, timeout=3, check=True)
    except (OSError, subprocess.SubprocessError):
        return None
    return out.stdout


def run_json(cmd_env: str, *args: str) -> dict:
    out = run(cmd_env, *args)
    try:
        value = json.loads(out) if out else {}
    except json.JSONDecodeError:
        return {}
    return value if isinstance(value, dict) else {}


# ---------- sources ----------


def read_agents(directory: Path | None = None) -> list[dict]:
    """Agent sessions: [{state, project, t}]; unreadable files are skipped."""
    d = directory or Path(os.environ.get("AGENT_STATUS_DIR") or runtime_dir() / "agent-status")
    sessions = []
    try:
        entries = list(d.iterdir())
    except OSError:
        return []
    for f in entries:
        if f.name.endswith((".tmp", ".start")) or not f.is_file():
            continue
        try:
            lines = f.read_text(errors="replace").splitlines()
            mtime = f.stat().st_mtime
        except OSError:
            continue
        state = lines[0].strip() if lines else ""
        if state not in ("working", "input", "done"):
            continue
        project = lines[1].strip() if len(lines) > 1 and lines[1].strip() else ""
        sessions.append({"state": state, "project": project, "t": mtime})
    return sessions


def parse_mail(status: dict) -> dict[str, int]:
    """mail-unread-status's tooltip ("account: n" per line) as {account: n}."""
    counts = {}
    for line in str(status.get("tooltip", "")).splitlines():
        m = re.fullmatch(r"(.+): (\d+)", line.strip())
        if m:
            counts[m.group(1)] = int(m.group(2))
    return counts


def parse_builds(status: dict) -> int:
    text = str(status.get("text", ""))
    return int(text) if status.get("class") == "build" and text.isdigit() else 0


def parse_sync(status: dict) -> int | None:
    """Items still to sync, 0 when idle, None when Syncthing is unknown."""
    cls = status.get("class")
    if cls == "syncing":
        m = re.search(r"(\d+) item", str(status.get("tooltip", "")))
        return int(m.group(1)) if m else 1
    if cls == "idle":
        return 0
    return None


def trusted(directory: Path | None = None) -> bool:
    d = directory or Path(os.environ.get("TRUSTED_NETWORKS_DIR") or "/run/trusted-networks")
    try:
        return any(p.is_file() for p in d.iterdir())
    except OSError:
        return False


def read_sources() -> dict:
    return {
        "agents": read_agents(),
        "mail": parse_mail(run_json("LOCK_INFO_MAIL_CMD")),
        "builds": parse_builds(run_json("LOCK_INFO_BUILD_CMD")),
        "sync": parse_sync(run_json("LOCK_INFO_SYNC_CMD")),
    }


# ---------- state: baselines at the lock, events since ----------


def new_state(now: float, src: dict) -> dict:
    return {
        "locked_at": now,
        "mail_base": dict(src["mail"]),
        "mail_t": None,
        "builds_prev": src["builds"],
        "builds_since": now if src["builds"] else None,
        "builds_done": 0,
        "builds_t": None,
        "builds_took": None,
        "sync_prev": src["sync"] or 0,
        "sync_peak": src["sync"] or 0,
        "sync_done": 0,
        "sync_t": None,
    }


def advance(state: dict, now: float, src: dict) -> dict:
    """One refresh: fold the current readings into the events since the lock."""
    s = dict(state)

    # Mail: new = above the lowest count seen since the lock (mail read on the
    # phone lowers the baseline, so later mail still counts).
    base = dict(s.get("mail_base") or {})
    before = mail_new(s)
    for acct, n in src["mail"].items():
        base[acct] = min(base.get(acct, n), n)
    s["mail_base"] = base
    s["mail_now"] = dict(src["mail"])
    if mail_new(s) > before:
        s["mail_t"] = now

    # Builds: a drop in the running count = builds finished.
    prev, cur = s.get("builds_prev") or 0, src["builds"]
    if cur > 0 and prev == 0:
        s["builds_since"] = now
    if cur < prev:
        s["builds_done"] = (s.get("builds_done") or 0) + prev - cur
        s["builds_t"] = now
        if cur == 0 and s.get("builds_since"):
            s["builds_took"] = now - s["builds_since"]
            s["builds_since"] = None
    s["builds_prev"] = cur

    # Sync: a syncing spell that reaches idle = its peak item count synced.
    if src["sync"] is not None:
        cur = src["sync"]
        if cur > 0:
            s["sync_peak"] = max(s.get("sync_peak") or 0, cur)
        elif (s.get("sync_prev") or 0) > 0:
            s["sync_done"] = (s.get("sync_done") or 0) + (s.get("sync_peak") or 0)
            s["sync_t"] = now
            s["sync_peak"] = 0
        s["sync_prev"] = cur
    return s


def mail_new(s: dict) -> int:
    now, base = s.get("mail_now") or {}, s.get("mail_base") or {}
    return sum(max(0, n - base.get(a, n)) for a, n in now.items())


# ---------- the ledger ----------


def plural(n: int, one: str, many: str | None = None) -> str:
    return f"{n} {one if n == 1 else (many or one + 's')}"


def duration(seconds: float) -> str:
    m = max(0, int(seconds // 60))
    if m < 60:
        return f"{m} min"
    return f"{m // 60} h" + (f" {m % 60} min" if m % 60 else "")


def ledger_rows(state: dict, agents: list[dict], names: bool) -> tuple[list[dict], int]:
    """Rows (needs first, then newest first) and the count still working."""
    locked = state["locked_at"]
    needs, rows = [], []

    waiting = sorted((a for a in agents if a["state"] == "input"), key=lambda a: -a["t"])
    if waiting:
        if names and all(a["project"] for a in waiting):
            needs += [{"t": a["t"], "glyph": "warn", "text": f"<span weight=\"medium\">{escape(a['project'])}</span> · waiting for you", "needs": True} for a in waiting]
        else:
            needs.append({"t": waiting[0]["t"], "glyph": "warn", "text": f"{plural(len(waiting), 'agent')} waiting for you", "needs": True})

    done = sorted((a for a in agents if a["state"] == "done" and a["t"] >= locked), key=lambda a: -a["t"])
    if done:
        if names and all(a["project"] for a in done):
            rows += [{"t": a["t"], "glyph": "check", "text": f"<span weight=\"medium\">{escape(a['project'])}</span> · finished"} for a in done]
        else:
            rows.append({"t": done[0]["t"], "glyph": "check", "text": f"{plural(len(done), 'agent')} finished"})

    if state.get("builds_done"):
        note = duration(state["builds_took"]) if state.get("builds_took") else ""
        rows.append({"t": state["builds_t"], "glyph": "check", "text": f"{plural(state['builds_done'], 'build')} finished", "note": note})

    n = mail_new(state)
    if n:
        text = plural(n, "new mail")
        if names:
            accts = [a for a, c in sorted((state.get("mail_now") or {}).items()) if c > (state.get("mail_base") or {}).get(a, c)]
            text += " · " + ", ".join(escape(a) for a in accts)
        rows.append({"t": state.get("mail_t") or locked, "glyph": "mail", "text": text})

    if state.get("sync_done"):
        rows.append({"t": state["sync_t"], "glyph": "down", "text": f"{plural(state['sync_done'], 'file')} synced"})

    rows.sort(key=lambda r: -r["t"])
    out = needs + rows
    if len(out) > LEDGER_ROWS:
        more = len(out) - (LEDGER_ROWS - 1)
        out = out[: LEDGER_ROWS - 1] + [{"t": None, "glyph": None, "text": f"and {more} more", "muted": True}]

    stale = time.time() - 12 * 3600  # "working" older than 12 h = a crashed session
    working = sum(1 for a in agents if a["state"] == "working" and a["t"] >= stale)
    return out, working


def clip(markup: str, limit: int) -> str:
    """Cut the visible text to `limit` characters, keeping the tags balanced."""
    visible = re.sub(r"<[^>]+>", "", markup)
    visible = re.sub(r"&[a-z]+;|&#\d+;", "x", visible)
    if len(visible) <= limit:
        return markup
    out, n, i = [], 0, 0
    while i < len(markup) and n < limit - 1:
        if markup[i] == "<":
            j = markup.index(">", i) + 1
            out.append(markup[i:j])
            i = j
            continue
        if markup[i] == "&":
            j = markup.index(";", i) + 1
            out.append(markup[i:j])
            i = j
        else:
            out.append(markup[i])
            i += 1
        n += 1
    text = "".join(out)
    open_tags = re.findall(r"<(\w+)[^>]*>", text)
    closed = re.findall(r"</(\w+)>", text)
    for tag in closed:
        if tag in open_tags:
            open_tags.remove(tag)
    return text + "…" + "".join(f"</{t}>" for t in reversed(open_tags))


def glyph(name: str | None) -> str:
    g = GLYPH.get(name or "")
    return span(g, font_family=os.environ.get("LOCK_INFO_GLYPH_FONT", "Symbols Nerd Font")) if g else NBSP


def mono() -> str:
    return os.environ.get("LOCK_INFO_MONO_FONT", "monospace")


def hhmm(t: float) -> str:
    return time.strftime("%H:%M", time.localtime(t))


def span(text: str, color: str | None = None, **attrs: str) -> str:
    a = "".join(f' {k}="{v}"' for k, v in attrs.items())
    if color:
        a += f' foreground="#{color}"'
    return f"<span{a}>{text}</span>"


def block(lines: list[str], count: int, pad_top: bool = False, blank: str = NBSP) -> str:
    """Exactly `count` lines at LINE_PX each: the plate behind is fixed-size."""
    lines = lines[:count]
    pad = [blank] * (count - len(lines))
    lines = pad + lines if pad_top else lines + pad
    return f'<span line_height="{LINE_PX * 1024}">' + "\n".join(lines) + "</span>"


def render_ledger(state: dict, agents: list[dict], names: bool, now: float, c: dict) -> str:
    rows, working = ledger_rows(state, agents, names)
    caption = "8.25pt"  # type.size.caption 11 px at 96 dpi
    lines = [span(f"Since you locked at {hhmm(state['locked_at'])} · {duration(now - state['locked_at'])}", c.get("muted"), size=caption)]
    if not rows:
        rows = [{"t": None, "glyph": "check", "text": "Nothing new", "muted": True}]
    for r in rows:
        color = c.get("warning") if r.get("needs") else (c.get("muted") if r.get("muted") else None)
        t = span(hhmm(r["t"]) if r["t"] else NBSP * 5, c.get("warning") if r.get("needs") else c.get("faint"), font_family=mono(), size=caption)
        note = "  " + span(escape(r["note"]), c.get("faint"), size=caption) if r.get("note") else ""
        lines.append(span(f"{t}  {glyph(r['glyph'])}  {clip(r['text'], LEDGER_CHARS)}{note}", color))
    footer = span(f"{NBSP * 5}  {glyph('agent')}  {plural(working, 'agent')} still working", c.get("faint"), size=caption) if working else NBSP
    body = lines[: LEDGER_ROWS + 1]
    body += [NBSP] * (LEDGER_ROWS + 1 - len(body))
    return block(body + [footer], LEDGER_ROWS + 2)


# ---------- the corner ----------


def read_battery(directory: Path | None = None) -> dict | None:
    """The first battery: {pct, status, hours_left}; None without one."""
    d = directory or Path(os.environ.get("POWER_SUPPLY_DIR") or "/sys/class/power_supply")
    try:
        bats = sorted(p for p in d.iterdir() if p.name.startswith("BAT"))
    except OSError:
        return None
    for b in bats:

        def val(name: str) -> str | None:
            try:
                return (b / name).read_text().strip()
            except OSError:
                return None

        pct = val("capacity")
        if pct is None or not pct.isdigit():
            continue
        status = val("status") or "Unknown"
        left = None
        now_, full, rate = (val(k) for k in ("energy_now", "energy_full", "power_now"))
        if now_ is None:  # charge-based batteries
            now_, full, rate = (val(k) for k in ("charge_now", "charge_full", "current_now"))
        try:
            n, f, r = int(now_), int(full), int(rate)
            if r > 0:
                left = n / r if status == "Discharging" else (f - n) / r if status == "Charging" else None
        except (TypeError, ValueError):
            pass
        return {"pct": int(pct), "status": status, "hours_left": left}
    return None


def hours(h: float) -> str:
    m = int(round(h * 60))
    return f"{m // 60} h {m % 60:02d}" if m >= 60 else f"{m} min"


def battery_line(bat: dict | None) -> str | None:
    """Only while on battery or charging: on AC and full the line is noise."""
    if not bat or bat["status"] not in ("Discharging", "Charging"):
        return None
    text = f"{bat['pct']} %"
    if bat["hours_left"]:
        text += f" · {hours(bat['hours_left'])} left" if bat["status"] == "Discharging" else f" · full in {hours(bat['hours_left'])}"
    elif bat["status"] == "Charging":
        text += " · charging"
    return text


def read_phone() -> dict | None:
    """The first reachable phone/tablet from kdeconnectd: {charge, charging}."""

    def call(*args: str) -> dict:
        out = run("LOCK_INFO_BUSCTL", "--user", "-j", "call", "org.kde.kdeconnect", *args, default="busctl")
        try:
            return json.loads(out) if out else {}
        except json.JSONDecodeError:
            return {}

    def props(path: str, iface: str) -> dict:
        data = (call(path, "org.freedesktop.DBus.Properties", "GetAll", "s", iface).get("data") or [{}])[0]
        return {k: v.get("data") for k, v in data.items()} if isinstance(data, dict) else {}

    ids = (call("/modules/kdeconnect", "org.kde.kdeconnect.daemon", "devices", "bb", "true", "true").get("data") or [[]])[0]
    for dev_id in ids or []:
        dev = props(f"/modules/kdeconnect/devices/{dev_id}", "org.kde.kdeconnect.device")
        if dev.get("type") not in ("phone", "tablet") or not dev.get("isReachable"):
            continue
        bat = props(f"/modules/kdeconnect/devices/{dev_id}/battery", "org.kde.kdeconnect.device.battery")
        if isinstance(bat.get("charge"), int) and bat["charge"] >= 0:
            return {"charge": bat["charge"], "charging": bool(bat.get("isCharging"))}
    return None


def phone_line(phone: dict | None) -> str | None:
    if not phone:
        return None
    return f"Phone {phone['charge']} %" + (" · charging" if phone["charging"] else "")


def read_playing() -> dict | None:
    fmt = "{{status}}\t{{title}}\t{{artist}}\t{{position}}\t{{mpris:length}}"
    out = run("LOCK_INFO_PLAYERCTL", "metadata", "--format", fmt, default="playerctl")
    if not out:
        return None
    parts = out.rstrip("\n").split("\t")
    if len(parts) != 5 or parts[0] != "Playing" or not parts[1]:
        return None

    def us(v: str) -> int | None:
        return int(v) // 1_000_000 if v.isdigit() else None

    return {"title": parts[1], "artist": parts[2], "position": us(parts[3]), "length": us(parts[4])}


def mmss(s: int) -> str:
    return f"{s // 3600}:{s % 3600 // 60:02d}:{s % 60:02d}" if s >= 3600 else f"{s // 60}:{s % 60:02d}"


def playing_parts(p: dict | None) -> tuple[str, str] | None:
    if not p:
        return None
    what = p["title"] + (f" · {p['artist']}" if p["artist"] else "")
    pos = ""
    if p["position"] is not None:
        pos = mmss(p["position"]) + (f" / {mmss(p['length'])}" if p["length"] else "")
    return what, pos


def fit(text: str, width: int) -> str:
    return text if len(text) <= width else text[: width - 1] + "…"


def corner_line(name: str, text: str, note: str = "", note_color: str | None = None) -> str:
    """One monospace row padded to CORNER_CHARS, so the label is fixed-width."""
    width = CORNER_CHARS - 3 - (len(note) + 1 if note else 0)
    text = fit(text, width)
    gap = CORNER_CHARS - 3 - len(text) - len(note)
    line = f"{glyph(name)}  {escape(text)}{NBSP * gap}"
    return span(line + (span(escape(note), note_color) if note else ""), font_family=mono())


def render_corner(bat: dict | None, phone: dict | None, playing: dict | None, c: dict) -> str:
    """Three rows, empty ones on top: the plate is fixed-size, content sits low."""
    lines = []
    if b := battery_line(bat):
        lines.append(corner_line("bat", b))
    if p := phone_line(phone):
        lines.append(corner_line("phone", p))
    if m := playing_parts(playing):
        lines.append(corner_line("music", m[0], m[1], c.get("faint")))
    return block(lines, 3, pad_top=True, blank=NBSP * CORNER_CHARS)


# ---------- commands ----------


def load_state() -> dict | None:
    try:
        s = json.loads(state_path().read_text())
        return s if isinstance(s, dict) and "locked_at" in s else None
    except (OSError, json.JSONDecodeError):
        return None


def save_state(s: dict) -> None:
    p = state_path()
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(s))
    tmp.replace(p)


def colours(args: list[str]) -> dict:
    out = {}
    for a in args:
        k, _, v = a.partition("=")
        if re.fullmatch(r"[0-9a-fA-F]{6}([0-9a-fA-F]{2})?", v):
            out[k] = v
    return out


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else ""
    c = colours(argv[2:])
    now = time.time()
    if cmd == "snapshot":
        save_state(new_state(now, read_sources()))
        return 0
    if cmd == "ledger":
        src = read_sources()
        state = load_state() or new_state(now, src)
        state = advance(state, now, src)
        try:
            save_state(state)
        except OSError:
            pass
        print(render_ledger(state, src["agents"], trusted(), now, c), end="")
        return 0
    if cmd == "corner":
        print(render_corner(read_battery(), read_phone(), read_playing(), c), end="")
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
