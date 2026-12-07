"""`sharepoint snapshot`: copy one library with rclone, then check it. Stdlib only.

rclone copy only ever adds to the destination: never sync, nothing is deleted.
"""
import subprocess
from pathlib import Path

import sharepoint_core as core
import sp_snapshot_discover as discover

LOCAL_ENCODING = "Slash,LtGt,DoubleQuote,Colon,Question,Asterisk,Pipe,BackSlash,Ctl,RightSpace,RightPeriod,InvalidUtf8,Dot"
COPY_FLAGS = [
    "--local-encoding", LOCAL_ENCODING, "--ignore-size", "--ignore-checksum", "--modify-window", "1s",
    "--transfers", "4", "--tpslimit", "8", "--retries", "5", "--low-level-retries", "20",
    "--onedrive-expose-onenote-files", "--use-json-log", "--log-level", "NOTICE",
    "--stats", "24h", "--stats-log-level", "NOTICE"]
MAX_SHOWN = 20  # the row cap for error messages and missing names

CURRENT_CHILD = None  # the running rclone copy, for a SIGTERM handler to terminate


def remote_spec(auth, drive_id):
    remote = discover.app_remote() if auth == "app" else (core.account_remote() or "sharepoint-account")
    return f"{remote},drive_id={drive_id},drive_type=documentLibrary:"


def copy_library(spec, dest_dir, log, popen=subprocess.Popen):
    global CURRENT_CHILD
    argv = ["rclone", "copy", spec, str(dest_dir), *COPY_FLAGS, "--log-file", str(log)]
    CURRENT_CHILD = popen(argv, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        code = CURRENT_CHILD.wait()
    finally:
        CURRENT_CHILD = None
    lines = core.read_log(log)
    stats = core.parse_stats(lines)
    errors = [str(x.get("msg", "")) for x in lines if x.get("level") == "error"]
    error_class, _ = core.classify(lines)
    if code != 0 and error_class is None:
        error_class = "other"
    return {"exit": code, "files": stats["transferred"], "bytes": stats["bytes"],
            "error_class": error_class, "errors": errors[:MAX_SHOWN]}


def _lsf(target, *extra):
    r = subprocess.run(["rclone", "lsf", "-R", "--files-only", *extra, str(target)],
                       capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"rclone lsf failed ({r.returncode}): {r.stderr.strip()[:200]}")
    return {x for x in r.stdout.splitlines() if x}


def verify_library(spec, dest_dir):
    """Upstream file names missing locally: sorted, at most MAX_SHOWN. Raises
    when either listing fails (never 'nothing missing' on an error)."""
    upstream = _lsf(spec, "--onedrive-expose-onenote-files")
    local = _lsf(dest_dir, "--local-encoding", LOCAL_ENCODING)
    return sorted(upstream - local)[:MAX_SHOWN]
