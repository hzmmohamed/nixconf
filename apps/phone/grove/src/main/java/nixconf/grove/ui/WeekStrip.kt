package nixconf.grove.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.WeekDay
import nixconf.core.ui.WeekStrip
import nixconf.grove.Entry
import nixconf.grove.R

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

/**
 * Home's week strip: [days] (from [weekStrip]) drawn by :core's [WeekStrip], one mood mark
 * and weekday initial per day, today on the inversion plate, each day one TalkBack node
 * ([GroveFormat.dayDescription]).
 */
@Composable
fun HomeWeekStrip(days: List<StripDay>, today: LocalDate, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val res = LocalContext.current.resources
    val noEntries = stringResource(R.string.diary_week_no_entries)
    val noMood = stringResource(R.string.diary_week_no_mood)
    val week = remember(days, today, locale) {
        days.map { day ->
            WeekDay(
                initial = GroveFormat.weekdayInitial(day.date.dayOfWeek, locale),
                mood = day.scale,
                hasEntries = day.entries > 0,
                isToday = day.date == today,
                description = GroveFormat.dayDescription(
                    day,
                    locale,
                    entries = { n -> res.getQuantityString(R.plurals.diary_week_entries, n, n) },
                    noEntries = noEntries,
                    mood = { n -> res.getString(R.string.diary_week_mood, n, MoodSteps.MAX) },
                    noMood = noMood,
                ),
            )
        }
    }
    WeekStrip(week, modifier)
}
