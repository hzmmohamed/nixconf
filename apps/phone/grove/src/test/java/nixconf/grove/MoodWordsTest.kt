package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoodWordsTest {
    @Test
    fun nothing_stored_is_the_defaults() {
        assertEquals(listOf("calm", "heavy", "restless", "light", "tired", "grateful"), MoodWordList.decode(null))
        assertEquals(DEFAULT_MOOD_WORDS, MoodWordList.decode("not json"))
    }

    @Test
    fun stored_list_round_trips() {
        val words = listOf("calm", "مبسوط", "a bit off")
        assertEquals(words, MoodWordList.decode(MoodWordList.encode(words)))
        // An empty list is a choice too, not "use the defaults".
        assertEquals(emptyList<String>(), MoodWordList.decode(MoodWordList.encode(emptyList())))
    }

    @Test
    fun add_cleans_and_skips_repeats() {
        val words = listOf("calm")
        assertEquals(listOf("calm", "a bit off"), MoodWordList.add(words, "  a   bit\toff "))
        assertEquals(words, MoodWordList.add(words, " calm "))
        assertEquals(words, MoodWordList.add(words, "   "))
        assertNull(MoodWordList.clean(""))
        assertEquals(MOOD_WORD_MAX_CHARS, MoodWordList.clean("x".repeat(40))!!.length)
    }

    @Test
    fun move_and_remove() {
        val words = listOf("a", "b", "c")
        assertEquals(listOf("c", "a", "b"), MoodWordList.move(words, 2, 0))
        assertEquals(listOf("b", "c", "a"), MoodWordList.move(words, 0, 9))
        assertEquals(words, MoodWordList.move(words, 5, 0))
        assertEquals(listOf("a", "c"), MoodWordList.remove(words, "b"))
    }

    @Test
    fun an_entry_keeps_words_removed_from_the_list() {
        assertEquals(listOf("calm", "heavy", "gone"), MoodWordList.offered(listOf("calm", "heavy"), listOf("heavy", "gone")))
    }
}
