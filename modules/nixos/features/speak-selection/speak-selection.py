"""speak-selection: read the selected text aloud (Kokoro, local, streamed).

    speak-selection [toggle]  speaking → stop; else speak the primary
                              selection (the clipboard if it is empty)
    speak-selection pause     pause / resume
    speak-selection stop      stop if speaking
    speak-selection file <f>  speak a .txt/.md/.pdf file (stops what is
                              speaking first; the same keys stop/pause it)
    speak-selection render <f>
                              write <f> as speech to <f-stem>.opus next to
                              it, in the background (silent, no lock)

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
import re
import signal
import subprocess
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import textprep  # noqa: E402

RUN = Path(os.environ.get("XDG_RUNTIME_DIR", "/tmp"))
PIDFILE = RUN / "speak-selection.pid"
PAUSED = RUN / "speak-selection.paused"
NOTIFY_ID = RUN / "speak-selection.notify"
KEY = os.environ.get("SPEAK_KEY", "Mod4+t")


# --- notifications (one, replaced in place, closed when speech ends) ---

def notify(body: str, transient: bool = False, idfile: Path = NOTIFY_ID,
           title: str = "Speak selection") -> None:
    args = ["notify-send", "--app-name=Speak selection", "--icon=audio-speakers",
            "--print-id", title, body]
    if transient:
        args[1:1] = ["--expire-time=2500", "--transient"]
    else:
        args[1:1] = ["--expire-time=0"]
    try:
        old = idfile.read_text().strip()
        if old:
            args[1:1] = [f"--replace-id={old}"]
    except OSError:
        pass
    try:
        out = subprocess.run(args, capture_output=True, text=True, timeout=5).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return
    if out.isdigit() and not transient:
        idfile.write_text(out)


def close_notification(idfile: Path = NOTIFY_ID) -> None:
    try:
        nid = idfile.read_text().strip()
        idfile.unlink()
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


def file_text(path: str) -> str:
    """A text/Markdown file as is; a PDF as its text, words split at line
    ends joined again."""
    if path.lower().endswith(".pdf"):
        text = subprocess.run(["pdftotext", "-enc", "UTF-8", path, "-"],
                              capture_output=True, text=True, timeout=300).stdout
        return re.sub(r"(\w)-\n(\w)", r"\1\2", text)
    return Path(path).read_text(encoding="utf-8", errors="replace")


def hms(sec: float) -> str:
    m, s = divmod(int(sec), 60)
    h, m = divmod(m, 60)
    return f"{h} h {m:02d} min" if h else f"{m} min {s:02d} s" if m else f"{s} s"


def render(path: str) -> int:
    """<path> as Opus speech next to it, written to a hidden .part file first."""
    src = Path(path)
    out = src.with_suffix(".opus")
    idfile = RUN / f"speak-selection-render-{os.getpid()}.notify"
    title = f"Audio file · {out.name}"
    try:
        parts = textprep.chunks(file_text(path))
    except (OSError, subprocess.SubprocessError) as e:
        notify(f"Could not read {src.name}: {e}", idfile=idfile, title=title)
        return 1
    if not parts:
        notify(f"Nothing to read in {src.name}", transient=True, idfile=idfile, title=title)
        return 0
    try:
        os.nice(10)  # leave the desk responsive; this may take a while
    except OSError:
        pass
    notify(f"Rendering · 0 of {len(parts)}", idfile=idfile, title=title)
    tmp = out.with_name(f".{out.name}.part")
    t0 = shown = time.monotonic()
    samples = 0
    rate, synth = engine()
    enc = subprocess.Popen(["ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-f", "f32le",
                            "-ar", str(rate), "-ac", "1", "-i", "-", "-c:a", "libopus",
                            "-b:a", "32k", "-application", "voip", "-f", "ogg", str(tmp)],
                           stdin=subprocess.PIPE)
    try:
        for i, part in enumerate(parts, 1):
            pcm = synth(part)
            samples += len(pcm) // 4
            enc.stdin.write(pcm)
            if time.monotonic() - shown > 5:
                shown = time.monotonic()
                notify(f"Rendering · {i} of {len(parts)} · {hms(samples / rate)} so far",
                       idfile=idfile, title=title)
        enc.stdin.close()
        ok = enc.wait() == 0
    except BrokenPipeError:
        ok = False
        enc.wait()
    if not ok:
        tmp.unlink(missing_ok=True)
        notify("Rendering failed (ffmpeg)", idfile=idfile, title=title)
        return 1
    os.replace(tmp, out)
    took = time.monotonic() - t0
    notify(f"Ready · {hms(samples / rate)} of speech, rendered in {hms(took)}",
           idfile=idfile, title=title)
    print(f"{out}: {samples / rate:.0f} s of speech in {took:.0f} s", file=sys.stderr)
    return 0


def speak(lock_fd: int, text: str | None = None) -> int:
    os.ftruncate(lock_fd, 0)
    os.write(lock_fd, f"{os.getpid()}\n".encode())
    PAUSED.unlink(missing_ok=True)

    text = selection() if text is None else text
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
    if cmd == "render" and len(argv) == 3:
        RUN.mkdir(parents=True, exist_ok=True)
        return render(argv[2])
    if cmd not in ("toggle", "file") or (cmd == "file") != (len(argv) == 3):
        print(__doc__, file=sys.stderr)
        return 2
    RUN.mkdir(parents=True, exist_ok=True)
    fd = os.open(PIDFILE, os.O_RDWR | os.O_CREAT, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        stop()
        if cmd == "toggle":
            os.close(fd)
            return 0
        fcntl.flock(fd, fcntl.LOCK_EX)  # a file replaces what was speaking
    text = None
    if cmd == "file":
        try:
            text = file_text(argv[2])
        except (OSError, subprocess.SubprocessError) as e:
            notify(f"Could not read {Path(argv[2]).name}: {e}", transient=True)
            return 1
    try:
        os.setsid()
    except PermissionError:
        pass  # already a group leader
    return speak(fd, text)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
