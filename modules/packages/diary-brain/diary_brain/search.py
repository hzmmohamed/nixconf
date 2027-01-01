"""Semantic search over a run's sentence embeddings (brute-force cosine in numpy), the
chunking that produces them, and reciprocal-rank fusion with the full-text hits."""

import numpy as np

from .textfold import fts_query

DIM = 1024  # qwen3-embedding:0.6b
RRF_K = 60


def chunks(sentences: list[tuple[int, str]], min_chars: int = 40, max_chars: int = 1500) -> list[tuple[int, int, str]]:
    """(first_idx, last_idx, text) to embed. Consecutive sentences shorter than [min_chars]
    are joined, up to [max_chars]; a sentence is never split."""
    out = []
    joinable = False  # the last chunk is made of short sentences
    for idx, text in sentences:
        short = len(text) < min_chars
        if short and joinable and len(out[-1][2]) + 1 + len(text) <= max_chars:
            first, _, head = out[-1]
            out[-1] = (first, idx, f"{head} {text}")
        else:
            out.append((idx, idx, text))
            joinable = short
    return out


def to_blob(vec, dim: int = DIM) -> bytes:
    """A vector as stored: little-endian float32. ValueError unless it has [dim] numbers, so
    another embedder's vectors are never mixed in."""
    array = np.asarray(vec, dtype="<f4")
    if array.shape != (dim,):
        raise ValueError(f"embedding is not {dim}-dimensional")
    return array.tobytes()


def from_blobs(blobs, dim: int = DIM) -> np.ndarray:
    """A float32 matrix of [blobs], one unit-length row each (a zero vector stays zero)."""
    if any(len(blob) != dim * 4 for blob in blobs):
        raise ValueError(f"embedding is not {dim}-dimensional")
    matrix = np.frombuffer(b"".join(blobs), dtype="<f4").reshape(len(blobs), dim).astype(np.float32)
    norms = np.linalg.norm(matrix, axis=1, keepdims=True)
    return matrix / np.where(norms, norms, 1)


def semantic(
    db, llm, model: str, run_id: str, query: str, limit: int, dim: int = DIM, timeout_s: float | None = None,
    entry_ids: list[str] | None = None,
) -> list[tuple[str, int, float]]:
    """(entry_id, first_idx, cosine) of the run's chunks nearest to [query], best first, of [entry_ids]
    only if given. [model] must be the embedder that made the run's vectors; [timeout_s] bounds its answer."""
    if fts_query(query) is None:  # blank or only punctuation, as for full-text search
        return []
    rows = db.embedding_rows(run_id, entry_ids)
    if not rows:
        return []
    matrix = from_blobs([row["vector"] for row in rows], dim)
    q = from_blobs([to_blob(llm.embed(model, [query], timeout_s=timeout_s)[0], dim)], dim)[0]
    scores = matrix @ q
    best = np.argsort(-scores, kind="stable")[:limit]
    return [(rows[i]["entry_id"], rows[i]["first_idx"], float(scores[i])) for i in best]


def rrf_scores(lists: list[list], k: int = RRF_K) -> dict:
    """Reciprocal-rank fusion: every key of [lists] once, with the sum of 1/(k + rank)."""
    scores = {}
    for ranked in lists:
        for rank, key in enumerate(ranked, 1):
            scores[key] = scores.get(key, 0) + 1 / (k + rank)
    return scores


def rrf(lists: list[list], k: int = RRF_K) -> list:
    """The keys of rrf_scores, best first."""
    scores = rrf_scores(lists, k)
    return sorted(scores, key=scores.get, reverse=True)
