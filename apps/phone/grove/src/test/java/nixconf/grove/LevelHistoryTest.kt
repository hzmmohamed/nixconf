package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Test

class LevelHistoryTest {
    @Test
    fun window_rolls_and_keeps_its_length() {
        var h = LevelHistory.empty
        for (i in 1..50) h = LevelHistory.push(h, i / 100f)
        assertEquals(LevelHistory.BARS, h.size)
        assertEquals(0.5f, h.last())
        assertEquals(0.07f, h.first()) // 50 - 44 + 1
    }

    @Test
    fun levels_are_clamped() {
        val h = LevelHistory.push(LevelHistory.push(LevelHistory.empty, 3f), -1f)
        assertEquals(listOf(1f, 0f), h.takeLast(2))
    }
}
