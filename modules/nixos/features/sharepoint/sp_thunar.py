"""Right-click entries in Thunar (decision 10). Stdlib only.

Thunar's custom actions (uca.xml) filter by file type and name pattern,
never by location, so the entries sit in one "SharePoint" submenu shown on
every file, and the command says "Not a SharePoint file" elsewhere. The
shipped Thunar 4.20 plugin knows these tags: icon, name, submenu,
unique-id, command, description, range, patterns, startup-notify,
directories and the five *-files types; nothing about a path.

`thunar-install` merges our entries (unique-id `sharepoint-*`) into
$XDG_CONFIG_HOME/Thunar/uca.xml, as text: every other action stays
byte for byte. `thunar <verb> <path>` is what each entry runs.
"""
import contextlib
import html
import io
import os
import re
import shlex
import sys
import xml.etree.ElementTree as ET
from datetime import datetime
from types import SimpleNamespace
from urllib.parse import quote
from xml.sax.saxutils import escape

import sharepoint_core as core
import sp_drafts
import sp_projects

PREFIX = "sharepoint-"
NOTE = "Sent from the file manager"
FILE_TYPES = ("audio-files", "image-files", "other-files", "text-files", "video-files")
HEAD = '<?xml version="1.0" encoding="UTF-8"?>\n<actions>\n'

# (verb, name, icon, description, also for folders)
ENTRIES = [
    ("open-web", "Open on SharePoint", "internet-web-browser", "Open this file or folder on SharePoint", True),
    ("copy-link", "Copy SharePoint link", "edit-copy", "Copy this item's SharePoint address", True),
    ("edit", "Edit a copy", "document-edit", "Make a working copy to change and send back", False),
    ("send", "Send to SharePoint", "document-send", "Send this working copy back to SharePoint", False),
    ("open-original", "Open the original on SharePoint", "document-open",
     "Open the SharePoint file this working copy came from", False),
    ("discard", "Discard this copy", "edit-delete", "Set this working copy aside and forget it", False),
]


def actions(core_argv):
    """The entries; `core_argv` is the core's path, or its argv."""
    cmd = shlex.join([core_argv] if isinstance(core_argv, str) else core_argv)
    return [{"id": PREFIX + verb, "name": name, "icon": icon, "description": desc, "dirs": dirs,
             "command": f"{cmd} thunar {verb} %f"}
            for verb, name, icon, desc, dirs in ENTRIES]


def block(a):
    kids = [("icon", a["icon"]), ("name", a["name"]), ("submenu", "SharePoint"), ("unique-id", a["id"]),
            ("command", a["command"]), ("description", a["description"]), ("range", ""), ("patterns", "*")]
    lines = ["<action>"] + [f"\t<{k}>{escape(v)}</{k}>" for k, v in kids]
    lines += ["\t<directories/>"] if a["dirs"] else []
    lines += [f"\t<{t}/>" for t in FILE_TYPES] + ["</action>"]
    return "\n".join(lines) + "\n"


def parses(text):
    try:
        return ET.fromstring(text).tag == "actions"
    except ET.ParseError:
        return False


def is_ours(blk):
    try:
        return (ET.fromstring(blk).findtext("unique-id") or "").startswith(PREFIX)
    except ET.ParseError:
        return False


def merge_uca(xml_text, acts):
    """uca.xml text with our actions replaced by `acts`, at the end. Works on
    text (every other action, comment and space is kept as it was); the
    tree parser only decides whether the file is usable. A missing or
    unusable file starts from an empty <actions>."""
    ours = "".join(block(a) for a in acts)
    end = xml_text.rfind("</actions>") if xml_text and parses(xml_text) else -1
    if end < 0:
        return HEAD + ours + "</actions>\n"
    body = re.sub(r"\s*<action>.*?</action>", lambda m: "" if is_ours(m.group().strip()) else m.group(),
                  xml_text[:end], flags=re.S)
    if body and not body.endswith("\n"):
        body += "\n"
    return body + ours + xml_text[end:]


def uca_path():
    base = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.environ.get("HOME", "."), ".config")
    return os.path.join(base, "Thunar", "uca.xml")


