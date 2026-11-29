"""The owner's admin channel: a Unix socket (0600, user diary-brain; root reaches it
through doas). One JSON line in, one JSON line out. The database is open in the
service, so the CLI never opens it itself."""

import json
import logging
import os
import socket
import socketserver

log = logging.getLogger("diary_brain.admin")

MAX_LINE = 1 << 16


class _Handler(socketserver.StreamRequestHandler):
    def handle(self):
        line = self.rfile.readline(MAX_LINE)
        try:
            req = json.loads(line)
            result = self.server.brain.admin(req["cmd"], req.get("args") or {})
            reply = {"ok": True, "result": result}
        except (ValueError, KeyError, TypeError) as e:
            reply = {"ok": False, "error": str(e)}
        except Exception as e:  # noqa: BLE001
            log.error("admin command failed: %s", type(e).__name__)
            reply = {"ok": False, "error": f"internal error ({type(e).__name__})"}
        self.wfile.write(json.dumps(reply, ensure_ascii=False).encode("utf-8") + b"\n")


class AdminServer(socketserver.ThreadingUnixStreamServer):
    daemon_threads = True

    def __init__(self, path: str, brain):
        self.brain = brain
        try:
            os.unlink(path)
        except FileNotFoundError:
            pass
        old = os.umask(0o177)
        try:
            super().__init__(path, _Handler)
        finally:
            os.umask(old)
        os.chmod(path, 0o600)


def call(path: str, cmd: str, **args):
    """Client: runs one admin command; returns its result or raises RuntimeError."""
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
        s.connect(path)
        s.sendall(json.dumps({"cmd": cmd, "args": args}).encode("utf-8") + b"\n")
        buf = b""
        while not buf.endswith(b"\n"):
            chunk = s.recv(1 << 16)
            if not chunk:
                break
            buf += chunk
    reply = json.loads(buf)
    if not reply.get("ok"):
        raise RuntimeError(reply.get("error", "failed"))
    return reply["result"]
