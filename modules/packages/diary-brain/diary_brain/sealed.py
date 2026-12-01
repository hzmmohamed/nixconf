"""PDY1 sealed entry files as the brain sees them (byte layout: EntryCipher.kt).

The reader itself is apps/phone/grove/tools/diary_recover.py, used unchanged (the
package carries it as diary_recover.py). On top of it, what a server needs:
strict validation of an upload (every frame authenticates, nothing trails),
the brain's own recipient by exact id, the append-only rule for audio, the
immutable rule for photos, and
re-wrapping a file to an extra recipient - the reference for the phone's
backfill (protocol §5.1).
"""

import hashlib
import io
import json
import os
import struct
from dataclasses import dataclass

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from . import diary_recover as pdy1

MAGIC = pdy1.MAGIC
ROLE_META = pdy1.ROLE_META
ROLE_AUDIO = pdy1.ROLE_AUDIO
ROLE_TRANSCRIPT = 3  # Grove's sealed transcript cache (protocol §6.2); the brain never writes it
ROLE_PHOTO = pdy1.ROLE_PHOTO
JPEG_SOI = b"\xff\xd8\xff"
OAEP = pdy1.OAEP  # SHA-256 / MGF1-SHA-256: recovery and brain recipients
KEY_BYTES = 32
NONCE_PREFIX_BYTES = 4
MIN_RSA_BITS = 3072
BRAIN_PREFIX = "brain:"
KNOWN_META_FORMATS = {1}


class BadFile(Exception):
    """Not a valid PDY1 file of the expected role. `code` is the protocol error code."""

    code = "bad_file"


class WrongRecipient(BadFile):
    code = "wrong_recipient"


class EntryMismatch(BadFile):
    code = "entry_mismatch"


def fingerprint(public_key) -> str:
    """First 16 hex chars of SHA-256(SPKI DER): RecoveryKey.fingerprint without the spaces."""
    der = public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return hashlib.sha256(der).hexdigest()[:16]


def grouped(fp: str) -> str:
    return " ".join(fp[i : i + 4] for i in range(0, len(fp), 4))


def brain_recipient_id(public_key) -> str:
    return BRAIN_PREFIX + fingerprint(public_key)


def load_brain_key(pem: bytes):
    """The brain's RSA private key (PEM, unencrypted). Refuses anything but RSA >= 3072."""
    key = serialization.load_pem_private_key(pem, password=None)
    if not isinstance(key, rsa.RSAPrivateKey) or key.key_size < MIN_RSA_BITS:
        raise ValueError(f"brain key must be RSA >= {MIN_RSA_BITS} bits")
    return key


def public_pem(public_key) -> str:
    return public_key.public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo).decode("ascii")


@dataclass
class Header:
    recipients: dict  # id -> wrapped key, in file order
    nonce_prefix: bytes
    length: int  # bytes up to the first frame


@dataclass
class Opened:
    header: Header
    secret: bytes
    frames: list  # plaintext of every frame, in order
    body: bytes  # the frames section as stored (everything after the header)


def parse_header(data: bytes) -> Header:
    f = io.BytesIO(data)
    try:
        recipients, nonce_prefix = pdy1.read_header(f)
    except (IndexError, struct.error, UnicodeDecodeError) as e:
        raise BadFile("truncated or malformed header") from e
    except ValueError as e:  # bad magic
        raise BadFile(str(e)) from e
    if len(nonce_prefix) != NONCE_PREFIX_BYTES:
        raise BadFile("truncated header")
    return Header(recipients, nonce_prefix, f.tell())


def unwrap(header: Header, private_key, recipient_id: str) -> bytes:
    wrapped = header.recipients.get(recipient_id)
    if wrapped is None:
        raise WrongRecipient(f"no {recipient_id} recipient")
    try:
        secret = private_key.decrypt(wrapped, OAEP)
    except ValueError as e:
        raise WrongRecipient("recipient does not unwrap with this key") from e
    if len(secret) != KEY_BYTES:
        raise BadFile("wrapped key has the wrong length")
    return secret


def open_sealed(data: bytes, private_key, recipient_id: str, role: int) -> Opened:
    """Opens a whole file strictly: every frame must authenticate, in order, up to EOF.

    diary_recover's reader (like the phone's) stops quietly at the first bad frame and
    keeps what came before - right for recovery, wrong for accepting an upload. Any
    warning from it means the file isn't whole.
    """
    header = parse_header(data)
    secret = unwrap(header, private_key, recipient_id)
    problems = []
    frames = list(pdy1.iter_frames(io.BytesIO(data[header.length :]), secret, header.nonce_prefix, role, problems.append))
    if problems:
        raise BadFile(problems[0])
    return Opened(header, secret, frames, data[header.length :])


