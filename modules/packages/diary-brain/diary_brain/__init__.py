"""diary-brain: the voice diary's server (design §11, protocol 2026-11-29-diary-brain-protocol.md)."""

import secrets
import time

_CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"


def now_ms() -> int:
    return time.time_ns() // 1_000_000


def new_ulid(at_ms: int | None = None) -> str:
    """A ULID (48-bit ms time + 80 random bits, Crockford base32), as the phone's Ulid.kt."""
    t = now_ms() if at_ms is None else at_ms
    value = (t << 80) | secrets.randbits(80)
    out = []
    for _ in range(26):
        out.append(_CROCKFORD[value & 31])
        value >>= 5
    return "".join(reversed(out))
