"""The protocol end to end over a real loopback socket: pairing, uploads, the
change feed, transcripts, hide, purge, and the error codes Grove branches on."""

import base64
import dataclasses
import http.client
import io
import json
import logging
import os
import stat
import threading
import unittest
from datetime import datetime
from urllib.parse import urlencode

import helpers

from diary_brain import admin, api, auth, now_ms, sealed
from diary_brain.config import Config
from diary_brain.derive import DeriveWorker
from diary_brain.llm import LlamaSwap, LlmError
from diary_brain.api import MetricsServer, Server
from diary_brain.service import Brain
from diary_brain.worker import Worker


EMBED = "qwen3-embedding:0.6b"
IDENTITIES = {"diary:9b": "diary:9b@analysis-9b.gguf:100", EMBED: f"{EMBED}@embed.gguf:10"}
ANSWER = {"mood": {"scale": 4, "words": ["calm"]}, "mentions": [{"kind": "place", "name": "النهر", "sentence": 1}]}
# Made-up sentences, in FakeModel's (start, end, word) form: two per entry, after a pause.
ARABIC_SCRIPT = [(0.0, 0.4, " ذهبت"), (0.4, 0.8, " إلى"), (0.8, 1.2, " المكتبة."), (2.0, 2.6, " قرأت"), (2.6, 3.4, " كتابا")]
ENGLISH_SCRIPT = [(0.0, 0.4, " We"), (0.4, 0.8, " walked"), (0.8, 1.2, " home."), (2.0, 2.6, " Quiet"), (2.6, 3.4, " harbour")]


class Client:
    def __init__(self, port, key=None, clock=now_ms):
        self.port = port
        self.key = key
        self.clock = clock

    def request(self, method, target, body=b"", headers=None, sign=True, key=None, timestamp=None, nonce=None):
        h = dict(headers or {})
        k = key or self.key
        if sign and k is not None:
            h.update(auth.sign(k, method, target, body, timestamp if timestamp is not None else self.clock(), nonce))
        if body or method in ("PUT", "POST"):
            h["Content-Length"] = str(len(body))
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        c.request(method, target, body=body, headers=h)
        r = c.getresponse()
        data = r.read()
        c.close()
        return r.status, (json.loads(data) if data else None), r

    def json(self, method, target, obj, **kw):
        return self.request(method, target, json.dumps(obj).encode(), {"Content-Type": "application/json"}, **kw)


