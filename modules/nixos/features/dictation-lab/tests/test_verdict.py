#!/usr/bin/env python3
"""Tests for the correction card's verdict (design/dictation-lab, decisions
1B, 2A, 3): which hints a draft's prompt held, the evidence box and the fix
that follows, one card per (text, suggestion), answers on a group, and the
drafts a rule or hint closes.

Run: python3 -m unittest discover -s <this dir> -v
"""
import hashlib
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "dictate-lab.py"
spec = importlib.util.spec_from_file_location("dictate_lab_verdict", SCRIPT)
lab = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)

NOW = 1_800_000_000_000
DAY = 86_400_000
FLEET = "NixOS, Sway, routelab."  # invented fleet prompt (public repo: fixtures only)
VOCAB = ["NixOS", "Sway", "routelab"]


def store(data, ident, text, created_ms, prompt=None, engine="butternut GPU", origin="hazel", carry=False):
    d = Path(data) / "drafts" / origin / ident
    d.mkdir(parents=True, exist_ok=True)
    meta = {"id": ident, "origin": origin, "created_ms": created_ms, "lang": "en", "tier": "work", "app": "kitty",
            "text": text, "engine": engine, "received_ms": created_ms + 1,
            "prompt_sha": lab.prompt_sha(prompt) if prompt is not None else "0123456789ab"}
    if carry:
        meta["prompt"] = prompt
    (d / "meta.json").write_text(json.dumps(meta))
    (d / "segments.jsonl").write_text(json.dumps({"i": 0, "start": 0, "end": 16000, "text": " " + text,
                                                  "ok": True}) + "\n")


def suspect(data, ident, word, suggestion, origin="hazel", kind="term"):
    text = " " + json.loads((Path(data) / "drafts" / origin / ident / "meta.json").read_text())["text"]
    start = text.index(word)
    s = lab.make_suspect(f"{origin}/{ident}", 0, text, start, start + len(word), kind, "heuristic", 0.8,
                         suggestion, now_ms=NOW - DAY)
    with open(Path(data) / "suspects.jsonl", "a") as f:
        f.write(json.dumps(s) + "\n")
    return s["id"]


class Prompts(unittest.TestCase):
    def setUp(self):
        self.data = tempfile.mkdtemp(prefix="lab-verdict-")

    def test_prompt_words(self):
        self.assertEqual(lab.prompt_words(FLEET), {"nixos", "sway", "routelab"})
        self.assertEqual(lab.prompt_words(""), set())
        self.assertEqual(lab.prompt_sha("NixOS, Sway."), hashlib.sha256(b"NixOS, Sway.").hexdigest()[:12])

    def test_state(self):
        h = lab.Hints(self.data, VOCAB, [FLEET])
        meta = {"prompt_sha": lab.prompt_sha(FLEET), "engine": "butternut GPU"}
        self.assertEqual(h.state(meta, "routelab"), "with")
        self.assertEqual(h.state(meta, "Thistle"), "without")
        self.assertEqual(h.state({"prompt_sha": lab.prompt_sha("")}, "routelab"), "without")  # old desktop
        self.assertEqual(h.state({"prompt_sha": "0123456789ab"}, "routelab"), "unknown")
        self.assertEqual(h.state({"prompt_sha": lab.prompt_sha(FLEET), "engine": "local"}, "routelab"), "parakeet")
        self.assertEqual(h.state({"prompt_sha": "0123456789ab", "prompt": "Thistle."}, "thistle"), "with")

    def test_where_and_private_and_prompt_files(self):
        Path(self.data, "private.json").write_text(json.dumps({"vocabulary": ["Thistle"]}))
        Path(self.data, "prompts.json").write_text(json.dumps(["NixOS."]))
        h = lab.Hints(self.data, VOCAB)
        self.assertEqual((h.where("routelab"), h.where("thistle"), h.where("other")), ("public", "private", None))
        self.assertEqual(h.state({"prompt_sha": lab.prompt_sha("NixOS.")}, "NixOS"), "with")

    def test_draft_prompts_are_learnt(self):
        store(self.data, "new", "open rootlab now", NOW - DAY, prompt="Sway, routelab.", carry=True)
        store(self.data, "old", "open rootlab again", NOW - 3 * DAY, prompt="Sway, routelab.")
        h = lab.Hints(self.data, VOCAB)
        h.learn_drafts([m for _, m, _ in lab.iter_drafts(self.data)])
        self.assertEqual(h.since["routelab"], NOW - 3 * DAY)  # the sha the newer draft taught


