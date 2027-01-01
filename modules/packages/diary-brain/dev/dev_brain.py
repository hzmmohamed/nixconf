"""A throwaway diary-brain for development: Grove's end-to-end test and trying a phone.

    python3 dev/dev_brain.py serve --dir DIR [--port 8765]
    python3 dev/dev_brain.py approve CODE --dir DIR      # what `doas diary-brain enrol approve` does
    python3 dev/dev_brain.py purge ENTRY_ID --dir DIR    # what `doas diary-brain purge confirm` does
    python3 dev/dev_brain.py revoke DEVICE_ID --dir DIR  # what `doas diary-brain devices revoke` does
    python3 dev/dev_brain.py status --dir DIR

What makes it a dev server, and why it can't become the real one:
- it lives outside the `diary_brain` package (pyproject installs only that), so the Nix
  package and the NixOS service (`diary-brain serve`) never contain it;
- its "transcriber" is fake: no model, no audio understanding; it writes made-up sentences
  timed to the recording's length ("Dev transcript, part 1."), so nothing said is ever
  turned into text here;
- its llama-swap is fake too: every entry gets the same made-up analysis (mood 3, the first
  mood word, one person "Synthetic Person") and search vectors that carry no meaning;
- DIR gets a freshly generated brain key and database key (never a real one: it refuses a
  DIR that already has keys it didn't make) and the server listens on loopback only.

Run it with a Python that has the package's dependencies (cryptography, sqlcipher3, numpy,
av), e.g. the env in apps/phone/grove/tools/brain-dev.sh.
"""

import argparse
import hashlib
import json
import logging
import os
import re
import signal
import sys
import threading
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import rsa  # noqa: E402

from diary_brain import admin, analyse, config, search  # noqa: E402

MARKER = "DEV-BRAIN-THROWAWAY"


class _Word:
    def __init__(self, start, end, word):
        self.start, self.end, self.word, self.probability = start, end, word, 0.9


class _Segment:
    def __init__(self, words):
        self.words = words


class _Info:
    language = "en"
    language_probability = 0.5


class FakeModel:
    """Stands in for faster_whisper.WhisperModel. Reads only the audio's length."""

    def transcribe(self, audio, **kw):
        seconds = len(audio) / 16000
        segments, t, part = [], 0.0, 1
        while t < seconds:
            end = min(seconds, t + 2.0)
            words = ["Dev", "transcript,", "part", f"{part}."]
            step = (end - t) / (len(words) + 1)
            segments.append(_Segment([_Word(t + i * step, t + (i + 1) * step, " " + w) for i, w in enumerate(words)]))
            t, part = end + 0.9, part + 1  # a pause: a new sentence
        return iter(segments), _Info()

    def detect_language(self, audio=None, **kw):
        return "en", 0.5, []


class FakeLlm:
    """Stands in for llm.LlamaSwap, with no model and no network."""

    def chat_json(self, model, messages, schema):
        first = int(re.search(r"^\[(\d+)\]", messages[-1]["content"], re.M).group(1))
        return {
            "mood": {"scale": 3, "words": [analyse.MOOD_WORDS[0]]},
            "mentions": [{"kind": "person", "name": "Synthetic Person", "sentence": first}],
        }

    def embed(self, model, texts, timeout_s=None):
        """Equal texts get equal vectors; nearness means nothing."""
        return [[b - 127.5 for b in hashlib.shake_256(t.encode()).digest(search.DIM)] for t in texts]

    def running(self):
        return []

    def identity(self, model):
        return f"{model}@fake:0"


def _socket(d: Path) -> str:
    """The admin socket: in DIR when its path is short enough for AF_UNIX, else the runtime dir."""
    path = d / "admin.sock"
    if len(str(path)) < 100:
        return str(path)
    tag = hashlib.sha256(str(d).encode()).hexdigest()[:12]
    return str(Path(os.environ.get("XDG_RUNTIME_DIR") or "/tmp") / f"dev-brain-{tag}.sock")


