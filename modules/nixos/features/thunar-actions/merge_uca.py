"""Merge declared Thunar custom actions into uca.xml. Stdlib only.

    merge_uca.py <actions.json> [uca.xml]

Our entries carry unique-id `nixconf-<key>`; every other action (yours,
SharePoint's) stays byte for byte, as in sharepoint/sp_thunar.py. A file
that doesn't parse is kept as uca.xml.bak-<time> and started afresh.
"""
import json
import os
import re
import sys
import tempfile
import xml.etree.ElementTree as ET
from datetime import datetime
from xml.sax.saxutils import escape

PREFIX = "nixconf-"
FILE_TYPES = ("audio-files", "image-files", "other-files", "text-files", "video-files")
HEAD = '<?xml version="1.0" encoding="UTF-8"?>\n<actions>\n'


def block(key, a):
    kids = [("icon", a.get("icon", "")), ("name", a["name"]), ("submenu", a.get("submenu", "")),
            ("unique-id", PREFIX + key), ("command", a["command"]),
            ("description", a.get("description", "")), ("range", a.get("range", "")),
            ("patterns", a.get("patterns", "*"))]
    lines = ["<action>"] + [f"\t<{k}>{escape(v)}</{k}>" for k, v in kids]
    lines += ["\t<directories/>"] if a.get("directories", True) else []
    lines += [f"\t<{t}/>" for t in FILE_TYPES] if a.get("files", True) else []
    return "\n".join(lines + ["</action>"]) + "\n"


def parses(text):
    try:
        return ET.fromstring(text).tag == "actions"
    except ET.ParseError:
        return False


# Thunar's stock entries that can't work here, by their exact default command
# ("Open Terminal Here" needs exo-open; desktop.nix ships its own).
STALE = {"exo-open --working-directory %f --launch TerminalEmulator"}


def is_ours(blk):
    """Ours to rewrite: our prefix, or a stale stock entry (dropped)."""
    try:
        a = ET.fromstring(blk)
    except ET.ParseError:
        return False
    return (a.findtext("unique-id") or "").startswith(PREFIX) or (a.findtext("command") or "").strip() in STALE


def merge(xml_text, actions):
    """uca.xml text with our actions replaced by `actions` ({key: spec}), at the end."""
    ours = "".join(block(k, actions[k]) for k in sorted(actions))
    end = xml_text.rfind("</actions>") if xml_text and parses(xml_text) else -1
    if end < 0:
        return HEAD + ours + "</actions>\n"
    present = [b + "\n" for b in re.findall(r"<action>.*?</action>", xml_text[:end], flags=re.S) if is_ours(b)]
    if "".join(present) == ours:
        return xml_text  # already current, wherever they sit (SharePoint's merge moves its own to the end)
    body = re.sub(r"\s*<action>.*?</action>", lambda m: "" if is_ours(m.group().strip()) else m.group(),
                  xml_text[:end], flags=re.S)
    if body and not body.endswith("\n"):
        body += "\n"
    return body + ours + xml_text[end:]


def default_path():
    base = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.environ["HOME"], ".config")
    return os.path.join(base, "Thunar", "uca.xml")


def main(argv):
    with open(argv[1], encoding="utf-8") as f:
        actions = json.load(f)
    path = argv[2] if len(argv) > 2 else default_path()
    try:
        with open(path, encoding="utf-8") as f:
            old = f.read()
    except FileNotFoundError:
        old = None
    if old is not None and not parses(old):
        bak = f"{path}.bak-{datetime.now().strftime('%Y%m%dT%H%M%S')}"
        os.replace(path, bak)
        print(f"{path} did not parse; kept as {bak}", file=sys.stderr)
    new = merge(old, actions)
    if new == old:
        return 0
    os.makedirs(os.path.dirname(path), exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path), prefix=".uca.xml.")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(new)
    os.replace(tmp, path)
    print(f"updated {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
