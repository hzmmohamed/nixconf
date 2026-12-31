#!/usr/bin/env python3
"""lock-info: the lock screen's plates (one hyprlock image + label per plate).

  lock-info snapshot        at lock time (lock-screen): record the lock time and
                            each source's baseline, then render every plate
  lock-info render PLATE    refresh PLATE: print its Pango markup (the plate's
                            hyprlock label runs this, off the render thread) and
                            write $dir/PLATE.png, the plate behind it (its image
                            widget reloads when the file changes)

A plate is one entry in PLATES: a function returning its lines (Pango markup).
No lines = nothing to say: empty markup and a fully transparent PNG, so the
plate is not drawn at all. A new idea is one new entry (and its Nix toggle).

  ledger  since the lock, from LEDGER_SOURCES: waiting agents first (warning),
          then newest first: agents finished, builds finished, new mail, files
          synced; a faint "N agents still working" under them
  corner  CORNER_LINES: battery (on battery or charging), phone, now playing

Config ($LOCK_INFO_CONFIG, JSON from Nix): {"names": "trusted|always|never",
"plates": {NAME: {"width": px, ...plate options}}}; only listed plates render.
Palette ($LOCK_INFO_PALETTE, JSON linked per light/dark mode): fg, muted,
faint, warning, surface, border.

Every source is optional: a missing file, command or daemon shows nothing.
  agents  $AGENT_STATUS_DIR (default $XDG_RUNTIME_DIR/agent-status): the files
          agent-status (waybar) reads: line 1 working|input|done, line 2 the
          project; the mtime is the last state change
  mail    $LOCK_INFO_MAIL_CMD: mail-unread-status (tooltip "account: n")
  builds  $LOCK_INFO_BUILD_CMD: nix-build-status (class build, text = count)
  sync    $LOCK_INFO_SYNC_CMD: sync-status (class syncing, "Syncing: N item(s)")
  trusted $TRUSTED_NETWORKS_DIR (default /run/trusted-networks): a file there =
          a trusted network is up (names = "trusted" shows names only then)
  battery $POWER_SUPPLY_DIR (default /sys/class/power_supply), BAT*
  phone   $LOCK_INFO_BUSCTL: kdeconnectd over the session bus
  music   $LOCK_INFO_PLAYERCTL
"""

from __future__ import annotations

import json
import os
import re
import struct
import subprocess
import sys
import time
import zlib
from html import escape
from pathlib import Path

LINE_PX = 20  # every line; the plate's height = lines * LINE_PX + 2 * PAD
PAD = 12  # space.lg
RADIUS = 8  # radius.panel
CORNER_CHARS = 30  # monospace columns of a corner line
LEDGER_CHARS = 44  # visible characters of a ledger row's text
NBSP = "\u00a0"
CAPTION = "8.25pt"  # type.size.caption 11 px at 96 dpi

GLYPH = {
    "warn": "\U000f0026",
    "check": "\U000f012c",
    "mail": "\U000f01ee",
    "down": "\U000f01da",
    "bat": "\U000f0079",
    "phone": "\U000f011c",
    "music": "\U000f0388",
}


# ---------- environment ----------


def runtime_dir() -> Path:
    return Path(os.environ.get("XDG_RUNTIME_DIR") or f"/run/user/{os.getuid()}")


def out_dir() -> Path:
    return Path(os.environ.get("LOCK_INFO_DIR") or runtime_dir() / "lock-screen")


def load_json(path: str | Path | None) -> dict:
    try:
        value = json.loads(Path(path).read_text()) if path else {}
    except (OSError, ValueError):
        return {}
    return value if isinstance(value, dict) else {}


def config() -> dict:
    return load_json(os.environ.get("LOCK_INFO_CONFIG"))


def palette() -> dict:
    p = load_json(os.environ.get("LOCK_INFO_PALETTE") or Path.home() / ".config/lock-info/palette.json")
    return {k: v for k, v in p.items() if isinstance(v, str) and re.fullmatch(r"[0-9a-fA-F]{6}", v)}