def cmd_thunar_install(a):
    path = uca_path()
    try:
        try:
            with open(path, encoding="utf-8") as f:
                old = f.read()
        except FileNotFoundError:
            old = None
        if old is not None and not parses(old):
            bak = f"{path}.bak-{datetime.now().strftime('%Y%m%dT%H%M%S')}"
            with open(bak, "w", encoding="utf-8") as f:
                f.write(old)
            print(f"{path} did not parse; kept as {bak}", file=sys.stderr)
        new = merge_uca(old, actions(sp_drafts.core_argv()))
        if new != old:
            core.write_atomic(path, new)
            print(f"updated {path}")
    except OSError as e:
        print(f"thunar-install: {e}", file=sys.stderr)
        return 1
    return 0


# --- the entries ------------------------------------------------------------------------

def notify(title, body=None):
    """Title and body are Pango markup: file names and the CLI's text escaped."""
    argv = ["notify-send", "-a", "SharePoint", html.escape(title, quote=False)] + (
        [html.escape(body, quote=False)] if body else [])
    core.run(argv)


def captured(fn, *args):
    """(exit code, what fn printed), so the notification can say what the CLI said."""
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        rc = fn(*args) or 0
    return rc, "\n".join(x.rstrip() for x in out.getvalue().splitlines() if x.strip())


def show_in_file_manager(path):
    core.run(["busctl", "--user", "call", "org.freedesktop.FileManager1", "/org/freedesktop/FileManager1",
              "org.freedesktop.FileManager1", "ShowItems", "ass", "1", "file://" + quote(path, safe="/"), ""])


def only(entry, verb_kind):
    return f"This works on {verb_kind}. Use “{entry}” here."


def cmd_thunar(a):
    verb, path = a.verb, os.path.realpath(os.path.expanduser(a.path))
    loc = sp_projects.locate_or_guess(path)
    if loc is None:
        notify("Not a SharePoint file", path)
        return 0
    remote, rel, kind = loc["remote"], loc["rel"], loc["kind"]
    if verb in ("open-web", "copy-link", "open-original"):
        if verb == "open-original" and kind != "draft":
            notify("This is not a working copy", "Use “Open on SharePoint” for this file.")
            return 0
        url = core.web_url_for(remote, rel)
        if url is None:
            notify("No SharePoint address known", f"Reconnect {remote} (sharepoint add) to learn it.")
        elif verb == "copy-link":
            core.run(["wl-copy", url])
            notify("SharePoint link copied", url)
        else:
            core.run(["xdg-open", url])
    elif verb == "edit":
        if kind == "draft":
            notify("This is already a working copy", "Use “Send to SharePoint” when you are done.")
            return 0
        rc, text = captured(sp_drafts.cmd_edit, SimpleNamespace(path=path, refresh=False, json=False))
        if rc:
            notify("Could not make a working copy", text)
            return 0
        dest = sp_drafts.draft_path(remote, rel)
        notify("Working copy ready", dest)
        show_in_file_manager(dest)
    elif verb in ("send", "discard"):
        if kind != "draft":
            notify("This is not a working copy", "Use “Edit a copy” first.")
            return 0
        if verb == "discard":
            rc, text = captured(sp_drafts.cmd_discard, SimpleNamespace(draft=path))
            notify("Discarded" if rc == 0 else "Could not discard", text)
            return 0
        # No wait: a file open in Word queues at once (exit 5), Thunar isn't held up.
        rc, text = captured(sp_drafts.send_one, path, NOTE, False, False)
        titles = {0: "Sent to SharePoint", 3: "Not sent: SharePoint's file changed or the name is taken",
                  4: "Not sent: not allowed here", 5: "Not sent yet: open in Word",
                  6: "Not sent: sign in to write"}
        if rc == 5:
            text = f"{os.path.basename(path)} is open in Word. It will be sent when it's closed."
        notify(titles.get(rc, "Could not send"), text)
    return 0


def register(sub):
    q = sub.add_parser("thunar-install", help="merge the SharePoint right-click entries into Thunar's uca.xml")
    q.set_defaults(fn=cmd_thunar_install)
    q = sub.add_parser("thunar", help="what a Thunar right-click entry runs (internal)")
    q.add_argument("verb", choices=[e[0] for e in ENTRIES])
    q.add_argument("path")
    q.set_defaults(fn=cmd_thunar)
