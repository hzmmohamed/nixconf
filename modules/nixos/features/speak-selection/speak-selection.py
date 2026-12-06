"""speak-selection: read the selected text aloud (Kokoro, local, streamed).

    speak-selection [toggle]  speaking → stop; else speak the primary
                              selection (the clipboard if it is empty)
    speak-selection pause     pause / resume
    speak-selection stop      stop if speaking

One voice at a time: the speaker holds an flock on
$XDG_RUNTIME_DIR/speak-selection.pid (its pid inside) and leads its own
process group (itself + pw-cat), which stop and pause signal as a whole.

Environment (set by the speak-selection feature):
    SPEAK_MODEL     Kokoro model directory (self.ttsModels); "silence" in
                    tests synthesizes zeros
    SPEAK_SPEAKER   speaker id (8 = af_river)
    SPEAK_SPEED     1.0 = the model's pace
    SPEAK_THREADS   CPU threads for synthesis
    SPEAK_KEY       key shown in the notification ("Mod4+t")
"""
import array
import fcntl
import os
import queue
import signal
import subprocess
import sys
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import textprep  # noqa: E402

RUN = Path(os.environ.get("XDG_RUNTIME_DIR", "/tmp"))
PIDFILE = RUN / "speak-selection.pid"
PAUSED = RUN / "speak-selection.paused"
NOTIFY_ID = RUN / "speak-selection.notify"
KEY = os.environ.get("SPEAK_KEY", "Mod4+t")


# --- notifications (one, replaced in place, closed when speech ends) ---

def notify(body: str, transient: bool = False) -> None:
    args = ["notify-send", "--app-name=Speak selection", "--icon=audio-speakers",
            "--print-id", "Speak selection", body]
    if transient:
        args[1:1] = ["--expire-time=2500", "--transient"]
    else:
        args[1:1] = ["--expire-time=0"]
    try:
        old = NOTIFY_ID.read_text().strip()
        if old:
            args[1:1] = [f"--replace-id={old}"]
    except OSError:
        pass
    try:
        out = subprocess.run(args, capture_output=True, text=True, timeout=5).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return
    if out.isdigit() and not transient:
        NOTIFY_ID.write_text(out)


def close_notification() -> None:
    try:
        nid = NOTIFY_ID.read_text().strip()
        NOTIFY_ID.unlink()
    except OSError:
        return
    subprocess.run(["gdbus", "call", "--session", "--dest", "org.freedesktop.Notifications",
                    "--object-path", "/org/freedesktop/Notifications",
                    "--method", "org.freedesktop.Notifications.CloseNotification", nid],
                   capture_output=True, timeout=5)


# --- the running speaker ---

def running_pgid() -> int | None:
    """Process group of the live speaker, or None (stale pidfiles are ignored)."""
    try:
        fd = os.open(PIDFILE, os.O_RDONLY)
    except FileNotFoundError:
        return None
    try:
        fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
        fcntl.flock(fd, fcntl.LOCK_UN)
        return None  # nobody holds it
    except BlockingIOError:
        pid = int(os.read(fd, 32).decode().strip() or 0)
    finally:
        os.close(fd)
    try:
        return os.getpgid(pid)
    except (ProcessLookupError, ValueError):
        return None


def stop() -> None:
    pgid = running_pgid()
    if pgid is None:
        return
    # A stopped group ignores SIGTERM until continued.
    os.killpg(pgid, signal.SIGCONT)
    os.killpg(pgid, signal.SIGTERM)
    PAUSED.unlink(missing_ok=True)
    close_notification()


def pause() -> None:
    pgid = running_pgid()
    if pgid is None:
        return
    if PAUSED.exists():
        PAUSED.unlink()
        os.killpg(pgid, signal.SIGCONT)
        notify(f"Speaking · {KEY} to stop")
    else:
        os.killpg(pgid, signal.SIGSTOP)
        PAUSED.touch()
        notify(f"Paused · {KEY} to stop")


# --- speaking ---

def selection() -> str:
    for args in (["wl-paste", "--primary", "--no-newline"], ["wl-paste", "--no-newline"]):
        try:
            text = subprocess.run(args, capture_output=True, text=True, timeout=5).stdout
        except (OSError, subprocess.SubprocessError):
            text = ""
        if text.strip():
            return text
    return ""


def engine():
    """(sample_rate, synth(text) -> float32 bytes)."""
    model = os.environ.get("SPEAK_MODEL", "")
    if model == "silence":
        return 24000, lambda text: array.array("f", [0.0] * 2400).tobytes()
    import sherpa_onnx as so

    tts = so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(
        kokoro=so.OfflineTtsKokoroModelConfig(
            model=f"{model}/model.int8.onnx", voices=f"{model}/voices.bin",
            tokens=f"{model}/tokens.txt", data_dir=f"{model}/espeak-ng-data",
            lexicon=f"{model}/lexicon-us-en.txt", dict_dir=f"{model}/dict"),
        num_threads=int(os.environ.get("SPEAK_THREADS", "4")))))
    sid = int(os.environ.get("SPEAK_SPEAKER", "8"))
    speed = float(os.environ.get("SPEAK_SPEED", "1.0"))

    def synth(text: str) -> bytes:
        return array.array("f", tts.generate(text, sid=sid, speed=speed).samples).tobytes()

    return tts.sample_rate, synth


def speak(lock_fd: int) -> int:
    os.ftruncate(lock_fd, 0)
    os.write(lock_fd, f"{os.getpid()}\n".encode())
    PAUSED.unlink(missing_ok=True)

    text = selection()
    if not text.strip():
        notify("Nothing selected", transient=True)
        return 0
    parts = textprep.chunks(text)
    if not parts:
        notify("Nothing to read in the selection", transient=True)
        return 0

    notify(f"Speaking · {KEY} to stop")
    try:
        rate, synth = engine()
        audio: queue.Queue[bytes | None] = queue.Queue(maxsize=4)

        def produce():
            try:
                for part in parts:
                    audio.put(synth(part))
            finally:
                audio.put(None)

        threading.Thread(target=produce, daemon=True).start()
        player = subprocess.Popen(["pw-cat", "--playback", "--rate", str(rate), "--channels", "1",
                                   "--format", "f32", "-"], stdin=subprocess.PIPE)
        try:
            while (chunk := audio.get()) is not None:
                player.stdin.write(chunk)
                player.stdin.flush()
            player.stdin.close()
        except BrokenPipeError:
            pass
        player.wait()
    finally:
        close_notification()
    return 0


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else "toggle"
    if cmd == "stop":
        stop()
        return 0
    if cmd == "pause":
        pause()
        return 0
    if cmd != "toggle":
        print(__doc__, file=sys.stderr)
        return 2
    RUN.mkdir(parents=True, exist_ok=True)
    fd = os.open(PIDFILE, os.O_RDWR | os.O_CREAT, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        os.close(fd)
        stop()
        return 0
    try:
        os.setsid()
    except PermissionError:
        pass  # already a group leader
    return speak(fd)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