def _config(d: Path, port: int) -> config.Config:
    model = d / "fake-model"
    model.mkdir(exist_ok=True)
    return config.Config(
        state_dir=str(d / "state"),
        brain_key_file=str(d / "brain.pem"),
        db_key_file=str(d / "db.key"),
        admin_socket=_socket(d),
        listen_host="127.0.0.1",
        listen_port=port,
        models={"fake": str(model)},
        model="fake",
        device="cpu",
        compute_type="int8",
        public_url=f"http://127.0.0.1:{port}",
        analysis_enabled=True,
        defer_recheck_s=2,  # analysis waits for transcription; don't make a developer wait 5 minutes
    )


def _keys(d: Path):
    d.mkdir(parents=True, exist_ok=True, mode=0o700)
    marker = d / MARKER
    key_file = d / "brain.pem"
    if key_file.exists() and not marker.exists():
        sys.exit(f"{d} has a brain key this script didn't make; use an empty directory")
    if not key_file.exists():
        key = rsa.generate_private_key(public_exponent=65537, key_size=3072)
        old = os.umask(0o077)
        try:
            key_file.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
            (d / "db.key").write_text(os.urandom(32).hex() + "\n")
            marker.write_text("throwaway keys made by dev_brain.py; delete the directory when done\n")
        finally:
            os.umask(old)


def serve(d: Path, port: int) -> int:
    from diary_brain.admin import AdminServer
    from diary_brain.api import Server
    from diary_brain.derive import DeriveWorker
    from diary_brain.service import Brain
    from diary_brain.transcribe import Transcriber
    from diary_brain.worker import Worker

    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s", stream=sys.stderr)
    _keys(d)
    cfg = _config(d, port)
    # Unloads after 2 s idle: analysis waits while Whisper is loaded.
    transcriber = Transcriber(cfg.models, "cpu", "int8", 2, loader=lambda path, device, compute_type: FakeModel())
    brain = Brain(cfg, transcriber, llm=FakeLlm())
    workers = [Worker(brain), DeriveWorker(brain)]
    http = Server(("127.0.0.1", port), brain)
    servers = [http, AdminServer(cfg.admin_socket, brain)]
    for s in servers:
        threading.Thread(target=s.serve_forever, daemon=True).start()
    for w in workers:
        w.start()
    info = brain.brain_info()
    (d / "dev.json").write_text(json.dumps({"url": f"http://127.0.0.1:{http.server_address[1]}", "admin_socket": cfg.admin_socket, "recipient_id": info["recipient_id"]}))
    print(f"dev brain on http://127.0.0.1:{http.server_address[1]}  (fake transcriber and analysis; throwaway keys in {d})", flush=True)
    print(f"brain fingerprint: {info['fingerprint']}", flush=True)
    done = threading.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: done.set())
    done.wait()
    for s in servers:
        s.shutdown()
    for w in workers:
        w.stop()
    brain.close()
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("cmd", choices=["serve", "approve", "purge", "revoke", "status"])
    p.add_argument("arg", nargs="?")
    p.add_argument("--dir", required=True, type=Path)
    p.add_argument("--port", type=int, default=8765)
    a = p.parse_args(argv)
    if a.cmd == "serve":
        return serve(a.dir.resolve(), a.port)
    sock = _socket(a.dir.resolve())
    if a.cmd == "approve":
        r = admin.call(sock, "enrol-show", code=a.arg)
        print(f"device {r['name']} ({r['device_id']}), brain {r['brain_fingerprint']}")
        print(json.dumps(admin.call(sock, "enrol-approve", code=a.arg)))
    elif a.cmd == "purge":
        print(json.dumps(admin.call(sock, "purge", entry_id=a.arg)))
    elif a.cmd == "revoke":
        print(json.dumps(admin.call(sock, "revoke", device_id=a.arg)))
    else:
        print(json.dumps(admin.call(sock, "status"), indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
