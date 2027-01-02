package nixconf.grove.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import java.time.ZoneId
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.WeekDay
import nixconf.core.ui.WeekStrip
import nixconf.grove.Entry
import nixconf.grove.R
import nixconf.grove.journalDay
import nixconf.grove.shownMood
import nixconf.grove.sync.MoodGuess

/**
 * One day of the week strip: [scale] is the mean (rounded half up) of that day's tapped moods;
 * on a day with none, of its guessed ones, and [guess] is set; null with neither. [entries] is
 * how many entries (hidden ones excluded) landed on that day, with a mood or not.
 */
data class StripDay(val date: LocalDate, val scale: Int?, val entries: Int, val guess: Boolean = false)

/**
 * The days [from] to [to], inclusive, oldest first. Each entry is counted on its [journalDay]:
 * the local date of its [Entry.recordedAt] in its own [Entry.zone] - never by [Entry.about], so
 * a backfilled entry about a long-past day still counts for the day it was spoken into the
 * phone - except a paper entry, which counts on the day it was written (and not at all when
 * that is only a period or unknown, so digitizing old pages never fills today). Hidden
 * entries never count, in the mean or in the count.
 *
 * [guesses] (by entry id) only count for an entry with no user mood ([shownMood]), and never
 * on a day that has a tap: a model's guess must not pull the mean of what the user said.
 */
fun moodDays(entries: List<Entry>, from: LocalDate, to: LocalDate, guesses: Map<String, MoodGuess> = emptyMap()): List<StripDay> {
    val byDay = entries.filter { !it.hidden }.filter { it.journalDay() != null }.groupBy { it.journalDay()!! }
    return generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.map { date ->
        val dayEntries = byDay[date].orEmpty()
        val (guessed, tapped) = dayEntries.mapNotNull { shownMood(it, guesses[it.id]) }.filter { it.scale != null }.partition { it.guess }
        val moods = tapped.ifEmpty { guessed }
        val scale = if (moods.isEmpty()) null else roundHalfUp(moods.sumOf { it.scale!! }, moods.size)
        StripDay(date, scale, dayEntries.size, guess = tapped.isEmpty() && guessed.isNotEmpty())
    }.toList()
}

/**
 * The 7 days ending [today] ([moodDays]). [zone] is accepted for API symmetry (a caller
 * naturally has one) but unused: [today] already pins the window, and every entry carries the
 * zone it needs to find its own day.
 */
fun weekStrip(entries: List<Entry>, today: LocalDate, @Suppress("UNUSED_PARAMETER") zone: ZoneId, guesses: Map<String, MoodGuess> = emptyMap()): List<StripDay> =
    moodDays(entries, today.minusDays(6), today, guesses)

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
    val res = LocalResources.current
    val noEntries = stringResource(R.string.diary_week_no_entries)
    val noMood = stringResource(R.string.diary_week_no_mood)
    val week = remember(days, today, locale) {
        days.map { day ->
            WeekDay(
                initial = GroveFormat.weekdayInitial(day.date.dayOfWeek, locale),
                mood = day.scale,
                hasEntries = day.entries > 0,
                guess = day.guess,
                isToday = day.date == today,
                description = GroveFormat.dayDescription(
                    day,
                    locale,
                    entries = { n -> res.getQuantityString(R.plurals.diary_week_entries, n, n) },
                    noEntries = noEntries,
                    mood = { n -> res.getString(if (day.guess) R.string.diary_week_mood_guess else R.string.diary_week_mood, n, MoodSteps.MAX) },
                    noMood = noMood,
                ),
            )
        }
    }
    WeekStrip(week, modifier)
}
