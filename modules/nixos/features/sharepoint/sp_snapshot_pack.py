"""Pack a snapshot tree into tar+zstd parts for S3 (`sharepoint snapshot` in AWS)."""

import hashlib
import io
import re
import subprocess
from datetime import datetime, timezone
from pathlib import Path

from sp_snapshot_state import SNAP

PART_BYTES = 2**30
README = "README.txt"
EXCLUDES = (f"{SNAP}/lock", f"{SNAP}/incoming")


def slug(folder):
    return re.sub(r"[^A-Za-z0-9._-]", "_", folder)[:60] or "_"


def archives(root):
    """(name, members) per archive: one per top-level folder, then the snapshot's own."""
    root = Path(root)
    tops = sorted(p.name for p in root.iterdir() if p.name not in (SNAP, README))
    out = [(f"{i:03d}-{slug(t)}", [t]) for i, t in enumerate(tops)]
    members = [SNAP] + ([README] if (root / README).exists() else [])
    out.append((f"{len(tops):03d}-{SNAP}", members))
    return out


class _Part(io.RawIOBase):
    """Reads at most `limit` bytes from `src`, hashing and counting them."""

    def __init__(self, src, limit):
        self.src, self.left = src, limit
        self.sha, self.bytes = hashlib.sha256(), 0

    def readable(self):
        return True

    def readinto(self, b):
        n = self.src.readinto(memoryview(b)[: self.left]) if self.left else 0
        n = n or 0
        self.left -= n
        self.bytes += n
        self.sha.update(memoryview(b)[:n])
        return n


def _pack_one(root, name, members, put, part_bytes):
    tar = subprocess.Popen(
        ["tar", "--anchored", *(f"--exclude={e}" for e in EXCLUDES), "-C", str(root), "-cf", "-", "--", *members],
        stdout=subprocess.PIPE,
    )
    zstd = subprocess.Popen(["zstd", "-q", "-3", "-T0", "-c"], stdin=tar.stdout, stdout=subprocess.PIPE)
    tar.stdout.close()
    src = io.BufferedReader(zstd.stdout, buffer_size=1 << 20)
    parts = []
    try:
        while not parts or src.peek(1):
            key = f"archives/{name}.tar.zst.{len(parts):04d}"
            part = _Part(src, part_bytes)
            put(key, io.BufferedReader(part, buffer_size=1 << 20))
            if part.left and src.peek(1):
                raise RuntimeError(f"{key}: upload did not read the whole part")
            parts.append({"key": key, "bytes": part.bytes, "sha256": part.sha.hexdigest()})
    finally:
        src.close()
        zstd_rc, tar_rc = zstd.wait(), tar.wait()
    if tar_rc or zstd_rc:
        raise RuntimeError(f"{name}: tar exited {tar_rc}, zstd exited {zstd_rc}")
    return parts


def pack(root, put, part_bytes=PART_BYTES):
    root = Path(root)
    arcs = [
        {"name": n, "members": m, "parts": _pack_one(root, n, m, put, part_bytes)}
        for n, m in archives(root)
    ]
    return {
        "version": 1,
        "created": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "part_bytes": part_bytes,
        "archives": arcs,
    }


def s3_put(bucket):
    def put(key, stream):
        p = subprocess.Popen(
            ["aws", "s3", "cp", "-", f"s3://{bucket}/{key}", "--expected-size", str(PART_BYTES)],
            stdin=subprocess.PIPE,
        )
        try:
            while chunk := stream.read(1 << 20):
                p.stdin.write(chunk)
        finally:
            p.stdin.close()
            rc = p.wait()
        if rc:
            raise RuntimeError(f"aws s3 cp {key} exited {rc}")

    return put
