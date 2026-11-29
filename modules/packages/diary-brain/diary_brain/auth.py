"""DIARY-SIG-1 request signing (protocol §3) and enrolment codes (§4)."""

import base64
import hashlib
import re
import secrets
from dataclasses import dataclass

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

VERSION = "DIARY-SIG-1"
CLOCK_WINDOW_MS = 300_000
NONCE_TTL_MS = 600_000
EMPTY_SHA256 = hashlib.sha256(b"").hexdigest()

H_DEVICE = "X-Diary-Device"
H_TIMESTAMP = "X-Diary-Timestamp"
H_NONCE = "X-Diary-Nonce"
H_CONTENT = "X-Diary-Content-SHA256"
H_SIGNATURE = "X-Diary-Signature"

_DEVICE_RE = re.compile(r"[0-9a-f]{16}")
_NONCE_RE = re.compile(r"[A-Za-z0-9_-]{16,64}")
_HEX64_RE = re.compile(r"[0-9a-f]{64}")
_TS_RE = re.compile(r"[0-9]{1,16}")
_B64URL_RE = re.compile(r"[A-Za-z0-9_-]{8,200}")


class AuthError(Exception):
    """A request that fails authentication. [code] is the protocol error code."""

    def __init__(self, code: str, detail: str = "", **extra):
        super().__init__(detail or code)
        self.code = code
        self.detail = detail
        self.extra = extra


@dataclass
class Signed:
    device_id: str
    timestamp: int
    nonce: str
    content_sha256: str
    signature: bytes


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def b64url_decode(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def canonical(method: str, target: str, timestamp: int, nonce: str, device_id: str, content_sha256: str) -> bytes:
    return "\n".join([VERSION, method.upper(), target, str(timestamp), nonce, device_id, content_sha256]).encode("utf-8")


def parse(headers) -> Signed:
    """The five signing headers off [headers] (any mapping with .get), or AuthError(bad_signature)."""
    values = {h: headers.get(h) for h in (H_DEVICE, H_TIMESTAMP, H_NONCE, H_CONTENT, H_SIGNATURE)}
    missing = [h for h, v in values.items() if not v]
    if missing:
        raise AuthError("bad_signature", "missing " + ", ".join(missing))
    device, ts, nonce, content, sig = (values[h].strip() for h in (H_DEVICE, H_TIMESTAMP, H_NONCE, H_CONTENT, H_SIGNATURE))
    if not _DEVICE_RE.fullmatch(device):
        raise AuthError("bad_signature", "malformed device id")
    if not _TS_RE.fullmatch(ts):
        raise AuthError("bad_signature", "malformed timestamp")
    if not _NONCE_RE.fullmatch(nonce):
        raise AuthError("bad_signature", "malformed nonce")
    if not _HEX64_RE.fullmatch(content):
        raise AuthError("bad_signature", "malformed content hash")
    if not _B64URL_RE.fullmatch(sig):
        raise AuthError("bad_signature", "malformed signature")
    return Signed(device, int(ts), nonce, content, b64url_decode(sig))


def load_device_key(spki_der: bytes):
    """A device's P-256 public key from SPKI DER; ValueError for anything else."""
    key = serialization.load_der_public_key(spki_der)
    if not isinstance(key, ec.EllipticCurvePublicKey) or not isinstance(key.curve, ec.SECP256R1):
        raise ValueError("device key must be EC P-256")
    return key


def device_id_for(public_key) -> str:
    der = public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return hashlib.sha256(der).hexdigest()[:16]


def check_clock(signed: Signed, now_ms: int):
    if abs(now_ms - signed.timestamp) > CLOCK_WINDOW_MS:
        raise AuthError("clock_skew", "timestamp outside the window", server_time=now_ms)


def verify(signed: Signed, method: str, target: str, public_key):
    message = canonical(method, target, signed.timestamp, signed.nonce, signed.device_id, signed.content_sha256)
    try:
        public_key.verify(signed.signature, message, ec.ECDSA(hashes.SHA256()))
    except InvalidSignature as e:
        raise AuthError("bad_signature", "signature does not verify") from e


def sign(private_key, method: str, target: str, body: bytes, timestamp: int, nonce: str | None = None) -> dict:
    """Client side (tests, and the reference for Grove): the headers for one request."""
    device_id = device_id_for(private_key.public_key())
    nonce = nonce or b64url(secrets.token_bytes(16))
    content = hashlib.sha256(body).hexdigest()
    sig = private_key.sign(canonical(method, target, timestamp, nonce, device_id, content), ec.ECDSA(hashes.SHA256()))
    return {
        H_DEVICE: device_id,
        H_TIMESTAMP: str(timestamp),
        H_NONCE: nonce,
        H_CONTENT: content,
        H_SIGNATURE: b64url(sig),
    }


# --- enrolment codes ---------------------------------------------------------

_CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
CODE_LEN = 8


def new_code() -> str:
    return "".join(secrets.choice(_CROCKFORD) for _ in range(CODE_LEN))


def show_code(code: str) -> str:
    return f"{code[:4]}-{code[4:]}"


def normalize_code(text: str) -> str:
    """What the owner typed → the stored form; ValueError if it can't be a code."""
    code = re.sub(r"[\s-]", "", text).upper().translate(str.maketrans({"O": "0", "I": "1", "L": "1"}))
    if len(code) != CODE_LEN or any(c not in _CROCKFORD for c in code):
        raise ValueError("not an enrolment code (8 characters, e.g. K7QF-2M9X)")
    return code
