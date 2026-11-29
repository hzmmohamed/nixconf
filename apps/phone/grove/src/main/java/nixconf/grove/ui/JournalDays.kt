package nixconf.grove.ui

import java.time.LocalDate
import nixconf.grove.Entry
import nixconf.grove.recordedOn

// Home A Journal's list, as plain code (JVM tests): entries grouped under the day they were
// recorded, newest day and newest entry first. What an entry is *about* shows on its row
// ("about Wed 25 Nov"), not by moving it to another day: the list reads as a log of when you
// spoke or wrote, the same days as the week strip above it.

/** One day group: its header's [date] and its [entries], newest first. */
data class JournalDay(val date: LocalDate, val entries: List<Entry>)

/** [entries] without the hidden ones, by recorded day (newest first), newest first within a day. */
fun journalDays(entries: List<Entry>): List<JournalDay> =
    entries.filter { !it.hidden }
        .sortedByDescending { it.recordedAt }
        .groupBy { it.recordedOn() }
        .map { (date, list) -> JournalDay(date, list) }
        .sortedByDescending { it.date }

/**
 * A typed entry's one-line excerpt on Home (D7): its first line with text, trimmed; null when
 * there's none. The row ellipsizes it.
 */
fun excerptOf(text: String?): String? = text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
