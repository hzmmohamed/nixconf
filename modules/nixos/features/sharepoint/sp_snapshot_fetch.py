"""`sharepoint snapshot-fetch|snapshot-unpack`: bring the parts a snapshot job
left on S3 (sp_snapshot_pack.py) down to the drive in capped rounds, then
unpack them into the snapshot layout. Stdlib only.

Everything lives in <dest>/_snapshot/incoming/: manifest.json, the parts, and
progress.json = {"verified": {key: sha256}, "unpacked": [archive name]}.
Unpack deletes nothing on the drive but its own parts there.

Exit codes: 0 done, 1 error or incomplete, 4 drive gone, 5 lock held,
7 budget reached (whole parts only).
"""
import hashlib
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path

import sp_snapshot as snap
import sp_snapshot_state as state_mod

MANIFEST = "manifest.json"
PROGRESS = "progress.json"
UNITS = {"": 1, "K": 2**10, "M": 2**20, "G": 2**30, "T": 2**40}


def parse_size(s):
    """`20G`, `500M`, `4096`: powers of 1024."""
    m = re.fullmatch(r"(\d+)([KMGT]?)", s.strip().upper())
    if not m:
        raise ValueError(f"not a size: {s!r} (e.g. 20G, 500M)")
    return int(m.group(1)) * UNITS[m.group(2)]


def _mib(n):
    return f"{n / 2**20:.1f} MiB"


def _incoming(dest):
    return Path(dest) / state_mod.SNAP / "incoming"


def _part_path(inc, key):
    return inc / Path(key).name


