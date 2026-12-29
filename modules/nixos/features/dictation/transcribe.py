"""transcribe: an audio or video file -> <name>.txt next to it (a name that
is taken is never overwritten: "<name> (transcript).txt"). Stdlib only.

    transcribe <file>

Sends the audio to the first reachable whisper.cpp server (the dictation
`servers`, dictation-server on butternut) as 16 kHz mono MP3 (32 kb/s:
~14 MB an hour, so a long recording is cheap over the tailnet), language
detected by Whisper. The text is split into paragraphs at pauses.

No server reachable: this machine runs its own whisper-server for the one
file (Whisper small, Vulkan iGPU or CPU, the dictation feature's offline
model; slower and less accurate than butternut's large-v3-turbo) and stops
it afterwards. Without a local model: a notification says so.

Environment (set by the dictation feature):
    TRANSCRIBE_SERVERS   space-separated base URLs, tried in order
    TRANSCRIBE_PROMPT    Whisper initial prompt (the fleet vocabulary)
    TRANSCRIBE_LOCAL_SERVER, TRANSCRIBE_LOCAL_MODEL, TRANSCRIBE_VAD_MODEL,
    TRANSCRIBE_THREADS   the local fallback (unset: no fallback)
"""
import itertools
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

PAUSE_SEC = 1.5  # a pause this long starts a paragraph
MAX_PARA = 700  # a long paragraph also breaks at its next sentence end
APP = "Transcribe"


def notify(title, body, nid=None, persistent=False):
    args = ["notify-send", f"--app-name={APP}", "--icon=audio-input-microphone", "--print-id",
            f"--expire-time={0 if persistent else 8000}"]
    if nid:
        args.append(f"--replace-id={nid}")
    try:
        out = subprocess.run(args + [title, body], capture_output=True, text=True, timeout=5).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return nid
    return out if out.isdigit() else nid


def reachable(url, timeout=20):
    """GET / (the server's readiness probe); a cold server loads meanwhile."""
    try:
        with urllib.request.urlopen(url.rstrip("/") + "/", timeout=timeout):
            return True
    except OSError:
        return False


def local_server():
    """(process, url) of a whisper-server for this run, or None."""
    exe, model = os.environ.get("TRANSCRIBE_LOCAL_SERVER"), os.environ.get("TRANSCRIBE_LOCAL_MODEL")
    if not exe or not model:
        return None
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    args = [exe, "--host", "127.0.0.1", "--port", str(port), "--model", model,
            "--threads", os.environ.get("TRANSCRIBE_THREADS", "4"), "--suppress-nst"]
    if os.environ.get("TRANSCRIBE_VAD_MODEL"):
        args += ["--vad", "--vad-model", os.environ["TRANSCRIBE_VAD_MODEL"]]
    try:
        proc = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL)
    except OSError:
        return None
    url = f"http://127.0.0.1:{port}"
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline and proc.poll() is None:
        if reachable(url, timeout=2):
            return proc, url
        time.sleep(0.2)
    proc.kill()
    proc.wait()
    return None


def paragraphs(segments):
    """Whisper's segments joined into paragraphs at pauses (and long runs)."""
    paras, cur, last_end = [], [], None
    for s in segments:
        text = (s.get("text") or "").strip()
        if not text:
            continue
        long_run = sum(len(t) + 1 for t in cur) > MAX_PARA and cur[-1][-1:] in ".?!…"
        if cur and ((last_end is not None and s.get("start", 0) - last_end >= PAUSE_SEC) or long_run):
            paras.append(" ".join(cur))
            cur = []
        cur.append(text)
        last_end = s.get("end", last_end)
    if cur:
        paras.append(" ".join(cur))
    return paras


def free_name(out):
    """`out`, or "<name> (transcript).txt", "(transcript 2)"... when taken."""
    names = (out.with_name(f"{out.stem} (transcript{f' {n}' if n > 1 else ''}){out.suffix}")
             for n in itertools.count(1))
    return next(p for p in itertools.chain([out], names) if not os.path.lexists(p))


def multipart(fields, file_path):
    boundary = f"----transcribe{os.getpid()}{int(time.time())}"
    out = []
    for k, v in fields.items():
        out += [f"--{boundary}", f'Content-Disposition: form-data; name="{k}"', "", v]
    head = "\r\n".join(out + [f"--{boundary}",
                              'Content-Disposition: form-data; name="file"; filename="audio.mp3"',
                              "Content-Type: audio/mpeg", "", ""]).encode()
    tail = f"\r\n--{boundary}--\r\n".encode()
    return head + Path(file_path).read_bytes() + tail, f"multipart/form-data; boundary={boundary}"


def main(argv):
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    src = Path(argv[1])
    out = src.with_suffix(".txt")
    title = f"Transcribe · {src.name}"
    servers = os.environ.get("TRANSCRIBE_SERVERS", "").split()
    nid = notify(title, "Looking for the transcription server…")
    server = next((s for s in servers if reachable(s)), None)
    local = None
    if not server:
        notify(title, "No server reachable: starting Whisper small on this machine…", nid)
        local = local_server()
        if not local:
            notify(title, "No transcription server reachable (" + (", ".join(servers) or "none set")
                   + ") and no local model. Nothing was transcribed.", nid, persistent=True)
            return 1
        server = local[1]
    try:
        return run(src, out, title, nid, server, local is not None)
    finally:
        if local:
            local[0].terminate()
            try:
                local[0].wait(10)
            except subprocess.TimeoutExpired:
                local[0].kill()


def run(src, out, title, nid, server, on_device):
    t0 = time.monotonic()
    with tempfile.TemporaryDirectory(prefix="transcribe-") as tmp:
        mp3 = Path(tmp) / "audio.mp3"
        notify(title, "Preparing the audio…", nid)
        enc = subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-i", str(src), "-vn",
                              "-ar", "16000", "-ac", "1", "-b:a", "32k", str(mp3)],
                             capture_output=True, text=True)
        if enc.returncode != 0 or not mp3.exists():
            notify(title, "Could not read the audio: " + (enc.stderr.strip().splitlines() or ["ffmpeg failed"])[-1],
                   nid, persistent=True)
            return 1
        where = "this machine (Whisper small, slower)" if on_device else server.split("//")[-1].split(":")[0]
        notify(title, f"Transcribing on {where}…", nid)
        body, ctype = multipart({"response_format": "verbose_json", "language": "auto",
                                 "prompt": os.environ.get("TRANSCRIBE_PROMPT", "")}, mp3)
        req = urllib.request.Request(server.rstrip("/") + "/inference", data=body,
                                     headers={"Content-Type": ctype}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=4 * 3600) as r:
                answer = json.load(r)
        except (OSError, ValueError) as e:
            notify(title, f"The server failed: {e}", nid, persistent=True)
            return 1
    segments = answer.get("segments") or [{"text": answer.get("text", "")}]
    text = "\n\n".join(paragraphs(segments)).strip()
    if not text:
        notify(title, "No speech found.", nid, persistent=True)
        return 0
    out = free_name(out)
    part = out.with_name(f".{out.name}.part")
    part.write_text(text + "\n", encoding="utf-8")
    os.replace(part, out)
    lang = answer.get("language", "")
    notify(title, f"Ready · {out.name}" + (f" ({lang})" if lang else "")
           + f", {int(time.monotonic() - t0)} s" + (" on this machine" if on_device else ""), nid, persistent=True)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
