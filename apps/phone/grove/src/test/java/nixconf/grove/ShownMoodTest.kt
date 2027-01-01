package nixconf.grove

import java.time.LocalDate
import nixconf.grove.sync.MoodGuess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShownMoodTest {
    private val d = LocalDate.of(2026, 12, 22)

    @Test
    fun the_users_mood_wins() = assertEquals(ShownMood(4, emptyList(), false), shownMood(entryOn(d, scale = 4), MoodGuess(2)))

    @Test
    fun words_only_is_still_the_users() = assertEquals(false, shownMood(entryOn(d, words = listOf("calm")), MoodGuess(2))!!.guess)

    @Test
    fun a_guess_fills_an_untapped_entry() =
        assertEquals(ShownMood(2, listOf("tired"), true), shownMood(entryOn(d), MoodGuess(2, listOf("tired"))))

    @Test
    fun nothing_is_null() = assertNull(shownMood(entryOn(d), null))

    @Test
    fun an_empty_guess_is_null() = assertNull(shownMood(entryOn(d), MoodGuess()))

    @Test
    fun a_stored_mood_that_is_not_the_users_gives_way_to_the_guess() {
        val entry = entryOn(d).copy(mood = Mood(scale = 5, source = "model"))
        assertEquals(ShownMood(2, emptyList(), true), shownMood(entry, MoodGuess(2)))
        assertNull(shownMood(entry, null))
    }
}
