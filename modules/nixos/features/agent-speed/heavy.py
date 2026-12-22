"""heavy: run a test suite, build or typecheck in one of the machine's heavy
slots, so parallel agents queue instead of thrashing the CPU.

    heavy <cmd> [args…]        run argv in a slot
    heavy -c '<shell>'         run a shell command line in a slot (bash -c)

A counting semaphore over flock'd slot files (/run/agent-heavy/slot-N, shared
by every user; HEAVY_DIR overrides). Slots: half the cores, HEAVY_SLOTS
overrides (D2). A free slot is taken at once; when all are busy, one thread
blocks on each slot and the first lock granted wins: no polling. The slot is
held by this process and released when the command exits (or this process
dies). Queue and run time go to ~/.local/state/agent-time/heavy.jsonl (the
command is kept only in its normalised form) for `agent-time scan`.

Replaces the single `flock /tmp/claude-1000/heavy.lock` (and tsc.lock) that
briefs used: that is one slot machine-wide.
"""
import fcntl
import os
import random
import signal
import subprocess
import sys
import threading
import time

import speedlib as sl


def _open(path):
    fd = os.open(path, os.O_RDONLY | os.O_CREAT | os.O_CLOEXEC, 0o666)
    try:
        os.fchmod(fd, 0o666)  # another user's agent opens the same slot
    except OSError:
        pass
    return fd


def acquire(n, d):
    """-> (fd, slot index, seconds queued). Blocks until a slot is free."""
    os.makedirs(d, exist_ok=True)
    order = list(range(n))
    random.shuffle(order)
    fds = {}
    for i in order:
        fd = _open(os.path.join(d, "slot-%d" % i))
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            for other in fds.values():
                os.close(other)
            return fd, i, 0.0
        except OSError:
            fds[i] = fd
    t0 = time.monotonic()
    won = threading.Event()
    winner = []
    guard = threading.Lock()

    def wait(i, fd):
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
        except OSError:
            return
        with guard:
            if not winner:
                winner.append((fd, i))
                won.set()
                return
        os.close(fd)  # another slot won meanwhile: give this one back

    for i, fd in fds.items():
        threading.Thread(target=wait, args=(i, fd), daemon=True).start()
    try:
        while not won.wait(3600):
            pass
    except KeyboardInterrupt:
        sys.exit(130)
    fd, i = winner[0]
    return fd, i, time.monotonic() - t0


def main(argv):
    args = argv[1:]
    if not args or args[0] in ("-h", "--help"):
        sys.stdout.write(__doc__)
        return 0 if args else 2
    if args[0] == "--":
        args = args[1:]
    if args[:1] == ["-c"]:
        if len(args) < 2:
            sys.stderr.write("heavy: -c needs a command line\n")
            return 2
        cmd = ["bash", "-c", args[1]] + args[2:]
        text = args[1]
    else:
        cmd = args
        text = " ".join(args)
    n = sl.heavy_slots()
    fd, slot, queued = acquire(n, sl.heavy_dir())
    if queued >= 1:
        sys.stderr.write("heavy: waited %.0f s for a slot (%d slots busy)\n" % (queued, n))
    t0 = time.monotonic()
    try:
        child = subprocess.Popen(cmd)
    except OSError as e:
        sys.stderr.write("heavy: %s: %s\n" % (cmd[0], e.strerror))
        return 127

    def forward(sig, _frame):
        try:
            child.send_signal(sig)
        except OSError:
            pass

    for s in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        signal.signal(s, forward)
    while True:
        try:
            rc = child.wait()
            break
        except InterruptedError:
            continue
    run = time.monotonic() - t0
    os.close(fd)
    try:
        sl.log_event("heavy", {"queue_s": round(queued, 2), "run_s": round(run, 2), "exit": rc,
                               "slots": n, "slot": slot, "norm": sl.norm(text)})
    except OSError:
        pass
    return rc if rc >= 0 else 128 - rc


if __name__ == "__main__":
    sys.exit(main(sys.argv))
