"""HTTP for the protocol (stdlib ThreadingHTTPServer on loopback, behind `tailscale serve`).

Request lines are never logged as sent (paths carry entry ids): each request
logs its method, route template, status, body size and duration.
"""

import json
import logging
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

from .service import ApiError

log = logging.getLogger("diary_brain.http")

ENROL_MAX = 16 << 10
# A body this far over a route's limit is still read (and dropped) before the
# 413, so the client sees the answer instead of a reset mid-upload; past it
# the connection is just closed.
DRAIN_SLACK = 16 << 20
ID = r"(?P<id>[^/]+)"
PHOTO_ID = r"(?P<photo_id>[^/]+)"  # a ULID, checked by the brain (400 bad_request), like ID
SEARCH_PARAMS = ("q", "limit", "mode", "from", "to", "kind", "person", "place")  # in Brain.search's order


class Route:
    def __init__(self, method, pattern, name, handler, max_body=0, signed=True):
        self.method = method
        self.regex = re.compile(pattern)
        self.name = name
        self.handler = handler
        self.max_body = max_body
        self.signed = signed


def _routes(brain):
    cfg = brain.config
    return [
        Route("GET", r"/v1/brain", "brain", lambda r: (200, brain.brain_info()), signed=False),
        Route("POST", r"/v1/enrol", "enrol", lambda r: (202, brain.enrol(r.method, r.target, r.headers, r.body)), ENROL_MAX, signed=False),
        Route("GET", r"/v1/enrol/status", "enrol-status", lambda r: (200, brain.enrol_status(r.method, r.target, r.headers)), signed=False),
        Route("GET", r"/v1/device", "device", lambda r: (200, brain.device_info(r.device_id))),
        Route("GET", r"/v1/entries", "entries", lambda r: (200, brain.changes(r.q("since"), r.q("limit")))),
        Route("GET", rf"/v1/entries/{ID}", "entry", lambda r: (200, brain.entry_state(r.match["id"]))),
        Route("PUT", rf"/v1/entries/{ID}/meta", "put-meta", lambda r: (200, brain.put_meta(r.device_id, r.match["id"], r.q("rev"), r.body)), cfg.max_meta_bytes),
        Route("PUT", rf"/v1/entries/{ID}/audio", "put-audio", lambda r: (200, brain.put_audio(r.device_id, r.match["id"], r.body)), cfg.max_audio_bytes),
        Route(
            "PUT",
            rf"/v1/entries/{ID}/photos/{PHOTO_ID}",
            "put-photo",
            lambda r: (200, brain.put_photo(r.device_id, r.match["id"], r.match["photo_id"], r.body)),
            cfg.max_photo_bytes,
        ),
        Route("GET", rf"/v1/entries/{ID}/transcript", "transcript", lambda r: _tagged(brain.transcript, r)),
        Route("GET", rf"/v1/entries/{ID}/analysis", "analysis", lambda r: _tagged(brain.analysis, r)),
        Route("GET", r"/v1/search", "search", lambda r: (200, brain.search(*map(r.q, SEARCH_PARAMS)))),
        Route("POST", rf"/v1/entries/{ID}/purge-request", "purge-request", lambda r: (202, brain.purge_request(r.match["id"], True))),
        Route("DELETE", rf"/v1/entries/{ID}/purge-request", "purge-cancel", lambda r: (200, brain.purge_request(r.match["id"], False))),
    ]


def _tagged(read, r):
    """A run-addressable read with an ETag: `read(entry_id, run)` -> (body, etag)."""
    body, etag = read(r.match["id"], r.q("run"))
    if etag in [t.strip() for t in (r.headers.get("If-None-Match") or "").split(",")]:
        return 304, None, {"ETag": etag}
    return 200, body, {"ETag": etag}


