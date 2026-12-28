import os
import sys
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import merge_uca as m  # noqa: E402

COPY = {"copy-path": {"name": "Copy path", "icon": "edit-copy", "command": "copy %F"}}
THEIRS = """<?xml version="1.0" encoding="UTF-8"?>
<actions>
<action>
\t<name>Mine &amp; yours</name>
\t<unique-id>123-1</unique-id>
\t<command>x %f</command>
</action>
</actions>
"""


def ids(text):
    return [a.findtext("unique-id") for a in ET.fromstring(text)]


class Merge(unittest.TestCase):
    def test_empty_file_gets_ours(self):
        out = m.merge(None, COPY)
        self.assertEqual(ids(out), ["nixconf-copy-path"])
        a = ET.fromstring(out)[0]
        self.assertIsNotNone(a.find("directories"))
        self.assertIsNotNone(a.find("other-files"))

    def test_keeps_others_byte_for_byte(self):
        out = m.merge(THEIRS, COPY)
        self.assertIn(THEIRS[THEIRS.index("<action>"):THEIRS.index("</actions>")], out)
        self.assertEqual(ids(out), ["123-1", "nixconf-copy-path"])

    def test_idempotent_and_replaces_stale(self):
        once = m.merge(THEIRS, COPY)
        self.assertEqual(m.merge(once, COPY), once)
        renamed = m.merge(once, {"copy-path": dict(COPY["copy-path"], name="Copy paths")})
        self.assertEqual(ids(renamed), ["123-1", "nixconf-copy-path"])
        self.assertIn("Copy paths", renamed)
        self.assertEqual(ids(m.merge(once, {})), ["123-1"])

    def test_current_entries_stay_put(self):
        once = m.merge(THEIRS, COPY)
        end = once.rfind("</actions>")
        moved = once[:end] + "<action>\n\t<unique-id>sharepoint-x</unique-id>\n</action>\n" + once[end:]
        self.assertEqual(m.merge(moved, COPY), moved)

    def test_drops_stale_stock_terminal(self):
        stock = THEIRS.replace("</actions>", "<action>\n\t<unique-id>99-1</unique-id>\n\t<command>"
                               "exo-open --working-directory %f --launch TerminalEmulator</command>\n</action>\n</actions>")
        self.assertEqual(ids(m.merge(stock, COPY)), ["123-1", "nixconf-copy-path"])

    def test_unparsable_starts_fresh(self):
        self.assertEqual(ids(m.merge("<actions><action>", COPY)), ["nixconf-copy-path"])

    def test_dirs_only(self):
        out = m.merge(None, {"k": dict(COPY["copy-path"], files=False)})
        a = ET.fromstring(out)[0]
        self.assertIsNotNone(a.find("directories"))
        self.assertIsNone(a.find("text-files"))


if __name__ == "__main__":
    unittest.main()
