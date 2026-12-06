"""What speak-selection says for a selection: markdown and terminal text
turned into plain sentences, then cut into chunks to synthesize one by one.

The first chunk is kept short (first clause, else FIRST_WORDS words) so
speech starts quickly; later chunks are whole sentences, split at MAX_CHARS
so a huge selection still streams.
"""
import re

FIRST_WORDS = 12
MAX_CHARS = 400
CODE_CUE = "Code block."

_FENCE = re.compile(r"^\s*(```|~~~).*?^\s*\1[^\n]*$", re.S | re.M)
_MD_LINK = re.compile(r"!?\[([^\]]*)\]\([^)]*\)")
_URL = re.compile(r"\b(?:https?|ftp)://(?:www\.)?([^/\s:]+)[^\s]*")
_TABLE_RULE = re.compile(r"^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$")
_LIST = re.compile(r"^\s*(?:[-*+•]|\d+[.)])\s+")
_HEADING = re.compile(r"^\s*#{1,6}\s+")
_QUOTE = re.compile(r"^\s*>+\s?")
_EMPH = re.compile(r"[*_`~]+")
_SENT_END = re.compile(r"[.!?:;…]$")
_SENTENCE = re.compile(r"(?<=[.!?…])\s+")
_CLAUSE = re.compile(r"(?<=[,;:—])\s+")


def _line_ends(line: str) -> str:
    return line if _SENT_END.search(line) else line + "."


def clean(text: str) -> str:
    text = _FENCE.sub(f"\n{CODE_CUE}\n", text)
    text = _MD_LINK.sub(r"\1", text)
    text = _URL.sub(r"\1", text)
    blocks: list[str] = []  # each a paragraph-like unit
    para: list[str] = []

    def flush():
        if para:
            blocks.append(" ".join(para))
            para.clear()

    for raw in text.splitlines():
        line = raw.strip()
        if not line or _TABLE_RULE.match(line):
            flush()
            continue
        if line.startswith("|") or line.count("|") >= 2:
            flush()
            cells = [c.strip() for c in line.strip("|").split("|")]
            blocks.append(", ".join(c for c in cells if c))
            continue
        if _HEADING.match(line) or _LIST.match(line) or line == CODE_CUE:
            flush()
            line = _LIST.sub("", _HEADING.sub("", line))
            blocks.append(line)
            continue
        para.append(_QUOTE.sub("", line))
    flush()

    out = []
    for block in blocks:
        block = _EMPH.sub("", block)
        block = re.sub(r"[#|]+", " ", block)
        block = re.sub(r"\s+", " ", block).strip(" -")
        if not re.search(r"\w", block):
            continue
        out.append(block if block == CODE_CUE else _line_ends(block))
    return re.sub(r"\s+", " ", " ".join(out)).strip()


def _split_long(sentence: str) -> list[str]:
    if len(sentence) <= MAX_CHARS:
        return [sentence]
    parts, cur = [], ""
    for word in sentence.split(" "):
        if cur and len(cur) + 1 + len(word) > MAX_CHARS:
            parts.append(cur)
            cur = word
        else:
            cur = f"{cur} {word}" if cur else word
    if cur:
        parts.append(cur)
    return parts


def chunks(text: str) -> list[str]:
    text = clean(text)
    if not text:
        return []
    sentences = [s for s in _SENTENCE.split(text) if s]
    first = sentences[0]
    words = first.split(" ")
    if len(words) > FIRST_WORDS:
        clause = _CLAUSE.split(first, maxsplit=1)
        if len(clause) == 2 and len(clause[0].split(" ")) <= FIRST_WORDS:
            head, rest = clause
        else:
            head, rest = " ".join(words[:FIRST_WORDS]), " ".join(words[FIRST_WORDS:])
        sentences[0:1] = [head, rest]
    out: list[str] = []
    for s in sentences:
        out.extend(_split_long(s))
    return out
