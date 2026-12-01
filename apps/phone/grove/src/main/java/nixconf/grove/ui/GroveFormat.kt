package nixconf.grove.ui

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import nixconf.grove.About
import nixconf.grove.Precision
import nixconf.grove.Season
import nixconf.grove.WrittenOn
import nixconf.grove.WrittenOns
import nixconf.grove.fromDate
import nixconf.grove.toDate

/**
 * Grove's dates, times and durations (design system §3, §5 `DayHeader`): names in the UI
 * [Locale], digits always Latin (java.time formatters default to ASCII digits, and durations
 * use [Locale.ROOT]), which Plex draws tabular. Pure, so it runs in JVM tests: the caller
 * passes today, the locale, the 24-hour setting ([is24Hour]) and the localised words.
 */
object GroveFormat {
    /** Whether times show as 21:12 or 9:12 PM: the system's own setting. */
    fun is24Hour(context: Context): Boolean = android.text.format.DateFormat.is24HourFormat(context)

    /**
     * A day group's header: [todayLabel], [yesterdayLabel], else "Thu 26 Nov", with the year
     * only when it isn't [today]'s ("12 Mar 2025"). A future date (a clock that moved back)
     * gets the plain date too.
     */
    fun dayHeader(date: LocalDate, today: LocalDate, locale: Locale, todayLabel: String, yesterdayLabel: String): String = when (date) {
        today -> todayLabel
        today.minusDays(1) -> yesterdayLabel
        else -> shortDate(date, today, locale)
    }

    /** "Thu 26 Nov", or "12 Mar 2025" when [date] isn't in [today]'s year. */
    fun shortDate(date: LocalDate, today: LocalDate, locale: Locale): String =
        date.format(formatter(if (date.year == today.year) "EEE d MMM" else "d MMM yyyy", locale))

    /** "Thursday 26 Nov" (an entry's top bar), with the year when it isn't [today]'s. */
    fun longDate(date: LocalDate, today: LocalDate, locale: Locale): String =
        date.format(formatter(if (date.year == today.year) "EEEE d MMM" else "EEEE d MMM yyyy", locale))

    /** "1 Dec 2026": a date with its year whatever today is (a paper entry's "read in"). */
    fun fullDate(date: LocalDate, locale: Locale): String = date.format(formatter("d MMM yyyy", locale))

    /** "21:12", or "9:12 PM" when the phone uses a 12-hour clock. */
    fun time(time: LocalTime, is24Hour: Boolean, locale: Locale): String =
        time.format(formatter(if (is24Hour) "HH:mm" else "h:mm a", locale))

    /** A duration or a running timer: "0:07", "3:24", "1:02:05". Never negative. */
    fun duration(ms: Long): String {
        val total = ms.coerceAtLeast(0) / 1000
        val h = total / 3600
        val m = total / 60 % 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s) else "%d:%02d".format(Locale.ROOT, m, s)
    }

    /**
     * What an entry is about, for its row ("about Wed 25 Nov", the caller adds "about"): the
     * day, or "Mon 23 Nov – Sun 29 Nov" for a range; null when it's just the day it was recorded.
     */
    fun about(about: About?, recordedOn: LocalDate, today: LocalDate, locale: Locale): String? = when (about) {
        null -> null
        is About.Day -> LocalDate.parse(about.date).takeIf { it != recordedOn }?.let { shortDate(it, today, locale) }
        is About.Range -> shortDate(LocalDate.parse(about.from), today, locale) + " – " + shortDate(LocalDate.parse(about.to), today, locale)
    }

    /**
     * When a paper entry was written: "14 Mar 2019", "Mar 2019", "Spring 2019" ("Winter
     * 2019/20" across the year boundary), "2019"; "~" in front when the user guessed.
     */
    fun writtenOn(
        w: WrittenOn,
        today: LocalDate,
        locale: Locale,
        seasonName: (Season) -> String = ::englishSeasonName,
    ): String {
        val from = w.fromDate
        val text = when (w.precision) {
            Precision.day -> from.format(formatter("d MMM yyyy", locale))
            Precision.month -> from.format(formatter("MMM yyyy", locale))
            Precision.season -> {
                val (y, season) = WrittenOns.seasonOf(from)
                "${seasonName(season)} ${seasonYear(y, season)}"
            }
            Precision.year -> "${from.year}"
        }
        return if (w.guess) "~$text" else text
    }

    /** A season's year on a wheel or a label: "2019", or "2019/20" for the winter that starts in Dec 2019. */
    fun seasonYear(year: Int, season: Season): String =
        if (season == Season.winter) "%d/%02d".format(Locale.ROOT, year, (year + 1) % 100) else "$year"

    /**
     * What a written-on covers, under its label in the picker: the weekday of a day
     * ("Thursday"), a season's months ("Mar – May 2019", "Dec 2019 – Feb 2020"); null for a
     * month or a year, whose label already says it all.
     */
    fun span(w: WrittenOn, locale: Locale): String? = when (w.precision) {
        Precision.day -> weekdayName(w.fromDate.dayOfWeek, locale)
        Precision.season -> {
            val from = w.fromDate
            val to = w.toDate
            if (from.year == to.year) {
                from.format(formatter("MMM", locale)) + " – " + to.format(formatter("MMM yyyy", locale))
            } else {
                from.format(formatter("MMM yyyy", locale)) + " – " + to.format(formatter("MMM yyyy", locale))
            }
        }
        Precision.month, Precision.year -> null
    }

    /**
     * Where [label] (a written-on, "~" and all) sits in [text] ("Written ~Spring 2019"), for its
     * dashed underline: the shared rule that a guess is "~" plus a dashed underline and a known
     * date is plain. Null when it isn't a guess or isn't there.
     */
    fun guessRange(text: String, label: String, guess: Boolean): IntRange? {
        if (!guess) return null
        val at = text.indexOf(label)
        return if (at < 0) null else at until at + label.length
    }

    private fun englishSeasonName(s: Season): String = when (s) {
        Season.spring -> "Spring"
        Season.summer -> "Summer"
        Season.autumn -> "Autumn"
        Season.winter -> "Winter"
    }

    /** "Thursday". */
    fun weekdayName(day: DayOfWeek, locale: Locale): String = day.getDisplayName(TextStyle.FULL, locale)

    /** The week strip's initial: "T". */
    fun weekdayInitial(day: DayOfWeek, locale: Locale): String = day.getDisplayName(TextStyle.NARROW, locale)

    /**
     * One week-strip day as TalkBack reads it: "Thursday, 2 entries, mood 3 of 5", "Friday,
     * 1 entry, no mood", "Tuesday, no entries". [entries] words a count above zero ("2
     * entries"), [mood] a scale ("mood 3 of 5").
     */
    fun dayDescription(
        day: StripDay,
        locale: Locale,
        entries: (Int) -> String,
        noEntries: String,
        mood: (Int) -> String,
        noMood: String,
    ): String {
        val parts = mutableListOf(weekdayName(day.date.dayOfWeek, locale))
        if (day.entries == 0) {
            parts += noEntries
        } else {
            parts += entries(day.entries)
            parts += day.scale?.let(mood) ?: noMood
        }
        return parts.joinToString(", ")
    }

    private fun formatter(pattern: String, locale: Locale): DateTimeFormatter = DateTimeFormatter.ofPattern(pattern, locale)
}
