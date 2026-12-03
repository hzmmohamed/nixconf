import json
import os
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import quote

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from test_drafts import DraftCase, ITEM, meta  # noqa: E402
import sp_thunar  # noqa: E402

# Thunar's own default action, as it writes the file: tab-indented children.
THUNAR_DEFAULT = """<?xml version="1.0" encoding="UTF-8"?>
<actions>
<action>
\t<icon>utilities-terminal</icon>
\t<name>Open Terminal Here</name>
\t<submenu></submenu>
\t<unique-id>1794881524233828-1</unique-id>
\t<command>exo-open --working-directory %f --launch TerminalEmulator</command>
\t<description>Example for a custom action</description>
\t<range></range>
\t<patterns>*</patterns>
\t<startup-notify/>
\t<directories/>
</action>
</actions>
"""
CORE = "/nix/store/x-sharepoint-core/bin/sharepoint-core"


def ids(text):
    return [a.findtext("unique-id") for a in ET.fromstring(text).findall("action")]


class MergeTests(unittest.TestCase):
    def actions(self):
        return sp_thunar.actions(CORE)

    def test_merge_keeps_user_actions_and_replaces_ours(self):
        once = sp_thunar.merge_uca(THUNAR_DEFAULT, self.actions())
        self.assertEqual(ids(once), ["1794881524233828-1"] + [a["id"] for a in self.actions()])
        # The user's action is untouched, byte for byte, in front.
        block = THUNAR_DEFAULT[THUNAR_DEFAULT.index("<action>"):THUNAR_DEFAULT.index("</action>") + 9]
        self.assertIn(block, once)
        self.assertTrue(once.startswith(THUNAR_DEFAULT[:THUNAR_DEFAULT.index("</actions>")]))
        self.assertEqual(sp_thunar.merge_uca(once, self.actions()), once)  # idempotent
        # A stale entry of ours is replaced, the user's one in between stays.
        stale = once.replace("Edit a copy", "Old name")
        self.assertEqual(sp_thunar.merge_uca(stale, self.actions()), once)
        self.assertNotIn("Old name", sp_thunar.merge_uca(stale, self.actions()))

    def test_merge_keeps_actions_after_ours(self):
        once = sp_thunar.merge_uca(THUNAR_DEFAULT, self.actions())
        extra = once.replace("</actions>", THUNAR_DEFAULT[THUNAR_DEFAULT.index("<action>"):].replace(
            "1794881524233828-1", "999-2"))
        twice = sp_thunar.merge_uca(extra, self.actions())
        self.assertEqual(ids(twice)[0], "1794881524233828-1")
        self.assertIn("999-2", ids(twice))
        self.assertEqual(ids(twice).count("sharepoint-send"), 1)

    def test_entries_shape(self):
        root = ET.fromstring(sp_thunar.merge_uca(None, self.actions()))
        acts = {a.findtext("unique-id"): a for a in root.findall("action")}
        self.assertEqual(list(acts), ["sharepoint-open-web", "sharepoint-copy-link", "sharepoint-edit",
                                      "sharepoint-send", "sharepoint-open-original", "sharepoint-discard"])
        for k, a in acts.items():
            self.assertEqual(a.findtext("submenu"), "SharePoint")
            self.assertEqual(a.findtext("patterns"), "*")
            for t in ("other-files", "text-files", "image-files", "audio-files", "video-files"):
                self.assertIsNotNone(a.find(t), (k, t))
            self.assertEqual(a.find("directories") is not None, k in ("sharepoint-open-web", "sharepoint-copy-link"))
            self.assertEqual(a.findtext("command"), f"{CORE} thunar {k.removeprefix('sharepoint-')} %f")
        self.assertEqual(acts["sharepoint-send"].findtext("name"), "Send to SharePoint")
        self.assertIn("\n\t<unique-id>", sp_thunar.merge_uca(None, self.actions()))

    def test_merge_missing_and_broken_file(self):
        for text in (None, "", "<actions><action>", "not xml at all"):
            out = sp_thunar.merge_uca(text, self.actions())
            self.assertEqual(ids(out), [a["id"] for a in self.actions()], text)
            self.assertTrue(out.startswith('<?xml version="1.0" encoding="UTF-8"?>\n<actions>'))
        self.assertTrue(sp_thunar.parses(THUNAR_DEFAULT))
        self.assertFalse(sp_thunar.parses("<actions><action>"))
        self.assertTrue(sp_thunar.parses("<actions/>"))
        self.assertEqual(ids(sp_thunar.merge_uca("<actions/>", self.actions())), [a["id"] for a in self.actions()])

    def test_command_with_odd_core_path_is_quoted(self):
        out = sp_thunar.merge_uca(None, sp_thunar.actions("/a b/core & co"))
        cmd = ET.fromstring(out).findall("action")[0].findtext("command")
        self.assertEqual(cmd, "'/a b/core & co' thunar open-web %f")


