import json
import struct
import unittest

import helpers
from cryptography.hazmat.primitives.asymmetric import rsa

from diary_brain import sealed


class GoldenTest(unittest.TestCase):
    """The phone's golden fixture opens strictly, and re-wraps to the brain without changing a frame."""

    def setUp(self):
        self.meta_bytes = (helpers.GOLDEN_ENTRY / "meta.pdy").read_bytes()
        self.audio_bytes = (helpers.GOLDEN_ENTRY / "audio.pdy").read_bytes()
        self.entry_id = helpers.GOLDEN_ENTRY.name

    def test_open_golden_through_recovery_recipient(self):
        m, _ = sealed.open_meta(self.meta_bytes, helpers.GOLDEN_KEY, helpers.GOLDEN_RECOVERY_ID, self.entry_id)
        self.assertEqual(json.loads((helpers.GOLDEN / "expected_meta.json").read_bytes()), m)
        audio = sealed.open_sealed(self.audio_bytes, helpers.GOLDEN_KEY, helpers.GOLDEN_RECOVERY_ID, sealed.ROLE_AUDIO)
        self.assertEqual((helpers.GOLDEN / "expected_frames.bin").read_bytes(), b"".join(audio.frames))

    def test_rewrap_adds_brain_keeps_frames(self):
        brain = helpers.brain_key()
        rid = helpers.brain_id()
        for data, role in ((self.meta_bytes, sealed.ROLE_META), (self.audio_bytes, sealed.ROLE_AUDIO)):
            wrapped = sealed.rewrap(data, helpers.GOLDEN_KEY, "recovery:", {rid: brain.public_key()})
            old, new = sealed.parse_header(data), sealed.parse_header(wrapped)
            self.assertEqual(list(old.recipients) + [rid], list(new.recipients))
            self.assertEqual(old.nonce_prefix, new.nonce_prefix)
            self.assertEqual(data[old.length :], wrapped[new.length :])  # frames byte-identical
            via_brain = sealed.open_sealed(wrapped, brain, rid, role)
            via_recovery = sealed.open_sealed(data, helpers.GOLDEN_KEY, helpers.GOLDEN_RECOVERY_ID, role)
            self.assertEqual(via_recovery.frames, via_brain.frames)
            self.assertTrue(sealed.extends(via_recovery, via_brain))  # a re-wrap counts as the same audio

    def test_golden_without_brain_is_wrong_recipient(self):
        with self.assertRaises(sealed.WrongRecipient):
            sealed.open_sealed(self.audio_bytes, helpers.brain_key(), helpers.brain_id(), sealed.ROLE_AUDIO)


class StrictTest(unittest.TestCase):
    def setUp(self):
        self.key = helpers.brain_key()
        self.rid = helpers.brain_id()
        self.frames = [b"frame-%d" % i * 10 for i in range(3)]
        self.data = helpers.seal_audio(self.frames)

    def open(self, data, role=sealed.ROLE_AUDIO):
        return sealed.open_sealed(data, self.key, self.rid, role)

    def test_round_trip(self):
        self.assertEqual(self.frames, self.open(self.data).frames)

    def test_rejects_truncated_tampered_trailing_wrong_role(self):
        bad = {
            "truncated frame": self.data[:-5],
            "tampered byte": self.data[:-1] + bytes([self.data[-1] ^ 1]),
            "trailing garbage": self.data + b"\x00\x00",
            "huge length": self.data + struct.pack(">I", 1 << 30),
            "bad magic": b"PDY0" + self.data[4:],
            "empty": b"",
            "header only": self.data[: sealed.parse_header(self.data).length - 2],
        }
        for what, data in bad.items():
            with self.subTest(what), self.assertRaises(sealed.BadFile):
                self.open(data)
        with self.assertRaises(sealed.BadFile):
            self.open(self.data, sealed.ROLE_META)  # the role is in the AAD

    def test_wrong_recipient(self):
        other = rsa.generate_private_key(public_exponent=65537, key_size=3072)
        data = helpers.seal_audio(self.frames, {"recovery:x": other.public_key()})
        with self.assertRaises(sealed.WrongRecipient):
            self.open(data)
        # a brain:<fp> id whose wrapped key isn't ours
        forged = helpers.seal_audio(self.frames, {self.rid: other.public_key()})
        with self.assertRaises(sealed.WrongRecipient):
            self.open(forged)

    def test_meta_rules(self):
        eid = helpers.new_entry_id()
        m, _ = sealed.open_meta(helpers.seal_meta(helpers.meta(eid)), self.key, self.rid, eid)
        self.assertEqual(eid, m["id"])
        with self.assertRaises(sealed.EntryMismatch):
            sealed.open_meta(helpers.seal_meta(helpers.meta(eid)), self.key, self.rid, helpers.new_entry_id())
        two = sealed.seal([b"{}", b"{}"], sealed.ROLE_META, helpers.recipients())
        with self.assertRaises(sealed.BadFile):
            sealed.open_meta(two, self.key, self.rid, eid)
        with self.assertRaises(sealed.BadFile):
            sealed.open_meta(helpers.seal_meta(helpers.meta(eid, format=9)), self.key, self.rid, eid)

    def test_extends_only_by_appending(self):
        old = self.open(self.data)
        grown = self.data + self._frame_after(self.data, 3, b"more")
        self.assertTrue(sealed.extends(old, self.open(grown)))
        self.assertFalse(sealed.extends(self.open(grown), old))
        resealed = self.open(helpers.seal_audio(self.frames))  # same plaintext, new key
        self.assertFalse(sealed.extends(old, resealed))

    def test_whole_frames_cuts_a_partial_tail(self):
        self.assertEqual(self.data, sealed.whole_frames(self.data + b"\x00\x00\x00\x40abc"))
        self.assertEqual(self.data, sealed.whole_frames(self.data))

    def _frame_after(self, data, index, plain):
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM

        opened = self.open(data)
        nonce = opened.header.nonce_prefix + struct.pack(">Q", index)
        ct = AESGCM(opened.secret).encrypt(nonce, plain, sealed.MAGIC + bytes([sealed.ROLE_AUDIO]) + struct.pack(">Q", index))
        return struct.pack(">I", len(ct)) + ct

    def test_fingerprint_matches_phone_convention(self):
        fp = sealed.fingerprint(self.key.public_key())
        self.assertRegex(fp, r"^[0-9a-f]{16}$")
        self.assertEqual("brain:" + fp, self.rid)
        self.assertEqual(19, len(sealed.grouped(fp)))


if __name__ == "__main__":
    unittest.main()
