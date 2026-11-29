package nixconf.grove

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import nixconf.grove.ui.GroveFormat
import nixconf.grove.ui.StripDay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroveFormatTest {
    private val today = LocalDate.of(2026, 11, 29) // a Sunday
    private val en = Locale.UK
    private val ar = Locale.forLanguageTag("ar-EG")

    private fun header(date: LocalDate, locale: Locale = en) = GroveFormat.dayHeader(date, today, locale, "Today", "Yesterday")

    @Test
    fun today_and_yesterday_are_words() {
        assertEquals("Today", header(today))
        assertEquals("Yesterday", header(today.minusDays(1)))
    }

    @Test
    fun this_year_has_weekday_and_no_year() {
        assertEquals("Thu 26 Nov", header(LocalDate.of(2026, 11, 26)))
        assertEquals("Fri 2 Jan", header(LocalDate.of(2026, 1, 2)))
    }

    @Test
    fun another_year_has_the_year_and_no_weekday() {
        assertEquals("12 Mar 2025", header(LocalDate.of(2025, 3, 12)))
        assertEquals("31 Dec 2025", header(LocalDate.of(2025, 12, 31)))
    }

    @Test
    fun long_date_names_the_weekday() {
        assertEquals("Thursday 26 Nov", GroveFormat.longDate(LocalDate.of(2026, 11, 26), today, en))
        assertEquals("Wednesday 12 Mar 2025", GroveFormat.longDate(LocalDate.of(2025, 3, 12), today, en))
    }

    @Test
    fun arabic_names_keep_latin_digits() {
        val h = header(LocalDate.of(2026, 11, 26), ar)
        assertTrue(h, h.contains("26"))
        assertTrue(h, h.none { it in '٠'..'٩' })
        val t = GroveFormat.time(LocalTime.of(21, 12), true, ar)
        assertEquals("21:12", t)
    }

    @Test
    fun times_follow_the_clock_setting() {
        assertEquals("21:12", GroveFormat.time(LocalTime.of(21, 12), true, Locale.US))
        assertEquals("09:05", GroveFormat.time(LocalTime.of(9, 5), true, Locale.US))
        assertEquals("9:12 PM", GroveFormat.time(LocalTime.of(21, 12), false, Locale.US).replace(' ', ' '))
    }

    @Test
    fun durations_are_minutes_and_seconds_then_hours() {
        assertEquals("0:00", GroveFormat.duration(0))
        assertEquals("0:07", GroveFormat.duration(7_999))
        assertEquals("3:24", GroveFormat.duration(204_000))
        assertEquals("59:59", GroveFormat.duration(3_599_000))
        assertEquals("1:02:05", GroveFormat.duration(3_725_000))
        assertEquals("0:00", GroveFormat.duration(-5_000))
    }

    @Test
    fun durations_ignore_the_default_locale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(ar)
            assertEquals("3:24", GroveFormat.duration(204_000))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun weekday_names_and_initials() {
        assertEquals("Thursday", GroveFormat.weekdayName(DayOfWeek.THURSDAY, en))
        assertEquals("T", GroveFormat.weekdayInitial(DayOfWeek.THURSDAY, en))
    }

    private fun describe(day: StripDay) = GroveFormat.dayDescription(
        day,
        en,
        entries = { if (it == 1) "1 entry" else "$it entries" },
        noEntries = "no entries",
        mood = { "mood $it of 5" },
        noMood = "no mood",
    )

    @Test
    fun day_descriptions() {
        val thu = LocalDate.of(2026, 11, 26)
        assertEquals("Thursday, 2 entries, mood 3 of 5", describe(StripDay(thu, 3, 2)))
        assertEquals("Thursday, 1 entry, no mood", describe(StripDay(thu, null, 1)))
        assertEquals("Thursday, no entries", describe(StripDay(thu, null, 0)))
    }
}
