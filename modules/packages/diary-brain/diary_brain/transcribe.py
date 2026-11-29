"""faster-whisper, loaded on demand and unloaded when idle (design §11.7).

One model in memory at a time (a re-run with another model swaps it). The
model is a directory in the Nix store (CTranslate2 export), so nothing is
downloaded: the service has no network.
"""

import gc
import logging
import time
from dataclasses import dataclass

from . import segment

log = logging.getLogger("diary_brain.transcribe")

MIN_LANGUAGE_MS = 1000  # shorter sentences take the segment's language


@dataclass
class Result:
    language: str | None
    duration_ms: int
    sentences: list  # dicts, the protocol's sentence shape


def _default_loader(path: str, device: str, compute_type: str):
    from faster_whisper import WhisperModel

    return WhisperModel(path, device=device, compute_type=compute_type, local_files_only=True)


class Transcriber:
    def __init__(self, models: dict, device: str, compute_type: str, idle_unload_s: int, loader=_default_loader, clock=time.monotonic):
        self.models = models  # name -> model directory
        self.device = device
        self.compute_type = compute_type
        self.idle_unload_s = idle_unload_s
        self.loader = loader
        self.clock = clock
        self.loaded_name = None
        self.model = None
        self.last_used = 0.0

    def model_id(self, name: str) -> str:
        return f"faster-whisper/{name}/{self.compute_type}"

    def params(self, name: str) -> dict:
        return {
            "engine": "faster-whisper",
            "model": name,
            "compute_type": self.compute_type,
            "beam_size": 5,
            "vad": True,
            "multilingual": True,
            "condition_on_previous_text": False,
            "pause_ms": segment.PAUSE_MS,
            "max_ms": segment.MAX_MS,
        }

    def _get(self, name: str):
        if self.loaded_name != name:
            self.unload()
            if name not in self.models:
                raise KeyError(f"model {name!r} is not configured")
            started = self.clock()
            self.model = self.loader(str(self.models[name]), self.device, self.compute_type)
            self.loaded_name = name
            log.info("loaded model %s on %s in %.1f s", name, self.device, self.clock() - started)
        self.last_used = self.clock()
        return self.model

    def unload(self):
        if self.model is not None:
            log.info("unloading model %s", self.loaded_name)
            self.model = None
            self.loaded_name = None
            gc.collect()

    def maybe_unload(self):
        if self.model is not None and self.clock() - self.last_used >= self.idle_unload_s:
            self.unload()

    @property
    def loaded(self) -> bool:
        return self.model is not None

    def transcribe(self, name: str, audio) -> Result:
        model = self._get(name)
        p = self.params(name)
        segments, info = model.transcribe(
            audio,
            language=None,
            task="transcribe",
            beam_size=p["beam_size"],
            word_timestamps=True,
            vad_filter=p["vad"],
            multilingual=p["multilingual"],
            condition_on_previous_text=p["condition_on_previous_text"],
        )
        words = [
            segment.Word(int(round(w.start * 1000)), int(round(w.end * 1000)), w.word, float(w.probability))
            for s in segments
            for w in (s.words or [])
        ]
        rate = 16  # samples per ms at 16 kHz
        sentences = []
        weights = {}
        for s in segment.split(words):
            language, language_prob = info.language, info.language_probability
            if s.end_ms - s.start_ms >= MIN_LANGUAGE_MS:
                language, language_prob, _ = model.detect_language(audio=audio[s.start_ms * rate : s.end_ms * rate])
            weights[language] = weights.get(language, 0) + (s.end_ms - s.start_ms)
            sentences.append(
                {
                    "start_ms": s.start_ms,
                    "end_ms": s.end_ms,
                    "text": s.text,
                    "language": language,
                    "language_prob": round(float(language_prob), 4),
                    "confidence": round(s.confidence, 4),
                    "words": [{"start_ms": w.start_ms, "end_ms": w.end_ms, "text": w.text, "prob": round(w.prob, 4)} for w in s.words],
                }
            )
        self.last_used = self.clock()
        dominant = max(weights, key=weights.get) if weights else info.language
        return Result(dominant, int(len(audio) / rate), sentences)
