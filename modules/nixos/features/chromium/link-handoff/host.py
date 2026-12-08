# Chromium native-messaging host for the link-handoff extension: opens one
# http(s) URL with xdg-open, detached, and answers {"ok": bool}.
import json
import struct
import subprocess
import sys

XDG_OPEN = "@xdgOpen@"


def main():
    head = sys.stdin.buffer.read(4)
    if len(head) < 4:
        return
    (size,) = struct.unpack("=I", head)
    url = json.loads(sys.stdin.buffer.read(size)).get("url", "")
    ok = isinstance(url, str) and url.startswith(("http://", "https://"))
    if ok:
        subprocess.Popen(
            [XDG_OPEN, url],
            start_new_session=True,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
    out = json.dumps({"ok": ok}).encode()
    sys.stdout.buffer.write(struct.pack("=I", len(out)) + out)
    sys.stdout.buffer.flush()


main()
