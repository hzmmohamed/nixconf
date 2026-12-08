"""The user side's own database (~/.local/state/data-usage/user.sqlite):
Claude tokens per session and day, T3 thread titles and parents, and which
warnings were already sent this cycle. Mode 0600.
"""
import json
import os
import sqlite3
import subprocess
import time
from pathlib import Path

import tokens

SCHEMA = """
CREATE TABLE IF NOT EXISTS threads (
  thread_id TEXT PRIMARY KEY, title TEXT, parent_id TEXT, project TEXT, branch TEXT
);
CREATE TABLE IF NOT EXISTS notified (cycle_start TEXT, level TEXT, PRIMARY KEY (cycle_start, level));
CREATE TABLE IF NOT EXISTS limit_samples (
  ts INTEGER, account TEXT, kind TEXT, utilization REAL, resets_at INTEGER,
  PRIMARY KEY (ts, account, kind)
);
"""


def state_dir() -> Path:
    base = os.environ.get("XDG_STATE_HOME") or str(Path.home() / ".local" / "state")
    return Path(base) / "data-usage"


def claude_roots():
    home = Path.home()
    return [p for p in (home / ".claude", home / ".claude-work") if p.is_dir()]


class UserDB:
    def __init__(self, path: Path):
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        old = os.umask(0o077)
        try:
            self.db = sqlite3.connect(path, timeout=10)
        finally:
            os.umask(old)
        self.db.executescript(SCHEMA + tokens.SCHEMA.format(tokens="tokens", offsets="offsets", hourly="tokens_hourly"))
        if "fetched_at" not in {c[1] for c in self.db.execute("PRAGMA table_info(threads)")}:
            self.db.execute("ALTER TABLE threads ADD COLUMN fetched_at INTEGER")
        self.db.commit()

    def close(self):
        self.db.close()

    def root_of(self, thread_id: str) -> str:
        """Top-level ancestor (delegates roll up into it)."""
        seen, cur = set(), thread_id
        while cur and cur not in seen:
            seen.add(cur)
            row = self.db.execute("SELECT parent_id FROM threads WHERE thread_id = ?", (cur,)).fetchone()
            if not row or not row[0]:
                return cur
            cur = row[0]
        return cur

    def thread(self, thread_id: str):
        row = self.db.execute("SELECT title, parent_id, project, branch FROM threads WHERE thread_id = ?",
                              (thread_id,)).fetchone()
        return dict(zip(("title", "parent_id", "project", "branch"), row)) if row else None


def scan_transcripts(db: UserDB, roots):
    tokens.scan(db.db, roots)


def _json(run, args):
    try:
        p = run(args, capture_output=True, text=True, timeout=20)
    except (OSError, subprocess.TimeoutExpired):
        return None
    if p.returncode != 0:
        return None
    try:
        return json.loads(p.stdout)
    except ValueError:
        return None


TITLE_TTL = 3600  # re-ask T3 about a thread at most hourly


def _thread_obj(data):
    obj = data.get("thread", data) if isinstance(data, dict) else None
    return obj if isinstance(obj, dict) and (obj.get("title") or obj.get("threadId") or obj.get("id")) else None


def sync_threads(db: UserDB, thread_ids, run=subprocess.run, t3="t3", base_dir=None, now=None, refresh=()):
    """Titles and parents from your own T3 server: `t3 thread show <id> --json`
    (as you, against ~/.t3). Unknown threads are looked up, then their
    parents (delegates roll up); threads in `refresh` (active today) are
    re-read at most hourly, a failed lookup is retried hourly. Any failure
    keeps what we had. (`t3ctl` is the isolated server's CLI, run through
    doas as its user: not usable here.)"""
    now = time.time() if now is None else now
    base_dir = base_dir or str(Path.home() / ".t3")
    refresh = set(refresh)
    todo, seen = [t for t in thread_ids if t], set()
    while todo:
        tid = todo.pop(0)
        if tid in seen or tid.startswith("session "):
            continue
        seen.add(tid)
        row = db.db.execute("SELECT title, parent_id, fetched_at FROM threads WHERE thread_id = ?", (tid,)).fetchone()
        stale = (row is None or row[2] is None
                 or (now - row[2] > TITLE_TTL and (tid in refresh or not row[0])))
        if stale:
            obj = _thread_obj(_json(run, [t3, "thread", "show", tid, "--json", "--messages", "0", "--base-dir", base_dir]))
            if obj:
                branch = obj.get("branch") or obj.get("worktreeBranch") or obj.get("gitBranch")
                db.db.execute(
                    "INSERT INTO threads (thread_id, title, parent_id, project, branch, fetched_at) VALUES (?,?,?,?,?,?) "
                    "ON CONFLICT DO UPDATE SET title = coalesce(excluded.title, title), parent_id = excluded.parent_id, "
                    "project = coalesce(excluded.project, project), branch = coalesce(excluded.branch, branch), "
                    "fetched_at = excluded.fetched_at",
                    (tid, obj.get("title"), obj.get("parentThreadId"), obj.get("projectId"), branch, now))
            else:  # remember the attempt, keep what we had
                db.db.execute("INSERT INTO threads (thread_id, fetched_at) VALUES (?, ?) "
                              "ON CONFLICT DO UPDATE SET fetched_at = excluded.fetched_at", (tid, now))
            db.db.commit()
            row = db.db.execute("SELECT title, parent_id, fetched_at FROM threads WHERE thread_id = ?", (tid,)).fetchone()
        if row and row[1]:
            todo.append(row[1])