class InstallTests(DraftCase):
    def uca(self):
        return self.home / ".config/Thunar/uca.xml"

    def test_install_writes_merges_and_writes_only_on_change(self):
        self.uca().parent.mkdir(parents=True)
        self.uca().write_text(THUNAR_DEFAULT)
        self.run_core("thunar-install")
        first = self.uca().read_text()
        self.assertIn("1794881524233828-1", first)
        self.assertEqual(ids(first).count("sharepoint-send"), 1)
        self.assertIn("/fake/sharepoint-core thunar send %f", first)
        before = self.uca().stat().st_mtime_ns
        os.utime(self.uca(), ns=(before - 10**9, before - 10**9))
        before = self.uca().stat().st_mtime_ns
        self.run_core("thunar-install")
        self.assertEqual(self.uca().stat().st_mtime_ns, before)
        self.assertEqual(self.uca().read_text(), first)

    def test_install_without_file_and_with_broken_file(self):
        self.run_core("thunar-install")
        self.assertEqual(len(ids(self.uca().read_text())), 6)
        self.uca().write_text("<actions><action>oops")
        self.run_core("thunar-install")
        self.assertEqual(len(ids(self.uca().read_text())), 6)
        baks = list(self.uca().parent.glob("uca.xml.bak-*"))
        self.assertEqual(len(baks), 1)
        self.assertEqual(baks[0].read_text(), "<actions><action>oops")

    def test_install_never_fails_the_activation_on_a_bad_dir(self):
        (self.home / ".config").mkdir(parents=True, exist_ok=True)
        (self.home / ".config/Thunar").write_text("a file, not a dir")
        r = self.run_core("thunar-install", check=False)
        self.assertEqual(r.returncode, 1)
        self.assertIn("Thunar", r.stderr)


