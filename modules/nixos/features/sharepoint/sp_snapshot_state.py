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
# Names the snapshot itself uses: a site, library or list never gets one
# (compared case-insensitively; it takes the " (2)" suffix instead).
TOP_RESERVED = (SNAP, "README.txt")  # directly under <dest>
SITE_RESERVED = ("_lists", "_subsites")  # directly under a site folder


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

    def folder_for(self, key, display, parent="", reserved=None):
        """Stable folder name for key under parent; folders[key] holds parent/name.
        `reserved` names count as taken (default: TOP_RESERVED at the top)."""
        if key in self.folders:
            return self.folders[key].rpartition("/")[2]
        prefix = parent + "/" if parent else ""
        taken = {v[len(prefix):].casefold() for v in self.folders.values()
                 if v.startswith(prefix) and "/" not in v[len(prefix):]}
        if reserved is None:
            reserved = () if parent else TOP_RESERVED
        taken |= {r.casefold() for r in reserved}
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
    if not state.rows:  # nothing discovered: all([]) would otherwise claim completeness
        return "incomplete", []
    bad = [r for r in state.rows.values() if r.get("status") != "done"]
    if bad:
        return "incomplete", bad
    if all(r.get("auth") == "app" for r in state.rows.values()):
        return "complete", []
    return "complete-visible", []


MANIFEST_COLUMNS = [
    "site", "site_url", "kind", "name", "folder", "upstream_bytes",
    "files_or_items", "bytes", "attachments", "status", "error_class", "auth", "last_attempt",
]

NOT_INCLUDED = [
    "older file versions",
    "site pages as pages",
    "Teams chat and channel messages",
    "OneDrives",
    "Loop workspaces (My workspace)",
    "list item attachments",
    "permissions and sharing",
    "the Preservation Hold Library",
]


def _attachments(r):
    """Lists only: whether any item has attachments (not copied), once exported."""
    if r.get("kind") != "list" or not isinstance(r.get("attachments"), bool):
        return ""
    return "true" if r["attachments"] else "false"


def _manifest_row(r):
    site_only = r.get("kind") == "site"  # a site that could not be accessed has no counts
    return [r.get("site", ""), r.get("site_url", ""), r.get("kind", ""), r.get("name", ""),
            r.get("folder", ""), r.get("upstream_bytes", ""),
            "" if site_only else r.get("files", ""), "" if site_only else r.get("bytes", ""),
            _attachments(r), r.get("status", ""), r.get("error_class", ""), r.get("auth", ""),
            r.get("last_attempt", "")]


def write_manifest(dest, state):
    buf = io.StringIO(newline="")
    w = csv.writer(buf, lineterminator="\r\n")
    w.writerow(MANIFEST_COLUMNS)
    for r in sorted(state.rows.values(), key=lambda r: r.get("folder", "")):
        w.writerow(_manifest_row(r))
    path = Path(dest) / SNAP / "manifest.csv"
    path.parent.mkdir(parents=True, exist_ok=True)
    _write_atomic(path, buf.getvalue(), encoding="utf-8", newline="")


def _sum(rows, field):
    return sum(r.get(field) or 0 for r in rows)


def render_readme(state):
    rows = list(state.rows.values())
    auths = {r.get("auth") for r in rows if r.get("auth")}
    v, bad = verdict(state, auths)
    sites = {k.split(":")[1] for k in state.rows if ":" in k}  # by id: display names repeat
    libs = [r for r in rows if r.get("kind") == "library"]
    lists = [r for r in rows if r.get("kind") == "list"]
    if not rows:
        first = "INCOMPLETE: nothing was discovered or copied (see _snapshot/manifest.csv)."
    elif v == "incomplete":
        first = (f"INCOMPLETE: {len(bad)} of {len(rows)} items were not copied "
                 "(see the list below and _snapshot/manifest.csv).")
    elif v == "complete-visible":
        n = len(sites)
        first = (f"Complete for what the account used could see ({n} site{'' if n == 1 else 's'}). "
                 "Sites and folders it cannot see are not included.")
    else:
        first = "Complete: every site in the tenant, as seen by the backup app."
    ends = [r.get("ended") for r in state.runs if r.get("ended")]
    lines = [
        first, "",
        f"First run: {state.started or '-'}",
        f"Last run: {ends[-1] if ends else '-'}",
        f"Sign-in modes used: {', '.join(sorted(auths)) or '-'}",
        f"Sites: {len(sites)}, libraries: {len(libs)}, lists: {len(lists)}",
        f"Files: {_sum(libs, 'files')}, bytes copied: {_sum(libs, 'bytes')}",
        "The size estimate in _snapshot/plan.json is each site's storage, counted once per site "
        "collection: it includes older versions and the recycle bin, so the files here are less.",
        "", "Not included:", *[f"- {s}" for s in NOT_INCLUDED], "",
        "File names: characters exFAT cannot store (: ? * \" < > | \\) were replaced "
        "with full-width look-alikes (：？＊＂＜＞｜＼).",
        "", "This drive is not encrypted.",
    ]
    if bad:
        lines += ["", "Not copied:"]
        lines += [f"{r.get('folder', '')} — {r.get('status', '')} — {r.get('error_class', '')}"
                  for r in sorted(bad, key=lambda r: r.get("folder", ""))]
    return "\r\n".join(lines) + "\r\n"


def write_readme(dest, state):
    _write_atomic(Path(dest) / "README.txt", render_readme(state), encoding="utf-8", newline="")
