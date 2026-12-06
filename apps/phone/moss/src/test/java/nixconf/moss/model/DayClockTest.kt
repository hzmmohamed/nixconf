package nixconf.moss.model

import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DayClockTest {
    private val egypt = setOf(SUNDAY, MONDAY, TUESDAY, WEDNESDAY, THURSDAY)
    private val s = ClockSchedule(days = egypt)
    // 2026-12-06 is a Sunday.
    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, day, h, m)

    @Test
    fun insideHoursOnAWorkday() = assertTrue(showClock(at(6, 9), s))

    @Test
    fun endIsExclusive() = assertFalse(showClock(at(6, 17), s))

    @Test
    fun weekendHidden() = assertFalse(showClock(at(11, 10), s)) // Friday

    @Test
    fun spansMidnightCountsTheStartDay() {
        val night = ClockSchedule(LocalTime.of(22, 0), LocalTime.of(2, 0), egypt)
        assertTrue(showClock(at(6, 23), night)) // Sunday 23:00
        assertTrue(showClock(at(7, 1), night)) // Monday 01:00, started Sunday
        assertFalse(showClock(at(12, 1), night)) // Saturday 01:00, started Friday
    }

    @Test
    fun egyptWorkweek() {
        assertEquals(egypt, defaultWorkdays(Locale.forLanguageTag("ar-EG")))
        assertEquals(setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY), defaultWorkdays(Locale.forLanguageTag("en-GB")))
        assertFalse(SATURDAY in defaultWorkdays(Locale.forLanguageTag("ar-EG")))
    }
}
