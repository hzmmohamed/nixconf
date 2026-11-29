package nixconf.phone.diary

import nixconf.phone.diary.ui.MoodChoice
import nixconf.phone.diary.ui.toMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoodPickerModelTest {
    @Test
    fun empty_choice_is_no_mood() {
        assertNull(MoodChoice(null, emptySet()).toMood())
    }

    @Test
    fun scale_only() {
        val mood = MoodChoice(4, emptySet()).toMood()
        assertEquals(Mood(scale = 4, words = emptyList()), mood)
    }

    @Test
    fun words_keep_order_of_defaults() {
        val mood = MoodChoice(null, setOf("heavy", "calm")).toMood()
        assertEquals(listOf("calm", "heavy"), mood?.words)
    }
}
