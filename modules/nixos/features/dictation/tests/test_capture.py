#!/usr/bin/env python3
"""Tests for dictate-stream's capture fields (training lab, plan 1): tier,
app, origin, prompt hash, Whisper verbose_json confidences.

dictate-stream.py is a script with a hyphenated name and module-level
config: it is loaded with importlib after DICTATE_CONFIG and XDG_RUNTIME_DIR
point at a temp dir. Run: python3 -m unittest discover -s <this dir> -v
(needs numpy and onnxruntime, as the script imports them).
"""
import hashlib
import importlib.util
import json
import os
import socket
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "dictate-stream.py"
TMP = tempfile.mkdtemp(prefix="dictate-test-")
CONFIG = {
    "servers": [], "threads": 4, "output": "print", "prompt": "NixOS, Sway.",
    "mode": "batch", "keep_days": 7, "default_lang": "en", "local_lang": "en",
    "whisper_model": "", "append_space": True, "work_apps": ["kitty"],
    "max_sec": 600, "no_speech_sec": 10, "pause_ms": 550, "max_segment_sec": 25,
    "workers": 1, "waybar_signal": 8, "journal_dir": os.path.join(TMP, "journal"),
    "vad_model": "", "overlay": {"enable": False, "css": "", "long_session_sec": 600},
    "bin": {},
}
with open(os.path.join(TMP, "dictate.json"), "w") as f:
    json.dump(CONFIG, f)
os.environ["DICTATE_CONFIG"] = os.path.join(TMP, "dictate.json")
os.environ["XDG_RUNTIME_DIR"] = TMP
for k in ("DICTATE_SERVERS", "DICTATE_OUTPUT", "DICTATE_JOURNAL_DIR"):
    os.environ.pop(k, None)

spec = importlib.util.spec_from_file_location("dictate_stream", SCRIPT)
ds = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ds)

# Invented text only (public repo).
VERBOSE = {
    "task": "transcribe", "language": "english", "duration": 4.0,
    "text": " the quick test of a sentence",
    "detected_language": "en", "detected_language_probability": 0.97,
    "segments": [
        {"id": 0, "text": " the quick", "start": 0.0, "end": 1.0, "temperature": 0.0,
         "avg_logprob": -0.2, "no_speech_prob": 0.01,
         "words": [{"word": " the", "start": 0.0, "end": 0.3, "t_dtw": -1, "probability": 0.99},
                   {"word": " quick", "start": 0.3, "end": 1.0, "t_dtw": -1, "probability": 0.81}]},
        {"id": 1, "text": " test of", "start": 1.0, "end": 2.0, "temperature": 0.0,
         "avg_logprob": -0.9, "no_speech_prob": 0.3,
         "words": [{"word": " test", "start": 1.0, "end": 1.5, "t_dtw": -1, "probability": 0.42},
                   {"word": " of", "start": 1.5, "end": 2.0, "t_dtw": -1, "probability": 0.9}]},
    ],
}


class Tier(unittest.TestCase):
    def test_tier_for(self):
        self.assertEqual(ds.tier_for("kitty", ["kitty"], None), "work")
        self.assertEqual(ds.tier_for("Kitty", ["kitty"], None), "work")
        self.assertEqual(ds.tier_for("firefox", ["kitty"], None), "personal")
        self.assertEqual(ds.tier_for("", ["kitty"], None), "personal")
        self.assertEqual(ds.tier_for("firefox", ["kitty"], "work"), "work")
        self.assertEqual(ds.tier_for("kitty", ["kitty"], "personal"), "personal")
        self.assertEqual(ds.tier_for("kitty", ["kitty"], "bogus"), "work")

    def test_prompt_sha(self):
        self.assertEqual(ds.prompt_sha("NixOS, Sway."),
                         hashlib.sha256(b"NixOS, Sway.").hexdigest()[:12])


class Inference(unittest.TestCase):
    def test_parse_inference_verbose(self):
        text, conf = ds.parse_inference(VERBOSE)
        self.assertEqual(text, VERBOSE["text"])
        self.assertEqual(conf["avg_logprob"], -0.9)
        self.assertEqual(conf["no_speech_prob"], 0.3)
        self.assertEqual(len(conf["words"]), 4)
        self.assertEqual(conf["words"][0], {"w": " the", "p": 0.99, "start": 0.0, "end": 0.3})
        self.assertEqual(conf["lang"], "en")
        self.assertEqual(conf["lang_p"], 0.97)

    def test_parse_inference_plain(self):
        self.assertEqual(ds.parse_inference({"text": "hello"}), ("hello", None))
        self.assertEqual(ds.parse_inference({"text": "hello", "segments": []}), ("hello", None))

    def test_malformed_confidence_keeps_the_text(self):
        bad = dict(VERBOSE, segments=[dict(VERBOSE["segments"][0], avg_logprob=None),
                                      dict(VERBOSE["segments"][1], words="nope")])
        self.assertEqual(ds.parse_inference(bad), (VERBOSE["text"], None))


