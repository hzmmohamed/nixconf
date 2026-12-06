"""Tailnet route per peer: LAN, directly over the internet (spends quota),
relayed (DERP), or idle; from `tailscale status --json`.

`GET /routes` (collector thread, trusted networks only) answers the phone's
tile: how butternut reaches *you*, with today's tailnet GB for that peer.
Requests from butternut itself (loopback or its own tailnet addresses) get
routes without any figures: usage data is not shown to agents. The CLI
(`data-usage routes`) never shows figures either.
"""
import ipaddress
import json
import subprocess
import sys
import threading
import time
from datetime import date
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from store import GB

# The one definition of "LAN" (same list in network-ui's jq and battery-alert):
# a carrier's 100.64/10 and other special ranges count as the internet.
LAN_NETS = [ipaddress.ip_network(n) for n in
            ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "fe80::/10", "fc00::/7")]
LABEL = {"lan": "LAN", "internet": "internet", "relay": "relay", "idle": "idle"}


def _host(curaddr: str) -> str:
    host = curaddr.rsplit(":", 1)[0] if curaddr.count(":") == 1 or curaddr.startswith("[") else curaddr
    return host.strip("[]")


def route_of(peer: dict) -> str:
    cur = peer.get("CurAddr") or ""
    if cur:
        try:
            ip = ipaddress.ip_address(_host(cur).split("%")[0])
        except ValueError:
            return "internet"
        return "lan" if any(ip in n for n in LAN_NETS if n.version == ip.version) else "internet"
    return "relay" if peer.get("Active") else "idle"


def _own(status: dict, requester) -> bool:
    if requester is None:
        return True
    try:
        if ipaddress.ip_address(requester.split("%")[0]).is_loopback:
            return True
    except ValueError:
        return True
    return requester in ((status.get("Self") or {}).get("TailscaleIPs") or [])


VERDICTS = {"unset", "on_track", "over_pace", "used_up"}
MAX_AGE = 300  # s: the exporter runs every minute


def read_extras(status_dir) -> dict:
    """The phone-status files (features/phone-status.nix writes status.json
    every minute as root): agents waiting summed, server mode if any file has
    it on, the quota verdict from whichever file carries one, the oldest wait
    (`waiting_since`, unix seconds) over all of them. Unreadable,
    malformed or stale (older than MAX_AGE: the exporter stopped) files are
    skipped; no directory gives {}."""
    from pathlib import Path
    d = Path(status_dir)
    if not d.is_dir():
        return {}
    waiting, working, server, verdict, since, seen = 0, 0, False, None, None, False
    for f in sorted(d.glob("*.json")):
        try:
            if not f.is_file() or time.time() - f.stat().st_mtime > MAX_AGE:
                continue
            data = json.loads(f.read_text())
        except (OSError, ValueError):
            continue
        if not isinstance(data, dict):
            continue
        def count(key):
            v = data.get(key, 0)
            return v if isinstance(v, int) and not isinstance(v, bool) and v >= 0 else 0
        waiting += count("waiting")
        working += count("working")
        server = server or data.get("server_mode") is True
        if data.get("verdict") in VERDICTS:
            verdict = data["verdict"]
        s = data.get("waiting_since")
        if isinstance(s, int) and not isinstance(s, bool) and s > 0 and count("waiting") > 0:
            since = s if since is None else min(since, s)
        seen = True
    if not seen:
        return {}
    out = {"waiting": waiting, "working": working, "server_mode": server}
    if verdict:
        out["verdict"] = verdict
    if since is not None:
        out["waiting_since"] = since
    return out


def routes_body(status: dict, today_bytes: dict, requester, figure_clients=frozenset(), extras=None) -> dict:
    """Routes for everyone; a GB figure (and the quota verdict) only for an
    allowlisted client (the phones in the hosts registry), only about itself
    (`you`). Never for butternut itself, the LAN, containers or other tailnet
    hosts (agent hosts). `extras` (read_extras): counts any tailnet peer may
    see, agents working and waiting (and since when the oldest has waited) and
    server mode, no titles."""
    if requester and requester.lower().startswith("::ffff:"):  # dual-stack socket, IPv4 client
        requester = requester[7:]
    figures = bool(requester) and requester in figure_clients and not _own(status, requester)
    peers, you = [], None
    for p in sorted((status.get("Peer") or {}).values(), key=lambda p: (p.get("HostName") or "").lower()):
        if not p.get("Online", True):
            continue
        e = {"name": p.get("HostName") or "?", "route": route_of(p), "addr": _host(p.get("CurAddr") or ""),
             "relay": p.get("Relay") or ""}
        peers.append(e)
        if requester and requester in (p.get("TailscaleIPs") or []) and not _own(status, requester):
            you = dict(e)
            if figures:
                you["gb_today"] = round(today_bytes.get(e["name"], 0) / GB, 2)
                if extras and extras.get("verdict"):
                    you["verdict"] = extras["verdict"]
    body = {"host": (status.get("Self") or {}).get("HostName") or "", "peers": peers, "you": you}
    if extras:
        body["waiting"] = extras.get("waiting", 0)
        body["working"] = extras.get("working", 0)
        body["server_mode"] = bool(extras.get("server_mode"))
        if extras.get("waiting_since"):
            body["waiting_since"] = extras["waiting_since"]
    return body


