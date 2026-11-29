#!/usr/bin/env python3
"""t3-cdp: drive a Chromium (or Electron) page over the DevTools protocol, for
the t3code VM tests. Runs inside the VM against --remote-debugging-port.

    t3-cdp [--port 9222] goto <url>
    t3-cdp eval <js>                 # prints the JSON value of the expression (awaits promises)
    t3-cdp wait <js> [timeout_s]     # polls until the expression is truthy
    t3-cdp type <text>               # types into the focused element
    t3-cdp key <key> [modifiers]     # e.g. key Enter, key Enter 4 (meta), key Enter 2 (ctrl)
    t3-cdp click <js-selector-expr>  # clicks the center of the element the expression returns
    t3-cdp screenshot <path.png>
    t3-cdp text                      # prints document.body.innerText

Uses the first page target (opens one when there is none). Exit 1 on a
failed wait or a JS exception, with the message on stderr.
"""

from __future__ import annotations

import json
import sys
import time
import urllib.request

from websockets.sync.client import connect

KEY_CODES = {"Enter": (13, "Enter", "\r"), "Escape": (27, "Escape", ""), "Tab": (9, "Tab", "\t")}


class Cdp:
    def __init__(self, port: int):
        self.port = port
        base = f"http://127.0.0.1:{port}"
        targets = json.loads(urllib.request.urlopen(f"{base}/json/list", timeout=10).read())
        pages = [t for t in targets if t.get("type") == "page"]
        if not pages:
            req = urllib.request.Request(f"{base}/json/new?about:blank", method="PUT")
            pages = [json.loads(urllib.request.urlopen(req, timeout=10).read())]
        self.ws = connect(pages[0]["webSocketDebuggerUrl"], max_size=64 * 1024 * 1024, open_timeout=10)
        self.seq = 0
        self.send("Page.enable")
        self.send("Runtime.enable")

    def send(self, method: str, **params):
        self.seq += 1
        self.ws.send(json.dumps({"id": self.seq, "method": method, "params": params}))
        while True:
            msg = json.loads(self.ws.recv(timeout=60))
            if msg.get("id") == self.seq:
                if "error" in msg:
                    raise RuntimeError(f"{method}: {msg['error']}")
                return msg.get("result", {})

    def eval(self, js: str):
        res = self.send("Runtime.evaluate", expression=js, awaitPromise=True, returnByValue=True)
        if "exceptionDetails" in res:
            desc = res["exceptionDetails"].get("exception", {}).get("description") or res["exceptionDetails"].get("text")
            raise RuntimeError(f"JS exception: {desc}")
        return res.get("result", {}).get("value")

    def goto(self, url: str):
        self.send("Page.navigate", url=url)
        self.wait("document.readyState === 'complete'", 30)

    def wait(self, js: str, timeout: float):
        deadline = time.monotonic() + timeout
        last = None
        while time.monotonic() < deadline:
            try:
                last = self.eval(js)
                if last:
                    return last
            except RuntimeError as e:  # the page may be mid-navigation
                last = str(e)
            time.sleep(0.5)
        raise SystemExit(f"t3-cdp: timed out waiting for {js!r}; last value: {last!r}")

    def type_text(self, text: str):
        self.send("Input.insertText", text=text)

    def key(self, name: str, modifiers: int = 0):
        code, key, text = KEY_CODES.get(name, (ord(name[0]), name, name))
        common = dict(key=key, code=key, windowsVirtualKeyCode=code, nativeVirtualKeyCode=code, modifiers=modifiers)
        self.send("Input.dispatchKeyEvent", type="keyDown", text=text, **common)
        self.send("Input.dispatchKeyEvent", type="keyUp", **common)

    def click(self, selector_js: str):
        box = self.wait(
            f"(() => {{ const e = ({selector_js}); if (!e) return null; e.scrollIntoView({{block: 'center'}});"
            f" const r = e.getBoundingClientRect(); return r.width ? {{x: r.x + r.width / 2, y: r.y + r.height / 2}} : null; }})()",
            20,
        )
        for t in ("mouseMoved", "mousePressed", "mouseReleased"):
            self.send("Input.dispatchMouseEvent", type=t, x=box["x"], y=box["y"], button="left", clickCount=1)

    def screenshot(self, path: str):
        import base64

        data = self.send("Page.captureScreenshot", format="png")["data"]
        with open(path, "wb") as f:
            f.write(base64.b64decode(data))


def main(argv: list[str]) -> int:
    port = 9222
    if len(argv) >= 2 and argv[0] == "--port":
        port = int(argv[1])
        argv = argv[2:]
    if not argv:
        print(__doc__, file=sys.stderr)
        return 2
    cmd, args = argv[0], argv[1:]
    cdp = Cdp(port)
    if cmd == "goto":
        cdp.goto(args[0])
    elif cmd == "eval":
        print(json.dumps(cdp.eval(args[0])))
    elif cmd == "wait":
        print(json.dumps(cdp.wait(args[0], float(args[1]) if len(args) > 1 else 30)))
    elif cmd == "type":
        cdp.type_text(args[0])
    elif cmd == "key":
        cdp.key(args[0], int(args[1]) if len(args) > 1 else 0)
    elif cmd == "click":
        cdp.click(args[0])
    elif cmd == "screenshot":
        cdp.screenshot(args[0])
    elif cmd == "text":
        print(cdp.eval("document.body.innerText"))
    else:
        print(f"t3-cdp: unknown command {cmd}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except RuntimeError as e:
        print(f"t3-cdp: {e}", file=sys.stderr)
        sys.exit(1)