class Harness:
    """A brain on an ephemeral port, its admin socket, a fake Whisper; the worker is stepped by hand."""

    def __init__(self, **cfg):
        self.env = helpers.make_env(**cfg)
        self.model = helpers.FakeModel()
        self.loader = helpers.ScriptedLoader(self.model)
        c = self.env.config
        self.transcriber = helpers.IdleTranscriber(c.models, c.device, c.compute_type, c.idle_unload_s, loader=self.loader)
        self.llm = helpers.FakeLlm(answers=[ANSWER] * 20, identities=IDENTITIES)
        self.brain = Brain(c, transcriber=self.transcriber, llm=self.llm)
        self.worker = Worker(self.brain)
        self.derive = DeriveWorker(self.brain)
        self.http = Server(("127.0.0.1", 0), self.brain)
        self.admin = admin.AdminServer(c.admin_socket, self.brain)
        self.metrics = MetricsServer(("127.0.0.1", 0), self.brain)
        for s in (self.http, self.admin, self.metrics):
            threading.Thread(target=s.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()
        self.port = self.http.server_address[1]

    def call(self, cmd, **kw):
        return admin.call(self.env.config.admin_socket, cmd, **kw)

    def pair(self, name="Test phone"):
        key = helpers.device_key()
        c = Client(self.port, key)
        status, body, _ = c.json("POST", "/v1/enrol", {"public_key": helpers.spki_b64(key.public_key()), "name": name, "app": "nixconf.grove.alpha"})
        assert status == 202, body
        self.call("enrol-approve", code=body["code"])
        return c

    def close(self):
        for s in (self.http, self.admin, self.metrics):
            s.shutdown()
            s.server_close()
        self.brain.close()
        self.env.cleanup()


class ProtocolTest(unittest.TestCase):
    def setUp(self):
        self.h = Harness()
        self.anon = Client(self.h.port)
        self.log = io.StringIO()
        self.log_handler = logging.StreamHandler(self.log)
        logging.getLogger("diary_brain").addHandler(self.log_handler)
        logging.getLogger("diary_brain").setLevel(logging.INFO)

    def tearDown(self):
        logging.getLogger("diary_brain").removeHandler(self.log_handler)
        self.h.close()

    # --- pairing ---------------------------------------------------------------

    def test_brain_info(self):
        status, body, _ = self.anon.request("GET", "/v1/brain", sign=False)
        self.assertEqual(200, status)
        self.assertEqual(helpers.brain_id(), body["recipient_id"])
        self.assertIn("BEGIN PUBLIC KEY", body["public_key_pem"])
        self.assertEqual(body["recipient_id"], "brain:" + body["fingerprint"].replace(" ", ""))

    def test_pairing(self):
        key = helpers.device_key()
        phone = Client(self.h.port, key)
        self.assertEqual(401, phone.request("GET", "/v1/device")[0])
        self.assertEqual("unknown", phone.request("GET", "/v1/enrol/status")[1]["status"])
        req = {"public_key": helpers.spki_b64(key.public_key()), "name": "Pixel", "app": "nixconf.grove", "app_version": "0.1"}
        status, body, _ = phone.json("POST", "/v1/enrol", req)
        self.assertEqual(202, status)
        self.assertEqual(auth.device_id_for(key.public_key()), body["device_id"])
        self.assertRegex(body["code"], r"^[0-9A-Z]{4}-[0-9A-Z]{4}$")
        again = phone.json("POST", "/v1/enrol", req)[1]
        self.assertEqual(body["request_id"], again["request_id"])  # still pending: same request
        self.assertEqual("pending", phone.request("GET", "/v1/enrol/status")[1]["status"])
        shown = self.h.call("enrol-show", code=body["code"].lower())
        self.assertEqual("Pixel", shown["name"])
        self.assertEqual(body["device_id"], shown["device_id"])
        self.h.call("enrol-approve", code=body["code"])
        self.assertEqual("approved", phone.request("GET", "/v1/enrol/status")[1]["status"])
        status, dev, _ = phone.request("GET", "/v1/device")
        self.assertEqual((200, "Pixel"), (status, dev["name"]))
        self.h.call("revoke", device_id=body["device_id"])
        self.assertEqual("revoked", phone.request("GET", "/v1/device")[1]["error"])

    def test_enrol_needs_possession_and_is_capped(self):
        key, other = helpers.device_key(), helpers.device_key()
        req = {"public_key": helpers.spki_b64(key.public_key()), "name": "x"}
        status, body, _ = Client(self.h.port, other).json("POST", "/v1/enrol", req)
        self.assertEqual((401, "bad_signature"), (status, body["error"]))
        for _ in range(4):
            k = helpers.device_key()
            self.assertEqual(202, Client(self.h.port, k).json("POST", "/v1/enrol", {"public_key": helpers.spki_b64(k.public_key())})[0])
        status, body, _ = Client(self.h.port, key).json("POST", "/v1/enrol", req)
        self.assertEqual((429, "rate_limited"), (status, body["error"]))
        self.h.call("enrol-reject", code=self.h.call("enrol-list")[0]["code"])
        self.assertEqual(202, Client(self.h.port, key).json("POST", "/v1/enrol", req)[0])

    # --- auth errors -----------------------------------------------------------

    def test_auth_errors(self):
        phone = self.h.pair()
        ok = phone.request("GET", "/v1/entries")
        self.assertEqual(200, ok[0])
        status, body, _ = phone.request("GET", "/v1/entries", timestamp=now_ms() - 400_000)
        self.assertEqual((401, "clock_skew"), (status, body["error"]))
        self.assertIn("server_time", body)
        phone.request("GET", "/v1/entries", nonce="N" * 22)
        self.assertEqual("replay", phone.request("GET", "/v1/entries", nonce="N" * 22)[1]["error"])
        self.assertEqual("bad_signature", self.anon.request("GET", "/v1/entries")[1]["error"])
        self.assertEqual("unknown_device", Client(self.h.port, helpers.device_key()).request("GET", "/v1/entries")[1]["error"])
        # body swapped after signing
        eid = helpers.new_entry_id()
        target = f"/v1/entries/{eid}/audio"
        h = auth.sign(phone.key, "PUT", target, b"signed body", now_ms())
        status, body, _ = phone.request("PUT", target, b"another body", headers=h, sign=False)
        self.assertEqual((400, "hash_mismatch"), (status, body["error"]))

    def test_too_large_is_refused_before_reading(self):
        phone = self.h.pair()
        status, body, _ = phone.request("PUT", f"/v1/entries/{helpers.new_entry_id()}/meta?rev=1", b"x" * ((1 << 20) + 1))
        self.assertEqual((413, "too_large"), (status, body["error"]))

    # --- uploads -------------------------------------------------------------

    def put_audio(self, phone, eid, data):
        return phone.request("PUT", f"/v1/entries/{eid}/audio", data)

    def put_meta(self, phone, eid, data, rev):
        return phone.request("PUT", f"/v1/entries/{eid}/meta?rev={rev}", data)

    def test_full_flow(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        pcm = helpers.sine_pcm(4.0)
        audio_bytes = helpers.seal_audio([pcm.tobytes()[:64000], pcm.tobytes()[64000:]])
        status, body, _ = self.put_audio(phone, eid, audio_bytes)
        self.assertEqual((200, "stored"), (status, body["result"]))
        self.assertEqual("unchanged", self.put_audio(phone, eid, audio_bytes)[1]["result"])
        state = phone.request("GET", f"/v1/entries/{eid}")[1]
        self.assertEqual("waiting", state["transcript"]["status"])  # no meta yet
        m = helpers.meta(eid, durationMs=4000)
        self.assertEqual("stored", self.put_meta(phone, eid, helpers.seal_meta(m), 1000)[1]["result"])
        feed = phone.request("GET", "/v1/entries?since=0")[1]
        self.assertEqual([eid], [e["entry_id"] for e in feed["entries"]])
        self.assertEqual("queued", feed["entries"][0]["transcript"]["status"])
        cursor = feed["next"]

        self.assertTrue(self.h.worker.run_once())
        feed = phone.request("GET", f"/v1/entries?since={cursor}")[1]
        t = feed["entries"][0]["transcript"]
        self.assertEqual(("done", "faster-whisper/fake-model/int8"), (t["status"], t["model_id"]))
        status, tr, resp = phone.request("GET", f"/v1/entries/{eid}/transcript")
        self.assertEqual(200, status)
        self.assertEqual(t["etag"], resp.getheader("ETag"))
        self.assertEqual(["Synthetic tone one.", "نغمة تجريبية"], [s["text"] for s in tr["sentences"]])
        self.assertEqual(["en", "ar"], [s["language"] for s in tr["sentences"]])
        self.assertEqual(4000, tr["duration_ms"])
        self.assertEqual(sealed.sha256_hex(audio_bytes), tr["audio_sha256"])
        status, _, _ = phone.request("GET", f"/v1/entries/{eid}/transcript", headers={"If-None-Match": t["etag"]})
        self.assertEqual(304, status)

        # the store on disk is the phone's layout and holds only ciphertext
        entry_dir = os.path.join(self.h.env.config.entries_dir, eid)
        self.assertEqual(sorted(["meta.pdy", "audio.pdy"]), sorted(os.listdir(entry_dir)))
        self.assertEqual(0o600, stat.S_IMODE(os.stat(os.path.join(entry_dir, "audio.pdy")).st_mode))
        with open(os.path.join(entry_dir, "audio.pdy"), "rb") as f:
            self.assertEqual(audio_bytes, f.read())

        # logs: route templates, never the entry id or what was said
        logs = self.log.getvalue()
        self.assertIn("put-audio", logs)
        for secret in (eid, "Synthetic", "نغمة"):
            self.assertNotIn(secret, logs)

        # metrics
        c = http.client.HTTPConnection("127.0.0.1", self.h.metrics.server_address[1])
        c.request("GET", "/metrics")
        text = c.getresponse().read().decode()
        self.assertIn('diary_brain_uploads_total{file="audio",result="stored"} 1', text)
        self.assertIn("diary_brain_transcripts 1", text)
        self.assertNotIn(eid, text)

    def test_opus_entry(self):
        enc = helpers.opus_packets(helpers.sine_pcm(2.0))
        if enc is None:
            self.skipTest("no libopus encoder in this PyAV")
        packets, head = enc
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        self.put_audio(phone, eid, helpers.seal_audio(helpers.opus_frames(packets)))
        m = helpers.meta(eid, codec="opus", codecConfig=base64.b64encode(head).decode())
        self.put_meta(phone, eid, helpers.seal_meta(m), 1)
        self.assertTrue(self.h.worker.run_once())
        self.assertEqual(200, phone.request("GET", f"/v1/entries/{eid}/transcript")[0])

    def test_meta_revs(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        v1, v2 = helpers.seal_meta(helpers.meta(eid)), helpers.seal_meta(helpers.meta(eid, mood={"scale": 3}))
        self.assertEqual("stored", self.put_meta(phone, eid, v1, 10)[1]["result"])
        self.assertEqual("unchanged", self.put_meta(phone, eid, v1, 10)[1]["result"])
        self.assertEqual("rev_conflict", self.put_meta(phone, eid, v2, 10)[1]["error"])
        self.assertEqual("stored", self.put_meta(phone, eid, v2, 11)[1]["result"])
        status, body, _ = self.put_meta(phone, eid, v1, 10)
        self.assertEqual((409, "stale_rev", 11), (status, body["error"], body["stored_rev"]))
        self.assertEqual("bad_request", self.put_meta(phone, eid, v1, 0)[1]["error"])
        self.assertEqual("bad_request", phone.request("PUT", f"/v1/entries/{eid}/meta", v1)[1]["error"])

    def test_rejected_files(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        golden_meta = (helpers.GOLDEN_ENTRY / "meta.pdy").read_bytes()
        status, body, _ = self.put_meta(phone, helpers.GOLDEN_ENTRY.name, golden_meta, 1)
        self.assertEqual((422, "wrong_recipient"), (status, body["error"]))
        rewrapped = sealed.rewrap(golden_meta, helpers.GOLDEN_KEY, "recovery:", {helpers.brain_id(): helpers.brain_key().public_key()})
        self.assertEqual(200, self.put_meta(phone, helpers.GOLDEN_ENTRY.name, rewrapped, 1)[0])
        self.assertEqual("entry_mismatch", self.put_meta(phone, eid, rewrapped, 1)[1]["error"])
        self.assertEqual("bad_file", self.put_audio(phone, eid, b"PDY1 not really")[1]["error"])
        self.assertEqual("bad_file", self.put_audio(phone, eid, helpers.seal_meta(helpers.meta(eid)))[1]["error"])  # meta role as audio
        self.assertEqual("bad_request", self.put_audio(phone, "not-an-id", b"")[1]["error"])

    def test_audio_only_grows(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        first = helpers.seal_audio([b"\x00\x01" * 800])
        self.put_audio(phone, eid, first)
        opened = sealed.open_sealed(first, helpers.brain_key(), helpers.brain_id(), sealed.ROLE_AUDIO)
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        import struct

        nonce = opened.header.nonce_prefix + struct.pack(">Q", 1)
        ct = AESGCM(opened.secret).encrypt(nonce, b"\x02\x03" * 800, sealed.MAGIC + bytes([sealed.ROLE_AUDIO]) + struct.pack(">Q", 1))
        grown = first + struct.pack(">I", len(ct)) + ct
        self.assertEqual("stored", self.put_audio(phone, eid, grown)[1]["result"])
        status, body, _ = self.put_audio(phone, eid, helpers.seal_audio([b"\x00\x01" * 800]))
        self.assertEqual((409, "not_prefix"), (status, body["error"]))

    def test_hide_unhide(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        self.put_audio(phone, eid, helpers.seal_audio([helpers.sine_pcm(1.0).tobytes()]))
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid)), 1)
        self.h.worker.run_once()
        self.assertEqual(200, phone.request("GET", f"/v1/entries/{eid}/transcript")[0])
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid, hidden=True)), 2)
        status, body, _ = phone.request("GET", f"/v1/entries/{eid}/transcript")
        self.assertEqual((404, "hidden"), (status, body["error"]))
        self.assertEqual("hidden", phone.request("GET", f"/v1/entries/{eid}")[1]["transcript"]["status"])
        self.assertEqual(0, self.h.brain.db.counts()["transcripts"])
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid, hidden=False)), 3)
        self.assertEqual("queued", phone.request("GET", f"/v1/entries/{eid}")[1]["transcript"]["status"])
        self.h.worker.run_once()
        self.assertEqual(200, phone.request("GET", f"/v1/entries/{eid}/transcript")[0])

    def test_recording_and_typed_entries_wait(self):
        phone = self.h.pair()
        rec, typed = helpers.new_entry_id(), helpers.new_entry_id()
        self.put_audio(phone, rec, helpers.seal_audio([b"\x00" * 3200]))
        self.put_meta(phone, rec, helpers.seal_meta(helpers.meta(rec, state="Recording")), 1)
        self.put_meta(phone, typed, helpers.seal_meta(helpers.meta(typed, kind="typed", codec=None, text="typed words")), 1)
        self.assertFalse(self.h.worker.run_once())
        states = {e["entry_id"]: e["transcript"]["status"] for e in phone.request("GET", "/v1/entries")[1]["entries"]}
        self.assertEqual({rec: "waiting", typed: "none"}, states)
        self.put_meta(phone, rec, helpers.seal_meta(helpers.meta(rec, state="Interrupted")), 2)
        self.assertTrue(self.h.worker.run_once())

    def test_paused_entry_waits(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        self.put_audio(phone, eid, helpers.seal_audio([b"\x00" * 3200]))
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid, state="Paused")), 1)
        self.assertFalse(self.h.worker.run_once())
        self.assertEqual("waiting", phone.request("GET", f"/v1/entries/{eid}")[1]["transcript"]["status"])
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid, state="Done")), 2)
        self.assertTrue(self.h.worker.run_once())

    def test_purge(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        self.put_audio(phone, eid, helpers.seal_audio([b"\x00" * 3200]))
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid)), 1)
        self.h.worker.run_once()
        self.assertEqual(202, phone.request("POST", f"/v1/entries/{eid}/purge-request")[0])
        self.assertTrue(phone.request("GET", f"/v1/entries/{eid}")[1]["purge_requested"])
        self.assertEqual([eid], [r["entry_id"] for r in self.h.call("purge-list")])
        self.assertEqual(200, phone.request("DELETE", f"/v1/entries/{eid}/purge-request")[0])
        self.assertEqual([], self.h.call("purge-list"))
        self.h.call("purge", entry_id=eid)
        self.assertFalse(os.path.exists(os.path.join(self.h.env.config.entries_dir, eid)))
        self.assertEqual(410, phone.request("GET", f"/v1/entries/{eid}/transcript")[0])
        self.assertEqual("purged", self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid)), 9)[1]["error"])
        feed = phone.request("GET", "/v1/entries")[1]["entries"]
        self.assertEqual([(eid, True)], [(e["entry_id"], e["purged"]) for e in feed])
        self.assertEqual(0, self.h.brain.db.counts()["transcripts"])

    # --- photos (§5.5) ----------------------------------------------------------

    def put_photo(self, phone, eid, pid, data):
        return phone.request("PUT", f"/v1/entries/{eid}/photos/{pid}", data)

    def photo_files(self, eid):
        d = os.path.join(self.h.env.config.entries_dir, eid)
        return sorted(f for f in os.listdir(d) if f.startswith("photo-")) if os.path.isdir(d) else []

    def test_brain_info_has_max_photo_bytes(self):
        body = self.anon.request("GET", "/v1/brain", sign=False)[1]
        self.assertEqual(1 << 20, body["max_photo_bytes"])  # helpers.make_env's limit
        default = next(f.default for f in dataclasses.fields(Config) if f.name == "max_photo_bytes")
        self.assertEqual(8 << 20, default)

    def test_photo_upload(self):
        phone = self.h.pair()
        eid, pid = helpers.new_entry_id(), helpers.new_entry_id()
        data = helpers.seal_photo()
        status, body, _ = self.put_photo(phone, eid, pid, data)
        self.assertEqual(200, status)
        self.assertEqual(
            {"entry_id": eid, "file": "photo", "photo_id": pid, "result": "stored", "sha256": sealed.sha256_hex(data), "size": len(data)}, body
        )
        self.assertEqual("unchanged", self.put_photo(phone, eid, pid, data)[1]["result"])
        path = os.path.join(self.h.env.config.entries_dir, eid, f"photo-{pid}.pdy")
        with open(path, "rb") as f:
            self.assertEqual(data, f.read())
        self.assertEqual(0o600, stat.S_IMODE(os.stat(path).st_mode))
        self.assertEqual("bad_request", self.put_photo(phone, eid, "not-a-ulid", data)[1]["error"])
        self.assertEqual("bad_request", self.put_photo(phone, "not-an-id", pid, data)[1]["error"])
        c = http.client.HTTPConnection("127.0.0.1", self.h.metrics.server_address[1])
        c.request("GET", "/metrics")
        text = c.getresponse().read().decode()
        self.assertIn('diary_brain_uploads_total{file="photo",result="stored"} 1', text)
        self.assertIn('diary_brain_uploads_total{file="photo",result="unchanged"} 1', text)
        self.assertNotIn(pid, self.log.getvalue())

    def test_photo_is_immutable(self):
        phone = self.h.pair()
        eid, pid = helpers.new_entry_id(), helpers.new_entry_id()
        first = helpers.seal_photo()
        self.put_photo(phone, eid, pid, first)
        status, body, _ = self.put_photo(phone, eid, pid, helpers.seal_photo())
        self.assertEqual((409, "immutable"), (status, body["error"]))
        with open(os.path.join(self.h.env.config.entries_dir, eid, f"photo-{pid}.pdy"), "rb") as f:
            self.assertEqual(first, f.read())

    def test_photo_rewrap_is_stored(self):
        phone = self.h.pair()
        eid, pid = helpers.new_entry_id(), helpers.new_entry_id()
        first = helpers.seal_photo()
        self.put_photo(phone, eid, pid, first)
        extra = helpers.rsa.generate_private_key(public_exponent=65537, key_size=2048).public_key()
        wrapped = sealed.rewrap(first, helpers.brain_key(), "brain:", {"recovery:extra": extra})
        self.assertNotEqual(first, wrapped)
        self.assertEqual("stored", self.put_photo(phone, eid, pid, wrapped)[1]["result"])
        self.assertEqual("unchanged", self.put_photo(phone, eid, pid, wrapped)[1]["result"])
        self.assertEqual("stored", self.put_photo(phone, eid, pid, first)[1]["result"])  # the header may change back too

    def test_photo_not_jpeg_rejected(self):
        phone = self.h.pair()
        eid, pid = helpers.new_entry_id(), helpers.new_entry_id()
        jpeg = helpers.fake_jpeg()
        bad = {
            "not a jpeg": helpers.seal_photo(b"\x89PNG\r\n\x1a\n" + b"\x00" * 64),
            "empty frame": helpers.seal_photo(b""),
            "two frames": sealed.seal([jpeg, jpeg], sealed.ROLE_PHOTO, helpers.recipients()),
            "audio role": helpers.seal_audio([jpeg]),
            "not pdy1": b"PDY1 not really",
        }
        for why, data in bad.items():
            status, body, _ = self.put_photo(phone, eid, pid, data)
            self.assertEqual((422, "bad_file"), (status, body["error"]), why)
        golden = (helpers.GOLDEN_ENTRY / "audio.pdy").read_bytes()
        self.assertEqual("wrong_recipient", self.put_photo(phone, eid, pid, golden)[1]["error"])
        self.assertEqual([], self.photo_files(eid))

    def test_photo_too_large(self):
        phone = self.h.pair()
        status, body, _ = self.put_photo(phone, helpers.new_entry_id(), helpers.new_entry_id(), b"x" * ((1 << 20) + 1))
        self.assertEqual((413, "too_large"), (status, body["error"]))

    def test_too_large_is_answered_after_the_whole_body(self):
        # Far bigger than the socket buffers: answering before reading the body reset
        # the connection mid-upload (BrokenPipeError on a slow host, peacelily 2027-01-01).
        phone = self.h.pair()
        status, body, _ = self.put_photo(phone, helpers.new_entry_id(), helpers.new_entry_id(), b"x" * (4 << 20))
        self.assertEqual((413, "too_large"), (status, body["error"]))

    def test_meta_drops_unlisted_photos(self):
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        a, b, c = (helpers.new_entry_id() for _ in range(3))
        for pid in (a, b, c):
            self.assertEqual("stored", self.put_photo(phone, eid, pid, helpers.seal_photo())[1]["result"])
        m = helpers.meta(eid, kind="paper", codec=None, photos=helpers.photos(a, b))
        self.put_meta(phone, eid, helpers.seal_meta(m), 1)
        self.assertEqual(sorted([f"photo-{a}.pdy", f"photo-{b}.pdy"]), self.photo_files(eid))
        # malformed items are ignored, not fatal; only well-formed ids keep a photo
        m["photos"] = [{"id": b}, "junk", {"id": 7}, None, {}]
        self.assertEqual("stored", self.put_meta(phone, eid, helpers.seal_meta(m), 2)[1]["result"])
        self.assertEqual([f"photo-{b}.pdy"], self.photo_files(eid))
        # a stale meta (409) deletes nothing
        self.put_photo(phone, eid, c, helpers.seal_photo())
        self.assertEqual(409, self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid)), 1)[0])
        self.assertEqual(sorted([f"photo-{b}.pdy", f"photo-{c}.pdy"]), self.photo_files(eid))
        # hide keeps photos
        m["photos"] = helpers.photos(b, c)
        m["hidden"] = True
        self.put_meta(phone, eid, helpers.seal_meta(m), 3)
        self.assertEqual(sorted([f"photo-{b}.pdy", f"photo-{c}.pdy"]), self.photo_files(eid))
        # no `photos` at all, or not a list: none listed
        m.pop("photos")
        self.put_meta(phone, eid, helpers.seal_meta(m), 4)
        self.assertEqual([], self.photo_files(eid))
        self.put_photo(phone, eid, a, helpers.seal_photo())
        m["photos"] = {"id": a}
        self.put_meta(phone, eid, helpers.seal_meta(m), 5)
        self.assertEqual([], self.photo_files(eid))
        self.assertTrue(os.path.exists(os.path.join(self.h.env.config.entries_dir, eid, "meta.pdy")))

    def test_meta_retry_prunes_after_a_failed_prune(self):
        """An `unchanged` meta (the phone retrying) prunes too: a prune that failed after the
        meta was stored, or an orphan photo uploaded since, goes with the retry."""
        phone = self.h.pair()
        eid = helpers.new_entry_id()
        a, b = helpers.new_entry_id(), helpers.new_entry_id()
        for pid in (a, b):
            self.put_photo(phone, eid, pid, helpers.seal_photo())
        data = helpers.seal_meta(helpers.meta(eid, kind="paper", codec=None, photos=helpers.photos(a)))
        store = self.h.brain.store
        real = store.delete_photo

        def failing(entry_id, photo_id):
            raise OSError("disk went away")

        store.delete_photo = failing
        try:
            status = self.put_meta(phone, eid, data, 1)[0]
        finally:
            store.delete_photo = real
        self.assertGreaterEqual(status, 500)
        self.assertEqual(sorted([f"photo-{a}.pdy", f"photo-{b}.pdy"]), self.photo_files(eid))
        status, body, _ = self.put_meta(phone, eid, data, 1)
        self.assertEqual((200, "unchanged"), (status, body["result"]))
        self.assertEqual([f"photo-{a}.pdy"], self.photo_files(eid))
        # an orphan uploaded after the meta goes with the next retry too
        self.put_photo(phone, eid, b, helpers.seal_photo())
        self.assertEqual("unchanged", self.put_meta(phone, eid, data, 1)[1]["result"])
        self.assertEqual([f"photo-{a}.pdy"], self.photo_files(eid))

    def test_purge_removes_photos(self):
        phone = self.h.pair()
        eid, pid = helpers.new_entry_id(), helpers.new_entry_id()
        self.put_photo(phone, eid, pid, helpers.seal_photo())
        self.put_meta(phone, eid, helpers.seal_meta(helpers.meta(eid, kind="paper", codec=None, photos=helpers.photos(pid))), 1)
        self.assertEqual([f"photo-{pid}.pdy"], self.photo_files(eid))
        self.h.call("purge", entry_id=eid)
        self.assertFalse(os.path.exists(os.path.join(self.h.env.config.entries_dir, eid)))
        status, body, _ = self.put_photo(phone, eid, pid, helpers.seal_photo())
        self.assertEqual((410, "purged"), (status, body["error"]))
        self.assertFalse(os.path.exists(os.path.join(self.h.env.config.entries_dir, eid)))

    def test_change_feed_pages(self):
        phone = self.h.pair()
        ids = [helpers.new_entry_id() for _ in range(5)]
        for eid in ids:
            self.put_audio(phone, eid, helpers.seal_audio([b"\x00" * 320]))
        page = phone.request("GET", "/v1/entries?since=0&limit=2")[1]
        self.assertEqual((2, True), (len(page["entries"]), page["more"]))
        seen = [e["entry_id"] for e in page["entries"]]
        while page["more"]:
            page = phone.request("GET", f"/v1/entries?since={page['next']}&limit=2")[1]
            seen += [e["entry_id"] for e in page["entries"]]
        self.assertEqual(ids, seen)
        self.assertEqual("bad_request", phone.request("GET", "/v1/entries?limit=999")[1]["error"])


