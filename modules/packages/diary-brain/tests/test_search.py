"""Arabic folding, the full-text index, semantic search and rank fusion. All sentences are made up."""

import os
import shutil
import tempfile
import unittest
from pathlib import Path

import helpers  # noqa: F401 - sys.path

from diary_brain import db, search, textfold
from diary_brain.textfold import fold, fts_query

NOW = 1795000000000
ENTRY = "01SYNTHETICENTRY0000000001"
OTHER = "01SYNTHETICENTRY0000000002"
SENTENCES = ["رحت المدرسة الصبح", "went to the Market"]
VECTOR = b"\x00" * 8


class TextFoldTest(unittest.TestCase):
    def test_fold_arabic(self):
        self.assertEqual(fold("أَحْمَد"), "احمد")
        self.assertEqual(fold("إلى آخر ٱلبيت"), "الي اخر البيت")
        self.assertEqual(fold("مدرسة"), "مدرسه")
        self.assertEqual(fold("مستشفى"), "مستشفي")
        self.assertEqual(fold("يـــوم"), "يوم")
        self.assertEqual(fold("هٰذا"), "هذا")
        self.assertEqual(fold("Cairo"), "cairo")

    def test_fts_query_is_literal(self):
        self.assertEqual(fts_query('a" OR *'), '"a" AND "or"')
        self.assertEqual(fts_query("NEAR -x"), '"near" AND "x"')
        self.assertEqual(fts_query('5"6'), '"5""6"')
        self.assertEqual(fts_query("a\x00b"), '"a" AND "b"')
        self.assertEqual(fts_query("a\ud800b \udfff"), '"a" AND "b"')  # lone surrogates can't be bound
        self.assertIsNone(fts_query("  ?! "))
        self.assertIsNone(fts_query(""))

    def test_fts_query_also_tries_the_arabic_article(self):
        self.assertEqual(fts_query("مدرسة"), '("مدرسه" OR "المدرسه")')
        self.assertEqual(fts_query("المدرسة"), '("المدرسه" OR "الالمدرسه")')
        # "ال" after folding need not be the article: ألوان (colours) folds to الوان.
        self.assertEqual(fts_query("ألوان"), '("الوان" OR "الالوان")')


class ChunksTest(unittest.TestCase):
    def test_chunks_join_short(self):
        self.assertEqual(search.chunks([(0, "hi"), (1, "ok"), (2, "x" * 50)]), [(0, 1, "hi ok"), (2, 2, "x" * 50)])

    def test_chunks_stay_within_max_and_never_split(self):
        self.assertEqual(
            search.chunks([(0, "aaaa"), (1, "bbbb"), (2, "cccc"), (3, "d" * 30)], min_chars=5, max_chars=9),
            [(0, 1, "aaaa bbbb"), (2, 2, "cccc"), (3, 3, "d" * 30)],
        )

    def test_chunks_of_nothing(self):
        self.assertEqual(search.chunks([]), [])


class VectorTest(unittest.TestCase):
    def test_from_blobs_normalises_rows(self):
        matrix = search.from_blobs([search.to_blob([3.0, 4.0], dim=2), search.to_blob([0.0, 0.0], dim=2)], dim=2)
        self.assertEqual(str(matrix.dtype), "float32")
        self.assertEqual([[round(float(x), 6) for x in row] for row in matrix], [[0.6, 0.8], [0.0, 0.0]])

    def test_wrong_size_raises(self):
        for size in (0, 1023, 1025):
            with self.subTest(size=size), self.assertRaises(ValueError):
                search.to_blob([1.0] * size)
        # Per blob: two wrong sizes that add up to two good ones must not pass.
        with self.assertRaises(ValueError):
            search.from_blobs([b"\x00" * 4 * 1023, b"\x00" * 4 * 1025])


class RrfTest(unittest.TestCase):
    def test_rrf_merges(self):
        self.assertEqual(search.rrf([["a", "b"], ["b", "c"]]), ["b", "a", "c"])
        self.assertEqual(search.rrf([[], []]), [])


