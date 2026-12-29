"""A reachable but slow server must not hold a dictation up: the session
moves to this machine's engine, with the segments already sent."""
import socket
import sys
import threading
import time
import unittest

from support import Engine, load, script


class SlowServer(unittest.TestCase):
    def setUp(self):
        self.ds = load(servers=[])
        self.ds.SLOW_GRACE = 0.4
        self.server = Engine("server", delay=0)
        self.local = Engine("local", unix=self.ds.CFG["local_socket"])
        self.addCleanup(self.server.close)
        self.addCleanup(self.local.close)
        self.ds.CFG["servers"] = [self.server.url]

    def backends(self, lang="en"):
        b = self.ds.Backends(lang)
        b.probe()
        return b

    def audio(self, sec):
        return self.ds.np.zeros(int(sec * self.ds.RATE), self.ds.np.float32)

    def test_fast_server_is_kept(self):
        b = self.backends()
        self.assertEqual(b.transcribe(self.audio(0.1))[0], "server")
        self.assertEqual(b.url, self.server.url)

    def test_slow_server_is_left_for_the_local_engine(self):
        self.server.delay = 5
        b, t = self.backends(), time.monotonic()
        self.assertEqual(b.transcribe(self.audio(0.1))[0], "local")
        self.assertLess(time.monotonic() - t, 3)
        self.assertEqual(b.transcribe(self.audio(0.1))[0], "local")
        self.assertEqual(self.server.requests, 1)  # not asked again

    def test_a_segment_in_flight_moves_with_the_session(self):
        self.server.delay = 8
        b, out, t = self.backends(), {}, time.monotonic()
        threads = [threading.Thread(target=lambda s=s: out.update({s: b.transcribe(self.audio(s))[0]}))
                   for s in (0.1, 20)]  # the long one alone would wait 5 s
        for th in threads:
            th.start()
        for th in threads:
            th.join(12)
        self.assertEqual(out, {0.1: "local", 20: "local"})
        self.assertLess(time.monotonic() - t, 4)

    def test_a_long_segment_does_not_wait_its_own_length(self):
        self.server.delay = 9
        b, t = self.backends(), time.monotonic()
        self.assertEqual(b.transcribe(self.audio(20))[0], "local")
        self.assertLess(time.monotonic() - t, 8)

    def test_without_a_local_engine_it_waits(self):
        self.server.delay = 1
        self.assertEqual(self.backends("ar").transcribe(self.audio(0.1))[0], "server")

    def test_label_names_the_host_not_a_gpu(self):
        label = self.backends().label
        self.assertEqual(label, socket.gethostname())

    def test_local_whisper_still_starting_serves_both_workers(self):
        exe = script(self.ds.tmp / "bin" / "whisper-server", f"""exec {sys.executable} -c '
import http.server, sys, time
time.sleep(1)
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self): self.r(b"ok")
    def do_POST(self):
        self.rfile.read(int(self.headers["Content-Length"])); self.r(b"{{\\"text\\": \\"small\\"}}")
    def r(self, d):
        self.send_response(200); self.send_header("Content-Length", str(len(d))); self.end_headers(); self.wfile.write(d)
    def log_message(self, *a): pass
http.server.HTTPServer(("127.0.0.1", int(sys.argv[sys.argv.index("--port") + 1])), H).serve_forever()
' "$@" """)
        self.ds.CFG["bin"]["whisper-server"] = str(exe)
        self.ds.CFG["whisper_model"] = "small.bin"
        self.server.delay = 8
        b, out = self.backends("ar"), []
        self.addCleanup(b.close)

        def run():
            try:
                out.append(b.transcribe(self.audio(0.1))[0])
            except OSError as err:
                out.append(repr(err))
        threads = [threading.Thread(target=run) for _ in range(2)]
        for th in threads:
            th.start()
        for th in threads:
            th.join(12)
        self.assertEqual(out, ["small", "small"])


if __name__ == "__main__":
    unittest.main()