def run(cmd_env: str, *args: str) -> str | None:
    """Output of the command named by $cmd_env (None when unset or failing)."""
    cmd = os.environ.get(cmd_env)
    if not cmd:
        return None
    try:
        return subprocess.run([cmd, *args], capture_output=True, text=True, timeout=3, check=True).stdout
    except (OSError, subprocess.SubprocessError):
        return None


def run_json(cmd_env: str, *args: str) -> dict:
    out = run(cmd_env, *args)
    try:
        value = json.loads(out) if out else {}
    except ValueError:
        return {}
    return value if isinstance(value, dict) else {}


def trusted(directory: Path | None = None) -> bool:
    d = directory or Path(os.environ.get("TRUSTED_NETWORKS_DIR") or "/run/trusted-networks")
    try:
        return any(p.is_file() for p in d.iterdir())
    except OSError:
        return False


def show_names(mode: str | None) -> bool:
    return mode == "always" or (mode in (None, "trusted") and trusted())


# ---------- text helpers ----------


def plural(n: int, one: str, many: str | None = None) -> str:
    return f"{n} {one if n == 1 else (many or one + 's')}"


def duration(seconds: float) -> str:
    m = max(0, int(seconds // 60))
    if m < 60:
        return f"{m} min"
    return f"{m // 60} h" + (f" {m % 60} min" if m % 60 else "")


def hhmm(t: float) -> str:
    return time.strftime("%H:%M", time.localtime(t))


def span(text: str, color: str | None = None, **attrs: str) -> str:
    a = "".join(f' {k}="{v}"' for k, v in attrs.items())
    if color:
        a += f' foreground="#{color}"'
    return f"<span{a}>{text}</span>"


def glyph(name: str) -> str:
    return span(GLYPH[name], font_family=os.environ.get("LOCK_INFO_GLYPH_FONT", "Symbols Nerd Font"))


def mono() -> str:
    return os.environ.get("LOCK_INFO_MONO_FONT", "monospace")


def fit(text: str, width: int) -> str:
    return text if len(text) <= width else text[: width - 1] + "…"


# ---------- ledger sources ----------
# Each source: observe(st, now) folds the current reading into its own state
# dict (empty at the lock = take the baseline); rows(st, ctx) -> its rows.
# A row: {"t": time, "glyph", "text" (plain), "name" (shown only with names),
#         "needs": waits for you, "note": short faint suffix}.


def read_agents(directory: Path | None = None) -> list[dict]:
    d = directory or Path(os.environ.get("AGENT_STATUS_DIR") or runtime_dir() / "agent-status")
    try:
        entries = list(d.iterdir())
    except OSError:
        return []
    sessions = []
    for f in entries:
        if f.name.endswith((".tmp", ".start")) or not f.is_file():
            continue
        try:
            lines = f.read_text(errors="replace").splitlines()
            mtime = f.stat().st_mtime
        except OSError:
            continue
        state = lines[0].strip() if lines else ""
        if state in ("working", "input", "done"):
            project = lines[1].strip() if len(lines) > 1 else ""
            sessions.append({"state": state, "project": project, "t": mtime})
    return sessions


def agents_observe(st: dict, now: float) -> None:
    st["sessions"] = read_agents()


def agents_rows(st: dict, ctx: dict) -> list[dict]:
    sessions = st.get("sessions") or []
    rows = []
    for state, verb, needs in (("input", "waiting for you", True), ("done", "finished", False)):
        group = sorted((a for a in sessions if a["state"] == state and (needs or a["t"] >= ctx["locked_at"])), key=lambda a: -a["t"])
        g = "warn" if needs else "check"
        if not group:
            continue
        if ctx["names"] and all(a["project"] for a in group):
            rows += [{"t": a["t"], "glyph": g, "name": a["project"], "text": verb, "needs": needs} for a in group]
        else:
            rows.append({"t": group[0]["t"], "glyph": g, "text": f"{plural(len(group), 'agent')} {verb}", "needs": needs})
    return rows


def agents_working(st: dict) -> int:
    stale = time.time() - 12 * 3600  # "working" older than 12 h = a crashed session
    return sum(1 for a in st.get("sessions") or [] if a["state"] == "working" and a["t"] >= stale)


def parse_mail(status: dict) -> dict[str, int]:
    counts = {}
    for line in str(status.get("tooltip", "")).splitlines():
        m = re.fullmatch(r"(.+): (\d+)", line.strip())
        if m:
            counts[m.group(1)] = int(m.group(2))
    return counts


def mail_new(st: dict) -> int:
    base = st.get("base") or {}
    return sum(max(0, n - base.get(a, n)) for a, n in (st.get("now") or {}).items())


def mail_fold(st: dict, now: float, cur: dict[str, int]) -> None:
    """New = above the lowest count seen since the lock (mail read on the
    phone lowers the baseline, so later mail still counts)."""
    before = mail_new(st)
    base = dict(st.get("base") or cur)
    for acct, n in cur.items():
        base[acct] = min(base.get(acct, n), n)
    st["base"], st["now"] = base, cur
    if mail_new(st) > before:
        st["t"] = now


def mail_observe(st: dict, now: float) -> None:
    mail_fold(st, now, parse_mail(run_json("LOCK_INFO_MAIL_CMD")))


def mail_rows(st: dict, ctx: dict) -> list[dict]:
    n = mail_new(st)
    if not n:
        return []
    base = st.get("base") or {}
    accts = [a for a, c in sorted((st.get("now") or {}).items()) if c > base.get(a, c)]
    return [{"t": st.get("t") or ctx["locked_at"], "glyph": "mail", "text": plural(n, "new mail"), "name": ", ".join(accts)}]


def parse_builds(status: dict) -> int:
    text = str(status.get("text", ""))
    return int(text) if status.get("class") == "build" and text.isdigit() else 0


def builds_fold(st: dict, now: float, cur: int) -> None:
    """A drop in the running build count = builds finished."""
    prev = st.get("prev", cur)
    if cur > 0 and "since" not in st:
        st["since"] = now
    if cur < prev:
        st["done"] = st.get("done", 0) + prev - cur
        st["t"] = now
        if cur == 0 and "since" in st:
            st["took"] = now - st.pop("since")
    st["prev"] = cur


def builds_observe(st: dict, now: float) -> None:
    builds_fold(st, now, parse_builds(run_json("LOCK_INFO_BUILD_CMD")))


def builds_rows(st: dict, ctx: dict) -> list[dict]:
    if not st.get("done"):
        return []
    return [{"t": st["t"], "glyph": "check", "text": f"{plural(st['done'], 'build')} finished", "note": duration(st["took"]) if "took" in st else ""}]


def parse_sync(status: dict) -> int | None:
    """Items still to sync, 0 when idle, None when Syncthing is unknown."""
    if status.get("class") == "syncing":
        m = re.search(r"(\d+) item", str(status.get("tooltip", "")))
        return int(m.group(1)) if m else 1
    return 0 if status.get("class") == "idle" else None


def sync_fold(st: dict, now: float, cur: int | None) -> None:
    """A syncing spell that ends idle = its peak item count synced."""
    if cur is None:
        return
    if cur > 0:
        st["peak"] = max(st.get("peak", 0), cur)
    elif st.get("prev", 0) > 0:
        st["done"] = st.get("done", 0) + st.get("peak", 0)
        st["t"] = now
        st["peak"] = 0
    st["prev"] = cur


def sync_observe(st: dict, now: float) -> None:
    sync_fold(st, now, parse_sync(run_json("LOCK_INFO_SYNC_CMD")))


def sync_rows(st: dict, ctx: dict) -> list[dict]:
    if not st.get("done"):
        return []
    return [{"t": st["t"], "glyph": "down", "text": f"{plural(st['done'], 'file')} synced"}]


LEDGER_SOURCES = {
    "agents": (agents_observe, agents_rows),
    "builds": (builds_observe, builds_rows),
    "mail": (mail_observe, mail_rows),
    "sync": (sync_observe, sync_rows),
}


# ---------- the ledger plate ----------


def state_path() -> Path:
    return out_dir() / "state.json"


def ledger_state(opts: dict, now: float, fresh: bool = False) -> dict:
    st = {} if fresh else load_json(state_path())
    if "locked_at" not in st:
        st = {"locked_at": now}
    for name in opts.get("sources", list(LEDGER_SOURCES)):
        if name in LEDGER_SOURCES:
            LEDGER_SOURCES[name][0](st.setdefault(name, {}), now)
    return st


def ledger_rows(st: dict, opts: dict, names: bool) -> list[dict]:
    """Needs-you rows first, then newest first; at most maxRows."""
    ctx = {"locked_at": st["locked_at"], "names": names}
    rows = []
    for name in opts.get("sources", list(LEDGER_SOURCES)):
        if name in LEDGER_SOURCES and name in st:
            rows += LEDGER_SOURCES[name][1](st[name], ctx)
    rows.sort(key=lambda r: (not r.get("needs"), -r["t"]))
    limit = max(1, int(opts.get("maxRows", 4)))
    if len(rows) > limit:
        more = len(rows) - (limit - 1)
        rows = rows[: limit - 1] + [{"t": None, "text": f"and {more} more", "muted": True}]
    return rows


def ledger_row(r: dict, names: bool, c: dict) -> str:
    accent = c.get("warning") if r.get("needs") else None
    t = span(hhmm(r["t"]) if r["t"] else NBSP * 5, accent or c.get("faint"), font_family=mono(), size=CAPTION)
    head = glyph(r["glyph"]) if r.get("glyph") else NBSP
    name = r.get("name") if names else ""
    plain = fit(f"{name} · {r['text']}" if name else r["text"], LEDGER_CHARS)
    if name and plain.startswith(name + " · "):
        text = span(escape(name), weight="medium") + escape(plain[len(name) :])
    else:
        text = escape(plain)
    note = "  " + span(escape(r["note"]), c.get("faint"), size=CAPTION) if r.get("note") else ""
    return span(f"{t}  {head}  {text}{note}", accent or (c.get("muted") if r.get("muted") else None))


def ledger_lines(opts: dict, ctx: dict) -> list[str]:
    now, c = ctx["now"], ctx["palette"]
    st = ledger_state(opts, now)
    write_if_changed(state_path(), json.dumps(st).encode())
    rows = ledger_rows(st, opts, ctx["names"])
    if not rows:
        return []  # quiet: no plate
    lines = [span(f"Since you locked at {hhmm(st['locked_at'])} · {duration(now - st['locked_at'])}", c.get("muted"), size=CAPTION)]
    lines += [ledger_row(r, ctx["names"], c) for r in rows]
    working = agents_working(st["agents"]) if opts.get("stillWorking", True) and "agents" in st else 0
    if working:
        lines.append(span(f"{NBSP * 5}  {NBSP}  {plural(working, 'agent')} still working", c.get("faint"), size=CAPTION))
    return lines


# ---------- the corner plate ----------


def read_battery(directory: Path | None = None) -> dict | None:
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
            if r > 0 and status in ("Discharging", "Charging"):
                left = n / r if status == "Discharging" else (f - n) / r
        except (TypeError, ValueError):
            pass
        return {"pct": int(pct), "status": status, "hours_left": left}
    return None


def hours(h: float) -> str:
    m = int(round(h * 60))
    return f"{m // 60} h {m % 60:02d}" if m >= 60 else f"{m} min"


def battery_text(bat: dict | None) -> tuple[str, str] | None:
    """Only on battery or charging: on AC and full the line is noise."""
    if not bat or bat["status"] not in ("Discharging", "Charging"):
        return None
    note = ""
    if bat["hours_left"]:
        note = f"{hours(bat['hours_left'])} left" if bat["status"] == "Discharging" else f"full {hours(bat['hours_left'])}"
    elif bat["status"] == "Charging":
        note = "charging"
    return f"{bat['pct']} %", note


def read_phone() -> dict | None:
    """The first reachable phone/tablet from kdeconnectd: {charge, charging}."""

    def call(*args: str) -> dict:
        out = run("LOCK_INFO_BUSCTL", "--user", "-j", "call", "org.kde.kdeconnect", *args)
        try:
            return json.loads(out) if out else {}
        except ValueError:
            return {}

    def props(path: str, iface: str) -> dict:
        data = (call(path, "org.freedesktop.DBus.Properties", "GetAll", "s", iface).get("data") or [{}])[0]
        return {k: v.get("data") for k, v in data.items() if isinstance(v, dict)} if isinstance(data, dict) else {}

    ids = (call("/modules/kdeconnect", "org.kde.kdeconnect.daemon", "devices", "bb", "true", "true").get("data") or [[]])[0]
    for dev_id in ids or []:
        dev = props(f"/modules/kdeconnect/devices/{dev_id}", "org.kde.kdeconnect.device")
        if dev.get("type") not in ("phone", "tablet") or not dev.get("isReachable"):
            continue
        bat = props(f"/modules/kdeconnect/devices/{dev_id}/battery", "org.kde.kdeconnect.device.battery")
        if isinstance(bat.get("charge"), int) and bat["charge"] >= 0:
            return {"charge": bat["charge"], "charging": bool(bat.get("isCharging"))}
    return None


def phone_text(phone: dict | None) -> tuple[str, str] | None:
    return (f"Phone {phone['charge']} %", "charging" if phone["charging"] else "") if phone else None


def read_playing() -> dict | None:
    fmt = "{{status}}\t{{title}}\t{{artist}}\t{{position}}"
    out = run("LOCK_INFO_PLAYERCTL", "metadata", "--format", fmt)
    parts = out.rstrip("\n").split("\t") if out else []
    if len(parts) != 4 or parts[0] != "Playing" or not parts[1]:
        return None
    return {"title": parts[1], "artist": parts[2], "position": int(parts[3]) // 1_000_000 if parts[3].isdigit() else None}


def mmss(s: int) -> str:
    return f"{s // 3600}:{s % 3600 // 60:02d}:{s % 60:02d}" if s >= 3600 else f"{s // 60}:{s % 60:02d}"


def playing_text(p: dict | None) -> tuple[str, str] | None:
    if not p:
        return None
    what = p["title"] + (f" · {p['artist']}" if p["artist"] else "")
    return what, mmss(p["position"]) if p["position"] is not None else ""


CORNER_LINES = {
    "battery": ("bat", lambda: battery_text(read_battery())),
    "phone": ("phone", lambda: phone_text(read_phone())),
    "nowPlaying": ("music", lambda: playing_text(read_playing())),
}


def corner_line(g: str, text: str, note: str, c: dict) -> str:
    """Monospace, padded to CORNER_CHARS: the right-anchored label keeps its
    left edge in the plate whatever the text."""
    width = CORNER_CHARS - 3 - (len(note) + 1 if note else 0)
    text = fit(text, width)
    gap = CORNER_CHARS - 3 - len(text) - len(note)
    line = f"{glyph(g)}  {escape(text)}{NBSP * gap}" + (span(escape(note), c.get("faint")) if note else "")
    return span(line, font_family=mono())


def corner_lines(opts: dict, ctx: dict) -> list[str]:
    lines = []
    for name in opts.get("lines", list(CORNER_LINES)):
        if name in CORNER_LINES:
            g, read = CORNER_LINES[name]
            if got := read():
                lines.append(corner_line(g, *got, ctx["palette"]))
    return lines


PLATES = {"ledger": ledger_lines, "corner": corner_lines}


# ---------- rendering: markup + plate PNG ----------


def markup(lines: list[str]) -> str:
    return f'<span line_height="{LINE_PX * 1024}">' + "\n".join(lines) + "</span>" if lines else ""


def plate_height(n_lines: int) -> int:
    return n_lines * LINE_PX + 2 * PAD if n_lines else 0


def rgb(hexstr: str | None, fallback: tuple[int, int, int]) -> tuple[int, int, int]:
    if not hexstr:
        return fallback
    return (int(hexstr[0:2], 16), int(hexstr[2:4], 16), int(hexstr[4:6], 16))


def corner_pixels(r: int, fill: tuple, border: tuple) -> list[bytes]:
    """Rows of the top-left r x r corner of a rounded rect with a 1 px border
    (edge antialiasing only; inside, everything is opaque)."""
    out = []
    for y in range(r):
        row = b""
        for x in range(r):
            d = ((r - x - 0.5) ** 2 + (r - y - 0.5) ** 2) ** 0.5
            a = min(1.0, max(0.0, r - d + 0.5))  # inside the outer edge
            b = min(1.0, max(0.0, r - 1 - d + 0.5))  # inside the border
            if a <= 0:
                row += b"\0\0\0\0"
            else:
                row += bytes((*(round((bc * (a - b) + fc * b) / a) for bc, fc in zip(border, fill)), round(a * 255)))
        out.append(row)
    return out


def mirror(row: bytes) -> bytes:
    return b"".join(row[i : i + 4] for i in range(len(row) - 4, -1, -4))


def plate_png(width: int, height: int, fill: tuple, border: tuple, radius: int = RADIUS) -> bytes:
    """A width x width canvas (hyprlock scales an image by its short side, so a
    square one with size = width stays 1:1) with the plate in its bottom
    `height` rows; the rest, or all of it at height 0, is transparent."""
    w, height = width, min(height, width)
    r = min(radius, height // 2)
    f, bo = bytes((*fill, 255)), bytes((*border, 255))
    corner = corner_pixels(r, fill, border)
    rows = [b"\0" + b"\0\0\0\0" * w] * (w - height)
    for y in range(height):
        cy = min(y, height - 1 - y)  # distance from the nearer edge
        if cy < r:
            left = corner[cy]
            line = left + (bo if cy == 0 else f) * (w - 2 * r) + mirror(left)
        elif cy == 0:
            line = bo * w
        else:
            line = bo + f * (w - 2) + bo
        rows.append(b"\0" + line)

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, w, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(b"".join(rows), 6)) + chunk(b"IEND", b"")


def write_if_changed(path: Path, data: bytes) -> None:
    """Rewrite only on change: hyprlock reloads an image when its mtime moves."""
    try:
        if path.read_bytes() == data:
            return
    except OSError:
        pass
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_bytes(data)
    tmp.replace(path)


def render(name: str, cfg: dict, now: float) -> str:
    opts = cfg["plates"][name]
    c = palette()
    lines = PLATES[name](opts, {"now": now, "palette": c, "names": show_names(cfg.get("names"))})
    fill, border = rgb(c.get("surface"), (255, 255, 255)), rgb(c.get("border"), (128, 128, 128))
    write_if_changed(out_dir() / f"{name}.png", plate_png(int(opts.get("width", 280)), plate_height(len(lines)), fill, border))
    return markup(lines)


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else ""
    cfg, now = config(), time.time()
    plates = [p for p in cfg.get("plates") or {} if p in PLATES]
    if cmd == "snapshot":
        if "ledger" in plates:  # the baselines everything since is measured against
            write_if_changed(state_path(), json.dumps(ledger_state(cfg["plates"]["ledger"], now, fresh=True)).encode())
        for p in plates:
            render(p, cfg, now)
        return 0
    if cmd == "render" and len(argv) > 2 and argv[2] in plates:
        print(render(argv[2], cfg, now), end="")
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
