package nixconf.grove

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import nixconf.grove.ui.GroveFormat
import nixconf.grove.ui.excerptOf
import nixconf.grove.ui.JournalGroup
import nixconf.grove.ui.journalGroups
import nixconf.grove.ui.guessedOnly
import nixconf.grove.ui.key
import nixconf.grove.ui.paperLead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalDaysTest {
    private val zone = ZoneId.of("Africa/Cairo")
    private val today = LocalDate.of(2026, 11, 29)

    private fun at(day: Int, hour: Int, minute: Int = 0, hidden: Boolean = false, about: About? = null, zoneId: ZoneId = zone): Entry {
        val recordedAt = LocalDateTime.of(2026, 11, day, hour, minute).atZone(zoneId).toInstant().toEpochMilli()
        return Entry(id = "$day-$hour-$minute", recordedAt = recordedAt, zone = zoneId.id, kind = Kind.spoken, codec = Codec.opus, hidden = hidden, about = about)
    }

    @Test
    fun groups_by_recorded_day_newest_first() {
        val days = journalGroups(listOf(at(28, 13, 30), at(29, 8, 5), at(26, 9, 48), at(29, 21, 12), at(28, 23, 2)), today).map { it as JournalGroup.Day }
        assertEquals(listOf(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 26)), days.map { it.date })
        assertEquals(listOf("29-21-12", "29-8-5"), days[0].entries.map { it.id })
        assertEquals(listOf("28-23-2", "28-13-30"), days[1].entries.map { it.id })
    }

    @Test
    fun about_doesnt_move_an_entry_and_hidden_ones_are_left_out() {
        val days = journalGroups(listOf(at(26, 20, 15, about = About.Day("2026-11-25")), at(27, 22, 40, hidden = true)), today).map { it as JournalGroup.Day }
        assertEquals(listOf(LocalDate.of(2026, 11, 26)), days.map { it.date })
    }

    @Test
    fun the_day_is_the_one_where_it_was_recorded() {
        // 23:30 in Cairo is already the next day in Tokyo: each entry keeps its own zone's day.
        val tokyo = ZoneId.of("Asia/Tokyo")
        val days = journalGroups(listOf(at(28, 23, 30), at(28, 23, 30, zoneId = tokyo)), today).map { it as JournalGroup.Day }
        assertEquals(listOf(LocalDate.of(2026, 11, 28)), days.map { it.date })
    }

    private fun paper(id: String, writtenOn: WrittenOn?, recordedDay: Int = 29): Entry {
        val recordedAt = LocalDateTime.of(2026, 11, recordedDay, 10, 0).atZone(zone).toInstant().toEpochMilli()
        return Entry(id = id, recordedAt = recordedAt, zone = zone.id, kind = Kind.paper, codec = Codec.opus, writtenOn = writtenOn)
    }

    @Test
    fun paper_entry_sits_on_written_day() {
        val groups = journalGroups(listOf(paper("p", WrittenOns.day(LocalDate.of(2019, 3, 14)))), today)
        val day = groups.filterIsInstance<JournalGroup.Day>().single { it.date == LocalDate.of(2019, 3, 14) }
        assertEquals(listOf("p"), day.entries.map { it.id })
        assertEquals(emptyList<Entry>(), groups.filterIsInstance<JournalGroup.Day>().filter { it.date == today }.flatMap { it.entries })
    }

    @Test
    fun period_group_sorts_at_period_end() {
        val spring = WrittenOns.season(2019, Season.spring)
        val groups = journalGroups(
            listOf(
                paper("d1", WrittenOns.day(LocalDate.of(2019, 6, 2))),
                paper("per", spring),
                paper("d2", WrittenOns.day(LocalDate.of(2019, 5, 30))),
            ),
            today,
        )
        val tail = groups.filter { it !is JournalGroup.Day || it.date.year == 2019 }
        assertEquals(listOf(LocalDate.of(2019, 6, 2)), (tail[0] as JournalGroup.Day).let { listOf(it.date) })
        assertEquals(spring, (tail[1] as JournalGroup.Period).writtenOn)
        assertEquals(LocalDate.of(2019, 5, 30), (tail[2] as JournalGroup.Day).date)
    }

    @Test
    fun period_comes_before_a_day_on_its_end_date() {
        val groups = journalGroups(listOf(paper("d", WrittenOns.day(LocalDate.of(2019, 5, 31))), paper("per", WrittenOns.season(2019, Season.spring))), today)
        val tail = groups.filter { it !is JournalGroup.Day || it.date.year == 2019 }
        assertEquals(listOf(true, true), listOf(tail[0] is JournalGroup.Period, tail[1] is JournalGroup.Day))
    }

    @Test
    fun undated_paper_goes_to_needs_a_date() {
        val groups = journalGroups(listOf(paper("u", null), at(29, 8)), today)
        val first = groups.first() as JournalGroup.NeedsDate
        assertEquals(listOf("u"), first.entries.map { it.id })
        assertEquals(today, (groups[1] as JournalGroup.Day).date)
    }

    @Test
    fun read_in_today_row() {
        val old1 = paper("a", WrittenOns.day(LocalDate.of(2019, 3, 14)))
        val old2 = paper("b", WrittenOns.year(2018))
        val fresh = paper("c", WrittenOns.day(today))
        val groups = journalGroups(listOf(old1, old2, fresh), today)
        val day = groups.filterIsInstance<JournalGroup.Day>().single { it.date == today }
        assertEquals(setOf("a", "b"), day.readInToday.map { it.id }.toSet())
        assertEquals(listOf("c"), day.entries.map { it.id })
    }

    @Test
    fun paper_without_written_on_sorts_by_recorded_time() {
        val e = paper("u", null)
        assertEquals("${e.recordedOn()}|${e.recordedAt.toString().padStart(19, '0')}", e.sortKey())
    }

    @Test
    fun guessed_period_is_its_own_group_with_a_unique_key() {
        val known = WrittenOns.season(2019, Season.spring)
        val guessed = WrittenOns.season(2019, Season.spring, guess = true)
        val year = WrittenOns.year(2019)
        val groups = journalGroups(listOf(paper("g", guessed), paper("k", known), paper("y", WrittenOns.month(2019, 5))), today)
            .filter { it !is JournalGroup.Day || it.date.year == 2019 }
        val periods = groups.filterIsInstance<JournalGroup.Period>()
        // Same end date (31 May): shorter span first, then known before guessed.
        assertEquals(listOf(WrittenOns.month(2019, 5), known, guessed), periods.map { it.writtenOn })
        assertEquals(groups.size, groups.map { it.key() }.toSet().size)
        assertEquals(false, year.guess)
    }

    @Test
    fun excerpt_is_the_first_line_with_text() {
        assertEquals("Finally fixed the bike chain.", excerptOf("\n  Finally fixed the bike chain.  \nTook three tries."))
        assertEquals("قهوة الصبح على البلكونة.", excerptOf("قهوة الصبح على البلكونة."))
        assertNull(excerptOf(" \n "))
        assertNull(excerptOf(null))
    }

    @Test
    fun about_label() {
        val recorded = LocalDate.of(2026, 11, 26)
        val en = Locale.UK
        assertNull(GroveFormat.about(null, recorded, today, en))
        assertNull(GroveFormat.about(About.Day("2026-11-26"), recorded, today, en))
        assertEquals("Wed 25 Nov", GroveFormat.about(About.Day("2026-11-25"), recorded, today, en))
        assertEquals("12 Mar 2025", GroveFormat.about(About.Day("2025-03-12"), recorded, today, en))
        assertEquals("Mon 23 Nov – Sun 29 Nov", GroveFormat.about(About.Range("2026-11-23", "2026-11-29"), recorded, today, en))
    }

    @Test
    fun a_guessed_day_leads_its_row_and_a_known_one_does_not() {
        val guessed = paper("g", WrittenOns.day(LocalDate.of(2019, 3, 14), guess = true))
        val known = paper("k", WrittenOns.day(LocalDate.of(2019, 3, 14)))
        val period = paper("p", WrittenOns.season(2019, Season.spring, guess = true))
        assertEquals(guessed.writtenOn, paperLead(guessed, inReadIn = false))
        assertNull(paperLead(known, inReadIn = false))
        assertNull(paperLead(period, inReadIn = false))
        // Under "read in today" every row says when it was written.
        assertEquals(known.writtenOn, paperLead(known, inReadIn = true))
        assertEquals(period.writtenOn, paperLead(period, inReadIn = true))
        assertNull(paperLead(paper("u", null), inReadIn = true))
        assertNull(paperLead(at(29, 9), inReadIn = true))
    }

    @Test
    fun a_day_of_guesses_only_has_a_guessed_header() {
        val date = LocalDate.of(2019, 3, 14)
        val groups = journalGroups(listOf(paper("g", WrittenOns.day(date, guess = true))), today)
        assertTrue(groups.filterIsInstance<JournalGroup.Day>().single { it.date == date }.guessedOnly())
        val mixed = journalGroups(listOf(paper("g", WrittenOns.day(date, guess = true)), paper("k", WrittenOns.day(date))), today)
        assertFalse(mixed.filterIsInstance<JournalGroup.Day>().single { it.date == date }.guessedOnly())
        assertFalse(journalGroups(listOf(at(29, 9)), today).filterIsInstance<JournalGroup.Day>().single().guessedOnly())
    }
}
