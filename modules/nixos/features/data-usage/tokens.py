"""Claude token counts from transcripts (`<config dir>/projects/**/*.jsonl`).

Incremental: each file is read from its last offset, complete lines only.
Claude Code writes one line per content block of a response, all carrying the
same message id and usage, so consecutive lines with the same id count once.
Shared by the user DB (~/.claude*, userdb.py) and the root collector
(isolation-mode agents under /var/lib/agents/*/claude).
"""
import json
import time
from datetime import datetime
from pathlib import Path

FIELDS = ("input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens", "output_tokens")
SCHEMA = """
CREATE TABLE IF NOT EXISTS {tokens} (
  session_id TEXT, day TEXT, input INTEGER, cache_read INTEGER,
  cache_write INTEGER, output INTEGER, cwd TEXT, PRIMARY KEY (session_id, day)
);
CREATE TABLE IF NOT EXISTS {offsets} (file TEXT PRIMARY KEY, pos INTEGER, last_id TEXT);
"""


def _day(ts: str) -> str:
    try:
        return datetime.fromisoformat(ts.replace("Z", "+00:00")).astimezone().date().isoformat()
    except (ValueError, AttributeError):
        return datetime.now().date().isoformat()


def iter_usage(path: Path, pos: int, last_id):
    """([(session, day, input, cache_read, cache_write, output, cwd)], new pos, last id)."""
    out = []
    with open(path, "rb") as f:
        f.seek(pos)
        data = f.read()
    end = data.rfind(b"\n") + 1  # complete lines only
    for raw in data[:end].splitlines():
        try:
            ev = json.loads(raw)
        except ValueError:
            continue
        msg = ev.get("message") if isinstance(ev, dict) else None
        usage = msg.get("usage") if isinstance(msg, dict) else None
        if ev.get("type") != "assistant" or not isinstance(usage, dict):
            continue
        mid = msg.get("id")
        if mid and mid == last_id:
            continue
        last_id = mid
        out.append((ev.get("sessionId") or path.stem, _day(ev.get("timestamp")),
                    *(int(usage.get(k) or 0) for k in FIELDS), ev.get("cwd")))
    return out, pos + end, last_id


def scan(db, roots, tokens="tokens", offsets="offsets"):
    """Scan every transcript under `roots` into `db` (sqlite3 connection)."""
    db.executescript(SCHEMA.format(tokens=tokens, offsets=offsets))
    for root in roots:
        base = Path(root) / "projects"
        if not base.is_dir():
            continue
        for path in base.rglob("*.jsonl"):
            key = str(path)
            row = db.execute(f"SELECT pos, last_id FROM {offsets} WHERE file = ?", (key,)).fetchone()
            pos, last_id = row if row else (0, None)
            try:
                if path.stat().st_size < pos:  # rewritten: start over
                    pos, last_id = 0, None
                recs, pos, last_id = iter_usage(path, pos, last_id)
            except OSError:
                continue
            for sid, day, i, cr, cw, o, cwd in recs:
                db.execute(
                    f"INSERT INTO {tokens} (session_id, day, input, cache_read, cache_write, output, cwd) "
                    "VALUES (?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET input = input + excluded.input, "
                    "cache_read = cache_read + excluded.cache_read, cache_write = cache_write + excluded.cache_write, "
                    "output = output + excluded.output, cwd = coalesce(excluded.cwd, cwd)",
                    (sid, day, i, cr, cw, o, cwd))
            db.execute(f"INSERT OR REPLACE INTO {offsets} (file, pos, last_id) VALUES (?,?,?)", (key, pos, last_id))
        db.commit()


def root_loop(db_path: Path, agents=Path("/var/lib/agents"), every=300):
    """Collector thread: isolation-mode agents' transcripts (unreadable for
    the user) into the root store."""
    import sqlite3
    db = sqlite3.connect(db_path, timeout=10)
    while True:
        try:
            scan(db, sorted(agents.glob("*/claude")), tokens="tokens_root", offsets="offsets_root")
        except (OSError, sqlite3.Error):
            pass
        time.sleep(every)
