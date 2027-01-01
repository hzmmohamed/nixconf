"""The mood and mentions analysis, against a fake llama-swap. All sentences are made up."""

import re
import unittest
from unittest import mock

import helpers
from diary_brain import analyse
from diary_brain.llm import LlmError


def answer(scale=None, words=(), mentions=()):
    return {
        "mood": {"scale": scale, "words": list(words)},
        "mentions": [{"kind": k, "name": n, "sentence": s} for k, n, s in mentions],
    }


def long_sentence(idx):
    return (idx, "x" * 12000)  # about 4000 tokens: two never share a window


def asked(chat):
    """The user message of one recorded call."""
    return chat[1][-1]["content"]


class AnalyseTest(unittest.TestCase):
    def test_empty_transcript_makes_no_call(self):
        llm = helpers.FakeLlm()
        self.assertEqual(analyse.Analysis(None, [], []), analyse.analyse(llm, "m", []))
        self.assertEqual([], llm.chats)

    def test_one_character_sentence(self):
        llm = helpers.FakeLlm([answer()])
        self.assertEqual(analyse.Analysis(None, [], []), analyse.analyse(llm, "m", [(0, "a")]))

    def test_single_window_parses(self):
        llm = helpers.FakeLlm([answer(4, ["calm"], [("person", "Mona", 1)])])
        got = analyse.analyse(llm, "diary:9b", [(0, "A made-up morning."), (1, "قابلت Mona.")])
        self.assertEqual(analyse.Analysis(4, ["calm"], [analyse.Mention("person", "Mona", 1)]), got)
        [(model, messages, schema)] = llm.chats
        self.assertEqual("diary:9b", model)
        self.assertEqual(["system", "user"], [m["role"] for m in messages])
        self.assertEqual(analyse.SCHEMA, schema)
        self.assertEqual("[0] A made-up morning.\n[1] قابلت Mona.", messages[1]["content"])

    def test_prompt_uses_the_transcript_sentence_numbers(self):
        llm = helpers.FakeLlm([answer(mentions=[("place", "the port", 7)])])
        got = analyse.analyse(llm, "m", [(5, "One."), (7, "To the\nport.")])
        self.assertEqual("[5] One.\n[7] To the port.", asked(llm.chats[0]))
        self.assertEqual(7, got.mentions[0].sentence_idx)

    def test_out_of_range_sentence_raises(self):
        llm = helpers.FakeLlm([answer(mentions=[("person", "Mona", 2)])])
        with self.assertRaises(LlmError):
            analyse.analyse(llm, "m", [(0, "One."), (1, "Two.")])

    def test_sentence_of_another_window_raises(self):
        llm = helpers.FakeLlm([answer(mentions=[("person", "Mona", 1)]), answer()])
        with self.assertRaises(LlmError):
            analyse.analyse(llm, "m", [long_sentence(0), long_sentence(1)])

    def test_invalid_answers_raise_without_content(self):
        ok = answer(mentions=[("person", "Mona", 0)])

        def mention(**kw):
            return {**ok, "mentions": [{**ok["mentions"][0], **kw}]}

        bad = {
            "no mood": {"mentions": []},
            "no mentions": {"mood": ok["mood"]},
            "mood not an object": {**ok, "mood": "calm"},
            "scale 0": answer(0),
            "scale 6": answer(6),
            "scale text": answer("4"),
            "scale bool": answer(True),
            "unknown word": answer(words=["sleepy"]),
            "four words": answer(words=["calm", "heavy", "light", "tired"]),
            "words not a list": {**ok, "mood": {"scale": None, "words": "calm"}},
            "unknown kind": mention(kind="animal"),
            "name not text": mention(name=3),
            "name too long": mention(name="n" * 81),
            "name not encodable": mention(name="\ud800"),
            "sentence text": mention(sentence="0"),
            "sentence bool": mention(sentence=False),
            "41 mentions": answer(mentions=[("theme", f"t{i}", 0) for i in range(41)]),
        }
        for why, reply in bad.items():
            with self.subTest(why), self.assertRaises(LlmError) as caught:
                analyse.analyse(helpers.FakeLlm([reply]), "m", [(0, "One.")])
            self.assertEqual("invalid answer", str(caught.exception), why)
            self.assertIsNone(caught.exception.__cause__)
            self.assertTrue(caught.exception.__suppress_context__)

    def test_blank_names_are_dropped_and_names_trimmed(self):
        llm = helpers.FakeLlm([answer(mentions=[("theme", "  ", 0), ("person", " Mona ", 0)])])
        self.assertEqual([analyse.Mention("person", "Mona", 0)], analyse.analyse(llm, "m", [(0, "One.")]).mentions)

    def test_same_mention_keeps_the_first_sentence(self):
        llm = helpers.FakeLlm([answer(mentions=[("person", "أحمد", 1), ("person", "احمد", 0), ("place", "احمد", 1)])])
        got = analyse.analyse(llm, "m", [(0, "One."), (1, "Two.")])
        self.assertEqual(
            [analyse.Mention("person", "احمد", 0), analyse.Mention("place", "احمد", 1)],
            got.mentions,
        )

    def test_long_entry_splits_and_merges(self):
        llm = helpers.FakeLlm(
            [
                answer(1, ["heavy"], [("person", "Mona", 0)]),
                answer(None, [], [("person", "mona", 1), ("event", "a made-up picnic", 1)]),
                answer(4, ["calm", "light"]),
            ]
        )
        got = analyse.analyse(llm, "m", [long_sentence(0), long_sentence(1), long_sentence(2)])
        self.assertEqual((4, ["calm", "light"]), (got.scale, got.words))
        self.assertEqual(
            [analyse.Mention("person", "Mona", 0), analyse.Mention("event", "a made-up picnic", 1)],
            got.mentions,
        )
        first, second, last = [asked(c) for c in llm.chats]
        self.assertTrue(first.startswith("[0] "))
        self.assertTrue(second.startswith("[1] "))
        context, sentences = last.split("\n", 1)
        self.assertIn("scale 1, words heavy", context)
        self.assertIn("scale null, words none", context)
        self.assertTrue(sentences.startswith("[2] "))

    def test_windows_pack_by_estimated_tokens(self):
        sentences = [(0, "a" * 12), (1, "b" * 12), (2, "c" * 12), (3, "d" * 60), (4, "e")]
        self.assertEqual(
            [[0, 1], [2], [3], [4]],
            [[i for i, _ in w] for w in analyse.windows(sentences, budget_tokens=8)],
        )
        self.assertEqual([], analyse.windows([]))


class VersioningTest(unittest.TestCase):
    def test_params_change_with_prompt_version(self):
        before = analyse.params()
        self.assertEqual({"prompt_version", "schema_sha256", "window_tokens"}, set(before))
        self.assertEqual((1, 6000), (before["prompt_version"], before["window_tokens"]))
        with mock.patch.object(analyse, "PROMPT_VERSION", 2):
            self.assertNotEqual(before, analyse.params())

    def test_mood_words_are_groves(self):
        kotlin = (helpers.HERE / "MoodWords.kt").read_text(encoding="utf-8")
        [listed] = re.findall(r"^val DEFAULT_MOOD_WORDS = listOf\((.*)\)$", kotlin, re.MULTILINE)
        self.assertEqual(tuple(re.findall(r'"([^"]*)"', listed)), analyse.MOOD_WORDS)


if __name__ == "__main__":
    unittest.main()
