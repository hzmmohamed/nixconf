import contextlib
import importlib.util
import io
import json
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("battery_alert", HERE / "battery-alert.py")
ba = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ba)

STATUS = {"Peer": {
    "a": {"HostName": "butternut", "CurAddr": "192.168.100.4:41641", "Active": True, "Relay": "fra"},
}}


class BarRoute(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        ba.BASE = Path(self.tmp.name)
        (ba.BASE / "butternut").mkdir()
        (ba.BASE / "butternut" / "state.json").write_text(json.dumps({"reachable": True, "pct": 100, "on_battery": False}))

    def tearDown(self):
        self.tmp.cleanup()

    def bar(self, peer):
        ba.tailscale_status = lambda: {"Peer": {"a": {"HostName": "butternut", **peer}}}
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            ba.bar("butternut", "Butternut", 11)
        return json.loads(out.getvalue())

    def test_bar_lan_unchanged(self):
        b = self.bar({"CurAddr": "192.168.100.4:41641", "Active": True})
        self.assertEqual(b["text"], ba.LAPTOP)
        self.assertEqual(b["class"], ["ac"])
        self.assertIn("Reached over LAN (192.168.100.4)", b["tooltip"])

    def test_bar_internet_caption(self):
        b = self.bar({"CurAddr": "41.1.2.3:41641", "Active": True})
        self.assertIn("net", b["text"])
        self.assertIn("costly", b["class"])
        self.assertIn("over the internet: spends quota", b["tooltip"])

    def test_bar_relay_caption(self):
        b = self.bar({"CurAddr": "", "Active": True, "Relay": "fra"})
        self.assertIn("relay", b["text"])
        self.assertIn("relayed", b["class"])
        self.assertIn("via relay (DERP fra)", b["tooltip"])

    def test_bar_no_tailscale(self):
        ba.tailscale_status = lambda: {}
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            ba.bar("butternut", "Butternut", 11)
        self.assertEqual(json.loads(out.getvalue())["class"], ["ac"])

    def test_bar_on_battery_keeps_percent(self):
        (ba.BASE / "butternut" / "state.json").write_text(json.dumps({"reachable": True, "pct": 40, "on_battery": True}))
        b = self.bar({"CurAddr": "41.1.2.3:41641", "Active": True})
        self.assertIn("40", b["text"])
        self.assertIn("costly", b["class"])


if __name__ == "__main__":
    unittest.main()
