import base64
import unittest

import helpers
import numpy as np

from diary_brain import audio, segment, transcribe


def dominant_hz(samples, rate=16000):
    spectrum = np.abs(np.fft.rfft(samples))
    return np.argmax(spectrum) * rate / len(samples)


class AudioTest(unittest.TestCase):
    def test_pcm(self):
        pcm = helpers.sine_pcm(0.5)
        out = audio.samples({"codec": "pcm_s16le"}, [pcm.tobytes()[:5000], pcm.tobytes()[5000:] + b"\x01"])
        self.assertEqual(8000, len(out))
        self.assertAlmostEqual(440, dominant_hz(out), delta=5)

    def test_opus_round_trip_in_memory(self):
        enc = helpers.opus_packets(helpers.sine_pcm(1.0))
        if enc is None:
            self.skipTest("no libopus encoder in this PyAV")
        packets, head = enc
        m = {"codec": "opus", "codecConfig": base64.b64encode(head).decode()}
        out = audio.samples(m, helpers.opus_frames(packets))
        self.assertAlmostEqual(16000, len(out), delta=400)
        self.assertAlmostEqual(440, dominant_hz(out[2000:14000]), delta=10)

    def test_bad_codec_config(self):
        with self.assertRaises(audio.AudioError):
            audio.samples({"codec": "opus", "codecConfig": "bm90IG9wdXM="}, [b""])
        with self.assertRaises(audio.AudioError):
            audio.samples({"codec": None}, [b""])


class SegmentTest(unittest.TestCase):
    def w(self, s, e, t):
        return segment.Word(s, e, t, 0.5)

    def test_punctuation_pause_and_length(self):
        words = [
            self.w(0, 100, " Hi"),
            self.w(100, 200, " there."),
            self.w(250, 400, " Next"),
            self.w(400, 500, " one"),
            self.w(1500, 1600, " after"),  # pause >= 800 ms
            self.w(1600, 1700, " pause؟"),  # Arabic question mark
            self.w(1700, 1800, ' "quoted."'),
        ]
        out = [s.text for s in segment.split(words)]
        self.assertEqual(["Hi there.", "Next one", "after pause؟", '"quoted."'], out)
        long = [self.w(i * 1000, i * 1000 + 900, " w") for i in range(70)]
        sentences = segment.split(long)
        self.assertTrue(all(s.end_ms - s.start_ms <= segment.MAX_MS for s in sentences))
        self.assertEqual(70, sum(len(s.words) for s in sentences))

    def test_empty(self):
        self.assertEqual([], segment.split([self.w(0, 1, " ")]))


class TranscriberTest(unittest.TestCase):
    def test_sentences_languages_and_unload(self):
        model = helpers.FakeModel()
        loader = helpers.ScriptedLoader(model)
        now = [0.0]
        t = transcribe.Transcriber({"m": "/nix/store/x"}, "cpu", "int8", 300, loader=loader, clock=lambda: now[0])
        r = t.transcribe("m", np.zeros(16000 * 4, dtype=np.float32))
        self.assertEqual(["Synthetic tone one.", "نغمة تجريبية"], [s["text"] for s in r.sentences])
        self.assertEqual(["en", "ar"], [s["language"] for s in r.sentences])
        self.assertEqual("ar", r.language)  # the longer sentence
        self.assertEqual(4000, r.duration_ms)
        self.assertEqual({"start_ms": 0, "end_ms": 400, "text": " Synthetic", "prob": 0.9}, r.sentences[0]["words"][0])
        self.assertTrue(t.loaded)
        now[0] = 299
        t.maybe_unload()
        self.assertTrue(t.loaded)
        now[0] = 300
        t.maybe_unload()
        self.assertFalse(t.loaded)
        t.transcribe("m", np.zeros(16000, dtype=np.float32))
        self.assertEqual(2, loader.loads)
        self.assertEqual("faster-whisper/m/int8", t.model_id("m"))


if __name__ == "__main__":
    unittest.main()
