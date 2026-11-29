package nixconf.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MoodStepsTest {
    @Test
    fun scale_bars_step_by_four_and_a_half() {
        assertEquals(listOf(4f, 8.5f, 13f, 17.5f, 22f), MoodSteps.range.map(MoodSteps::scaleBarDp))
    }

    @Test
    fun entry_row_marks_are_twenty_tall() {
        assertEquals(listOf(4, 8, 12, 16, 20), MoodSteps.range.map { MoodSteps.markBarDp(it, 20) })
    }

    @Test
    fun week_strip_marks_are_twenty_four_tall() {
        assertEquals(listOf(4, 9, 14, 19, 24), MoodSteps.range.map { MoodSteps.markBarDp(it, 24) })
    }

    @Test
    fun every_step_is_taller_than_the_last() {
        for (max in listOf(16, 20, 24)) {
            val heights = MoodSteps.range.map { MoodSteps.markBarDp(it, max) }
            assertEquals(heights.sorted().distinct(), heights)
        }
    }

    @Test
    fun outside_the_scale_is_an_error() {
        assertThrows(IllegalArgumentException::class.java) { MoodSteps.scaleBarDp(0) }
        assertThrows(IllegalArgumentException::class.java) { MoodSteps.markBarDp(6, 20) }
        assertThrows(IllegalArgumentException::class.java) { MoodSteps.markBarDp(3, 2) }
    }
}