def _write_json(path, obj):
    tmp = path.with_name(path.name + ".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=1)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def _load_progress(inc):
    """progress.json, or a fresh one; ValueError when it is unreadable."""
    path = inc / PROGRESS
    try:
        p = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return {"verified": {}, "unpacked": []}
    except (ValueError, UnicodeDecodeError) as e:
        raise ValueError(f"{path} is corrupt ({e})") from None
    if not (isinstance(p, dict) and isinstance(p.get("verified", {}), dict)
            and isinstance(p.get("unpacked", []), list)):
        raise ValueError(f"{path} is corrupt (not a progress record)")
    return {"verified": dict(p.get("verified") or {}), "unpacked": list(p.get("unpacked") or [])}


def _load_manifest(path):
    """The manifest at path; ValueError when it is unreadable or not version 1."""
    try:
        m = json.loads(Path(path).read_text(encoding="utf-8"))
    except (ValueError, UnicodeDecodeError) as e:
        raise ValueError(f"{path} is corrupt ({e})") from None
    if not isinstance(m, dict) or m.get("version") != 1 or not isinstance(m.get("archives"), list):
        raise ValueError(f"{path}: not a version 1 manifest")
    try:
        for a in m["archives"]:
            a["name"], [(p["key"], p["bytes"], p["sha256"]) for p in a["parts"]]
    except (KeyError, TypeError) as e:
        raise ValueError(f"{path}: malformed archive entry ({e!r})") from None
    return m


def _created(path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8")).get("created") or "unknown"
    except (OSError, ValueError, UnicodeDecodeError, AttributeError):
        return "unreadable"


def _sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def _have(inc, part, prog):
    """A verified part still on the drive, whole."""
    p = _part_path(inc, part["key"])
    return prog["verified"].get(part["key"]) == part["sha256"] and p.is_file() and p.stat().st_size == part["bytes"]


def _adopt(inc, raw, manifest, prog, restart):
    """Install a freshly fetched manifest; True when it may go ahead. A
    different one (a new job) is refused unless `restart`: then only the
    parts it lists with the same hash are kept, and nothing counts as unpacked."""
    old = inc / MANIFEST
    if old.exists() and old.read_bytes() != raw:
        if not restart:
            print(f"The bucket's snapshot (created {manifest.get('created') or 'unknown'}) is not the one "
                  f"on the drive (created {_created(old)}). Nothing was changed. To drop the drive's "
                  "fetch and start the bucket's, run snapshot-fetch again with --restart.", flush=True)
            return False
        print("--restart: starting the bucket's snapshot over (parts with the same content are kept).",
              flush=True)
        keep = {p["key"]: p["sha256"] for a in manifest["archives"] for p in a["parts"]}
        names = {Path(k).name for k in keep}
        prog["verified"] = {k: v for k, v in prog["verified"].items() if keep.get(k) == v}
        prog["unpacked"] = []
        for f in inc.iterdir():
            if f.is_file() and not f.is_symlink() and f.name not in (MANIFEST, PROGRESS) and f.name not in names:
                f.unlink()
    _write_json(inc / PROGRESS, prog)
    tmp = inc / (MANIFEST + ".tmp")
    tmp.write_bytes(raw)
    os.replace(tmp, old)
    return True


def _fetch_part(inc, get, part, prog, left, label=""):
    """Download one part, verify it, and once more if the copy is bad.
    Returns (code or None, bytes transferred)."""
    key, path = part["key"], _part_path(inc, part["key"])
    tmp = path.with_name(path.name + ".tmp")
    spent = 0
    for attempt in (1, 2):
        if left is not None and part["bytes"] > left - spent:
            _budget_stop(part, left - spent)
            return 7, spent
        print(f"{label}{key} {_mib(part['bytes'])}", flush=True)
        try:
            get(key, tmp)
        except Exception as e:  # noqa: BLE001  (aws exit, network: the run stops, a re-run resumes)
            tmp.unlink(missing_ok=True)
            print(f"Could not fetch {key}: {e}", flush=True)
            return 1, spent
        spent += tmp.stat().st_size
        if tmp.stat().st_size == part["bytes"] and _sha256(tmp) == part["sha256"]:
            os.replace(tmp, path)
            prog["verified"][key] = part["sha256"]
            _write_json(inc / PROGRESS, prog)
            print(f"{label}{key} verified", flush=True)
            return None, spent
        tmp.unlink()
        print(f"{key}: the download does not match the manifest" + (", fetching it again." if attempt == 1
                                                                     else " twice: stopping."), flush=True)
    return 1, spent


def _budget_stop(part, left):
    print(f"Budget reached: the next part, {part['key']}, is {_mib(part['bytes'])} and "
          f"{_mib(max(left, 0))} of this round's budget is left. Run snapshot-fetch again "
          "(another day) to carry on.", flush=True)


def fetch(dest, get, max_bytes, restart=False):
    """Fetch the parts not yet on the drive, in manifest order, whole parts
    within `max_bytes` (None: no cap). `restart` lets a different manifest
    (a new job) replace the drive's."""
    dest = Path(dest)
    lock = snap._lock(dest)
    if lock is None:
        return 5
    try:
        with tempfile.TemporaryDirectory(prefix="sp-manifest-") as t:
            try:
                get(MANIFEST, Path(t) / MANIFEST)
                raw = (Path(t) / MANIFEST).read_bytes()
                manifest = _load_manifest(Path(t) / MANIFEST)
            except Exception as e:  # noqa: BLE001
                print(f"Could not fetch {MANIFEST} ({e}): has the snapshot job finished?", flush=True)
                return 1
        inc = _incoming(dest)
        inc.mkdir(exist_ok=True)
        try:
            prog = _load_progress(inc)
        except ValueError as e:
            print(f"{e}: move it aside and run snapshot-fetch again.", flush=True)
            return 1
        if not _adopt(inc, raw, manifest, prog, restart):
            return 1
        left, fetched = max_bytes, 0
        todo = [p for a in manifest["archives"] if a["name"] not in prog["unpacked"]
                for p in a["parts"] if not _have(inc, p, prog)]
        for i, part in enumerate(todo, 1):
            code, spent = _fetch_part(inc, get, part, prog, left, f"[{i}/{len(todo)}] ")
            fetched += spent
            if left is not None:
                left -= spent
            if code is not None:
                print(f"Fetched {_mib(fetched)} this round.", flush=True)
                return code
        print(f"All parts are on the drive ({_mib(fetched)} fetched this round): run snapshot-unpack.",
              flush=True)
        return 0
    finally:
        lock.close()


def _extract(dest, inc, arc):
    zstd = subprocess.Popen(["zstd", "-q", "-d", "-c"], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    tar = subprocess.Popen(["tar", "-x", "-C", str(dest), "-f", "-"], stdin=zstd.stdout)
    zstd.stdout.close()
    try:
        for part in arc["parts"]:
            with open(_part_path(inc, part["key"]), "rb") as f:
                while chunk := f.read(1 << 20):
                    zstd.stdin.write(chunk)
    except BrokenPipeError:
        pass
    finally:
        try:
            zstd.stdin.close()
        except BrokenPipeError:
            pass
        zstd_rc, tar_rc = zstd.wait(), tar.wait()
    if zstd_rc or tar_rc:
        print(f"{arc['name']}: zstd exited {zstd_rc}, tar exited {tar_rc}; nothing recorded, "
              "run snapshot-unpack again.", flush=True)
        return False
    return True


def unpack(dest):
    """Extract every archive not yet unpacked, in order, once all their parts
    are on the drive; each archive's parts are deleted after it is recorded."""
    dest = Path(dest)
    lock = snap._lock(dest)
    if lock is None:
        return 5
    try:
        inc = _incoming(dest)
        try:
            manifest = _load_manifest(inc / MANIFEST)
            prog = _load_progress(inc)
        except FileNotFoundError:
            print(f"No {inc / MANIFEST}: run snapshot-fetch first.", flush=True)
            return 1
        except ValueError as e:
            print(f"{e}. Nothing was unpacked.", flush=True)
            return 1
        todo = [a for a in manifest["archives"] if a["name"] not in prog["unpacked"]]
        missing = [p["key"] for a in todo for p in a["parts"] if not _have(inc, p, prog)]
        if missing:
            print(f"{len(missing)} part(s) not fetched yet, first {missing[0]}: run snapshot-fetch "
                  "until it exits 0. Nothing was unpacked.", flush=True)
            return 1
        for arc in todo:
            print(f"Unpacking {arc['name']} ({len(arc['parts'])} part(s)).", flush=True)
            if not _extract(dest, inc, arc):
                return 1
            prog["unpacked"].append(arc["name"])
            _write_json(inc / PROGRESS, prog)
            for p in arc["parts"]:
                _part_path(inc, p["key"]).unlink()
        print(f"Unpacked {len(todo)} archive(s): the snapshot is on {dest}.", flush=True)
        return 0
    finally:
        lock.close()


def s3_get(bucket):
    def get(key, path):
        r = subprocess.run(["aws", "s3", "cp", f"s3://{bucket}/{key}", str(path), "--only-show-errors"])
        if r.returncode:
            raise RuntimeError(f"aws s3 cp s3://{bucket}/{key} exited {r.returncode}")

    return get
