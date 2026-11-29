"""Sealed audio → float32 mono 16 kHz samples, in memory only.

Opus: the frames hold `u16 BE len | packet` runs and meta's codecConfig the raw
OpusHead; diary_recover rebuilds an Ogg Opus stream from them, which PyAV
(libavcodec's Opus decoder, as faster-whisper uses) decodes from a BytesIO.
pcm_s16le (older entries, the golden fixture) is already 16 kHz mono.
Nothing here touches the filesystem.
"""

import base64
import binascii
import io

import numpy as np

from . import sealed

SAMPLE_RATE = 16000


class AudioError(Exception):
    pass


def samples(meta: dict, frames: list) -> np.ndarray:
    data = b"".join(frames)
    codec = meta.get("codec")
    if codec == "pcm_s16le":
        data = data[: len(data) - (len(data) % 2)]
        return np.frombuffer(data, dtype="<i2").astype(np.float32) / 32768.0
    if codec == "opus":
        problems = []
        packets = sealed.unpack_opus_packets(data, problems.append)
        try:
            head = base64.b64decode(meta.get("codecConfig") or "", validate=True)
        except (binascii.Error, ValueError) as e:
            raise AudioError("codecConfig is not base64") from e
        if not head.startswith(b"OpusHead"):
            raise AudioError("codecConfig is not an OpusHead")
        return decode(sealed.build_ogg_opus(packets, head))
    raise AudioError(f"no audio codec {codec!r}")


def decode(container: bytes) -> np.ndarray:
    """Any container PyAV reads (here: Ogg Opus), resampled to mono 16 kHz float32."""
    import av  # PyAV; imported here so the rest of the package loads without it

    out = []
    try:
        with av.open(io.BytesIO(container), mode="r") as f:
            resampler = av.audio.resampler.AudioResampler(format="s16", layout="mono", rate=SAMPLE_RATE)
            for frame in f.decode(audio=0):
                for r in resampler.resample(frame):
                    out.append(r.to_ndarray().reshape(-1))
            for r in resampler.resample(None):
                out.append(r.to_ndarray().reshape(-1))
    except av.FFmpegError as e:
        raise AudioError(f"decoder failed ({type(e).__name__})") from e
    if not out:
        return np.zeros(0, dtype=np.float32)
    return np.concatenate(out).astype(np.float32) / 32768.0