class Evidence(unittest.TestCase):
    """The real case: routelab was a public hint, but older laptop drafts had
    an empty prompt."""

    def setUp(self):
        self.data = tempfile.mkdtemp(prefix="lab-verdict-")
        self.hints = lab.Hints(self.data, VOCAB, [FLEET])

    def card(self, word="rootlab"):
        return next(c for c in lab.cards(self.data, now_ms=NOW, hints=self.hints) if c["text"] == word)

    def test_hint_not_enough_is_a_rule(self):
        store(self.data, "a", "how to use rootlab here", NOW - 10 * DAY, prompt="")
        store(self.data, "b", "the rootlab monorepo", NOW - 9 * DAY, prompt="")
        store(self.data, "c", "open rootlab in the editor", NOW - 2 * DAY, prompt=FLEET)
        ids = {suspect(self.data, d, "rootlab", "routelab") for d in "abc"}
        c = self.card()
        ev = c["evidence"]
        self.assertEqual((ev["hint"], ev["since_ms"], ev["without"], ev["with"]), ("public", NOW - 2 * DAY, 2, 1))
        self.assertEqual((ev["verdict"], ev["timeline"], c["teach"]), ("rule", ["without", "without", "with"], "rule"))
        self.assertEqual({m["id"] for m in c["members"]}, ids)
        self.assertEqual([m["hint"] for m in c["members"]], ["with", "without", "without"])  # newest first

    def test_only_before_the_hint_is_once(self):
        store(self.data, "a", "how to use rootlab here", NOW - 10 * DAY, prompt="")
        suspect(self.data, "a", "rootlab", "routelab")
        self.assertEqual(self.card()["evidence"]["verdict"], "once")

    def test_not_a_hint_yet(self):
        store(self.data, "a", "push it to thistle over usb", NOW - DAY, prompt=FLEET)
        suspect(self.data, "a", "thistle", "Thistle")
        c = self.card("thistle")
        self.assertEqual((c["evidence"]["hint"], c["evidence"]["verdict"], c["teach"]), (None, "hint", "word-private"))

    def test_parakeet_is_a_rule(self):
        store(self.data, "a", "push it to thistle over usb", NOW - DAY, prompt=FLEET, engine="local", origin="phone")
        suspect(self.data, "a", "thistle", "Thistle", origin="phone")
        self.assertEqual(self.card("thistle")["evidence"]["verdict"], "rule")

    def test_no_prompt_record_falls_back(self):
        store(self.data, "a", "how to use rootlab here", NOW - DAY)
        suspect(self.data, "a", "rootlab", "routelab")
        ev = self.card()["evidence"]
        self.assertEqual((ev["verdict"], ev["unknown"], ev["hint"]), (None, 1, "public"))

    def test_nothing_to_hint(self):
        store(self.data, "a", "this is is fine", NOW - DAY, prompt=FLEET)
        suspect(self.data, "a", "is is", "")
        self.assertIsNone(self.card("is is")["evidence"])

    def test_answered_drafts_count_but_are_not_rows(self):
        store(self.data, "a", "how to use rootlab here", NOW - 10 * DAY, prompt="")
        store(self.data, "b", "open rootlab in the editor", NOW - 2 * DAY, prompt=FLEET)
        first = suspect(self.data, "a", "rootlab", "routelab")
        suspect(self.data, "b", "rootlab", "routelab")
        lab.record_answer(self.data, {"suspect": first, "answer": "right"}, NOW)
        c = self.card()
        self.assertEqual((c["repeats"], len(c["members"]), c["evidence"]["without"]), (2, 1, 1))


