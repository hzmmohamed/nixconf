"""Service configuration: one JSON file, written by the NixOS module (no secrets in it)."""

import json
import os
from dataclasses import dataclass, field, fields

DEFAULT_PATH = "/etc/diary-brain/config.json"


@dataclass
class Config:
    state_dir: str
    brain_key_file: str
    db_key_file: str
    admin_socket: str
    listen_host: str = "127.0.0.1"
    listen_port: int = 8765
    metrics_host: str = "127.0.0.1"
    metrics_port: int = 0  # 0: no metrics listener
    models: dict = field(default_factory=dict)  # name -> CTranslate2 model directory
    model: str = "large-v3-turbo"
    device: str = "cuda"
    compute_type: str = "int8_float16"
    idle_unload_s: int = 300
    max_meta_bytes: int = 1 << 20
    max_audio_bytes: int = 256 << 20
    max_photo_bytes: int = 8 << 20
    public_url: str = ""
    # Analysis and search (design 2027-01-01): llama-swap on loopback.
    analysis_enabled: bool = False
    llm_url: str = "http://127.0.0.1:9292"
    analysis_model: str = "diary:9b"
    embed_model: str = "qwen3-embedding:0.6b"
    max_defer_hours: int = 24
    defer_recheck_s: int = 300
    search_embed_timeout_s: float = 15  # a search waits this long for the embedder, then does without
    resident_models: list = field(default_factory=list)  # llama-swap's resident group: never waited for

    @property
    def entries_dir(self) -> str:
        return os.path.join(self.state_dir, "entries")

    @property
    def db_path(self) -> str:
        return os.path.join(self.state_dir, "brain.db")


def load(path: str | None = None) -> Config:
    path = path or os.environ.get("DIARY_BRAIN_CONFIG") or DEFAULT_PATH
    with open(path, encoding="utf-8") as f:
        raw = json.load(f)
    known = {f.name for f in fields(Config)}
    unknown = set(raw) - known
    if unknown:
        raise ValueError(f"unknown config keys: {', '.join(sorted(unknown))}")
    return Config(**raw)