def open_meta(data: bytes, private_key, recipient_id: str, entry_id: str) -> tuple[dict, Opened]:
    """A meta file: exactly one frame of JSON whose id is [entry_id]."""
    opened = open_sealed(data, private_key, recipient_id, ROLE_META)
    if len(opened.frames) != 1:
        raise BadFile(f"meta has {len(opened.frames)} frames, expected 1")
    try:
        meta = json.loads(opened.frames[0].decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as e:
        raise BadFile("meta is not JSON") from e
    if not isinstance(meta, dict):
        raise BadFile("meta is not a JSON object")
    if meta.get("id") != entry_id:
        raise EntryMismatch("meta id differs from the entry id")
    if meta.get("format", 1) not in KNOWN_META_FORMATS:
        raise BadFile("unknown meta format")
    return meta, opened


def open_photo(data: bytes, private_key, recipient_id: str) -> Opened:
    """A photo file: exactly one frame, a JPEG (protocol §5.5)."""
    opened = open_sealed(data, private_key, recipient_id, ROLE_PHOTO)
    if len(opened.frames) != 1:
        raise BadFile(f"photo has {len(opened.frames)} frames, expected 1")
    if not opened.frames[0].startswith(JPEG_SOI):
        raise BadFile("photo is not a JPEG")
    return opened


def _same_key(old: Opened, new: Opened) -> bool:
    return old.secret == new.secret and old.header.nonce_prefix == new.header.nonce_prefix


def same_frames(old: Opened, new: Opened) -> bool:
    """True if [new] is [old] re-wrapped: same file key, nonce prefix and frame bytes (header may differ)."""
    return _same_key(old, new) and new.body == old.body


def extends(old: Opened, new: Opened) -> bool:
    """True if [new] is [old] grown: same file key and nonce prefix, old frames a byte prefix.

    The header may differ (a re-wrap adds a recipient); the frames may not.
    """
    return _same_key(old, new) and new.body.startswith(old.body)


def whole_frames(data: bytes) -> bytes:
    """[data] cut back to its last whole frame, reading only the length prefixes.

    What the phone sends after a crash left a partial frame (protocol §5.3).
    """
    header = parse_header(data)
    off = header.length
    while off + 4 <= len(data):
        (length,) = struct.unpack_from(">I", data, off)
        if length < pdy1.GCM_TAG_BYTES or length > pdy1.MAX_FRAME_CT or off + 4 + length > len(data):
            break
        off += 4 + length
    return data[:off]


def _header_bytes(recipients: dict, nonce_prefix: bytes) -> bytes:
    if len(recipients) > 255:
        raise ValueError("too many recipients")
    out = bytearray(MAGIC)
    out.append(len(recipients))
    for rid, wrapped in recipients.items():
        rid_bytes = rid.encode("ascii")
        if len(rid_bytes) > 255 or len(wrapped) > 0xFFFF:
            raise ValueError("recipient id or wrapped key too long")
        out.append(len(rid_bytes))
        out += rid_bytes
        out += struct.pack(">H", len(wrapped))
        out += wrapped
    out += nonce_prefix
    return bytes(out)


def rewrap(data: bytes, private_key, id_prefix: str, add: dict, unwrap_padding=OAEP) -> bytes:
    """Adds recipients to a sealed file without touching its frames.

    Unwraps the file key with [private_key] through the first recipient whose id starts
    with [id_prefix] (the phone: "device:" with OAEP_DEVICE's MGF1-SHA-1; tests: the
    golden fixture's recovery key), wraps it to every public key in [add] (id -> key,
    OAEP SHA-256/MGF1-SHA-256) and writes a new header: existing recipients in order, then
    the added ones (an existing id is replaced in place). Nonce prefix and frames stay
    byte-identical, so nothing is re-encrypted and no nonce is reused.
    """
    header = parse_header(data)
    secret = None
    for rid, wrapped in header.recipients.items():
        if rid.startswith(id_prefix):
            try:
                secret = private_key.decrypt(wrapped, unwrap_padding)
                break
            except ValueError:
                continue
    if secret is None:
        raise WrongRecipient(f"no {id_prefix} recipient unwraps with this key")
    recipients = dict(header.recipients)
    for rid, public_key in add.items():
        recipients[rid] = public_key.encrypt(secret, OAEP)
    return _header_bytes(recipients, header.nonce_prefix) + data[header.length :]


def seal(frames: list, role: int, recipients: dict) -> bytes:
    """A fresh PDY1 file (new key, new nonce prefix) holding [frames], wrapped to [recipients]
    (id -> RSA public key, OAEP SHA-256/MGF1-SHA-256). Tests and fixtures only: the brain
    never writes entry files."""
    secret = os.urandom(KEY_BYTES)
    nonce_prefix = os.urandom(NONCE_PREFIX_BYTES)
    out = bytearray(_header_bytes({rid: k.encrypt(secret, OAEP) for rid, k in recipients.items()}, nonce_prefix))
    aes = AESGCM(secret)
    for index, plain in enumerate(frames):
        nonce = nonce_prefix + struct.pack(">Q", index)
        aad = MAGIC + bytes([role]) + struct.pack(">Q", index)
        ct = aes.encrypt(nonce, plain, aad)
        out += struct.pack(">I", len(ct)) + ct
    return bytes(out)


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


# re-exported for audio.py
unpack_opus_packets = pdy1.unpack_opus_packets
build_ogg_opus = pdy1.build_ogg_opus
