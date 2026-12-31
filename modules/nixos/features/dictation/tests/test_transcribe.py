"""transcribe: paragraphs, and a whole run against a fake whisper server
(fake ffmpeg and notify-send first on PATH)."""
import http.server
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path

HERE = Path(__file__).parent.parent
sys.path.insert(0, str(HERE))
import transcribe as t  # noqa: E402

FAKES = {
    "ffmpeg": '#!/bin/sh\nfor a; do out=$a; done\nprintf mp3 > "$out"\n',
    "notify-send": '#!/bin/sh\necho "notify $*" >> "$FAKE_LOG"\necho 5\n',
}
ANSWER = {"language": "english", "segments": [
    {"start": 0.0, "end": 2.0, "text": " Hello there."},
    {"start": 2.1, "end": 4.0, "text": " Same paragraph."},
    {"start": 6.0, "end": 8.0, "text": " After a pause."}]}


class Fake(http.server.BaseHTTPRequestHandler):
    seen = []

    def do_GET(self):
        self.send_response(200)
        self.end_headers()

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        Fake.seen.append(body)
        data = json.dumps(ANSWER).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *a):
        pass


class Paragraphs(unittest.TestCase):
    def test_pause_breaks(self):
        self.assertEqual(t.paragraphs(ANSWER["segments"]), ["Hello there. Same paragraph.", "After a pause."])

    def test_long_run_breaks_at_sentence_end(self):
        segs = [{"start": i, "end": i + 0.9, "text": "x" * 99 + "."} for i in range(10)]
        self.assertGreater(len(t.paragraphs(segs)), 1)

    def test_plain_text_answer(self):
        self.assertEqual(t.paragraphs([{"text": " just text "}]), ["just text"])


class Run(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        bindir = self.tmp / "bin"
        bindir.mkdir()
        for name, body in FAKES.items():
            (bindir / name).write_text(body)
            (bindir / name).chmod(0o755)
        self.env = {**os.environ, "PATH": f"{bindir}:{os.environ['PATH']}", "FAKE_LOG": str(self.tmp / "log")}

    def run_on(self, servers, **env):
        src = self.tmp / "talk.m4a"
        src.write_text("audio")
        r = subprocess.run([sys.executable, str(HERE / "transcribe.py"), str(src)], capture_output=True, text=True,
                           env={**self.env, "TRANSCRIBE_SERVERS": servers, **env}, timeout=30)
        return r, self.tmp / "talk.txt", (self.tmp / "log").read_text()

    def test_writes_txt_next_to_the_file(self):
        srv = http.server.HTTPServer(("127.0.0.1", 0), Fake)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            r, out, log = self.run_on(f"http://127.0.0.1:1 http://127.0.0.1:{srv.server_port}")
        finally:
            srv.shutdown()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(out.read_text(), "Hello there. Same paragraph.\n\nAfter a pause.\n")
        self.assertIn(b'name="response_format"', Fake.seen[-1])
        self.assertIn("Ready", log)

    def test_never_overwrites_a_text_file_of_the_same_name(self):
        srv = http.server.HTTPServer(("127.0.0.1", 0), Fake)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        (self.tmp / "talk.txt").write_text("my notes")
        try:
            for _ in range(2):
                r, out, log = self.run_on(f"http://127.0.0.1:{srv.server_port}")
                self.assertEqual(r.returncode, 0, r.stderr)
        finally:
            srv.shutdown()
        self.assertEqual(out.read_text(), "my notes")
        for name in ("talk (transcript).txt", "talk (transcript 2).txt"):
            self.assertIn("After a pause.", (self.tmp / name).read_text())
            self.assertIn(name, log)

    def test_no_server_says_so(self):
        r, out, log = self.run_on("http://127.0.0.1:1")
        self.assertEqual(r.returncode, 1)
        self.assertFalse(out.exists())
        self.assertIn("No transcription server reachable", log)

    def test_falls_back_to_a_local_server_and_stops_it(self):
        fake = self.tmp / "bin" / "whisper-server"
        pidfile = self.tmp / "local.pid"
        fake.write_text(f"""#!{sys.executable}
import http.server, json, os, sys
open({str(pidfile)!r}, "w").write(str(os.getpid()))
args = sys.argv[1:]
assert "--vad-model" in args, args
port = int(args[args.index("--port") + 1])
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200); self.end_headers()
    def do_POST(self):
        self.rfile.read(int(self.headers["Content-Length"]))
        body = json.dumps({{"language": "arabic", "segments": [{{"start": 0, "end": 1, "text": " local"}}]}}).encode()
        self.send_response(200); self.end_headers(); self.wfile.write(body)
    def log_message(self, *a):
        pass
http.server.HTTPServer(("127.0.0.1", port), H).serve_forever()
""")
        fake.chmod(0o755)
        r, out, log = self.run_on("http://127.0.0.1:1", TRANSCRIBE_LOCAL_SERVER=str(fake),
                                  TRANSCRIBE_LOCAL_MODEL="small.bin", TRANSCRIBE_VAD_MODEL="vad.bin")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(out.read_text(), "local\n")
        self.assertIn("on this machine", log)
        pid = int(pidfile.read_text())
        self.assertFalse(Path(f"/proc/{pid}").exists())  # stopped and reaped


if __name__ == "__main__":
    unittest.main()
