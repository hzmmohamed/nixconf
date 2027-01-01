import contextlib
import dataclasses
import io
import json
import unittest

import helpers  # noqa: F401 - sys.path
from test_http import Harness

from diary_brain import cli, config


class _Stopped:
    def shutdown(self):
        pass

    def server_close(self):
        pass


class CliTest(unittest.TestCase):
    def setUp(self):
        self.h = Harness()
        self.path = self.h.env.dir / "config.json"
        self.path.write_text(json.dumps(dataclasses.asdict(self.h.env.config)))

    def tearDown(self):
        self.h.close()

    def run_cli(self, *argv):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            rc = cli.main(["--config", str(self.path), *argv])
        return rc, out.getvalue()

    def test_status_and_enrol(self):
        rc, out = self.run_cli("--json", "status")
        self.assertEqual(0, rc)
        self.assertEqual(helpers.brain_id(), json.loads(out)["recipient_id"])
        self.assertIn("no pending enrolments", self.run_cli("enrol", "list")[1])
        self.h.pair()
        rc, out = self.run_cli("devices")
        self.assertIn("Test phone", out)
        rc, out = self.run_cli("runs")
        self.assertIn("faster-whisper/fake-model/int8", out)

    def test_approve_with_yes(self):
        key = helpers.device_key()
        from test_http import Client

        body = Client(self.h.port, key).json("POST", "/v1/enrol", {"public_key": helpers.spki_b64(key.public_key()), "name": "Pixel"})[1]
        rc, out = self.run_cli("enrol", "approve", body["code"], "--yes")
        self.assertEqual(0, rc)
        self.assertIn("enrolled " + body["device_id"], out)

    def test_cli_rerun_requires_model_for_transcribe(self):
        for argv in (("rerun",), ("rerun", "--kind", "transcribe"), ("rerun", "--kind", "index", "--model", "fake-model")):
            with self.assertRaises(SystemExit) as e, contextlib.redirect_stderr(io.StringIO()):
                self.run_cli(*argv)
            self.assertEqual(2, e.exception.code, argv)
        rc, out = self.run_cli("rerun", "--model", "fake-model-2")
        self.assertEqual(0, rc)
        self.assertIn("runs activate", out)

    def test_cli_derive_status_runs_and_rerun(self):
        self.h.brain.config.analysis_enabled = True
        b = self.h.brain
        for kind in ("analyse", "index"):  # the first runs, as the derive worker makes them
            b.db.ensure_run(b.derive_model(kind), f"{kind}@model.gguf:1", b.derive_params(kind), 0, kind=kind)
        rc, out = self.run_cli("rerun", "--kind", "analyse")
        self.assertIn("runs activate", out)
        rc, out = self.run_cli("rerun", "--kind", "index")
        self.assertIn("once it holds every entry", out)
        rc, out = self.run_cli("runs")
        self.assertIn("analyse", out)
        self.assertIn("0 analyses, 0 pending", out)
        self.assertIn("0 index entries, 0 pending", out)
        rc, out = self.run_cli("status")
        self.assertIn("analyse jobs: 0 queued, 0 deferred, 0 running, 0 failed", out)

    def test_not_running(self):
        self.h.admin.shutdown()
        self.h.admin.server_close()
        import os

        os.unlink(self.h.env.config.admin_socket)
        with self.assertRaises(SystemExit) as e:
            self.run_cli("status")
        self.assertIn("not running", str(e.exception))
        self.h.admin = _Stopped()  # already shut down; tearDown stops the rest

    def test_config_rejects_unknown_keys(self):
        self.path.write_text(json.dumps({**dataclasses.asdict(self.h.env.config), "surprise": 1}))
        with self.assertRaises(ValueError):
            config.load(str(self.path))


if __name__ == "__main__":
    unittest.main()