class Request:
    def __init__(self, method, target, headers, match, query):
        self.method = method
        self.target = target
        self.headers = headers
        self.match = match
        self.query = query
        self.body = b""
        self.device_id = None

    def q(self, name):
        values = self.query.get(name)
        return values[0] if values else None


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "diary-brain"
    sys_version = ""
    timeout = 120

    def do_GET(self):
        self._dispatch("GET")

    def do_PUT(self):
        self._dispatch("PUT")

    def do_POST(self):
        self._dispatch("POST")

    def do_DELETE(self):
        self._dispatch("DELETE")

    def log_request(self, code="-", size="-"):
        pass  # _dispatch logs its own line, without the path

    def log_error(self, format, *args):  # noqa: A002 - BaseHTTPRequestHandler's signature
        log.warning("http error before routing (malformed request line or headers)")

    def _dispatch(self, method):
        brain = self.server.brain
        started = time.monotonic()
        status, route_name, size = 500, "unknown", 0
        try:
            split = urlsplit(self.path)
            route, match = None, None
            for r in self.server.routes:
                m = r.regex.fullmatch(split.path)
                if m and r.method == method:
                    route, match = r, m
                    break
                if m:
                    route_name = r.name
            if route is None:
                raise ApiError(404 if route_name == "unknown" else 405, "not_found" if route_name == "unknown" else "bad_request")
            route_name = route.name
            req = Request(method, self.path, self.headers, match, parse_qs(split.query, keep_blank_values=True))
            if self.headers.get("Transfer-Encoding"):
                raise ApiError(400, "bad_request", "chunked bodies are not supported")
            try:
                size = int(self.headers.get("Content-Length") or "0")
            except ValueError as e:
                raise ApiError(400, "bad_request", "Content-Length") from e
            if size < 0:
                raise ApiError(400, "bad_request", "Content-Length")
            if size > route.max_body:
                self.close_connection = True
                if size <= route.max_body + DRAIN_SLACK:
                    self._drain(size)
                raise ApiError(413, "too_large", f"at most {route.max_body} bytes")
            signed = None
            if route.signed:
                signed = brain.authenticate(method, self.path, self.headers)  # before reading the body
                req.device_id = signed.device_id
            req.body = self._read(size)
            if signed:
                brain.check_body(signed, req.body)
            result = route.handler(req)
            status, body = result[0], result[1]
            headers = result[2] if len(result) > 2 else {}
            self._send(status, body, headers)
        except ApiError as e:
            status = e.status
            self._send(status, {"error": e.code, "detail": e.detail, **e.extra})
        except (ConnectionError, TimeoutError):
            status = 499
            self.close_connection = True
        except Exception as e:  # noqa: BLE001 - never echo internals; log the class only
            status = 500
            log.error("internal error in %s: %s", route_name, type(e).__name__)
            self._send(500, {"error": "internal", "detail": ""})
        finally:
            brain.metrics.inc("diary_brain_requests_total", route=route_name, status=str(status))
            log.info("%s %s %d %d B %.0f ms", method, route_name, status, size, (time.monotonic() - started) * 1000)

    def _read(self, size):
        chunks, left = [], size
        while left:
            chunk = self.rfile.read(min(left, 1 << 20))
            if not chunk:
                raise ConnectionError("body truncated")
            chunks.append(chunk)
            left -= len(chunk)
        return b"".join(chunks)

    def _drain(self, size):
        left = size
        while left:
            chunk = self.rfile.read(min(left, 1 << 20))
            if not chunk:
                return
            left -= len(chunk)

    def _send(self, status, body, headers=None):
        data = b"" if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        if body is not None:
            self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        if self.close_connection:
            self.send_header("Connection", "close")
        self.end_headers()
        if data:
            self.wfile.write(data)


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, brain):
        self.brain = brain
        self.routes = _routes(brain)
        super().__init__(address, Handler)


class MetricsHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/metrics":
            self.send_error(404)
            return
        data = self.server.brain.metrics.render(self.server.brain.gauges()).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; version=0.0.4")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, format, *args):  # noqa: A002
        pass


class MetricsServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, brain):
        self.brain = brain
        super().__init__(address, MetricsHandler)
