"""Sealed entry files on disk, exactly as uploaded: <root>/<entry_id>/{meta,audio}.pdy.

The phone's layout, so apps/phone/grove/tools/diary_recover.py reads the brain's store
too. Files are ciphertext; they are still written 0600 inside a 0700 tree.
"""

import os
import re
import tempfile
from pathlib import Path

ENTRY_ID_RE = re.compile(r"[0-9A-HJKMNP-TV-Z]{26}")
FILES = {"meta": "meta.pdy", "audio": "audio.pdy"}


def valid_entry_id(entry_id: str) -> bool:
    return bool(ENTRY_ID_RE.fullmatch(entry_id))


def _fsync_dir(path: Path):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


class Store:
    def __init__(self, root):
        self.root = Path(root)
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)

    def path(self, entry_id: str, file: str) -> Path:
        if not valid_entry_id(entry_id) or file not in FILES:
            raise ValueError("bad entry id or file")
        return self.root / entry_id / FILES[file]

    def read(self, entry_id: str, file: str) -> bytes | None:
        try:
            return self.path(entry_id, file).read_bytes()
        except FileNotFoundError:
            return None

    def write(self, entry_id: str, file: str, data: bytes):
        """Atomic replace: temp file in the same dir, fsync, rename, fsync the dir."""
        target = self.path(entry_id, file)
        new_dir = not target.parent.exists()
        target.parent.mkdir(mode=0o700, exist_ok=True)
        if new_dir:
            _fsync_dir(self.root)
        fd, tmp = tempfile.mkstemp(dir=target.parent, prefix=f".{target.name}.", suffix=".tmp")
        try:
            with os.fdopen(fd, "wb") as f:
                f.write(data)
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp, target)
        except BaseException:
            try:
                os.unlink(tmp)
            except FileNotFoundError:
                pass
            raise
        _fsync_dir(target.parent)

    def delete(self, entry_id: str):
        """Purge: unlinks the entry's files and its directory (only files this store wrote)."""
        d = self.root / entry_id
        if not valid_entry_id(entry_id) or not d.is_dir():
            return
        for child in d.iterdir():
            if child.is_file() and not child.is_symlink():
                child.unlink()
        d.rmdir()
        _fsync_dir(self.root)