class GroupAnswers(unittest.TestCase):
    def setUp(self):
        self.data = tempfile.mkdtemp(prefix="lab-verdict-")
        self.hints = lab.Hints(self.data, VOCAB, [FLEET])
        store(self.data, "a", "how to use rootlab here", NOW - 10 * DAY, prompt="")
        store(self.data, "b", "the rootlab monorepo", NOW - 9 * DAY, prompt="")
        store(self.data, "c", "open rootlab in the editor", NOW - 2 * DAY, prompt=FLEET)
        store(self.data, "p", "rootlab on the phone", NOW - DAY, prompt=FLEET, engine="local")
        self.a, self.b, self.c, self.p = (suspect(self.data, d, "rootlab", "routelab") for d in "abcp")

    def open_ids(self):
        return {m["id"] for c in lab.cards(self.data, now_ms=NOW, hints=self.hints) for m in c["members"]}

    def test_one_row_per_ticked_suspect(self):
        r = lab.answer_group(self.data, {"suspects": [self.a, self.b], "keep": [self.c, self.p],
                                         "answer": "accept"}, NOW, self.hints)
        self.assertEqual([(x["suspect"], x["to"], x["teaches"]) for x in r["rows"]],
                         [(self.a, "routelab", "once"), (self.b, "routelab", "once")])
        self.assertEqual((r["closed"], self.open_ids()), ([], {self.c, self.p}))

    def test_rule_closes_the_rest(self):
        r = lab.answer_group(self.data, {"suspects": [self.a], "answer": "accept", "teaches": "rule"},
                             NOW, self.hints)
        self.assertEqual({x["suspect"] for x in r["closed"]}, {self.b, self.c, self.p})
        self.assertEqual({(x["source"], x["answer"], x["teaches"], x["to"]) for x in r["closed"]},
                         {("rule", "auto", "once", "routelab")})
        self.assertEqual(self.open_ids(), set())
        review = lab.open_cards(self.data, NOW, self.hints, only={x["suspect"] for x in r["closed"]})
        self.assertEqual({m["id"] for c in review for m in c["members"]}, {self.b, self.c, self.p})

    def test_rule_keeps_unticked_and_answered(self):
        lab.record_answer(self.data, {"suspect": self.p, "answer": "right"}, NOW)
        r = lab.answer_group(self.data, {"suspects": [self.a], "keep": [self.b], "answer": "accept",
                                         "teaches": "rule"}, NOW, self.hints)
        self.assertEqual([x["suspect"] for x in r["closed"]], [self.c])
        self.assertEqual(lab.answers(self.data)[self.p]["answer"], "right")
        self.assertEqual(self.open_ids(), {self.b})

    def test_hint_closes_only_drafts_without_it(self):
        r = lab.answer_group(self.data, {"suspects": [self.a], "answer": "accept", "teaches": "word-public"},
                             NOW, self.hints)
        self.assertEqual([x["suspect"] for x in r["closed"]], [self.b])
        self.assertEqual(r["closed"][0]["source"], "hint")
        self.assertEqual(self.open_ids(), {self.c, self.p})  # had the hint / Parakeet: the case for a rule

    def test_once_closes_nothing(self):
        r = lab.answer_group(self.data, {"suspects": [self.a], "answer": "accept"}, NOW, self.hints)
        self.assertEqual(r["closed"], [])

    def test_validation_writes_nothing(self):
        for body in ({"suspects": [], "answer": "accept"}, {"suspects": [self.a, 3], "answer": "accept"},
                     {"suspects": [self.a, "000000000000"], "answer": "accept"},
                     {"suspects": [self.a], "keep": "x", "answer": "accept"}):
            with self.assertRaises(ValueError, msg=body):
                lab.answer_group(self.data, body, NOW, self.hints)
        self.assertFalse((Path(self.data) / "corrections.jsonl").exists())

    def test_stats_count_cards_not_auto_rows(self):
        lab.answer_group(self.data, {"suspects": [self.a], "answer": "accept", "teaches": "rule"}, NOW, self.hints)
        self.assertEqual(lab.stats(self.data, NOW)["fixed_week"], 1)


class Normalize(unittest.TestCase):
    def test_laptop_prompt_kept(self):
        meta, _ = lab.normalize("hazel", {"meta.json": json.dumps({"t0": 1, "prompt": FLEET,
                                                                   "prompt_sha": lab.prompt_sha(FLEET)}),
                                          "commits.jsonl": b""})
        self.assertEqual(meta["prompt"], FLEET)
        meta, _ = lab.normalize("hazel", {"meta.json": json.dumps({"t0": 1}), "commits.jsonl": b""})
        self.assertNotIn("prompt", meta)


if __name__ == "__main__":
    unittest.main()
