package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TimingTest {
    @Test
    fun nextMinuteBoundary() {
        assertEquals(60_000L, msToNextMinute(0L))
        assertEquals(1L, msToNextMinute(59_999L))
        assertEquals(30_000L, msToNextMinute(90_000L))
    }

    @Test
    fun longPressDeadlineIsFromTheDown() {
        // Moves don't restart the window: the time left shrinks from the first touch.
        assertEquals(400L, longPressLeft(downAt = 1_000L, now = 1_000L, timeout = 400L))
        assertEquals(50L, longPressLeft(downAt = 1_000L, now = 1_350L, timeout = 400L))
        assertEquals(0L, longPressLeft(downAt = 1_000L, now = 1_500L, timeout = 400L))
    }
}
