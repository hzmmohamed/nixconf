"""The user side's own database (~/.local/state/data-usage/user.sqlite):
Claude tokens per session and day, T3 thread titles and parents, and which
warnings were already sent this cycle. Mode 0600.
"""
import json
import os
import sqlite3
import subprocess
from pathlib import Path

import tokens

SCHEMA = """
CREATE TABLE IF NOT EXISTS threads (
  thread_id TEXT PRIMARY KEY, title TEXT, parent_id TEXT, project TEXT, branch TEXT
);
CREATE TABLE IF NOT EXISTS notified (cycle_start TEXT, level TEXT, PRIMARY KEY (cycle_start, level));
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
        self.db.executescript(SCHEMA + tokens.SCHEMA.format(tokens="tokens", offsets="offsets"))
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


def _items(data, key):
    if isinstance(data, dict):
        data = data.get(key) or data.get("items") or []
    return data if isinstance(data, list) else []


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


def sync_threads(db: UserDB, run=subprocess.run, t3ctl="t3ctl"):
    """Thread titles and parents from the running T3 server. Any failure
    keeps what we had."""
    projects = _json(run, [t3ctl, "project", "list", "--json"])
    for p in _items(projects, "projects"):
        pid = p.get("projectId") or p.get("id")
        if not pid:
            continue
        threads = _json(run, [t3ctl, "thread", "list", "--project", pid, "--json"])
        for t in _items(threads, "threads"):
            tid = t.get("threadId") or t.get("id")
            if not tid:
                continue
            branch = t.get("branch") or t.get("worktreeBranch") or t.get("gitBranch")
            db.db.execute(
                "INSERT INTO threads (thread_id, title, parent_id, project, branch) VALUES (?,?,?,?,?) "
                "ON CONFLICT DO UPDATE SET title = excluded.title, parent_id = excluded.parent_id, "
                "project = excluded.project, branch = coalesce(excluded.branch, branch)",
                (tid, t.get("title"), t.get("parentThreadId"), t.get("projectId") or pid, branch))
    db.db.commit()
