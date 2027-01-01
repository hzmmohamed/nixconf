package nixconf.grove

import java.time.LocalDate
import java.time.ZoneId
import nixconf.grove.sync.MoodGuess
import nixconf.grove.ui.moodDays
import nixconf.grove.ui.weekStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeekStripTest {
    private val zone = ZoneId.of("Africa/Cairo")
    private val today = LocalDate.of(2026, 11, 28)

    private fun entryAt(date: LocalDate, scale: Int? = null, hidden: Boolean = false, about: About? = null): Entry {
        // Mid-morning: well inside the local day, not near a boundary.
        val recordedAt = date.atStartOfDay(zone).toInstant().toEpochMilli() + 10 * 3_600_000L
        return Entry(
            id = "id-$date-$scale-$hidden-$about-$recordedAt",
            recordedAt = recordedAt,
            zone = zone.id,
            kind = Kind.spoken,
            codec = Codec.opus,
            mood = scale?.let { Mood(scale = it) },
            hidden = hidden,
            about = about,
        )
    }

    @Test
    fun seven_days_ending_today() {
        val days = weekStrip(emptyList(), today, zone)
        assertEquals(7, days.size)
        assertEquals(today.minusDays(6), days.first().date)
        assertEquals(today, days.last().date)
    }

    @Test
    fun mean_of_taps_rounded_half_up() {
        val entries = listOf(entryAt(today, scale = 3), entryAt(today, scale = 4))
        val days = weekStrip(entries, today, zone)
        assertEquals(4, days.last().scale)
        assertEquals(2, days.last().entries)
    }

    @Test
    fun untapped_day_is_null_but_counted() {
        val entries = listOf(entryAt(today), entryAt(today))
        val days = weekStrip(entries, today, zone)
        assertNull(days.last().scale)
        assertEquals(2, days.last().entries)
    }

    @Test
    fun hidden_excluded() {
        val entries = listOf(entryAt(today, scale = 5, hidden = true))
        val days = weekStrip(entries, today, zone)
        assertNull(days.last().scale)
        assertEquals(0, days.last().entries)
    }

    @Test
    fun about_date_does_not_move_into_strip() {
        // Backfilled: about a long-past day, but recorded today - counts for today's capture,
        // not 2024. No day outside the 7-day window appears for the about date either.
        val entries = listOf(entryAt(today, scale = 2, about = About.Day("2024-01-01")))
        val days = weekStrip(entries, today, zone)
        assertEquals(7, days.size)
        assertEquals(2, days.last().scale)
        assertEquals(1, days.last().entries)
    }

    @Test
    fun model_guesses_not_counted() {
        // Mood.source exists for a future model guess (Entry.kt's own doc); the mean must only
        // ever reflect what the user actually tapped, never pull toward a guess.
        val guessed = entryAt(today, scale = 1).let { it.copy(mood = Mood(scale = 1, source = "model")) }
        val tapped = entryAt(today, scale = 5)
        val days = weekStrip(listOf(guessed, tapped), today, zone)
        assertEquals(5, days.last().scale)
        assertEquals(2, days.last().entries) // still counted as an entry, just not in the mean
    }

    private fun paperEntry(written: LocalDate, id: String): Entry {
        val recordedAt = today.atStartOfDay(zone).toInstant().toEpochMilli() + 10 * 3_600_000L
        return Entry(id = id, recordedAt = recordedAt, zone = zone.id, kind = Kind.paper, codec = Codec.opus, writtenOn = WrittenOns.day(written))
    }

    @Test
    fun paper_counts_on_written_day() {
        val days = weekStrip(listOf(paperEntry(today.minusDays(1), "p")), today, zone)
        assertEquals(1, days.single { it.date == today.minusDays(1) }.entries)
        assertEquals(0, days.single { it.date == today }.entries)
    }

    @Test
    fun digitizing_does_not_fill_today() {
        val entries = (1..3).map { paperEntry(LocalDate.of(2019, 3, it), "p$it") }
        assertEquals(0, weekStrip(entries, today, zone).single { it.date == today }.entries)
    }

    private fun oneDay(entries: List<Entry>, vararg guesses: Pair<Entry, Int>) =
        moodDays(entries, today, today, guesses.associate { (e, scale) -> e.id to MoodGuess(scale) }).single()

    @Test
    fun a_tap_beats_guesses_on_the_same_day() {
        val tapped = entryOn(today, scale = 3)
        val a = entryOn(today, hour = 11)
        val b = entryOn(today, hour = 12)
        val day = oneDay(listOf(tapped, a, b), a to 5, b to 5)
        assertEquals(3, day.scale)
        assertEquals(false, day.guess)
    }

    @Test
    fun a_day_of_guesses_is_dashed() {
        val a = entryOn(today)
        val b = entryOn(today, hour = 11)
        val day = oneDay(listOf(a, b), a to 2, b to 3)
        assertEquals(3, day.scale) // 2.5 rounds up
        assertEquals(true, day.guess)
    }

    @Test
    fun an_entry_with_user_words_adds_no_guess() {
        val worded = entryOn(today, words = listOf("calm"))
        val day = oneDay(listOf(worded), worded to 1)
        assertNull(day.scale)
        assertEquals(false, day.guess)
        assertEquals(1, day.entries)
    }

    @Test
    fun the_week_strip_takes_guesses() {
        val a = entryOn(today.minusDays(6))
        val days = weekStrip(listOf(a), today, zone, mapOf(a.id to MoodGuess(4)))
        assertEquals(4, days.first().scale)
        assertEquals(true, days.first().guess)
    }
}
