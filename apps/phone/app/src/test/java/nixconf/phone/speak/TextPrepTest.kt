package nixconf.phone.speak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The cases of modules/nixos/features/speak-selection/tests/test_textprep.py,
// one for one: the laptops and the phone say the same thing for a selection.
class TextPrepTest {
    // --- clean ---

    @Test fun markdownMarkersDropped() =
        assertEquals("Result. Done. Use just check.", TextPrep.clean("## Result\n\n**Done.** Use `just check`."))

    @Test fun listItemsBecomeSentences() =
        assertEquals("first item. second item.", TextPrep.clean("- first item\n- second item"))

    @Test fun fencedCodeBecomesCue() =
        assertEquals("Run this: Code block. Then wait.", TextPrep.clean("Run this:\n```bash\nnix build .#x\n```\nThen wait."))

    @Test fun onlyCodeIsTheCue() = assertEquals("Code block.", TextPrep.clean("```\nfoo()\n```"))

    @Test fun urlBecomesDomain() =
        assertEquals("See github.com for it.", TextPrep.clean("See https://github.com/k2-fsa/sherpa-onnx/releases for it."))

    @Test fun markdownLinkKeepsLabel() =
        assertEquals("Read the design first.", TextPrep.clean("Read [the design](docs/plans/x.md) first."))

    @Test fun hardWrappedLinesJoined() =
        assertEquals("one line that wraps here. New paragraph.", TextPrep.clean("one line that\nwraps here.\n\nNew paragraph"))

    @Test fun tablePipesDropped() =
        assertEquals("Host, Role. hazel, laptop.", TextPrep.clean("| Host | Role |\n|---|---|\n| hazel | laptop |"))

    @Test fun onlySymbolsIsEmpty() = assertEquals("", TextPrep.clean("*** --- ###"))

    // --- chunks ---

    @Test fun empty() = assertEquals(emptyList<String>(), TextPrep.chunks("   \n "))

    @Test fun sentences() = assertEquals(listOf("One.", "Two?", "Three!"), TextPrep.chunks("One. Two? Three!"))

    @Test fun longFirstSentenceCutAtClause() {
        val text = "The build failed on butternut, because the CUDA kernel module " +
            "did not match the running kernel after the update. Then it passed."
        val out = TextPrep.chunks(text)
        assertEquals("The build failed on butternut,", out[0])
        assertEquals(text, out.joinToString(" "))
    }

    @Test fun longFirstSentenceWithoutClauseCutAtWords() {
        val text = List(30) { "word" }.joinToString(" ") + "."
        val out = TextPrep.chunks(text)
        assertEquals(12, out[0].split(" ").size)
        assertEquals(text, out.joinToString(" "))
    }

    @Test fun noChunkOverLimit() {
        val text = "alpha beta gamma delta ".repeat(200).trim()
        val out = TextPrep.chunks(text)
        assertTrue(out.all { it.length <= 400 })
        assertEquals("$text.", out.joinToString(" "))
    }

    @Test fun cleansFirst() = assertEquals(listOf("Hi there."), TextPrep.chunks("**Hi** there."))

    // --- Android ---

    // Android compiles regexes with ICU, which rejects the U flag (Pattern.UNICODE_CHARACTER_CLASS)
    // that the JVM accepts: Speak's process died on its first selection.
    @Test fun patternsCompileOnAndroid() {
        val patterns = TextPrep::class.java.declaredFields
            .filter { it.type == Regex::class.java }
            .map { f -> f.isAccessible = true; (f.get(TextPrep) as Regex).toPattern() }
        assertTrue(patterns.size >= 10)
        for (p in patterns) {
            assertTrue(p.pattern(), !Regex("""\(\?[a-zA-Z]*U""").containsMatchIn(p.pattern()))
            assertEquals(p.pattern(), 0, p.flags() and java.util.regex.Pattern.UNICODE_CHARACTER_CLASS)
        }
    }

    // A line of non-ASCII letters is words (Python's Unicode \w), not punctuation to drop.
    @Test fun nonAsciiLineKept() = assertEquals("Привет.", TextPrep.clean("Привет"))

    // --- ramp (phone only) ---

    private fun words(n: Int, from: Int = 0) = (from until from + n).joinToString(" ") { "w$it" }

    @Test fun rampStartsShortAndGrows() {
        val out = TextPrep.ramp(listOf(words(40) + "."))
        assertEquals(listOf(6, 9, 14, 11), out.map { it.split(" ").size })
        assertEquals(words(40) + ".", out.joinToString(" "))
    }

    @Test fun rampCutsAfterAClause() =
        assertEquals(listOf("w0 w1 w2 w3,", "w4 w5 w6 w7."), TextPrep.ramp(listOf("w0 w1 w2 w3, w4 w5 w6 w7.")))

    @Test fun rampIgnoresAnEarlyClause() =
        assertEquals("w0, w1 w2 w3 w4 w5", TextPrep.ramp(listOf("w0, w1 w2 w3 w4 w5 w6 w7."))[0])

    @Test fun rampLimitFollowsTheChunkBefore() {
        // After a 2-word sentence the next may have only the first chunk's 6 words.
        val out = TextPrep.ramp(listOf("Hi there.", words(10) + "."))
        assertEquals(listOf(2, 6, 4), out.map { it.split(" ").size })
    }

    @Test fun rampKeepsShortChunks() = assertEquals(listOf("One.", "Two."), TextPrep.ramp(listOf("One.", "Two.")))
}
