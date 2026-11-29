#!/usr/bin/env python3
"""Tests for the correction game (training lab, plan 4): which suspects
become cards and in what order, answers in corrections.jsonl, audio clips,
tier flip, delete, and the stats Pollen's lab card reads.

Run: python3 -m unittest discover -s <this dir> -v
"""
import importlib.util
import json
import shutil
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "dictate-lab.py"
spec = importlib.util.spec_from_file_location("dictate_lab_game", SCRIPT)
lab = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)

NOW = 1_800_000_000_000
HOUR = 3_600_000
DAY = 24 * HOUR


# Invented text only (public repo).
def store(data, ident, segments, origin="hazel", tier="personal", app=None, created_ms=NOW - DAY):
    d = Path(data) / "drafts" / origin / ident
    d.mkdir(parents=True, exist_ok=True)
    meta = {"id": ident, "origin": origin, "created_ms": created_ms, "lang": "en", "tier": tier, "app": app,
            "text": " ".join(s.strip() for s in segments), "received_ms": NOW - DAY}
    (d / "meta.json").write_text(json.dumps(meta))
    (d / "segments.jsonl").write_text("".join(
        json.dumps({"i": i, "start": i * 16000, "end": (i + 1) * 16000, "text": t, "ok": True}) + "\n"
        for i, t in enumerate(segments)))
    return d


def suspect(data, draft, word, source="heuristic", kind="term", score=0.5, suggestion=None, segment=0):
    origin, ident = draft.split("/")
    seg = json.loads((Path(data) / "drafts" / origin / ident / "segments.jsonl").read_text().splitlines()[segment])
    start = seg["text"].index(word)
    s = lab.make_suspect(draft, segment, seg["text"], start, start + len(word), kind, source, score, suggestion,
                         now_ms=NOW - DAY)
    with open(Path(data) / "suspects.jsonl", "a") as f:
        f.write(json.dumps(s) + "\n")
    return s


