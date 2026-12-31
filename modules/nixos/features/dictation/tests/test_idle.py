"""The idle lock is held off by a child process for as long as a session runs."""
import unittest

from support import load, script


class HoldIdle(unittest.TestCase):
    def test_holds_until_released(self):
        ds = load()
        ds.CFG["bin"]["idle-inhibit"] = str(script(ds.tmp / "bin" / "inhibit", "[ $1 = --what=idle ] && exec sleep 60")) + " --what=idle"
        p = ds.hold_idle()
        self.assertIsNone(p.poll())
        ds.release_idle(p)
        self.assertIsNotNone(p.poll())

    def test_a_missing_tool_never_stops_a_dictation(self):
        ds = load()
        self.assertIsNone(ds.hold_idle())
        ds.CFG["bin"]["idle-inhibit"] = "/nonexistent"
        self.assertIsNone(ds.hold_idle())
        ds.release_idle(None)


if __name__ == "__main__":
    unittest.main()
