package nixconf.phone.diary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import nixconf.phone.diary.Entry

/**
 * One day of the week strip: [scale] is the mean (rounded half up) of that day's recorded
 * moods, or null when nobody tapped a mood that day; [entries] is how many entries (hidden
 * ones excluded) landed on that day, tapped or not.
 */
data class StripDay(val date: LocalDate, val scale: Int?, val entries: Int)

/**
 * The 7 days ending [today] (oldest first). Each entry is counted on the local date of its
 * own [Entry.recordedAt] in its own [Entry.zone] - never by [Entry.about]: a backfilled entry
 * about a long-past day still counts for the day it was actually spoken into the phone (the
 * strip is about how *this* week felt to record, not what it was about - the entry's own mood
 * stays with the entry). Hidden entries never count, in the mean or in the count.
 *
 * The mean only ever counts a [Mood] whose [Mood.source] is "user" - model guesses (the field
 * exists for them, per Entry.kt's doc, but nothing produces one yet) must never silently pull
 * the mean toward what a model thought a day felt like.
 *
 * [zone] is accepted for API symmetry (a caller naturally has one) but unused: [today] already
 * pins the 7-day window, and every entry carries the zone it needs to find its own day.
 */
fun weekStrip(entries: List<Entry>, today: LocalDate, @Suppress("UNUSED_PARAMETER") zone: ZoneId): List<StripDay> {
    val byDay = entries.filter { !it.hidden }.groupBy(::entryLocalDate)
    return (6 downTo 0).map { daysBack ->
        val date = today.minusDays(daysBack.toLong())
        val dayEntries = byDay[date].orEmpty()
        val scales = dayEntries.mapNotNull { e -> e.mood?.takeIf { it.source == "user" }?.scale }
        val scale = if (scales.isEmpty()) null else roundHalfUp(scales.sum(), scales.size)
        StripDay(date, scale, dayEntries.size)
    }
}

private fun entryLocalDate(entry: Entry): LocalDate =
    Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone)).toLocalDate()

/** Mean of [sum]/[n] (both positive), rounded half up: 3 and 4 (sum 7, n 2) -> 3.5 -> 4. */
private fun roundHalfUp(sum: Int, n: Int): Int = (2 * sum + n) / (2 * n)

private val DAY_LABEL: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE")

/**
 * The week strip itself: one column per [days], a short weekday label and either the day's
 * mean mood (1-5) or a plain mark for entries with no mood tapped, nothing at all for an
 * empty day.
 */
@Composable
fun WeekStripRow(days: List<StripDay>, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.SpaceEvenly) {
        for (day in days) {
            Column {
                Text(day.date.format(DAY_LABEL), style = MaterialTheme.typography.labelSmall)
                val mark = day.scale?.toString() ?: if (day.entries > 0) "·" else ""
                Text(mark, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
