package nixconf.grove.ui

import java.time.LocalDate
import nixconf.grove.Entry
import nixconf.grove.Kind
import nixconf.grove.Precision
import nixconf.grove.WrittenOn
import nixconf.grove.journalDay
import nixconf.grove.recordedOn
import nixconf.grove.fromDate
import nixconf.grove.toDate

// Home A Journal's list, as plain code (JVM tests): entries grouped under their journal day
// (see journalDay), newest day and newest entry first. Spoken and typed entries sit on the day
// they were recorded; a paper entry sits on the day it was written, or in a period group when
// only a month, season or year is known, or under "needs a date" when it has none. What an
// entry is *about* shows on its row ("about Wed 25 Nov"), not by moving it to another day.

/** One block of Home's list. */
sealed interface JournalGroup {
    /**
     * A day's header and [entries], newest first. [readInToday] are paper entries recorded on
     * this day (only ever today) but written elsewhere: they also appear in their own group.
     */
    data class Day(val date: LocalDate, val entries: List<Entry>, val readInToday: List<Entry> = emptyList()) : JournalGroup

    /** Paper entries known only to a month, season or year. */
    data class Period(val writtenOn: WrittenOn, val entries: List<Entry>) : JournalGroup

    /** Paper entries with no written-on date yet. */
    data class NeedsDate(val entries: List<Entry>) : JournalGroup
}

/** A stable, unique LazyColumn key for the group's header (a guessed period is its own group). */
fun JournalGroup.key(): String = when (this) {
    is JournalGroup.Day -> "day:$date"
    is JournalGroup.Period -> "period:${writtenOn.from}:${writtenOn.to}:${writtenOn.precision}:${writtenOn.guess}"
    is JournalGroup.NeedsDate -> "needsdate"
}

/**
 * [entries] without the hidden ones, grouped: undated paper first, then everything newest
 * first. A period is placed by its end date, ahead of a day on that same date.
 */
fun journalGroups(entries: List<Entry>, today: LocalDate): List<JournalGroup> {
    val visible = entries.filter { !it.hidden }.sortedByDescending { it.recordedAt }
    val needsDate = visible.filter { it.kind == Kind.paper && it.writtenOn == null }
    val periods = visible.filter { it.kind == Kind.paper && it.writtenOn != null && it.writtenOn.precision != Precision.day }
        .groupBy { it.writtenOn!! }
        .map { (w, list) -> JournalGroup.Period(w, list) }
    val readIn = visible.filter { it.kind == Kind.paper && it.recordedOn() == today && it.journalDay() != today }
    val days = visible.filter { it.journalDay() != null }.groupBy { it.journalDay()!! }.toMutableMap()
    if (readIn.isNotEmpty()) days.putIfAbsent(today, emptyList())
    val dated = days.map { (date, list) -> JournalGroup.Day(date, list, if (date == today) readIn else emptyList()) } + periods
    val ordered = dated.sortedWith(
        compareByDescending<JournalGroup> { g ->
            when (g) {
                is JournalGroup.Day -> g.date
                is JournalGroup.Period -> g.writtenOn.toDate
                is JournalGroup.NeedsDate -> LocalDate.MAX
            }
        }.thenBy { if (it is JournalGroup.Period) 0 else 1 }
            // Periods ending on the same date: the more precise (later start) first, known before guessed.
            .thenByDescending { (it as? JournalGroup.Period)?.writtenOn?.fromDate ?: LocalDate.MIN }
            .thenBy { (it as? JournalGroup.Period)?.writtenOn?.guess ?: false },
    )
    return (if (needsDate.isEmpty()) emptyList() else listOf(JournalGroup.NeedsDate(needsDate))) + ordered
}

/**
 * What a paper row leads with in place of a clock time (the read-in time would pass for when
 * it was written): its written-on when the header above doesn't already say it, i.e. under
 * "read in today" ([inReadIn]) or for a guessed day (its day header is a known date's); null
 * for "Paper" (under its own day, period or "Needs a date" header) and for any other entry.
 */
fun paperLead(entry: Entry, inReadIn: Boolean): WrittenOn? {
    val w = entry.writtenOn?.takeIf { entry.kind == Kind.paper } ?: return null
    return if (inReadIn || (w.precision == Precision.day && w.guess)) w else null
}

/**
 * A day whose entries are all guessed paper days: its header then reads as a guess too, so
 * a guessed day never looks like a known one. Never true for a day with a read-in row (today).
 */
fun JournalGroup.Day.guessedOnly(): Boolean =
    readInToday.isEmpty() && entries.isNotEmpty() &&
        entries.all { it.kind == Kind.paper && it.writtenOn?.precision == Precision.day && it.writtenOn.guess }

/**
 * A typed entry's one-line excerpt on Home (D7): its first line with text, trimmed; null when
 * there's none. The row ellipsizes it.
 */
fun excerptOf(text: String?): String? = text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