class DispatchTests(DraftCase):
    def setUp(self):
        super().setUp()
        for tool in ("wl-copy", "xdg-open", "busctl"):
            self.fb.add(tool)
        self.mount_file = self.mnt / "Proposals/Tech v3.docx"
        self.link = "https://t.sharepoint.com/sites/x/Shared%20Documents/Proposals/Tech%20v3.docx"

    def notes(self):
        return [c[1:] for c in self.fb.calls("notify-send")]

    def test_thunar_not_sharepoint_notifies(self):
        other = self.root / "elsewhere.txt"
        other.write_text("x")
        for verb in ("open-web", "copy-link", "edit", "send", "open-original", "discard"):
            r = self.run_core("thunar", verb, str(other))
            self.assertEqual(r.returncode, 0)
        self.assertEqual(len(self.notes()), 6)
        self.assertIn("Not a SharePoint file", " ".join(self.notes()[0]))
        self.assertEqual(self.fb.calls("xdg-open"), [])
        self.assertEqual(self.fb.calls("wl-copy"), [])

    def test_thunar_copy_link(self):
        self.run_core("thunar", "copy-link", str(self.mount_file))
        self.assertEqual([c[1:] for c in self.fb.calls("wl-copy")], [[self.link]])
        self.assertEqual(len(self.notes()), 1)

    def test_thunar_open_web(self):
        self.run_core("thunar", "open-web", str(self.mount_file))
        self.assertEqual([c[1:] for c in self.fb.calls("xdg-open")], [[self.link]])

    def test_uca_command_quotes_path(self):
        # Thunar quotes %f itself; what the dispatcher gets in argv is the plain path.
        name = 'Q "x" it\'s 100% #1 عقد $HOME `x`.docx'
        (self.mnt / "Proposals" / name).write_bytes(b"x")
        self.run_core("thunar", "copy-link", str(self.mnt / "Proposals" / name))
        want = ("https://t.sharepoint.com/sites/x/Shared%20Documents/Proposals/"
                + quote(name, safe=""))
        self.assertEqual([c[1:] for c in self.fb.calls("wl-copy")], [[want]])
        self.assertIn("%23", want)
        self.assertIn("%22", want)

    def test_misfit_verbs_say_which_entry_applies(self):
        self.run_core("thunar", "send", str(self.mount_file))
        self.run_core("thunar", "discard", str(self.mount_file))
        self.run_core("thunar", "open-original", str(self.mount_file))
        n = [" ".join(x) for x in self.notes()]
        self.assertIn("Edit a copy", n[0])
        self.assertIn("Edit a copy", n[1])
        self.assertIn("Open on SharePoint", n[2])
        self.assertEqual(self.fb.calls("xdg-open"), [])
        self.draft.parent.mkdir(parents=True)
        self.draft.write_bytes(b"d")
        self.run_core("thunar", "edit", str(self.draft))
        self.assertIn("Send to SharePoint", " ".join(self.notes()[-1]))

    def test_thunar_open_original_from_draft(self):
        self.draft.parent.mkdir(parents=True)
        self.draft.write_bytes(b"d")
        self.run_core("thunar", "open-original", str(self.draft))
        self.assertEqual([c[1:] for c in self.fb.calls("xdg-open")], [[self.link]])

    def test_thunar_discard_a_draft(self):
        self.draft.parent.mkdir(parents=True)
        self.draft.write_bytes(b"d")
        self.run_core("thunar", "discard", str(self.draft))
        self.assertFalse(self.draft.exists())
        self.assertIn("Discarded", " ".join(self.notes()[-1]))

    def test_thunar_send_reports_refusal(self):
        # Nothing allowed outside Proposals: exit 4's text is the notification.
        other = self.home / "drafts/alex/Contracts/c.docx"
        other.parent.mkdir(parents=True)
        other.write_bytes(b"d")
        r = self.run_core("thunar", "send", str(other))
        self.assertEqual(r.returncode, 0)
        n = " ".join(self.notes()[-1])
        self.assertIn("not allowed", n)
        self.assertIn("Contracts", n)

    def test_thunar_send_open_in_word_queues_at_once(self):
        self.serve_item(meta())
        self.run_core("edit", str(self.mount_file))
        self.draft.write_bytes(b"changed")
        self.serve_item(meta())
        self.locked()
        # send's own wait would sleep a minute here: Thunar's must not wait.
        self.env.update(SHAREPOINT_LOCK_RETRY_S="60", SHAREPOINT_LOCK_WAIT_S="600")
        r = self.run_core("thunar", "send", str(self.draft))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(len(self.calls("PUT", ITEM + "/content")), 1)
        self.assertEqual(self.drafts()[str(self.draft)]["state"], "queued")
        self.assertEqual(self.notes()[-1][-2:], [
            "Not sent yet: open in Word",
            "Tech v3.docx is open in Word. It will be sent when it's closed."])

    def test_thunar_notifications_escape_markup(self):
        other = self.root / "R&D <draft>.txt"
        other.write_text("x")
        self.run_core("thunar", "send", str(other))
        self.assertEqual(self.notes()[-1][-2:], ["Not a SharePoint file",
                                                 str(self.root / "R&amp;D &lt;draft&gt;.txt")])

    def test_thunar_edit_makes_a_copy_and_shows_it(self):
        self.serve_item(meta())
        r = self.run_core("thunar", "edit", str(self.mount_file))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.draft.read_bytes(), b"server v1")
        (call,) = self.fb.calls("busctl")
        self.assertEqual(call[-2], "file://" + quote(str(self.draft), safe="/"))
        self.assertTrue(self.notes())

    def test_thunar_edit_refused_notifies_the_cli_text(self):
        (self.mnt / "Contracts/signed.pdf").write_bytes(b"x")
        r = self.run_core("thunar", "edit", str(self.mnt / "Contracts/signed.pdf"))
        self.assertEqual(r.returncode, 0)
        self.assertEqual(self.fb.calls("busctl"), [])
        self.assertIn("agents may not write in Contracts", " ".join(self.notes()[-1]))

    def test_thunar_send_sends_with_the_file_manager_note(self):
        self.serve_item(meta())
        self.run_core("edit", str(self.mount_file))
        self.draft.write_bytes(b"changed")
        self.serve_item(meta(), meta(etag="E2", ctag="C2", size=18, when="2026-12-02T10:31:00Z", by="Hazem"),
                        content=b"server v2 adjusted")
        self.g.route("PUT", ITEM + "/content", meta(etag="E2"))
        self.g.route_seq("GET", ITEM + "/versions?$top=1", [(200, {"value": [{"id": "1.0"}]}),
                                                           (200, {"value": [{"id": "2.0"}]})])
        self.run_core("thunar", "send", str(self.draft))
        journal = [json.loads(x) for x in (self.sp / "sent.jsonl").read_text().splitlines()]
        self.assertEqual(journal[-1]["note"], "Sent from the file manager")
        self.assertIn("Sent", " ".join(self.notes()[-1]))


class ShowTests(unittest.TestCase):
    def test_show_in_file_manager_call(self):
        from unittest import mock
        path = '/h/a b/Q "x" #1 عقد.docx'
        with mock.patch("sharepoint_core.run", return_value=0) as run:
            sp_thunar.show_in_file_manager(path)
        run.assert_called_once_with(["busctl", "--user", "call", "org.freedesktop.FileManager1",
                                     "/org/freedesktop/FileManager1", "org.freedesktop.FileManager1", "ShowItems",
                                     "ass", "1", "file://" + quote(path, safe="/"), ""])


if __name__ == "__main__":
    unittest.main()
