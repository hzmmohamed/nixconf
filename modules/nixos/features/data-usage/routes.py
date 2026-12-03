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
from datetime import date
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from store import GB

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
        cgnat = ip.version == 4 and ip in ipaddress.ip_network("100.64.0.0/10")  # a mobile carrier, not a LAN
        return "lan" if (ip.is_private and not cgnat) or ip.is_link_local else "internet"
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


def routes_body(status: dict, today_bytes: dict, requester) -> dict:
    if requester and requester.lower().startswith("::ffff:"):  # dual-stack socket, IPv4 client
        requester = requester[7:]
    # Figures only for the tailnet's own devices (allowlist): never for
    # butternut itself, the LAN, containers, or when tailscale is unknown.
    tailnet_ips = {ip for p in (status.get("Peer") or {}).values() for ip in (p.get("TailscaleIPs") or [])}
    local = _own(status, requester) or requester not in tailnet_ips
    peers, you = [], None
    for p in sorted((status.get("Peer") or {}).values(), key=lambda p: (p.get("HostName") or "").lower()):
        if not p.get("Online", True):
            continue
        e = {"name": p.get("HostName") or "?", "route": route_of(p), "addr": _host(p.get("CurAddr") or ""),
             "relay": p.get("Relay") or ""}
        if not local:
            e["gb_today"] = round(today_bytes.get(e["name"], 0) / GB, 2)
        peers.append(e)
        if not local and requester in (p.get("TailscaleIPs") or []):
            you = e
    return {"host": (status.get("Self") or {}).get("HostName") or "", "peers": peers, "you": you}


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


def serve(port: int, db_path):
    import views
    from store import Store

    class Handler(BaseHTTPRequestHandler):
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
            body = json.dumps(routes_body(tailscale_status(), today, self.client_address[0])).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *a):  # no access log: requests reveal nothing worth keeping
            pass

    ThreadingHTTPServer.address_family = __import__("socket").AF_INET6
    srv = ThreadingHTTPServer(("::", port), Handler)
    srv.serve_forever()


if __name__ == "__main__":
    sys.exit(cli(None))
