"""Whisper's timed words → sentences (design §5.13; the cut rules are my call).

A sentence ends after a word ending in sentence punctuation (Latin or Arabic),
before a pause of PAUSE_MS or more, or before it would pass MAX_MS. Whisper's
word strings carry their own leading space, so text is their concatenation.
"""

from dataclasses import dataclass, field

PAUSE_MS = 800
MAX_MS = 30_000
# . ! ? … and the Arabic question mark, full stop (Urdu-style) and semicolon.
ENDS = set(".!?…؟۔؛")
CLOSERS = set("\"'”’»)]")


@dataclass
class Word:
    start_ms: int
    end_ms: int
    text: str
    prob: float


@dataclass
class Sentence:
    words: list = field(default_factory=list)

    @property
    def start_ms(self):
        return self.words[0].start_ms

    @property
    def end_ms(self):
        return self.words[-1].end_ms

    @property
    def text(self):
        return "".join(w.text for w in self.words).strip()

    @property
    def confidence(self):
        return sum(w.prob for w in self.words) / len(self.words)


def _ends_sentence(text: str) -> bool:
    t = text.rstrip()
    while t and t[-1] in CLOSERS:
        t = t[:-1]
    return bool(t) and t[-1] in ENDS


def split(words: list, pause_ms: int = PAUSE_MS, max_ms: int = MAX_MS) -> list:
    sentences = []
    current = Sentence()
    for w in words:
        if not w.text.strip():
            continue
        if current.words and (w.start_ms - current.end_ms >= pause_ms or w.end_ms - current.start_ms > max_ms):
            sentences.append(current)
            current = Sentence()
        current.words.append(w)
        if _ends_sentence(w.text):
            sentences.append(current)
            current = Sentence()
    if current.words:
        sentences.append(current)
    return sentences
