"""Pure state for `sharepoint snapshot`: exFAT names, state.json, verdict, manifest, README."""

import csv
import io
import json
import os
from pathlib import Path

_FULLWIDTH = {
    "/": "／", "\\": "＼", ":": "：", "*": "＊", "?": "？",
    '"': "＂", "<": "＜", ">": "＞", "|": "｜",
}

MAX_ERRORS = 20
SNAP = "_snapshot"


def exfat_name(display):
    """rclone's Windows encoding applied to a single name."""
    if display == "":
        return "_"
    if display in (".", ".."):
        return "．" * len(display)
    out = []
    for c in display:
        if c in _FULLWIDTH:
            out.append(_FULLWIDTH[c])
        elif ord(c) < 0x20 or ord(c) == 0x7F:
            out.append(chr(0x2400 + ord(c)) if ord(c) < 0x20 else "␡")
        else:
            out.append(c)
    name = "".join(out)
    if name.endswith(" "):
        name = name[:-1] + "␠"
    elif name.endswith("."):
        name = name[:-1] + "．"
    return name


def _write_atomic(path, data, mode="w", **kw):
    tmp = path.with_name(path.name + ".tmp")
    with open(tmp, mode, **kw) as f:
        f.write(data)
    os.replace(tmp, path)


class State:
    def __init__(self, dest):
        self.dest = Path(dest)
        self.rows = {}
        self.folders = {}
        self.started = ""
        self.runs = []

    @property
    def path(self):
        return self.dest / SNAP / "state.json"

    @classmethod
    def load(cls, dest):
        st = cls(dest)
        if st.path.exists():
            data = json.loads(st.path.read_text(encoding="utf-8"))
            st.rows = data.get("rows", {})
            st.folders = data.get("folders", {})
            st.started = data.get("started", "")
            st.runs = data.get("runs", [])
        return st

    def save(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        data = {"started": self.started, "runs": self.runs,
                "folders": self.folders, "rows": self.rows}
        _write_atomic(self.path, json.dumps(data, indent=1, ensure_ascii=False, sort_keys=True),
                      encoding="utf-8")

    def folder_for(self, key, display, parent=""):
        """Stable folder name for key under parent; folders[key] holds parent/name."""
        if key in self.folders:
            return self.folders[key].rpartition("/")[2]
        prefix = parent + "/" if parent else ""
        taken = {v[len(prefix):].casefold() for v in self.folders.values()
                 if v.startswith(prefix) and "/" not in v[len(prefix):]}
        base = exfat_name(display)
        name, n = base, 1
        while name.casefold() in taken:
            n += 1
            name = f"{base} ({n})"
        self.folders[key] = prefix + name
        return name

    def upsert(self, key, **fields):
        row = self.rows.get(key)
        if row is None:
            row = self.rows[key] = {"status": "pending"}
        if row.get("status") == "done":
            fields.pop("status", None)
        row.update(fields)
        return row


def next_action(row, auth):
    if row.get("status") == "done" and row.get("auth") in (auth, "app"):
        return "skip"
    return "run"


def verdict(state, auth_modes):
    bad = [r for r in state.rows.values() if r.get("status") != "done"]
    if bad:
        return "incomplete", bad
    if all(r.get("auth") == "app" for r in state.rows.values()):
        return "complete", []
    return "complete-visible", []