class Drafts(unittest.TestCase):
    def test_draft_meta_has_tier_fields(self):
        d = ds.Draft.create("en", "batch", "mic", journal=True, t0=1_700_000_000,
                            app="kitty", tier="work")
        d.close_audio()
        with open(d.file("meta.json")) as f:
            meta = json.load(f)
        self.assertEqual(meta["app"], "kitty")
        self.assertEqual(meta["tier"], "work")
        self.assertEqual(meta["origin"], socket.gethostname())
        self.assertEqual(meta["prompt_sha"], ds.prompt_sha(ds.CFG["prompt"]))
        self.assertEqual(meta["prompt"], ds.CFG["prompt"])

    def test_old_draft_loads_as_personal(self):
        path = os.path.join(ds.DRAFTS, "2020-01-01_000000-abcd")
        os.makedirs(path)
        with open(os.path.join(path, "meta.json"), "w") as f:
            json.dump({"id": "2020-01-01_000000-abcd", "status": "done", "lang": "en"}, f)
        d = ds.Draft.load(path)
        self.assertEqual(d.meta.get("tier", "personal"), "personal")
        self.assertIn("2020-01-01_000000-abcd", [x.id for x in ds.list_drafts()])

    def test_commit_entry_carries_confidence(self):
        conf = {"avg_logprob": -0.5, "no_speech_prob": 0.1, "words": [], "lang": "en", "lang_p": 0.9}
        self.assertEqual(ds.commit_entry(0, 0, 16000, True, "x", False, conf),
                         {"i": 0, "start": 0, "end": 16000, "ok": True, "text": "x",
                          "delivered": False, "conf": conf})
        self.assertNotIn("conf", ds.commit_entry(1, 0, 16000, True, "x", True, None))


def _node(nid, **props):
    return {"id": nid, "type": "PipeWire:Interface:Node", "info": {"props": props}}


def _link(out_id, in_id):
    return {"type": "PipeWire:Interface:Link",
            "info": {"output-node-id": out_id, "input-node-id": in_id}}


class Inputs(unittest.TestCase):
    MIC = _node(10, **{"node.name": "alsa_input.pci-0000_00_1f.3.Mic1", "node.nick": "Digital Microphone",
                       "media.class": "Audio/Source"})
    HEADSET = _node(20, **{"node.name": "bluez_input.11:22:33:44:55:66", "node.description": "Earbuds",
                           "media.class": "Audio/Source"})
    CARD = {"id": 21, "type": "PipeWire:Interface:Device",
            "info": {"props": {"device.api": "bluez5", "api.bluez5.address": "11:22:33:44:55:66",
                               "device.description": "Test earbuds", "object.serial": 5}}}
    FILTER_IN = _node(30, **{"node.name": "deep_filter_mono_input", "node.link-group": "fc-1",
                             "media.class": "Stream/Input/Audio"})
    FILTER_OUT = _node(31, **{"node.name": "deep_filter_mono_output", "node.link-group": "fc-1",
                              "node.description": "DeepFilter", "media.class": "Audio/Source"})

    def labels(self, *objs):
        return {i["name"]: i["label"] for i in ds.list_inputs(list(objs))[0]}

    def test_filter_names_the_mic_it_records(self):
        got = self.labels(self.MIC, self.FILTER_IN, self.FILTER_OUT, _link(10, 30))
        self.assertEqual(got["deep_filter_mono_output"], "DeepFilter ← Built-in digital microphone")

    def test_filter_on_a_headset_names_the_headset(self):
        got = self.labels(self.MIC, self.HEADSET, self.CARD, self.FILTER_IN, self.FILTER_OUT, _link(20, 30))
        self.assertEqual(got["deep_filter_mono_output"], "DeepFilter ← Test earbuds")
        self.assertEqual(got["bluez_input.11:22:33:44:55:66"], "Test earbuds")

    def test_unlinked_filter_keeps_its_own_label(self):
        self.assertEqual(self.labels(self.FILTER_IN, self.FILTER_OUT)["deep_filter_mono_output"], "DeepFilter")

    ABC = [{"name": n, "label": n.upper(), "kind": "mic", "serial": 0} for n in ("a", "b", "c")]

    def test_next_input_cycles_and_wraps(self):
        self.assertEqual(ds.next_input(self.ABC, "a")["name"], "b")
        self.assertEqual(ds.next_input(self.ABC, "c")["name"], "a")

    def test_next_input_unknown_current_is_first(self):
        self.assertEqual(ds.next_input(self.ABC, None)["name"], "a")
        self.assertEqual(ds.next_input(self.ABC, "gone")["name"], "a")

    def test_next_input_single(self):
        self.assertEqual(ds.next_input(self.ABC[:1], "a")["name"], "a")

    def test_recorder_node_by_pid(self):
        objs = [_node(50, **{"media.class": "Stream/Input/Audio", "application.process.id": "4242"}),
                _node(51, **{"media.class": "Stream/Input/Audio", "application.process.id": "1"}),
                _node(52, **{"media.class": "Audio/Source", "application.process.id": "7"})]
        self.assertEqual(ds.recorder_node(objs, 4242), 50)
        self.assertIsNone(ds.recorder_node(objs, 7))

    def test_switch_file_last_wins(self):
        saved = ds.SWITCH_FILE
        ds.SWITCH_FILE = os.path.join(tempfile.mkdtemp(dir=TMP), "switch")
        try:
            x = {"name": "a", "label": "A", "kind": "mic"}
            y = {"name": "b", "label": "B", "kind": "headset"}
            ds.write_switch(x)
            ds.write_switch(y)
            self.assertEqual(ds.read_switch(), y)
            self.assertIsNone(ds.read_switch())
            ds.write_switch(y, 4242)  # tagged with the recorder it moved
            self.assertEqual(ds.read_switch(), dict(y, pid=4242))
        finally:
            ds.SWITCH_FILE = saved

    def test_silence_warning_names_key(self):
        self.assertEqual(ds.silence_warning("Earbuds", "Mod4+m"),
                         ("Earbuds sends silence. Super+M: next mic",
                          "No sound from Earbuds. Press Super+M for the next mic."))

    def test_silence_warning_without_key(self):
        panel = "Earbuds sends silence. Pick another mic in “Dictation drafts” → Microphone."
        self.assertEqual(ds.silence_warning("Earbuds", None),
                         (panel, "No sound from Earbuds. " + panel))


if __name__ == "__main__":
    unittest.main()
