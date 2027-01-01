"""Shared harness: dictate-stream.py loaded against a temp dir, fake desktop
tools (each call logged) and fake engines on real sockets."""
import http.server
import importlib.util
import json
import os
import shutil
import socketserver
import tempfile
import threading
import time
from pathlib import Path

HERE = Path(__file__).parent.parent
BASH = shutil.which("bash")  # no /usr/bin/env in the Nix build sandbox


def load(**config):
    """A fresh dictate-stream module with its own state, journal and tools."""
    tmp = Path(tempfile.mkdtemp(prefix="dictate-test-"))
    (tmp / "bin").mkdir()
    log = tmp / "calls.log"
    log.write_text("")
    bins = {}
    for name in ("notify-send", "wtype", "wl-copy", "wl-paste"):
        bins[name] = str(script(tmp / "bin" / name, f'echo "{name} $*" >> {log}'))
    # The panel: keeps every message it gets (panel()).
    bins["overlay"] = str(script(tmp / "bin" / "dictate-overlay", f"cat >> {tmp}/panel.log"))
    (tmp / "panel.log").write_text("")
    (tmp / "dictate").mkdir()  # the runtime dir
    bins["swaymsg"] = str(script(tmp / "bin" / "swaymsg", f"cat {tmp}/tree.json"))
    cfg = {
        "servers": [], "threads": 1, "output": "type", "prompt": "", "mode": "batch",
        "keep_days": 7, "default_lang": "en", "local_lang": "en", "whisper_model": "",
        "append_space": False, "work_apps": [], "max_sec": 600, "no_speech_sec": 10,
        "pause_ms": 550, "max_segment_sec": 25, "workers": 2, "waybar_signal": 8,
        "journal_dir": str(tmp / "journal"), "vad_model": "", "bin": bins,
        "local_socket": str(tmp / "local.sock"),
        "overlay": {"enable": False, "css": "", "long_session_sec": 600},
    } | config
    (tmp / "cfg.json").write_text(json.dumps(cfg))
    old = {k: os.environ.pop(k, None) for k in (
        "DICTATE_SERVERS", "DICTATE_OUTPUT", "DICTATE_JOURNAL_DIR", "DICTATE_LOCAL_SOCKET",
        "DICTATE_CONFIG", "XDG_RUNTIME_DIR")}
    os.environ.update(DICTATE_CONFIG=str(tmp / "cfg.json"), XDG_RUNTIME_DIR=str(tmp))
    try:
        spec = importlib.util.spec_from_file_location("dictate_stream_t", HERE / "dictate-stream.py")
        ds = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(ds)
    finally:
        for k, v in old.items():
            os.environ.pop(k, None)
            if v is not None:
                os.environ[k] = v
    ds.tmp, ds.calls = tmp, lambda: log.read_text().splitlines()
    focus(ds, 1)
    return ds


def panel(ds):
    """Every message the panel got, once it has closed."""
    if ds.PANEL and ds.PANEL.proc:
        ds.PANEL.proc.wait(5)
    return [json.loads(x) for x in (ds.tmp / "panel.log").read_text().splitlines()]


def script(path, body):
    path.write_text(f"#!{BASH}\n{body}\n")
    path.chmod(0o755)
    return path


def focus(ds, con_id, app="kitty"):
    (ds.tmp / "tree.json").write_text(json.dumps({"id": 0, "type": "root", "nodes": [
        {"id": i, "type": "con", "app_id": app, "focused": i == con_id, "nodes": []}
        for i in (1, 2)]}))


class Engine:
    """A whisper.cpp-like server on TCP, or the local engine on a unix socket."""

    def __init__(self, text, delay=0.0, unix=None):
        self.delay, self.requests = delay, 0
        engine = self

        class H(http.server.BaseHTTPRequestHandler):
            def reply(self, data):
                self.send_response(200)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                self.reply(b"ok")

            def do_POST(self):
                self.rfile.read(int(self.headers["Content-Length"]))
                engine.requests += 1
                time.sleep(engine.delay)
                try:
                    self.reply(json.dumps({"text": text}).encode())
                except OSError:
                    pass  # the client gave up

            def log_message(self, *a):
                pass

        if unix:
            class S(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
                daemon_threads = True
            self.srv = S(unix, H)
        else:
            self.srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
            self.url = f"http://127.0.0.1:{self.srv.server_port}"
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()

    def close(self):
        self.srv.shutdown()
        self.srv.server_close()


def session(ds, mode="batch", target=None, overlay=False):
    draft = ds.Draft.create("en", mode, "mic", journal=False, t0=time.time())
    draft.write_audio(b"\1\0" * ds.RATE)
    return ds.Session(draft, mode, overlay=overlay, stream_print=False,
                      **({"target": target} if target is not None else {}))


def speak(ds, sess, n=1, sec=1):
    for k in range(n):
        sess.submit((k * ds.RATE, (k + 1) * ds.RATE, ds.np.zeros(sec * ds.RATE, ds.np.float32)),
                    time.time())