class WorkerTest(unittest.TestCase):
    def setUp(self):
        self.h = Harness()
        self.phone = self.h.pair()

    def tearDown(self):
        self.h.close()

    def upload(self, eid, frames=None):
        self.phone.request("PUT", f"/v1/entries/{eid}/audio", helpers.seal_audio(frames or [b"\x00" * 3200]))
        self.phone.request("PUT", f"/v1/entries/{eid}/meta?rev=1", helpers.seal_meta(helpers.meta(eid)))

    def test_failure_is_retried_and_logged_without_content(self):
        self.h.model.fail = RuntimeError("CUDA out of memory: SECRET-ish detail")
        eid = helpers.new_entry_id()
        self.upload(eid)
        with self.assertLogs("diary_brain.worker", "WARNING") as logs:
            self.assertTrue(self.h.worker.run_once())
        self.assertIn("RuntimeError", logs.output[0])
        self.assertNotIn("SECRET", logs.output[0])
        self.assertNotIn(eid, logs.output[0])
        self.assertEqual("queued", self.phone.request("GET", f"/v1/entries/{eid}")[1]["transcript"]["status"])
        self.assertFalse(self.h.worker.run_once())  # backing off

    def test_rerun_and_activate(self):
        eid = helpers.new_entry_id()
        self.upload(eid)
        self.h.worker.run_once()
        first = self.phone.request("GET", f"/v1/entries/{eid}/transcript")[1]["run_id"]
        r = self.h.call("rerun", model="fake-model-2", note="compare")
        self.assertEqual(1, r["queued"])
        self.h.worker.run_once()
        self.assertEqual(2, self.h.loader.loads)  # swapped models
        self.assertEqual(first, self.phone.request("GET", f"/v1/entries/{eid}/transcript")[1]["run_id"])  # still the active run
        self.assertEqual(r["run_id"], self.phone.request("GET", f"/v1/entries/{eid}/transcript?run={r['run_id']}")[1]["run_id"])
        self.h.call("activate", run_id=r["run_id"])
        t = self.phone.request("GET", f"/v1/entries/{eid}/transcript")[1]
        self.assertEqual((r["run_id"], "faster-whisper/fake-model-2/int8"), (t["run_id"], t["model_id"]))
        runs = self.h.call("runs")
        self.assertEqual([1, 1], [x["transcripts"] for x in runs])
        with self.assertRaises(RuntimeError):
            self.h.call("rerun", model="not-configured")

    def test_rerun_skips_paused_entries(self):
        eid = helpers.new_entry_id()
        self.phone.request("PUT", f"/v1/entries/{eid}/audio", helpers.seal_audio([b"\x00" * 3200]))
        self.phone.request("PUT", f"/v1/entries/{eid}/meta?rev=1", helpers.seal_meta(helpers.meta(eid, state="Paused")))
        r = self.h.call("rerun", model="fake-model-2")
        self.assertEqual(0, r["queued"])
        self.assertFalse(self.h.worker.run_once())

    def test_restart_keeps_the_queue(self):
        eid = helpers.new_entry_id()
        self.upload(eid)
        self.h.brain.db.claim(now_ms())  # "running" when the process dies
        self.h.brain.close()
        c = self.h.env.config
        self.h.brain = Brain(c, transcriber=self.h.transcriber)
        self.h.http.brain = self.h.brain
        self.h.http.routes = api._routes(self.h.brain)  # the handlers close over the brain
        self.h.admin.brain = self.h.brain
        self.h.metrics.brain = self.h.brain
        self.h.worker = Worker(self.h.brain)
        self.assertTrue(self.h.worker.run_once())
        self.assertEqual(200, self.phone.request("GET", f"/v1/entries/{eid}/transcript")[0])

    def test_admin_socket_is_private(self):
        mode = stat.S_IMODE(os.stat(self.h.env.config.admin_socket).st_mode)
        self.assertEqual(0o600, mode)
        status = self.h.call("status")
        self.assertEqual(helpers.brain_id(), status["recipient_id"])
        self.assertEqual(1, status["devices"])


