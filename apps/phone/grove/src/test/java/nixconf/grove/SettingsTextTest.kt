package nixconf.grove

import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale
import nixconf.grove.ui.DragReorder
import nixconf.grove.ui.SettingsText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTextTest {
    @Test
    fun fingerprint_groups_in_fours_four_to_a_line() {
        assertEquals(listOf("3ea1 f82c fd5a 0745"), SettingsText.fingerprintLines("3ea1 f82c fd5a 0745"))
        // The script's ungrouped, any-case output reads the same.
        assertEquals(listOf("3ea1 f82c fd5a 0745"), SettingsText.fingerprintLines("3EA1F82CFD5A0745"))
        assertEquals(
            listOf("3f2a 91c0 7b4e d218", "5a0c 66f1 e93b c91d"),
            SettingsText.fingerprintLines("3F2A91C07B4ED2185A0C66F1E93BC91D"),
        )
        assertEquals(listOf("3ea1 f82c", "fd5a 0745"), SettingsText.fingerprintLines("3ea1f82cfd5a0745", perLine = 2))
    }

    @Test
    fun fingerprint_short_is_first_and_last_group() {
        assertEquals("3ea1 … 0745", SettingsText.fingerprintShort("3ea1 f82c fd5a 0745"))
        assertEquals("ab12 cd34", SettingsText.fingerprintShort("ab12cd34"))
    }

    @Test
    fun weekly_line_is_day_and_time() {
        assertEquals("Sunday · 19:00", SettingsText.weekly(DayOfWeek.SUNDAY, LocalTime.of(19, 0), true, Locale.UK))
        // The 12-hour suffix ("pm", "PM", a narrow space) is the JDK's locale data; the digits are ours.
        assertTrue(SettingsText.weekly(DayOfWeek.SUNDAY, LocalTime.of(19, 0), false, Locale.UK).startsWith("Sunday · 7:00"))
    }

    @Test
    fun mood_words_preview_counts_the_rest() {
        assertEquals("calm, heavy, restless, light, +2", SettingsText.moodWordsPreview(DEFAULT_MOOD_WORDS))
        assertEquals("calm, heavy", SettingsText.moodWordsPreview(listOf("calm", "heavy")))
        assertEquals("a, b, c, d", SettingsText.moodWordsPreview(listOf("a", "b", "c", "d")))
        assertNull(SettingsText.moodWordsPreview(emptyList()))
    }

    @Test
    fun week_order_follows_the_locale() {
        assertEquals(DayOfWeek.MONDAY, SettingsText.weekOrder(Locale.UK).first())
        assertEquals(DayOfWeek.SUNDAY, SettingsText.weekOrder(Locale.US).first())
        assertEquals(7, SettingsText.weekOrder(Locale.UK).toSet().size)
    }

    @Test
    fun drag_swaps_past_half_a_neighbour() {
        // Not far enough: stays.
        assertEquals(DragReorder.Step(2, 20f), DragReorder.step(2, 20f, 52f, 52f))
        // Past half the row below: one down, offset now relative to the new place.
        assertEquals(DragReorder.Step(3, -22f), DragReorder.step(2, 30f, 52f, 52f))
        // Past half the row above: one up.
        assertEquals(DragReorder.Step(1, 22f), DragReorder.step(2, -30f, 52f, 52f))
        // At the ends there's nothing to swap with.
        assertEquals(DragReorder.Step(0, -200f), DragReorder.step(0, -200f, null, 52f))
        assertEquals(DragReorder.Step(5, 200f), DragReorder.step(5, 200f, 52f, null))
    }
}
