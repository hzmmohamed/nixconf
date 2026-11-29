package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// The mood half of the wrap-up (WrapUp): scale and words, both optional.
class MoodPickerModelTest {
    @Test
    fun empty_choice_is_no_mood() {
        assertNull(WrapUp().mood())
    }

    @Test
    fun scale_only() {
        assertEquals(Mood(scale = 4, words = emptyList()), WrapUp().tapScale(4).mood())
    }

    @Test
    fun tapping_the_chosen_step_clears_it() {
        assertNull(WrapUp().tapScale(4).tapScale(4).mood())
        assertEquals(2, WrapUp().tapScale(4).tapScale(2).scale)
    }

    @Test
    fun words_keep_the_order_of_the_list() {
        val order = listOf("calm", "heavy", "restless", "مبسوط")
        val picked = WrapUp().toggleWord("مبسوط", order).toggleWord("heavy", order).toggleWord("calm", order)
        assertEquals(listOf("calm", "heavy", "مبسوط"), picked.mood()?.words)
    }

    @Test
    fun a_word_off_again_is_gone() {
        val order = DEFAULT_MOOD_WORDS
        assertNull(WrapUp().toggleWord("tired", order).toggleWord("tired", order).mood())
    }

    @Test
    fun words_not_in_the_list_go_last() {
        val picked = WrapUp(words = listOf("old")).toggleWord("calm", DEFAULT_MOOD_WORDS)
        assertEquals(listOf("calm", "old"), picked.words)
    }
}
