"""Synthetic fixtures for the diary-brain tests. Nothing here is real diary data:
keys are generated per test run, audio is sine tones, text is made up.

Run from the repo root:
    nix build .#checks.x86_64-linux.diary-brain      (what the build does), or
    python3 -m unittest discover -s modules/packages/diary-brain/tests
    in a Python with cryptography, sqlcipher3, numpy, av.
"""

import base64
import hashlib
import json
import os
import shutil
import socket
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ec, rsa  # noqa: E402

from diary_brain import config as config_mod  # noqa: E402
from diary_brain import new_ulid, sealed  # noqa: E402
from diary_brain.transcribe import Transcriber  # noqa: E402

GOLDEN = HERE / "golden"  # the phone's golden fixture (a symlink in the repo, a copy in the build)
GOLDEN_ENTRY = next(p for p in GOLDEN.iterdir() if p.is_dir())
GOLDEN_KEY = serialization.load_pem_private_key((GOLDEN / "recovery_test_key.pem").read_bytes(), password=None)
GOLDEN_RECOVERY_ID = "recovery:test-key-v1"

_BRAIN_KEY = None


def brain_key():
    """One RSA-3072 test key per test process (generating one takes a moment)."""
    global _BRAIN_KEY
    if _BRAIN_KEY is None:
        _BRAIN_KEY = rsa.generate_private_key(public_exponent=65537, key_size=3072)
    return _BRAIN_KEY


def brain_id():
    return sealed.brain_recipient_id(brain_key().public_key())


def device_key():
    return ec.generate_private_key(ec.SECP256R1())


def spki_b64(public_key) -> str:
    der = public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return base64.b64encode(der).decode("ascii")


def sine_pcm(seconds=1.0, freq=440.0, rate=16000):
    import numpy as np

    t = np.arange(int(seconds * rate)) / rate
    return (0.3 * np.sin(2 * np.pi * freq * t) * 32767).astype("<i2")


def opus_packets(pcm):
    """(packets, OpusHead) for 16 kHz mono s16 samples, 20 ms frames; None if no libopus encoder."""
    try:
        import av

        c = av.CodecContext.create("libopus", "w")
    except Exception:  # noqa: BLE001
        return None
    c.sample_rate = 16000
    c.layout = "mono"
    c.format = "s16"
    c.bit_rate = 32000
    packets = []
    for i in range(0, len(pcm), 320):
        chunk = pcm[i : i + 320]
        if len(chunk) < 320:
            import numpy as np

            chunk = np.concatenate([chunk, np.zeros(320 - len(chunk), dtype="<i2")])
        f = av.AudioFrame.from_ndarray(chunk.reshape(1, -1), format="s16", layout="mono")
        f.sample_rate = 16000
        f.pts = i
        packets += [bytes(p) for p in c.encode(f)]
    packets += [bytes(p) for p in c.encode(None)]
    return packets, bytes(c.extradata)


def opus_frames(packets, per_frame=10):
    """Audio frame plaintexts as the phone writes them: runs of `u16 BE len | packet`."""
    frames = []
    for i in range(0, len(packets), per_frame):
        frames.append(b"".join(len(p).to_bytes(2, "big") + p for p in packets[i : i + per_frame]))
    return frames


def meta(entry_id, **kw):
    m = {
        "id": entry_id,
        "recordedAt": 1795000000000,
        "zone": "Africa/Cairo",
        "about": None,
        "kind": "spoken",
        "codec": "pcm_s16le",
        "codecConfig": None,
        "durationMs": 1000,
        "mood": None,
        "text": None,
        "state": "Done",
        "hidden": False,
        "format": 1,
    }
    m.update(kw)
    return m


def recipients(extra=None):
    r = {brain_id(): brain_key().public_key()}
    r.update(extra or {})
    return r


def seal_meta(m: dict, to=None) -> bytes:
    return sealed.seal([json.dumps(m).encode()], sealed.ROLE_META, to or recipients())


def seal_audio(frames, to=None) -> bytes:
    return sealed.seal(frames, sealed.ROLE_AUDIO, to or recipients())


def fake_jpeg(size=2048, salt=b""):
    """Bytes that start like a JPEG (SOI + APP0) and end like one: the brain checks only the start."""
    head = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00" + salt
    return head + os.urandom(max(0, size - len(head) - 2)) + b"\xff\xd9"


def seal_photo(jpeg=None, to=None) -> bytes:
    """A photo-<id>.pdy as Grove writes it: one ROLE_PHOTO frame of JPEG."""
    return sealed.seal([jpeg if jpeg is not None else fake_jpeg()], sealed.ROLE_PHOTO, to or recipients())


def photos(*ids):
    """meta["photos"] entries for [ids], shaped like Grove's Photo."""
    return [{"id": i, "role": "page", "takenAt": 1795000000000, "width": 3000, "height": 2250, "source": "camera"} for i in ids]


