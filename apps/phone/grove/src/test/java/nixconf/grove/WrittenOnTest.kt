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

    @Test
    fun season_of_a_date() {
        assertEquals(2019 to Season.spring, WrittenOns.seasonOf(LocalDate.of(2019, 4, 14)))
        assertEquals(2019 to Season.winter, WrittenOns.seasonOf(LocalDate.of(2019, 12, 1)))
        // January and February belong to the winter that began the December before.
        assertEquals(2019 to Season.winter, WrittenOns.seasonOf(LocalDate.of(2020, 2, 29)))
        assertEquals(2019 to Season.autumn, WrittenOns.seasonOf(LocalDate.of(2019, 11, 30)))
    }

    @Test
    fun finer_precision_starts_at_the_first_unit_inside() {
        val year = WrittenOns.year(2019, guess = true)
        assertEquals(WrittenOns.season(2019, Season.spring, guess = true), year.withPrecision(Precision.season))
        assertEquals(WrittenOns.month(2019, 1, guess = true), year.withPrecision(Precision.month))
        assertEquals(WrittenOns.day(LocalDate.of(2019, 3, 1)), WrittenOns.season(2019, Season.spring).withPrecision(Precision.day))
        assertEquals(WrittenOns.month(2019, 12), WrittenOns.season(2019, Season.winter).withPrecision(Precision.month))
    }

    @Test
    fun coarser_precision_is_the_unit_around_it() {
        val day = WrittenOns.day(LocalDate.of(2020, 1, 14))
        assertEquals(WrittenOns.month(2020, 1), day.withPrecision(Precision.month))
        assertEquals(WrittenOns.season(2019, Season.winter), day.withPrecision(Precision.season))
        assertEquals(WrittenOns.year(2020), day.withPrecision(Precision.year))
        assertEquals(WrittenOns.year(2019), WrittenOns.season(2019, Season.winter).withPrecision(Precision.year))
        assertEquals(day, day.withPrecision(Precision.day))
    }

    @Test
    fun day_is_clamped_to_the_month() {
        assertEquals(WrittenOns.day(LocalDate.of(2019, 2, 28)), WrittenOns.dayIn(2019, 2, 31))
        assertEquals(WrittenOns.day(LocalDate.of(2020, 2, 29), guess = true), WrittenOns.dayIn(2020, 2, 30, guess = true))
    }

    @Test
    fun seasons_take_their_names_from_the_caller() {
        val names = mapOf(Season.spring to "Frühling", Season.summer to "Sommer", Season.autumn to "Herbst", Season.winter to "Winter")
        assertEquals("~Frühling 2019", GroveFormat.writtenOn(WrittenOns.season(2019, Season.spring, guess = true), today, Locale.GERMANY) { names.getValue(it) })
    }

    @Test
    fun spans_say_what_a_written_on_covers() {
        assertEquals("Mar – May 2019", GroveFormat.span(WrittenOns.season(2019, Season.spring), Locale.UK))
        assertEquals("Dec 2019 – Feb 2020", GroveFormat.span(WrittenOns.season(2019, Season.winter), Locale.UK))
        assertEquals("Thursday", GroveFormat.span(WrittenOns.day(LocalDate.of(2019, 3, 14)), Locale.UK))
        assertEquals(null, GroveFormat.span(WrittenOns.month(2019, 3), Locale.UK))
        assertEquals(null, GroveFormat.span(WrittenOns.year(2019), Locale.UK))
    }

    @Test
    fun guess_range_covers_the_label_only_for_a_guess() {
        assertEquals(8..19, GroveFormat.guessRange("Written ~Spring 2019", "~Spring 2019", guess = true))
        assertEquals(null, GroveFormat.guessRange("Written Spring 2019", "Spring 2019", guess = false))
        assertEquals(null, GroveFormat.guessRange("Written", "~Spring 2019", guess = true))
    }
}