class Cards(unittest.TestCase):
    def setUp(self):
        self.data = tempfile.mkdtemp(prefix="lab-game-")
        store(self.data, "d1", [" please restart the hormonia cache on butter nut tonight"])
        store(self.data, "d2", [" open the nix oh s config and the hormonia page"], tier="work", app="kitty")
        self.mined = suspect(self.data, "hazel/d1", "butter nut", source="agent-diff", kind="other", score=0.6,
                             suggestion="butternut")
        self.rep1 = suspect(self.data, "hazel/d1", "hormonia", source="agent-diff", kind="other", score=0.9,
                            suggestion="harmonia")
        self.rep2 = suspect(self.data, "hazel/d2", "hormonia", source="agent-diff", kind="other", score=0.9,
                            suggestion="harmonia")
        self.high = suspect(self.data, "hazel/d2", "nix oh s", score=0.95, suggestion="NixOS")
        self.low = suspect(self.data, "hazel/d1", "tonight", kind="other", score=0.2)

    def ids(self, **kw):
        return [c["id"] for c in lab.cards(self.data, now_ms=kw.pop("now_ms", NOW), **kw)]

    def test_cards_order(self):
        ids = self.ids()
        self.assertEqual(ids[0], self.mined["id"])  # agent-diff, not repeated
        self.assertEqual(set(ids[1:3]), {self.rep1["id"], self.rep2["id"]})  # repeated agent-diff pair
        self.assertEqual(ids[3:], [self.high["id"], self.low["id"]])
        self.assertEqual(len(self.ids(n=2)), 2)

    def test_answered_cards_drop_and_skip_returns_later(self):
        lab.record_answer(self.data, {"suspect": self.mined["id"], "answer": "accept"}, NOW)
        lab.record_answer(self.data, {"suspect": self.high["id"], "answer": "skip"}, NOW)
        self.assertNotIn(self.mined["id"], self.ids())
        self.assertNotIn(self.high["id"], self.ids(now_ms=NOW + HOUR))
        later = self.ids(now_ms=NOW + 13 * HOUR)
        self.assertEqual(later[-1], self.high["id"])  # after never-seen ones, even the low score

    def test_stale_span_and_missing_draft_omitted(self):
        store(self.data, "d1", [" please restart the harmonia cache on butter nut tonight"])
        self.assertNotIn(self.rep1["id"], self.ids())
        shutil.rmtree(Path(self.data) / "drafts" / "hazel" / "d2")
        self.assertFalse({self.rep2["id"], self.high["id"]} & set(self.ids()))

    def test_record_answer_validation(self):
        bad = [{"suspect": "000000000000", "answer": "accept"},
               {"suspect": self.mined["id"], "answer": "maybe"},
               {"suspect": self.mined["id"], "answer": "edit", "to": ""},
               {"suspect": self.mined["id"], "answer": "edit", "to": 7},
               {"suspect": self.mined["id"], "answer": "accept", "teaches": "x"},
               "not an object"]
        for body in bad:
            with self.assertRaises(ValueError, msg=body):
                lab.record_answer(self.data, body, NOW)
        self.assertFalse((Path(self.data) / "corrections.jsonl").exists())

    def test_last_answer_wins(self):
        lab.record_answer(self.data, {"suspect": self.mined["id"], "answer": "skip"}, NOW)
        row = lab.record_answer(self.data, {"suspect": self.mined["id"], "answer": "edit", "to": "Butternut",
                                            "teaches": "word-private"}, NOW + 1)
        self.assertEqual((row["from"], row["to"], row["teaches"], row["draft"], row["segment"]),
                         ("butter nut", "Butternut", "word-private", "hazel/d1", 0))
        self.assertEqual(lab.answers(self.data)[self.mined["id"]]["answer"], "edit")
        self.assertEqual(len((Path(self.data) / "corrections.jsonl").read_text().splitlines()), 2)
        right = lab.record_answer(self.data, {"suspect": self.low["id"], "answer": "right"}, NOW)
        self.assertEqual((right["to"], right["teaches"]), ("tonight", "none"))
        accept = lab.record_answer(self.data, {"suspect": self.high["id"], "answer": "accept"}, NOW)
        self.assertEqual((accept["to"], accept["teaches"]), ("NixOS", "once"))

    def test_card_fields(self):
        cards = {c["id"]: c for c in lab.cards(self.data, now_ms=NOW)}
        c = cards[self.mined["id"]]
        text = " please restart the hormonia cache on butter nut tonight"
        self.assertEqual(c["text"], "butter nut")
        self.assertEqual(c["before"] + c["text"] + c["after"], text.strip())
        self.assertTrue(c["why"].endswith("checked on your machines only"))
        self.assertEqual((c["tier"], c["lang"], c["audio"], c["repeats"]), ("personal", "en", False, 1))
        self.assertEqual(cards[self.rep1["id"]]["repeats"], 2)
        self.assertEqual(cards[self.rep1["id"]]["teach"], "rule")
        self.assertEqual(cards[self.high["id"]]["teach"], "word-public")
        self.assertEqual(cards[self.high["id"]]["app"], "kitty")
        self.assertFalse(cards[self.high["id"]]["why"].endswith("machines only"))  # work tier
        self.assertEqual(cards[self.low["id"]]["teach"], "once")

    def test_context_is_cut_at_a_word(self):
        long = " ".join(f"w{i}" for i in range(60))
        store(self.data, "d3", [f" {long} hormonia {long}"])
        s = suspect(self.data, "hazel/d3", "hormonia")
        c = next(c for c in lab.cards(self.data, n=50, now_ms=NOW) if c["id"] == s["id"])
        self.assertLessEqual(len(c["before"]), 80)
        self.assertLessEqual(len(c["after"]), 80)
        self.assertTrue(c["before"].startswith("w") and c["after"].rstrip().endswith(tuple("0123456789")))


if __name__ == "__main__":
    unittest.main()