class SearchTest(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="diary-search-"))
        self.db = db.Database(str(self.dir / "brain.db"), os.urandom(32).hex())
        self.transcriber = self.db.ensure_run("fake", "fake@1", {}, NOW)
        self.run = self.db.ensure_run("embed", "embed@1", {}, NOW, kind="index")

    def tearDown(self):
        self.db.close()
        shutil.rmtree(self.dir, ignore_errors=True)

    def _transcribe(self, entry_id, sentences, audio="a1"):
        """An entry with a served transcript; returns the index job for it."""
        self.db.put_audio(entry_id, audio, 1, "dev", NOW, lambda: True, lambda: None)
        self.db.enqueue(entry_id, self.transcriber, audio, NOW)
        timed = [{"start_ms": i, "end_ms": i + 1, "text": t} for i, t in enumerate(sentences)]
        self.assertTrue(self.db.save_transcript(self.db.claim(NOW), "fake@1", 1000, "ar", timed, NOW))
        etag = db.transcript_etag(self.db.served_transcript(entry_id))
        return {"job_id": None, "entry_id": entry_id, "run_id": self.run, "source_etag": etag}

    def _save(self, job, sentences, now=NOW):
        chunks = [(0, len(sentences) - 1, VECTOR)] if sentences else []
        return self.db.save_index(job, "embed@1", list(enumerate(sentences)), chunks, now)

    def _hits(self, query, limit=10):
        return [(r["entry_id"], r["idx"]) for r in self.db.search_fts(query, limit)]

    def _rows(self, table, entry_id=ENTRY):
        return self.db.conn.execute(f"SELECT count(*) FROM {table} WHERE entry_id = ?", (entry_id,)).fetchone()[0]

    def _index_counts(self):
        return [self._rows(t) for t in ("sentences_fts", "embeddings", "index_entries")]

    def test_fts_finds_folded_arabic(self):
        self.assertTrue(self._save(self._transcribe(ENTRY, SENTENCES), SENTENCES))
        self.assertEqual(self._hits(fold("مدرسه")), [(ENTRY, 0)])
        self.assertEqual(self._hits("المَدْرَسَة"), [(ENTRY, 0)])
        self.assertEqual(self._hits("market"), [(ENTRY, 1)])
        self.assertEqual(self._hits("market مدرسه"), [])  # AND-joined, per sentence

    def test_fts_finds_article_on_words_that_fold_to_al(self):
        sentences = ["شفت الألوان في السوق"]
        self._save(self._transcribe(ENTRY, sentences), sentences)
        for q in ("ألوان", "الوان", "الألوان"):
            with self.subTest(q=q):
                self.assertEqual(self._hits(q), [(ENTRY, 0)])

    def test_fts_hostile_queries_never_raise(self):
        self._save(self._transcribe(ENTRY, SENTENCES), SENTENCES)
        for q in ("", "  ?! ", '"', '"*', "*", "-", "(", "^", "NEAR", "AND OR NOT", "text:market", "a\x00b", "a\ud800b", "w " * 3000):
            with self.subTest(q=q[:20]):
                self.assertEqual(self._hits(q), [])
        self.assertEqual(self._hits('"Market*'), [(ENTRY, 1)])

    def test_fts_is_limited(self):
        for eid in (ENTRY, OTHER):
            self._save(self._transcribe(eid, SENTENCES), SENTENCES)
        self.assertEqual(len(self._hits("market")), 2)
        self.assertEqual(len(self._hits("market", limit=1)), 1)

    def test_fts_rows_are_per_entry_across_index_runs(self):
        job = self._transcribe(ENTRY, SENTENCES)
        self._save(job, SENTENCES)
        other = self.db.create_run("embed", "embed@2", {}, None, NOW, kind="index")
        self._save({**job, "run_id": other}, ["a walk by the river"])  # a re-embed rewrites them
        self.assertEqual(1, self._rows("sentences_fts"))
        self.assertEqual(self._hits("market"), [])
        self.assertEqual(self._hits("river"), [(ENTRY, 0)])
        self.assertEqual(2, self._rows("index_entries"))  # vectors and index rows stay per run

    def test_save_index_replaces_the_runs_rows(self):
        job = self._transcribe(ENTRY, SENTENCES)
        self._save(job, SENTENCES)
        self._save(job, ["a walk by the river"])
        self.assertEqual(self._index_counts(), [1, 1, 1])
        self.assertEqual(self._hits("market"), [])
        self.assertEqual(self._hits("river"), [(ENTRY, 0)])

    def test_fts_skips_hidden(self):
        self._save(self._transcribe(ENTRY, SENTENCES), SENTENCES)
        self.db.drop_derived(ENTRY, NOW)
        self.assertEqual(self._hits("market"), [])

    def test_fts_skips_hidden_rows_still_there(self):
        self._save(self._transcribe(ENTRY, SENTENCES), SENTENCES)
        self.db.conn.execute("UPDATE entries SET hidden = 1")
        self.assertEqual(self._hits("market"), [])

    def test_save_index_stores_nothing_for_a_hidden_entry(self):
        job = self._transcribe(ENTRY, SENTENCES)
        self.db.conn.execute("UPDATE entries SET hidden = 1")
        self.assertFalse(self._save(job, SENTENCES))
        self.assertEqual(self._index_counts(), [0, 0, 0])

    def test_save_index_stores_nothing_for_a_purged_entry(self):
        job = self._transcribe(ENTRY, SENTENCES)
        self.db.purge(ENTRY, NOW, lambda: None)
        self.assertFalse(self._save(job, SENTENCES))
        self.assertEqual(self._index_counts(), [0, 0, 0])

    def test_save_index_stores_nothing_for_a_stale_transcript(self):
        job = self._transcribe(ENTRY, SENTENCES)
        self._transcribe(ENTRY, ["recorded again"], audio="a2")
        self.assertFalse(self._save(job, SENTENCES))
        self.assertEqual(self._index_counts(), [0, 0, 0])

    def _embed_and_save(self, entry_id, sentences, llm):
        chunks = search.chunks(list(enumerate(sentences)), min_chars=0)
        vectors = llm.embed("embed", [text for _, _, text in chunks])
        rows = [(first, last, search.to_blob(v)) for (first, last, _), v in zip(chunks, vectors)]
        self.assertTrue(self.db.save_index(self._transcribe(entry_id, sentences), "embed@1", list(enumerate(sentences)), rows, NOW))

    def _semantic(self, llm, query, limit=10):
        return search.semantic(self.db, llm, "embed", self.run, query, limit)

    def test_semantic_ranks_exact_text_first(self):
        llm = helpers.FakeLlm()
        self._embed_and_save(ENTRY, SENTENCES, llm)
        self._embed_and_save(OTHER, ["a walk by the river"], llm)
        hits = self._semantic(llm, SENTENCES[1])
        self.assertEqual(hits[0][:2], (ENTRY, 1))
        self.assertAlmostEqual(hits[0][2], 1.0, places=5)
        self.assertEqual(len(hits), 3)
        self.assertEqual([h[2] for h in hits], sorted((h[2] for h in hits), reverse=True))
        self.assertEqual(self._semantic(llm, SENTENCES[1], limit=1), hits[:1])
        self.assertEqual(search.semantic(self.db, llm, "embed", "another-run", "river", 10), [])

    def test_semantic_skips_hidden(self):
        llm = helpers.FakeLlm()
        self._embed_and_save(ENTRY, SENTENCES, llm)
        self.db.conn.execute("UPDATE entries SET hidden = 1")
        self.assertEqual(self._semantic(llm, SENTENCES[0]), [])

    def test_semantic_blank_query(self):
        llm = helpers.FakeLlm()
        self._embed_and_save(ENTRY, SENTENCES, llm)
        for q in ("", "  ?! "):
            with self.subTest(q=q):
                self.assertEqual(self._semantic(llm, q), [])

    def test_semantic_rejects_another_dimension(self):
        self._embed_and_save(ENTRY, SENTENCES, helpers.FakeLlm())
        with self.assertRaises(ValueError):  # the query's embedder
            self._semantic(helpers.FakeLlm(dim=768), "river")
        self.db.conn.execute("UPDATE embeddings SET vector = ?", (b"\x00" * 4 * 768,))
        with self.assertRaises(ValueError):  # the stored rows
            self._semantic(helpers.FakeLlm(), "river")

    def test_purged_words_leave_the_fts_segments(self):
        keep, gone = ["a walk by the river"], ["qzxplum jam"]
        self._save(self._transcribe(ENTRY, gone), gone)
        self._save(self._transcribe(OTHER, keep), keep)

        def in_segments(word):
            blocks = self.db.conn.execute("SELECT block FROM sentences_fts_data").fetchall()
            return any(word.encode() in bytes(b[0]) for b in blocks)

        self.assertTrue(in_segments("qzxplum"))
        self.db.purge(ENTRY, NOW, lambda: None)
        self.assertFalse(in_segments("qzxplum"))
        self.db.conn.execute("CREATE VIRTUAL TABLE temp.vocab USING fts5vocab(main, sentences_fts, 'row')")
        terms = {r[0] for r in self.db.conn.execute("SELECT term FROM temp.vocab")}
        self.assertNotIn("qzxplum", terms)
        self.assertIn("river", terms)


if __name__ == "__main__":
    unittest.main()
