import json
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import tv_compat as tc  # noqa: E402


def streams(*specs):
    out = []
    for i, (kind, codec, pic) in enumerate(specs):
        out.append({"index": i, "codec_type": kind, "codec_name": codec, "disposition": {"attached_pic": int(pic)}})
    return out


VP9_FILE = {"streams": streams(("video", "vp9", 0), ("audio", "aac", 0), ("video", "mjpeg", 1)), "format": {"bit_rate": "1840517", "duration": "2048.2"}}


class Plan(unittest.TestCase):
    def test_tv_codecs_left_alone(self):
        for codec in ("h264", "av1"):
            probe = {"streams": streams(("video", codec, 0), ("audio", "opus", 0), ("video", "mjpeg", 1)), "format": {}}
            self.assertIsNone(tc.plan(probe))

    def test_vp9_reencoded_with_streams_kept(self):
        p = tc.plan(VP9_FILE)
        self.assertEqual((p["video"], p["copy"], p["pictures"]), (0, [1], [2]))
        # 1.84 Mb/s source x 1.5, within [1500, 4000] kb/s.
        self.assertEqual(p["kbps"], 2760)

    def test_bitrate_bounds_and_unknown(self):
        low = dict(VP9_FILE, format={"bit_rate": "300000"})
        high = dict(VP9_FILE, format={"bit_rate": "20000000"})
        none = dict(VP9_FILE, format={})
        self.assertEqual([tc.plan(x)["kbps"] for x in (low, high, none)], [1500, 4000, 2500])

    def test_audio_only_or_no_video(self):
        self.assertIsNone(tc.plan({"streams": streams(("audio", "opus", 0)), "format": {}}))
        self.assertIsNone(tc.plan({"streams": streams(("video", "mjpeg", 1), ("audio", "aac", 0)), "format": {}}))


class Command(unittest.TestCase):
    def test_nvenc_maps_and_dispositions(self):
        cmd = tc.command("ffmpeg", "in.mp4", "out.mp4", tc.plan(VP9_FILE), nvenc=True)
        s = " ".join(cmd)
        self.assertIn("-map 0:0 -map 0:1 -map 0:2", s)
        self.assertIn("-c:v:0 h264_nvenc", s)
        self.assertIn("-b:v:0 2760k", s)
        self.assertIn("-disposition:v:1 attached_pic", s)
        self.assertIn("-hwaccel cuda", s)
        self.assertEqual(cmd[-1], "out.mp4")

    def test_cpu_fallback(self):
        s = " ".join(tc.command("ffmpeg", "in.mp4", "out.mp4", tc.plan(VP9_FILE), nvenc=False))
        self.assertIn("-c:v:0 libx264", s)
        self.assertNotIn("cuda", s)


class Events(unittest.TestCase):
    def test_pinchflat_hook_args(self):
        item = {"media_filepath": "/m/a.mp4", "title": "A"}
        self.assertEqual(tc.files_from_args(["media_downloaded", json.dumps(item)]), ["/m/a.mp4"])
        self.assertEqual(tc.files_from_args(["media_deleted", json.dumps(item)]), [])
        self.assertEqual(tc.files_from_args(["media_downloaded", "{}"]), [])

    def test_plain_files(self):
        self.assertEqual(tc.files_from_args(["/m/a.mp4", "/m/b.mkv"]), ["/m/a.mp4", "/m/b.mkv"])


class Convert(unittest.TestCase):
    def test_replaces_only_after_a_good_result(self):
        with tempfile.TemporaryDirectory() as d:
            src = pathlib.Path(d, "a.mp4")
            src.write_bytes(b"old")
            calls = []

            def run(cmd):
                calls.append(cmd)
                pathlib.Path(cmd[-1]).write_bytes(b"new")

            def probe(path):
                return VP9_FILE if path == str(src) and src.read_bytes() == b"old" else {
                    "streams": streams(("video", "h264", 0), ("audio", "aac", 0)),
                    "format": {"duration": "2048.0"},
                }

            self.assertTrue(tc.convert(str(src), probe=probe, run=run, ffmpeg="ffmpeg", nvenc=True))
            self.assertEqual(src.read_bytes(), b"new")
            self.assertEqual(len(calls), 1)
            # Second run: already H.264, nothing to do.
            self.assertFalse(tc.convert(str(src), probe=probe, run=run, ffmpeg="ffmpeg", nvenc=True))

    def test_bad_result_keeps_the_original(self):
        with tempfile.TemporaryDirectory() as d:
            src = pathlib.Path(d, "a.mp4")
            src.write_bytes(b"old")

            def run(cmd):
                pathlib.Path(cmd[-1]).write_bytes(b"broken")

            def probe(path):
                if path == str(src):
                    return VP9_FILE
                return {"streams": streams(("video", "h264", 0)), "format": {"duration": "12.0"}}

            with self.assertRaises(tc.ConvertError):
                tc.convert(str(src), probe=probe, run=run, ffmpeg="ffmpeg", nvenc=True)
            self.assertEqual(src.read_bytes(), b"old")
            self.assertEqual(sorted(p.name for p in pathlib.Path(d).iterdir()), ["a.mp4"])


if __name__ == "__main__":
    unittest.main()