def stalled_server(test) -> str:
    """The URL of a loopback server that takes connections and never answers."""
    listener = socket.create_server(("127.0.0.1", 0))
    test.addCleanup(listener.close)
    return f"http://127.0.0.1:{listener.getsockname()[1]}"


def new_entry_id(at_ms=1795000000000):
    return new_ulid(at_ms)


@dataclass
class Env:
    dir: Path
    config: config_mod.Config

    def cleanup(self):
        shutil.rmtree(self.dir, ignore_errors=True)


def make_env(**overrides) -> Env:
    d = Path(tempfile.mkdtemp(prefix="diary-brain-test-"))
    key_file = d / "brain.pem"
    key_file.write_bytes(
        brain_key().private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    )
    db_key = d / "db.key"
    db_key.write_text(os.urandom(32).hex() + "\n")
    model_dir = d / "model"
    model_dir.mkdir()
    cfg = dict(
        state_dir=str(d / "state"),
        brain_key_file=str(key_file),
        db_key_file=str(db_key),
        admin_socket=str(d / "admin.sock"),
        listen_port=0,
        models={"fake-model": str(model_dir), "fake-model-2": str(model_dir)},
        model="fake-model",
        device="cpu",
        compute_type="int8",
        idle_unload_s=300,
        max_audio_bytes=4 << 20,
        max_photo_bytes=1 << 20,
    )
    cfg.update(overrides)
    return Env(d, config_mod.Config(**cfg))


# --- a fake Whisper -----------------------------------------------------------


@dataclass
class FakeWord:
    start: float
    end: float
    word: str
    probability: float


@dataclass
class FakeSegment:
    words: list


@dataclass
class FakeInfo:
    language: str
    language_probability: float


SCRIPT = [
    # (start s, end s, word): two sentences, the second after a pause, all made up.
    (0.0, 0.4, " Synthetic"),
    (0.4, 0.8, " tone"),
    (0.8, 1.2, " one."),
    (2.0, 2.6, " نغمة"),
    (2.6, 3.4, " تجريبية"),
]


class FakeModel:
    """Stands in for faster_whisper.WhisperModel: a fixed script whatever the audio, and
    detect_language answering from [languages] in call order (one call per sentence)."""

    def __init__(self, script=SCRIPT, languages=("en", "ar"), fail=None):
        self.script = script
        self.languages = list(languages)
        self.fail = fail
        self.calls = 0
        self.detected = 0

    def transcribe(self, audio, **kw):
        self.calls += 1
        if self.fail:
            raise self.fail
        assert kw["word_timestamps"] is True
        words = [FakeWord(s, e, w, 0.9) for s, e, w in self.script]
        return iter([FakeSegment(words[:3]), FakeSegment(words[3:])]), FakeInfo("en", 0.8)

    def detect_language(self, audio=None, **kw):
        lang = self.languages[self.detected % len(self.languages)]
        self.detected += 1
        return lang, 0.95, []


class ScriptedLoader:
    def __init__(self, model):
        self.model = model
        self.loads = 0

    def __call__(self, path, device, compute_type):
        self.loads += 1
        return self.model


class IdleTranscriber(Transcriber):
    """Unloads Whisper as each transcription ends, as if idle_unload_s had passed before the
    derive worker looks (the tests step the workers by hand, and analysis never runs while
    Whisper is loaded)."""

    def transcribe(self, name, audio):
        try:
            return super().transcribe(name, audio)
        finally:
            self.unload()


# --- a fake llama-swap --------------------------------------------------------


class FakeLlm:
    """Stands in for llm.LlamaSwap: chat_json pops [answers] (raising the exceptions among
    them) and keeps what was asked in [chats]; equal texts embed to equal unit vectors."""

    def __init__(self, answers=(), running_models=(), identities=None, dim=1024):
        self.answers = list(answers)
        self.running_models = list(running_models)
        self.identities = dict(identities or {})
        self.dim = dim
        self.chats = []  # (model, messages, schema) per chat_json call
        self.embed_timeouts = []  # timeout_s per embed call

    def chat_json(self, model, messages, schema):
        self.chats.append((model, messages, schema))
        answer = self.answers.pop(0)
        if isinstance(answer, Exception):
            raise answer
        return answer

    def embed(self, model, texts, timeout_s=None):
        import numpy as np

        self.embed_timeouts.append(timeout_s)

        vectors = []
        for text in texts:
            seed = int.from_bytes(hashlib.sha256(text.encode()).digest()[:8], "big")
            v = np.random.default_rng(seed).standard_normal(self.dim)
            vectors.append((v / np.linalg.norm(v)).tolist())
        return vectors

    def running(self):
        return list(self.running_models)

    def identity(self, model):
        return self.identities[model]