class StatusCache:
    """`tailscale status` at most once per `ttl` seconds, however many requests."""

    def __init__(self, fetch, ttl=5.0):
        self.fetch, self.ttl = fetch, ttl
        self.value, self.at = None, 0.0
        self.lock = threading.Lock()

    def get(self):
        with self.lock:
            if self.value is None or time.monotonic() - self.at > self.ttl:
                self.value, self.at = self.fetch(), time.monotonic()
            return self.value


def text_lines(body: dict):
    out = []
    for p in body["peers"]:
        extra = p["addr"] if p["route"] in ("lan", "internet") else (f"DERP {p['relay']}" if p["route"] == "relay" else "")
        out.append(f"{p['name'][:16]:<17}{LABEL[p['route']]:<10}{extra}".rstrip())
    return out


def tailscale_status() -> dict:
    try:
        p = subprocess.run(["tailscale", "status", "--json"], capture_output=True, text=True, timeout=5)
        return json.loads(p.stdout) if p.returncode == 0 else {}
    except (OSError, ValueError, subprocess.TimeoutExpired):
        return {}


def cli(args) -> int:
    body = routes_body(tailscale_status(), {}, requester=None)
    if getattr(args, "json", False):
        print(json.dumps(body, indent=2))
    else:
        print("\n".join(text_lines(body)) or "no tailnet peers online")
    return 0


def serve(port: int, db_path, figure_clients=frozenset(), status_dir=None):
    import views
    from store import Store

    status = StatusCache(tailscale_status)
    slots = threading.BoundedSemaphore(8)  # a flood can't starve the collector

    class Handler(BaseHTTPRequestHandler):
        timeout = 5  # idle or slow clients are dropped

        def handle(self):
            if not slots.acquire(blocking=False):
                return  # busy: close without an answer
            try:
                super().handle()
            finally:
                slots.release()

        def do_GET(self):
            if self.path.split("?")[0] != "/routes":
                self.send_error(404)
                return
            today = {}
            try:
                st = Store(db_path, readonly=True)
                try:
                    lo, hi = views.bounds(date.today(), date.today())
                    today = views.tailnet_by_peer(st, lo, hi)
                finally:
                    st.close()
            except Exception:  # noqa: BLE001 - routes still work without the store
                pass
            extras = read_extras(status_dir) if status_dir else None
            body = json.dumps(routes_body(status.get(), today, self.client_address[0], figure_clients, extras)).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *a):  # no access log: requests reveal nothing worth keeping
            pass

    import socket

    class V6(ThreadingHTTPServer):
        address_family = socket.AF_INET6

    try:
        srv = V6(("::", port), Handler)  # dual-stack
    except OSError as e:  # no IPv6 here: IPv4 only, and say so
        print(f"data-usage-routes: IPv6 bind failed ({e}); serving IPv4 only", file=sys.stderr, flush=True)
        srv = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    srv.serve_forever()


def main():
    import argparse
    from pathlib import Path
    ap = argparse.ArgumentParser(prog="data-usage-routes")
    ap.add_argument("--db", default="/var/lib/data-usage/usage.sqlite")
    ap.add_argument("--port", type=int, default=8193)
    ap.add_argument("--figures-for", action="append", default=[],
                    help="tailnet IP allowed its own GB today (the phones); repeatable")
    ap.add_argument("--status-dir", default="/run/phone-status",
                    help="phone-status files: agents waiting, server mode, quota verdict")
    args = ap.parse_args()
    serve(args.port, Path(args.db), frozenset(args.figures_for), Path(args.status_dir))


if __name__ == "__main__":
    sys.path.insert(0, str(__import__("pathlib").Path(__file__).resolve().parent))
    main()
