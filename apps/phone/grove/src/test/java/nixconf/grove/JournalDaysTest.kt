package nixconf.grove

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import nixconf.grove.ui.GroveFormat
import nixconf.grove.ui.excerptOf
import nixconf.grove.ui.journalDays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        val days = journalDays(listOf(at(28, 13, 30), at(29, 8, 5), at(26, 9, 48), at(29, 21, 12), at(28, 23, 2)))
        assertEquals(listOf(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 26)), days.map { it.date })
        assertEquals(listOf("29-21-12", "29-8-5"), days[0].entries.map { it.id })
        assertEquals(listOf("28-23-2", "28-13-30"), days[1].entries.map { it.id })
    }

    @Test
    fun about_doesnt_move_an_entry_and_hidden_ones_are_left_out() {
        val days = journalDays(listOf(at(26, 20, 15, about = About.Day("2026-11-25")), at(27, 22, 40, hidden = true)))
        assertEquals(listOf(LocalDate.of(2026, 11, 26)), days.map { it.date })
    }

    @Test
    fun the_day_is_the_one_where_it_was_recorded() {
        // 23:30 in Cairo is already the next day in Tokyo: each entry keeps its own zone's day.
        val tokyo = ZoneId.of("Asia/Tokyo")
        val days = journalDays(listOf(at(28, 23, 30), at(28, 23, 30, zoneId = tokyo)))
        assertEquals(listOf(LocalDate.of(2026, 11, 28)), days.map { it.date })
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
}
