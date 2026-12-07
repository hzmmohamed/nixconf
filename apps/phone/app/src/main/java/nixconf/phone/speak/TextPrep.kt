package nixconf.phone.speak

/**
 * What Speak says for a selection: markdown and terminal text turned into
 * plain sentences, then cut into chunks to synthesize one by one. A port of
 * the laptops' modules/nixos/features/speak-selection/textprep.py, rule for
 * rule (TextPrepTest holds its test cases): change both together.
 *
 * The first chunk is kept short (first clause, else [FIRST_WORDS] words) so
 * speech starts quickly; later chunks are whole sentences, split at
 * [MAX_CHARS] so a huge selection still streams.
 */
object TextPrep {
    const val FIRST_WORDS = 12
    const val MAX_CHARS = 400
    const val CODE_CUE = "Code block."

    // Python 3's Unicode \w, spelled out: Android's ICU regex rejects the U flag
    // (UNICODE_CHARACTER_CLASS) and the JVM's plain \w is ASCII-only. Patterns
    // starting with ^ match at the start of the line only, like Python's re.match.
    private const val W = """[\p{L}\p{M}\p{N}_]"""
    private val FENCE = Regex("""(?sm)^\s*(```|~~~).*?^\s*\1[^\n]*$""")
    private val MD_LINK = Regex("""!?\[([^\]]*)\]\([^)]*\)""")
    private val URL = Regex("""(?<!$W)(?:https?|ftp)://(?:www\.)?([^/\s:]+)\S*""")
    private val TABLE_RULE = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$""")
    private val LIST = Regex("""^\s*(?:[-*+•]|\d+[.)])\s+""")
    private val HEADING = Regex("""^\s*#{1,6}\s+""")
    private val QUOTE = Regex("""^\s*>+\s?""")
    private val EMPH = Regex("""[*_`~]+""")
    private val SENT_END = Regex("""[.!?:;…]$""")
    private val SENTENCE = Regex("""(?<=[.!?…])\s+""")
    private val CLAUSE = Regex("""(?<=[,;:—])\s+""")
    private val SPACES = Regex("""\s+""")
    private val HASH_PIPE = Regex("""[#|]+""")
    private val WORD = Regex(W)

    private fun lineEnds(line: String) = if (SENT_END.containsMatchIn(line)) line else "$line."

    fun clean(input: String): String {
        var text = FENCE.replace(input, "\n$CODE_CUE\n")
        text = MD_LINK.replace(text, "$1")
        text = URL.replace(text, "$1")
        val blocks = mutableListOf<String>() // each a paragraph-like unit
        val para = mutableListOf<String>()

        fun flush() {
            if (para.isNotEmpty()) {
                blocks += para.joinToString(" ")
                para.clear()
            }
        }

        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || TABLE_RULE.matches(line)) {
                flush()
                continue
            }
            if (line.startsWith("|") || line.count { it == '|' } >= 2) {
                flush()
                val cells = line.trim('|').split("|").map { it.trim() }
                blocks += cells.filter { it.isNotEmpty() }.joinToString(", ")
                continue
            }
            if (HEADING.containsMatchIn(line) || LIST.containsMatchIn(line) || line == CODE_CUE) {
                flush()
                blocks += LIST.replaceFirst(HEADING.replaceFirst(line, ""), "")
                continue
            }
            para += QUOTE.replaceFirst(line, "")
        }
        flush()

        val out = mutableListOf<String>()
        for (b in blocks) {
            var block = EMPH.replace(b, "")
            block = HASH_PIPE.replace(block, " ")
            block = SPACES.replace(block, " ").trim(' ', '-')
            if (!WORD.containsMatchIn(block)) continue
            out += if (block == CODE_CUE) block else lineEnds(block)
        }
        return SPACES.replace(out.joinToString(" "), " ").trim()
    }

    private fun splitLong(sentence: String): List<String> {
        if (sentence.length <= MAX_CHARS) return listOf(sentence)
        val parts = mutableListOf<String>()
        var cur = ""
        for (word in sentence.split(" ")) {
            if (cur.isNotEmpty() && cur.length + 1 + word.length > MAX_CHARS) {
                parts += cur
                cur = word
            } else {
                cur = if (cur.isNotEmpty()) "$cur $word" else word
            }
        }
        if (cur.isNotEmpty()) parts += cur
        return parts
    }

    fun chunks(input: String): List<String> {
        val text = clean(input)
        if (text.isEmpty()) return emptyList()
        val sentences = text.split(SENTENCE).filter { it.isNotEmpty() }.toMutableList()
        val first = sentences[0]
        val words = first.split(" ")
        if (words.size > FIRST_WORDS) {
            val clause = first.split(CLAUSE, limit = 2)
            val (head, rest) = if (clause.size == 2 && clause[0].split(" ").size <= FIRST_WORDS) {
                clause[0] to clause[1]
            } else {
                words.take(FIRST_WORDS).joinToString(" ") to words.drop(FIRST_WORDS).joinToString(" ")
            }
            sentences.removeAt(0)
            sentences.addAll(0, listOf(head, rest))
        }
        return sentences.flatMap(::splitLong)
    }
}
