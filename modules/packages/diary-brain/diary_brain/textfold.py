"""Text folding for search (design §5.4): stored sentences and queries are folded the same way."""

# Tashkeel (U+064B–U+0652, U+0670) and tatweel go; alef forms, alef maqsura and teh marbuta unify.
_FOLD = str.maketrans("أإآٱىة", "ااااي\u0647", "".join(map(chr, (*range(0x064B, 0x0653), 0x0670, 0x0640))))


def fold(text: str) -> str:
    return text.translate(_FOLD).casefold()


def fts_query(text: str) -> str | None:
    """[text] as an FTS5 MATCH string that is only ever literal words, all required; None if it has none."""
    terms = []
    # NUL ends the string inside FTS5's parser, quoted or not.
    for token in fold(text).replace("\0", " ").split():
        while token and not token[0].isalnum():
            token = token[1:]
        while token and not token[-1].isalnum():
            token = token[:-1]
        if token:
            terms.append(_term(token))
    return " AND ".join(terms) or None


def _term(token: str) -> str:
    phrase = '"' + token.replace('"', '""') + '"'
    # The Arabic article is written onto its word: a bare word also finds it with "ال".
    if "\u0621" <= token[0] <= "\u064a" and not token.startswith("ال"):
        return f'({phrase} OR "ال{phrase[1:]})'
    return phrase
