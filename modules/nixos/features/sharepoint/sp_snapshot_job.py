"""The one-off cloud run (`sharepoint-snapshot-job`): snapshot, pack to S3, power off.

Runs as root on a throwaway EC2 box whose shutdown behaviour is terminate,
with only the instance role for AWS. The sign-in comes from an SSM
parameter (the output of `rclone config show <remote>`), is written to
rclone.conf for the run and removed before the box powers off. Whatever
happens, the box ends powered off with the conf gone and job.log uploaded.
"""

import json
import os
import re
import signal
import subprocess
import sys
import threading
import traceback
from pathlib import Path

from sp_snapshot_pack import pack as _pack
from sp_snapshot_pack import s3_put
from sp_snapshot_state import SNAP

LOG_EVERY = 300  # seconds between job.log uploads
STOP_GRACE = 3600  # after SIGTERM, how long the snapshot gets to stop before SIGKILL
SIGNIN = 6


def say(msg):
    print(f"snapshot-job: {msg}", file=sys.stderr, flush=True)


def conf_path():
    cfg = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.environ.get("HOME", "/root"), ".config")
    return Path(cfg) / "rclone" / "rclone.conf"


def _write_conf(run, param, conf):
    """The SSM parameter into `conf` (0600); returns the remote's name."""
    r = run(["aws", "ssm", "get-parameter", "--name", param, "--with-decryption",
             "--query", "Parameter.Value", "--output", "text"],
            capture_output=True, text=True)
    if r.returncode:
        raise RuntimeError(f"aws ssm get-parameter {param} exited {r.returncode}")
    m = re.search(r"^\[([^\]\n]+)\]\s*$", r.stdout, re.M)
    if not m:
        raise RuntimeError(f"{param}: no [remote] section in the parameter")
    conf.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    conf.unlink(missing_ok=True)
    fd = os.open(conf, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(r.stdout if r.stdout.endswith("\n") else r.stdout + "\n")
    return m.group(1)


def _seed(run, bucket, root):
    dst = root / SNAP / "state.json"
    r = run(["aws", "s3", "cp", f"s3://{bucket}/seed/state.json", str(dst)],
            capture_output=True, text=True)
    say("seeded _snapshot/state.json" if r.returncode == 0
        else f"no seed (aws s3 cp exited {r.returncode}); starting fresh")


def _snapshot(popen, root, remote, conf, deadline_s):
    """Run the snapshot; SIGTERM at the deadline. Its exit code."""
    core = os.environ.get("SHAREPOINT_CORE", "sharepoint-core")
    env = dict(os.environ, SHAREPOINT_ACCOUNT_REMOTE=remote, RCLONE_CONFIG=str(conf))
    p = popen([core, "snapshot", str(root), "--foreground", "--allow-not-mount"], env=env)
    try:
        try:
            return p.wait(timeout=deadline_s)
        except subprocess.TimeoutExpired:
            say(f"deadline ({deadline_s}s) reached: stopping the snapshot")
            p.send_signal(signal.SIGTERM)
        try:
            return p.wait(timeout=STOP_GRACE)
        except subprocess.TimeoutExpired:
            say("snapshot did not stop: killing it")
            p.kill()
            return p.wait()
    except BaseException:  # the job itself is stopping (SIGTERM): stop the snapshot too
        if p.poll() is None:
            p.send_signal(signal.SIGTERM)
            try:
                p.wait(timeout=60)
            except subprocess.TimeoutExpired:
                p.kill()
        raise


def _on_term(signum, frame):
    say("SIGTERM: cleaning up and powering off")
    raise SystemExit(143)


class _LogUploader:
    def __init__(self, run, bucket, log, every):
        self.run, self.bucket, self.log, self.every = run, bucket, log, every
        self.stop = threading.Event()
        self.lock = threading.Lock()
        self.thread = threading.Thread(target=self._loop, daemon=True)

    def upload(self):
        with self.lock:
            try:
                r = self.run(["aws", "s3", "cp", str(self.log), f"s3://{self.bucket}/job.log"],
                             capture_output=True, text=True)
                if r.returncode:
                    say(f"job.log upload exited {r.returncode}")
            except OSError as e:
                say(f"job.log upload failed: {e}")

    def _loop(self):
        while not self.stop.wait(self.every):
            self.upload()

    def start(self):
        self.thread.start()

    def finish(self):
        self.stop.set()
        self.thread.join()
        self.upload()


def run_job(root, bucket, param, deadline_s, run=subprocess.run, popen=subprocess.Popen,
            log=Path("/var/log/snapshot-job.log"), pack=_pack, log_every=LOG_EVERY):
    root, conf = Path(root), conf_path()
    uploader = _LogUploader(run, bucket, Path(log), log_every)
    code = 1
    # The 24 h `shutdown` SIGTERMs the job: unwind through `finally` (conf
    # removed, job.log uploaded, poweroff) instead of dying on the spot.
    main = threading.current_thread() is threading.main_thread()
    old = signal.signal(signal.SIGTERM, _on_term) if main else None
    try:
        uploader.start()
        r = run(["shutdown", "-h", "+1440"])
        if r.returncode:
            say(f"shutdown -h +1440 exited {r.returncode}")
        root.mkdir(parents=True, exist_ok=True)
        (root / SNAP).mkdir(exist_ok=True)
        remote = _write_conf(run, param, conf)
        say(f"sign-in for remote {remote!r} written")
        _seed(run, bucket, root)
        code = _snapshot(popen, root, remote, conf, deadline_s)
        say(f"snapshot exited {code}")
        if code == SIGNIN:
            say("sign-in refused: not packing")
            return code
        try:
            manifest = pack(root, s3_put(bucket))
        except Exception:  # noqa: BLE001 - logged, the box still powers off
            say("pack failed:\n" + traceback.format_exc())
            return 1
        manifest["snapshot_exit"] = code
        r = run(["aws", "s3", "cp", "-", f"s3://{bucket}/manifest.json"],
                input=json.dumps(manifest, indent=1).encode())
        if r.returncode:
            say(f"manifest.json upload exited {r.returncode}")
            return 1
        say("manifest.json uploaded: done")
        return code
    except Exception:  # noqa: BLE001 - logged, the box still powers off
        say("failed:\n" + traceback.format_exc())
        code = 1
        return code
    finally:
        if main:
            signal.signal(signal.SIGTERM, signal.SIG_IGN)  # a second SIGTERM must not cut the cleanup short
        try:
            conf.unlink(missing_ok=True)
        except OSError as e:
            say(f"could not remove {conf}: {e}")
        uploader.finish()
        try:
            r = run(["poweroff"])
            if r.returncode:
                say(f"poweroff exited {r.returncode}")
        except OSError as e:
            say(f"poweroff failed: {e}")
        if main:
            signal.signal(signal.SIGTERM, old)
