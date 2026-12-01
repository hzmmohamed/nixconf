package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrapUpTest {
    private val entry = Entry(id = "X", recordedAt = 1L, zone = "UTC", kind = Kind.spoken, codec = Codec.opus, durationMs = 3_240)

    @Test
    fun nothing_chosen_writes_nothing() {
        assertFalse(WrapUp().needsWrite(WrapUp()))
    }

    @Test
    fun a_choice_writes_once() {
        val chosen = WrapUp().tapScale(3)
        assertTrue(chosen.needsWrite(WrapUp()))
        assertFalse(chosen.needsWrite(chosen))
    }

    @Test
    fun clearing_a_written_choice_writes_again() {
        val written = WrapUp().tapScale(2)
        assertTrue(WrapUp().needsWrite(written))
    }

    @Test
    fun apply_sets_mood() {
        val wrapped = WrapUp(scale = 4, words = listOf("calm")).applyTo(entry)
        assertEquals(Mood(4, listOf("calm")), wrapped.mood)
        assertEquals(3_240L, wrapped.durationMs)
    }

    @Test
    fun apply_clears_an_unchosen_mood() {
        val wrapped = WrapUp().applyTo(entry.copy(mood = Mood(2)))
        assertNull(wrapped.mood)
    }

    @Test
    fun applyTo_keeps_existing_about() {
        val old = entry.copy(about = About.Day("2026-11-25"))
        assertEquals(About.Day("2026-11-25"), WrapUp(scale = 3).applyTo(old).about)
        assertEquals(About.Day("2026-11-25"), WrapUp().applyTo(old).about)
    }

    @Test
    fun changed_ignores_about() {
        val old = entry.copy(mood = Mood(3), about = About.Range("2026-11-23", "2026-11-29"))
        val initial = wrapUpOf(old)
        assertFalse(initial.needsWrite(wrapUpOf(old.copy(about = About.Day("2026-11-25")))))
    }

    @Test
    fun toggling_words_keeps_the_chip_order() {
        val order = listOf("calm", "tired", "glad")
        val w = WrapUp().toggleWord("glad", order).toggleWord("calm", order)
        assertEquals(listOf("calm", "glad"), w.words)
    }

    @Test
    fun edit_starts_from_the_entry() {
        assertEquals(WrapUp(), wrapUpOf(entry))
        val e = entry.copy(mood = Mood(3, listOf("tired")), about = About.Day("2026-11-28"))
        assertEquals(WrapUp(3, listOf("tired")), wrapUpOf(e))
    }

    @Test
    fun edit_keeps_about_and_sets_the_mood() {
        val review = entry.copy(about = About.Range("2026-11-23", "2026-11-29"))
        val edited = wrapUpOf(review).tapScale(4).applyEdit(review)
        assertEquals(review.about, edited.about)
        assertEquals(Mood(4), edited.mood)
    }

    @Test
    fun an_edited_mood_is_the_users() {
        val guessed = entry.copy(mood = Mood(2, source = "model"))
        val initial = wrapUpOf(guessed)
        assertNull(initial.tapScale(2).applyEdit(guessed).mood)
        assertEquals(Mood(5, source = "user"), initial.tapScale(5).applyEdit(guessed).mood)
    }
}
