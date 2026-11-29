package nixconf.grove

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrapUpTest {
    private val recordedOn = LocalDate.of(2026, 11, 29)
    private val entry = Entry(id = "X", recordedAt = 1L, zone = "UTC", kind = Kind.spoken, codec = Codec.opus, durationMs = 3_240)

    @Test
    fun today_stores_no_about() {
        assertNull(WrapUp().about(recordedOn))
        // Picking the recording's own day in the date picker is the same as Today.
        assertNull(WrapUp(about = AboutChoice.Day(recordedOn)).about(recordedOn))
    }

    @Test
    fun yesterday_and_a_picked_day() {
        assertEquals(About.Day("2026-11-28"), WrapUp(about = AboutChoice.Yesterday).about(recordedOn))
        assertEquals(About.Day("2026-11-03"), WrapUp(about = AboutChoice.Day(LocalDate.of(2026, 11, 3))).about(recordedOn))
    }

    @Test
    fun nothing_chosen_writes_nothing() {
        assertFalse(WrapUp().needsWrite(WrapUp(), recordedOn))
        assertFalse(WrapUp(about = AboutChoice.Day(recordedOn)).needsWrite(WrapUp(), recordedOn))
    }

    @Test
    fun a_choice_writes_once() {
        val chosen = WrapUp().tapScale(3)
        assertTrue(chosen.needsWrite(WrapUp(), recordedOn))
        assertFalse(chosen.needsWrite(chosen, recordedOn))
    }

    @Test
    fun clearing_a_written_choice_writes_again() {
        val written = WrapUp(about = AboutChoice.Yesterday)
        assertTrue(WrapUp().needsWrite(written, recordedOn))
    }

    @Test
    fun apply_sets_mood_and_about() {
        val wrapped = WrapUp(scale = 4, words = listOf("calm"), about = AboutChoice.Yesterday).applyTo(entry, recordedOn)
        assertEquals(Mood(4, listOf("calm")), wrapped.mood)
        assertEquals(About.Day("2026-11-28"), wrapped.about)
        assertEquals(3_240L, wrapped.durationMs)
    }

    @Test
    fun apply_clears_what_was_unchosen() {
        val before = entry.copy(mood = Mood(2), about = About.Day("2026-11-28"))
        val wrapped = WrapUp().applyTo(before, recordedOn)
        assertNull(wrapped.mood)
        assertNull(wrapped.about)
    }
}