class AnalysisApiTest(unittest.TestCase):
    """The feed's analysis field, GET .../analysis and GET /v1/search (protocol §6)."""

    def setUp(self):
        self.h = Harness(analysis_enabled=True)
        self.log = io.StringIO()
        self.log_handler = logging.StreamHandler(self.log)
        logging.getLogger("diary_brain").addHandler(self.log_handler)
        logging.getLogger("diary_brain").setLevel(logging.INFO)
        self.phone = self.h.pair()

    def tearDown(self):
        logging.getLogger("diary_brain").removeHandler(self.log_handler)
        self.h.close()

    def upload(self, eid=None, script=None, rev=1, **meta):
        eid = eid or helpers.new_entry_id()
        if script:
            self.h.model.script = script
        self.phone.request("PUT", f"/v1/entries/{eid}/audio", helpers.seal_audio([b"\x00" * 3200]))
        self.phone.request("PUT", f"/v1/entries/{eid}/meta?rev={rev}", helpers.seal_meta(helpers.meta(eid, **meta)))
        return eid

    def derive_all(self):
        while self.h.derive.run_once():
            pass

    def analysed(self, script=None):
        eid = self.upload(script=script)
        self.assertTrue(self.h.worker.run_once())
        self.derive_all()
        return eid

    def state(self, eid):
        return self.phone.request("GET", f"/v1/entries/{eid}")[1]["analysis"]

    def analysis(self, eid, query="", **kw):
        return self.phone.request("GET", f"/v1/entries/{eid}/analysis{query}", **kw)

    def search(self, q, **params):
        return self.phone.request("GET", "/v1/search?" + urlencode({"q": q, **params}))

    def hits(self, q, **params):
        status, body, _ = self.search(q, **params)
        self.assertEqual(200, status, body)
        return body["hits"]

    def set_job(self, state, deferred_since=None):
        self.h.brain.db.conn.execute("UPDATE derive_jobs SET state = ?, deferred_since = ? WHERE kind = 'analyse'", (state, deferred_since))

    def test_feed_reports_analysis_states(self):
        eid = self.upload()
        empty = {"status": "none", "run_id": None, "model_id": None, "etag": None, "updated_at": None}
        self.assertEqual(empty, self.state(eid))
        self.h.worker.run_once()
        self.assertEqual({**empty, "status": "waiting"}, self.state(eid))  # no analysis run known yet
        self.h.derive.queue_backlogs()
        self.assertEqual({**empty, "status": "queued"}, self.state(eid))
        for state, since, want in (("queued", 1, "deferred"), ("running", 1, "running"), ("failed", None, "failed")):
            self.set_job(state, since)
            self.assertEqual(want, self.state(eid)["status"])
        self.set_job("queued")
        self.derive_all()
        done = self.phone.request("GET", "/v1/entries")[1]["entries"][0]["analysis"]
        self.assertEqual(("done", "diary:9b@analysis-9b.gguf:100"), (done["status"], done["model_id"]))
        self.assertTrue(done["etag"].startswith(f'"{done["run_id"]}.'))
        self.assertIsInstance(done["updated_at"], int)

    def test_stale_analysis_keeps_its_etag_while_queued(self):
        eid = self.analysed()
        before = self.state(eid)
        run = self.h.call("rerun", model="fake-model-2")["run_id"]
        self.assertTrue(self.h.worker.run_once())
        self.h.call("activate", run_id=run)
        self.assertEqual("waiting", self.state(eid)["status"])
        self.assertEqual(before["etag"], self.state(eid)["etag"])
        self.h.derive.queue_backlogs()  # the analysis is of another transcript now: queued again
        self.assertEqual({**before, "status": "queued"}, self.state(eid))
        self.assertEqual(200, self.analysis(eid)[0])  # the old one is still readable

    def test_analysis_route_and_304(self):
        eid = self.upload()
        self.h.worker.run_once()
        status, body, _ = self.analysis(eid)
        self.assertEqual((404, "not_found"), (status, body["error"]))
        self.derive_all()
        status, body, resp = self.analysis(eid)
        self.assertEqual(200, status)
        state = self.state(eid)
        self.assertEqual(state["etag"], resp.getheader("ETag"))
        transcript = self.phone.request("GET", f"/v1/entries/{eid}/transcript")[2].getheader("ETag")
        self.assertEqual(
            {
                "run_id": state["run_id"],
                "model_id": state["model_id"],
                "source_etag": transcript,
                "mood_guess": {"scale": 4, "words": ["calm"]},
                "mentions": [{"kind": "place", "name": "النهر", "sentence_idx": 1, "want_to_return": None}],
            },
            body,
        )
        status, empty, resp = self.analysis(eid, headers={"If-None-Match": state["etag"]})
        self.assertEqual((304, None, state["etag"]), (status, empty, resp.getheader("ETag")))
        self.assertEqual(body, self.analysis(eid, "?run=" + state["run_id"])[1])
        self.assertEqual(404, self.analysis(eid, "?run=nope")[0])
        self.assertEqual(404, self.analysis(helpers.new_entry_id())[0])
        self.assertEqual("bad_request", self.analysis("not-an-id")[1]["error"])

    def test_empty_mood_guess_is_null(self):
        self.h.llm.answers = [{"mood": {"scale": None, "words": []}, "mentions": []}]
        body = self.analysis(self.analysed())[1]
        self.assertEqual((None, []), (body["mood_guess"], body["mentions"]))

    # --- admin: status, runs, rerun, metrics ----------------------------------------

    def scrape(self):
        c = http.client.HTTPConnection("127.0.0.1", self.h.metrics.server_address[1])
        c.request("GET", "/metrics")
        return c.getresponse().read().decode()

    def test_rerun_kind_analyse_queues_all(self):
        first, second = self.analysed(), self.analysed()
        old = self.h.call("status")["active_run"]
        old_analyse = self.h.brain.db.active_run("analyse")
        r = self.h.call("rerun", kind="analyse", note="again")
        self.assertEqual(2, r["queued"])
        self.assertNotEqual(old_analyse, r["run_id"])
        self.assertEqual(old_analyse, self.h.brain.db.active_run("analyse"))  # switched by hand, as a transcription rerun
        self.derive_all()
        rows = {x["run_id"]: x for x in self.h.call("runs")}
        self.assertEqual(("analyse", 2, 0), tuple(rows[r["run_id"]][k] for k in ("kind", "analyses", "pending")))
        self.assertEqual(("analyse", 2), (rows[old_analyse]["kind"], rows[old_analyse]["analyses"]))
        self.assertEqual(("transcribe", 2), (rows[old]["kind"], rows[old]["transcripts"]))
        self.assertEqual(2, rows[self.h.brain.db.active_run("index")]["index_entries"])
        self.h.call("activate", run_id=r["run_id"])
        self.assertEqual({r["run_id"]}, {self.state(first)["run_id"], self.state(second)["run_id"]})
        # a transcript saved after the rerun goes to the new run
        self.assertEqual(r["run_id"], self.state(self.analysed())["run_id"])

    def test_rerun_calls_no_llama_swap(self):
        """Resolving the model would load the 9B on the admin thread, evicting an agent's model."""
        eid = self.analysed()
        identity, running = self.h.llm.identity, self.h.llm.running

        def down(*_):
            raise AssertionError("llama-swap called")

        self.h.llm.identity = self.h.llm.running = down
        new = {}
        for kind in ("analyse", "index"):
            r = self.h.call("rerun", kind=kind)
            self.assertEqual(1, r["queued"])
            new[kind] = r["run_id"]
            self.assertEqual(IDENTITIES[self.h.brain.derive_model(kind)], self.h.brain.db.run(r["run_id"])["model_id"])
        self.h.llm.identity, self.h.llm.running = identity, running
        self.derive_all()
        runs = {x["run_id"]: x for x in self.h.call("runs")}
        # The jobs ran in the reruns' own runs, not moved: the model is the same.
        self.assertEqual((1, 1), (runs[new["analyse"]]["analyses"], runs[new["index"]]["index_entries"]))
        self.assertEqual(new["index"], self.h.brain.db.active_run("index"))
        self.assertEqual(200, self.analysis(eid)[0])

    def test_rerun_keeps_its_date_range(self):
        self.analysed()
        self.assertEqual(0, self.h.call("rerun", kind="analyse", date_to="2020-01-01")["queued"])

    def test_rerun_supersedes_jobs_still_queued(self):
        self.upload()
        self.h.worker.run_once()
        self.h.derive.queue_backlogs()
        r = self.h.call("rerun", kind="analyse")
        jobs = self.h.brain.db.conn.execute("SELECT run_id FROM derive_jobs WHERE kind = 'analyse'").fetchall()
        self.assertEqual([r["run_id"]], [j["run_id"] for j in jobs])

    def test_rerun_index_switches_once_complete(self):
        eid = self.analysed()
        self.analysed()
        old = self.h.brain.db.active_run("index")
        r = self.h.call("rerun", kind="index")
        self.assertEqual(2, r["queued"])
        self.assertEqual({"run_id": r["run_id"], "missing": 2}, self.h.call("status")["index_pending"])
        self.assertEqual(old, self.h.brain.db.active_run("index"))
        self.derive_all()
        self.assertEqual(r["run_id"], self.h.brain.db.active_run("index"))
        self.assertIsNone(self.h.call("status")["index_pending"])
        self.assertTrue(self.hits("synthetic", mode="semantic"))
        self.assertEqual(200, self.analysis(eid)[0])

    def test_rerun_refusals(self):
        for kw, message in (
            ({"kind": "analyse", "model": "fake-model"}, "only for transcribe"),
            ({"kind": "transcribe"}, "needs a model"),
            ({"kind": "mood"}, "unknown run kind"),
        ):
            with self.assertRaisesRegex(RuntimeError, message):
                self.h.call("rerun", **kw)

        for kind in ("analyse", "index"):
            with self.assertRaisesRegex(RuntimeError, f"no {kind} run yet: the first one starts by itself"):
                self.h.call("rerun", kind=kind)
        self.assertEqual(["transcribe"], [r["kind"] for r in self.h.call("runs")])
        self.h.brain.config.analysis_enabled = False
        with self.assertRaisesRegex(RuntimeError, "analysis is not enabled"):
            self.h.call("rerun", kind="index")

    def test_status_shows_derive_counts(self):
        none = {"queued": 0, "deferred": 0, "running": 0, "failed": 0}
        status = self.h.call("status")
        self.assertEqual({"index": none, "analyse": none}, status["derive"])
        self.assertIsNone(status["index_pending"])
        self.upload()
        self.h.worker.run_once()
        self.h.derive.queue_backlogs()
        for state, since, key in (("queued", None, "queued"), ("queued", 1, "deferred"), ("running", 1, "running"), ("failed", None, "failed")):
            self.set_job(state, since)
            self.assertEqual({"index": {**none, "queued": 1}, "analyse": {**none, key: 1}}, self.h.call("status")["derive"])
            text = self.scrape()
            self.assertIn(f'diary_brain_derive_jobs{{kind="analyse",state="{key}"}} 1', text)
            self.assertIn('diary_brain_derive_jobs{kind="index",state="queued"} 1', text)
        self.assertIn('diary_brain_jobs{state="queued"} 0', text)
        self.set_job("queued")
        self.derive_all()
        text = self.scrape()
        self.assertIn('diary_brain_derive_total{kind="analyse",result="done"} 1', text)
        self.assertIn('diary_brain_derive_seconds_total{kind="index"} ', text)
        self.assertNotIn("diary_brain_derive_jobs_total", text)

    def test_search_both_modes(self):
        arabic = self.analysed(ARABIC_SCRIPT)
        english = self.analysed(ENGLISH_SCRIPT)
        # Folded on both sides (teh marbuta, the article), answered with the text as stored.
        top = self.hits("مكتبه")[0]
        self.assertEqual(
            {"entry_id": arabic, "sentence_idx": 0, "start_ms": 0, "end_ms": 1200, "text": "ذهبت إلى المكتبة.", "via": "both"},
            {k: v for k, v in top.items() if k != "score"},
        )
        fts = self.hits("harbour", mode="fts")
        self.assertEqual([(english, 1, "Quiet harbour", "fts")], [(h["entry_id"], h["sentence_idx"], h["text"], h["via"]) for h in fts])
        self.assertEqual(2000, fts[0]["start_ms"])
        # The fake embedder gives equal texts equal vectors: the chunk's own text is nearest.
        semantic = self.hits("We walked home. Quiet harbour", mode="semantic")
        self.assertEqual([(english, 0, "semantic"), (arabic, 0, "semantic")], [(h["entry_id"], h["sentence_idx"], h["via"]) for h in semantic])
        self.assertEqual("We walked home.", semantic[0]["text"])
        self.assertGreater(semantic[0]["score"], semantic[1]["score"])
        self.assertEqual(1, len(self.hits("harbour", limit=1)))
        self.assertNotIn("harbour", self.log.getvalue())

    def test_search_hostile_queries(self):
        self.analysed()
        for q in ("", "   ", '"*', "NEAR", "-", "a AND (", "\0", "x" * 512):
            for mode in ("fts", "semantic", "both"):
                self.assertIsInstance(self.hits(q, mode=mode), list, (q, mode))
        self.assertEqual([], self.hits('"*'))
        self.assertEqual(200, self.phone.request("GET", "/v1/search")[0])
        for params in ({"limit": 0}, {"limit": 51}, {"limit": "x"}, {"mode": "bad"}):
            status, body, _ = self.search("tone", **params)
            self.assertEqual((400, "bad_request"), (status, body["error"]), params)
        status, body, _ = self.search("x" * 513)
        self.assertEqual((400, "bad_request"), (status, body["error"]))

    def test_search_without_the_embedder(self):
        self.analysed()

        def down(model, texts, timeout_s=None):
            raise LlmError("URLError")

        self.h.llm.embed = down
        self.assertEqual(["fts"], [h["via"] for h in self.hits("tone")])
        status, body, _ = self.search("tone", mode="semantic")
        self.assertEqual((503, "unavailable"), (status, body["error"]))
        self.assertEqual(["fts"], [h["via"] for h in self.hits("tone", mode="fts")])
        # an embedder answering with another size of vector is as good as down
        self.h.llm.embed = lambda model, texts, timeout_s=None: [[1.0, 0.0] for _ in texts]
        self.assertEqual(["fts"], [h["via"] for h in self.hits("tone")])
        self.assertEqual(503, self.search("tone", mode="semantic")[0])

    def test_search_does_not_wait_for_a_stalled_embedder(self):
        self.analysed()
        self.h.brain.llm = LlamaSwap(helpers.stalled_server(self))  # takes the request, never answers
        self.h.env.config.search_embed_timeout_s = 0.2
        # The test client gives up after 10 s, far below the client's 900 s default.
        self.assertEqual(["fts"], [h["via"] for h in self.hits("tone")])
        status, body, _ = self.search("tone", mode="semantic")
        self.assertEqual((503, "unavailable"), (status, body["error"]))

    def test_hidden_entry_vanishes_from_search_and_analysis(self):
        eid = self.analysed()
        self.assertTrue(self.hits("tone"))
        self.upload(eid, rev=2, hidden=True)
        for mode in ("fts", "semantic", "both"):
            self.assertEqual([], self.hits("tone", mode=mode))
        status, body, _ = self.analysis(eid)
        self.assertEqual((404, "hidden"), (status, body["error"]))
        self.assertEqual({"status": "hidden", "run_id": None, "model_id": None, "etag": None, "updated_at": None}, self.state(eid))
        self.h.call("purge", entry_id=eid)
        self.assertIsNone(self.state(eid))
        self.assertEqual(410, self.analysis(eid)[0])

    # --- search filters and the meaning-search flag ---------------------------------

    def entry(self, day, script=ENGLISH_SCRIPT, mentions=(), kind="spoken"):
        """An analysed entry recorded at noon UTC of [day], mentioning the (kind, name) pairs."""
        answer = {"mood": ANSWER["mood"], "mentions": [{"kind": k, "name": n, "sentence": 0} for k, n in mentions]}
        self.h.llm.answers = [answer]
        at = int(datetime.fromisoformat(day + "T12:00:00+00:00").timestamp() * 1000)
        eid = self.upload(script=script, recordedAt=at, kind=kind)
        self.assertTrue(self.h.worker.run_once())
        self.derive_all()
        return eid

    def found(self, q, **params):
        return {h["entry_id"] for h in self.hits(q, **params)}

    def test_search_filters(self):
        march = self.entry("2026-03-01", mentions=[("person", "أمل"), ("place", "Old Harbour")])
        april = self.entry("2026-04-10", mentions=[("person", "Nadia"), ("place", "أمل")], kind="written")
        for mode in ("fts", "semantic", "both"):
            for params, want in (
                ({}, {march, april}),
                ({"from": "2026-03-02"}, {april}),
                ({"to": "2026-03-31"}, {march}),
                ({"from": "2026-03-01", "to": "2026-03-01"}, {march}),  # both days inclusive
                ({"from": "2026-04-11"}, set()),
                ({"kind": "written"}, {april}),
                ({"kind": "writ"}, set()),
                ({"person": "امل"}, {march}),  # folded, and a place of that name doesn't count
                ({"place": "old harbour"}, {march}),
                ({"person": " Nadia "}, {april}),  # spaces around the name don't count
                ({"person": "Nadia", "place": "أمل"}, {april}),
                ({"person": "Nadia", "place": "Old Harbour"}, set()),
                ({"person": "nobody"}, set()),
            ):
                self.assertEqual(want, self.found("harbour", mode=mode, **params), (mode, params))
        for name in ("Nadia", "Old Harbour", "أمل", "harbour"):
            self.assertNotIn(name, self.log.getvalue())

    def test_search_filters_follow_the_served_analysis(self):
        eid = self.entry("2026-03-01", mentions=[("person", "Nadia")])
        self.h.llm.answers = [{"mood": ANSWER["mood"], "mentions": [{"kind": "person", "name": "Salma", "sentence": 0}]}]
        run = self.h.call("rerun", kind="analyse")["run_id"]
        self.derive_all()
        self.h.call("activate", run_id=run)
        self.assertEqual({eid}, self.found("harbour", person="Salma"))
        self.assertEqual(set(), self.found("harbour", person="Nadia"))

    def test_search_filters_apply_before_the_limit(self):
        long = [(0.0, 0.4, " The"), (0.4, 0.8, " crowded noisy old harbour market was loud all through the long"), (0.8, 1.2, " evening.")]
        old = self.entry("2026-01-05", script=long, mentions=[("person", "Nadia")])
        newer = {self.entry(f"2026-03-0{n}") for n in (1, 2)}
        # Nearest by words and by meaning to the newer entries: they fill the unfiltered top two.
        for mode, q in (("fts", "harbour"), ("semantic", "We walked home. Quiet harbour"), ("both", "harbour")):
            if mode != "both":
                self.assertEqual(newer, self.found(q, mode=mode, limit=2), mode)
            for params in ({"to": "2026-01-31"}, {"person": "Nadia"}):
                self.assertEqual({old}, self.found(q, mode=mode, limit=2, **params), (mode, params))

    def test_search_bad_dates(self):
        for name in ("from", "to"):
            for value in ("yesterday", "2026-13-01", "2026-02-30", "20260301", "2026-W10-1"):
                status, body, _ = self.search("tone", **{name: value})
                self.assertEqual((400, "bad_request"), (status, body.get("error")), (name, value))

    def test_search_says_whether_meaning_search_ran(self):
        def semantic(**params):
            status, body, _ = self.search("tone", **params)
            self.assertEqual(200, status, body)
            return body["semantic"]

        self.assertEqual((False, False), (semantic(), semantic(mode="semantic")))  # no index run yet
        self.analysed()
        self.assertEqual((True, True, False), (semantic(), semantic(mode="semantic"), semantic(mode="fts")))

        def down(model, texts, timeout_s=None):
            raise LlmError("URLError")

        self.h.llm.embed = down
        self.assertFalse(semantic())

    def test_unsigned_search_is_rejected(self):
        anon = Client(self.h.port)
        for target in ("/v1/search?q=tone", f"/v1/entries/{helpers.new_entry_id()}/analysis"):
            status, body, _ = anon.request("GET", target, sign=False)
            self.assertEqual((401, "bad_signature"), (status, body["error"]), target)


if __name__ == "__main__":
    unittest.main()
