"""Tests for textprep: what speak-selection says for a selection."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))
import textprep  # noqa: E402


class Clean(unittest.TestCase):
    def test_markdown_markers_dropped(self):
        self.assertEqual(textprep.clean("## Result\n\n**Done.** Use `just check`."),
                         "Result. Done. Use just check.")

    def test_list_items_become_sentences(self):
        self.assertEqual(textprep.clean("- first item\n- second item"),
                         "first item. second item.")

    def test_fenced_code_becomes_cue(self):
        self.assertEqual(textprep.clean("Run this:\n```bash\nnix build .#x\n```\nThen wait."),
                         "Run this: Code block. Then wait.")

    def test_only_code_is_the_cue(self):
        self.assertEqual(textprep.clean("```\nfoo()\n```"), "Code block.")

    def test_url_becomes_domain(self):
        self.assertEqual(textprep.clean("See https://github.com/k2-fsa/sherpa-onnx/releases for it."),
                         "See github.com for it.")

    def test_markdown_link_keeps_label(self):
        self.assertEqual(textprep.clean("Read [the design](docs/plans/x.md) first."),
                         "Read the design first.")

    def test_hard_wrapped_lines_joined(self):
        self.assertEqual(textprep.clean("one line that\nwraps here.\n\nNew paragraph"),
                         "one line that wraps here. New paragraph.")

    def test_table_pipes_dropped(self):
        self.assertEqual(textprep.clean("| Host | Role |\n|---|---|\n| hazel | laptop |"),
                         "Host, Role. hazel, laptop.")

    def test_only_symbols_is_empty(self):
        self.assertEqual(textprep.clean("*** --- ###"), "")


class Chunks(unittest.TestCase):
    def test_empty(self):
        self.assertEqual(textprep.chunks("   \n "), [])

    def test_sentences(self):
        self.assertEqual(textprep.chunks("One. Two? Three!"), ["One.", "Two?", "Three!"])

    def test_long_first_sentence_cut_at_clause(self):
        text = ("The build failed on butternut, because the CUDA kernel module "
                "did not match the running kernel after the update. Then it passed.")
        out = textprep.chunks(text)
        self.assertEqual(out[0], "The build failed on butternut,")
        self.assertEqual(" ".join(out), text)

    def test_long_first_sentence_without_clause_cut_at_words(self):
        text = " ".join(["word"] * 30) + "."
        out = textprep.chunks(text)
        self.assertEqual(len(out[0].split()), 12)
        self.assertEqual(" ".join(out), text)

    def test_no_chunk_over_limit(self):
        text = ("alpha beta gamma delta " * 200).strip()
        out = textprep.chunks(text)
        self.assertTrue(all(len(c) <= 400 for c in out))
        self.assertEqual(" ".join(out), text + ".")

    def test_cleans_first(self):
        self.assertEqual(textprep.chunks("**Hi** there."), ["Hi there."])


if __name__ == "__main__":
    unittest.main()
