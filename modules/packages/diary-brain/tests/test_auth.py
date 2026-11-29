import hashlib
import unittest

import helpers  # noqa: F401 - sys.path
from cryptography.hazmat.primitives.asymmetric import ec

from diary_brain import auth


class SignatureTest(unittest.TestCase):
    def test_vector(self):
        """The canonical string of protocol §3's example, byte for byte."""
        body = b"test"
        target = "/v1/entries/01M7Q5CQG00VKP61JMHXG1PGJ8/meta?rev=1795000000000"
        c = auth.canonical("put", target, 1795000000000, "AAAAAAAAAAAAAAAAAAAAAA", "0123456789abcdef", hashlib.sha256(body).hexdigest())
        self.assertEqual(
            b"DIARY-SIG-1\nPUT\n/v1/entries/01M7Q5CQG00VKP61JMHXG1PGJ8/meta?rev=1795000000000\n1795000000000\n"
            b"AAAAAAAAAAAAAAAAAAAAAA\n0123456789abcdef\n9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
            c,
        )

    def test_sign_verify(self):
        key = ec.generate_private_key(ec.SECP256R1())
        h = auth.sign(key, "GET", "/v1/entries?since=0", b"", 1000)
        signed = auth.parse(h)
        self.assertEqual(auth.device_id_for(key.public_key()), signed.device_id)
        self.assertEqual(auth.EMPTY_SHA256, signed.content_sha256)
        auth.verify(signed, "GET", "/v1/entries?since=0", key.public_key())
        for method, target in (("PUT", "/v1/entries?since=0"), ("GET", "/v1/entries?since=1")):
            with self.subTest(target=target), self.assertRaises(auth.AuthError) as e:
                auth.verify(signed, method, target, key.public_key())
            self.assertEqual("bad_signature", e.exception.code)
        other = ec.generate_private_key(ec.SECP256R1())
        with self.assertRaises(auth.AuthError):
            auth.verify(signed, "GET", "/v1/entries?since=0", other.public_key())

    def test_clock(self):
        key = ec.generate_private_key(ec.SECP256R1())
        signed = auth.parse(auth.sign(key, "GET", "/v1/device", b"", 1_000_000))
        auth.check_clock(signed, 1_000_000 + auth.CLOCK_WINDOW_MS)
        with self.assertRaises(auth.AuthError) as e:
            auth.check_clock(signed, 1_000_001 + auth.CLOCK_WINDOW_MS)
        self.assertEqual("clock_skew", e.exception.code)
        self.assertIn("server_time", e.exception.extra)

    def test_malformed_headers(self):
        key = ec.generate_private_key(ec.SECP256R1())
        good = auth.sign(key, "GET", "/v1/device", b"", 1000)
        for header, value in ((auth.H_DEVICE, "XYZ"), (auth.H_NONCE, "short"), (auth.H_TIMESTAMP, "-1"), (auth.H_CONTENT, "ab"), (auth.H_SIGNATURE, None)):
            h = dict(good)
            h[header] = value
            with self.subTest(header), self.assertRaises(auth.AuthError):
                auth.parse(h)

    def test_only_p256(self):
        from cryptography.hazmat.primitives import serialization

        k = ec.generate_private_key(ec.SECP384R1()).public_key()
        der = k.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        with self.assertRaises(ValueError):
            auth.load_device_key(der)


class CodeTest(unittest.TestCase):
    def test_codes(self):
        code = auth.new_code()
        self.assertEqual(8, len(code))
        shown = auth.show_code(code)
        self.assertEqual(code, auth.normalize_code(shown.lower()))
        self.assertEqual("K7QF2M90", auth.normalize_code(" k7qf-2m9o "))
        self.assertEqual("11000000", auth.normalize_code("IL00-0000"))
        for bad in ("K7QF-2M9", "K7QF-2M9XX", "K7QF-2M9U"):
            with self.subTest(bad), self.assertRaises(ValueError):
                auth.normalize_code(bad)


if __name__ == "__main__":
    unittest.main()
