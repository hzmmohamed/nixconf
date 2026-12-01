package nixconf.grove

import java.time.LocalDate
import java.util.Locale
import nixconf.grove.ui.GroveFormat
import org.junit.Assert.assertEquals
import org.junit.Test

class WrittenOnTest {
    private val today = LocalDate.of(2026, 12, 1)

    private fun label(w: WrittenOn) = GroveFormat.writtenOn(w, today, Locale.UK)

    @Test
    fun day_span_is_one_day() {
        val w = WrittenOns.day(LocalDate.of(2019, 3, 14))
        assertEquals("2019-03-14", w.from)
        assertEquals("2019-03-14", w.to)
        assertEquals(Precision.day, w.precision)
    }

    @Test
    fun month_span() {
        val w = WrittenOns.month(2019, 2)
        assertEquals("2019-02-01", w.from)
        assertEquals("2019-02-28", w.to)
        assertEquals(Precision.month, w.precision)
    }

    @Test
    fun season_spans() {
        val spring = WrittenOns.season(2019, Season.spring)
        assertEquals("2019-03-01", spring.from)
        assertEquals("2019-05-31", spring.to)
        val winter = WrittenOns.season(2019, Season.winter)
        assertEquals("2019-12-01", winter.from)
        assertEquals("2020-02-29", winter.to)
        assertEquals(LocalDate.of(2020, 2, 29), winter.toDate)
    }

    @Test
    fun year_span() {
        val w = WrittenOns.year(2019)
        assertEquals("2019-01-01", w.from)
        assertEquals("2019-12-31", w.to)
        assertEquals(LocalDate.of(2019, 1, 1), w.fromDate)
    }

    @Test
    fun labels() {
        assertEquals("14 Mar 2019", label(WrittenOns.day(LocalDate.of(2019, 3, 14))))
        assertEquals("Mar 2019", label(WrittenOns.month(2019, 3)))
        assertEquals("Spring 2019", label(WrittenOns.season(2019, Season.spring)))
        assertEquals("2019", label(WrittenOns.year(2019)))
        assertEquals("~Spring 2019", label(WrittenOns.season(2019, Season.spring, guess = true)))
    }

    @Test
    fun winter_label_spans_years() {
        assertEquals("Winter 2019/20", label(WrittenOns.season(2019, Season.winter)))
    }
}
