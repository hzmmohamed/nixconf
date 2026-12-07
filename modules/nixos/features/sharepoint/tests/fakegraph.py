#!/usr/bin/env python3
"""Test helper: a fake Microsoft Graph server and a fake `rclone`.

FakeGraph serves canned answers on 127.0.0.1 (the nix build sandbox allows
loopback). Routes are keyed by (method, unquoted path with query), e.g.
("GET", "/drives/b!D?$select=name,webUrl"); an unknown route answers 404
itemNotFound. A route may hold a list of answers, served in turn (the last
one sticks), for an item that changes between requests. Every request lands
in `.calls` as (method, unquoted path, headers, body bytes).
"""
import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote


class FakeGraph:
    def __init__(self):
        self.routes = {}
        self.calls = []
        self.lock = threading.Lock()

    def __enter__(self):
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def _serve(self):
                n = int(self.headers.get("Content-Length") or 0)
                body = self.rfile.read(n) if n else b""
                path = unquote(self.path)
                with fake.lock:
                    fake.calls.append((self.command, path, dict(self.headers), body))
                    r = fake.routes.get((self.command, path), (404, {"error": {"code": "itemNotFound"}}, {}))
                    if isinstance(r, list):
                        r = r.pop(0) if len(r) > 1 else r[0]
                status, out, headers = r
                if isinstance(out, (dict, list)):
                    data = json.dumps(out).encode()
                    headers = {"Content-Type": "application/json", **(headers or {})}
                else:
                    data = out or b""
                self.send_response(status)
                for k, v in (headers or {}).items():
                    self.send_header(k, v)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = _serve

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.server.shutdown()
        self.server.server_close()
        return False

    def route(self, method, path, body, status=200, headers=None):
        self.routes[(method, path)] = (status, body, headers or {})

    def route_seq(self, method, path, answers):
        """Answers [(status, body) or (status, body, headers)] in turn; the last sticks."""
        self.routes[(method, path)] = [(a[0], a[1], a[2] if len(a) > 2 else {}) for a in answers]

    def paths(self, method=None):
        return [c[1] for c in self.calls if method is None or c[0] == method]


def fake_rclone(fb, dump, lsf_exit=0, lsf_stderr="", reveal=None):
    """A fake `rclone` in FakeBin `fb`: `config dump` prints `dump` (JSON),
    `listremotes` lists its keys, `lsf` prints `lsf_stderr` and exits
    `lsf_exit`, `reveal X` prints `reveal[X]` (a dict) when given;
    every call is logged like FakeBin.add's."""
    calls_file = fb.calls_dir / "rclone.jsonl"
    script = fb.bin_dir / "rclone"
    script.write_text("\n".join([
        f"#!{sys.executable}",
        "import json, sys",
        f"with open({str(calls_file)!r}, 'a') as f:",
        "    f.write(json.dumps(sys.argv) + chr(10))",
        "a = sys.argv[1:]",
        "if a[:2] == ['config', 'dump']:",
        f"    sys.stdout.write({json.dumps(dump)!r})",
        "    sys.exit(0)",
        "if a[:1] == ['listremotes']:",
        f"    sys.stdout.write(''.join(r + ':' + chr(10) for r in {list(dump)!r}))",
        "    sys.exit(0)",
        "if a[:1] == ['reveal']:",
        f"    sys.stdout.write({reveal!r}.get(a[1], '') if {reveal!r} else '')",
        "    sys.exit(0 if " + repr(bool(reveal)) + " else 1)",
        "if a[:1] == ['lsf']:",
        f"    sys.stderr.write({lsf_stderr!r})",
        f"    sys.exit({lsf_exit!r})",
        "sys.exit(1)",
    ]) + "\n")
    script.chmod(0o755)
    return script
