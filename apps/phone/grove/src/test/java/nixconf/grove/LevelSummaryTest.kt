package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelSummaryTest {
    @Test
    fun one_bucket_per_100_ms_keeps_the_loudest() {
        val s = LevelSummary()
        s.add(0.2f, 800)
        s.add(0.6f, 800) // same bucket
        s.add(0.1f, 1600) // next one
        assertEquals(listOf(60, 10), s.bars())
    }

    @Test
    fun a_long_write_fills_several_buckets() {
        val s = LevelSummary()
        s.add(0.5f, 1600 * 3 + 10)
        assertEquals(listOf(50, 50, 50, 50), s.bars())
    }

    @Test
    fun an_hour_stays_within_the_cap_and_keeps_its_shape() {
        val s = LevelSummary()
        // An hour at 16 kHz in 640-sample reads: loud in the first half, quiet after.
        val reads = 3600 * 16000 / 640
        for (i in 0 until reads) s.add(if (i < reads / 2) 0.8f else 0.1f, 640)
        val bars = s.bars()
        assertEquals(LevelSummary.ENTRY_BARS, bars.size)
        assertTrue(bars.take(47).all { it == 80 })
        assertTrue(bars.drop(49).all { it == 10 })
    }

    @Test
    fun merging_keeps_time_even() {
        // A tone that is loud only in the last tenth must stay in the last tenth after many merges.
        val s = LevelSummary()
        val reads = 20_000
        for (i in 0 until reads) s.add(if (i >= reads * 9 / 10) 1f else 0f, 1600)
        val bars = s.bars(10)
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 100), bars)
    }

    @Test
    fun fit_takes_the_loudest_of_each_span() {
        assertEquals(listOf(0.5f, 0.9f), LevelSummary.fit(listOf(0.1f, 0.5f, 0.9f, 0.2f), 2))
        assertEquals(listOf(0.1f, 0.2f), LevelSummary.fit(listOf(0.1f, 0.2f), 5))
        assertEquals(emptyList<Float>(), LevelSummary.fit(listOf(0.1f), 0))
    }

    @Test
    fun rms_of_silence_and_full_scale() {
        assertEquals(0f, LevelSummary.rms(ShortArray(100), 100))
        assertEquals(1f, LevelSummary.rms(ShortArray(100) { Short.MAX_VALUE }, 100))
        assertEquals(0f, LevelSummary.rms(ShortArray(0), 0))
    }
}
