package nixconf.moss.model

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * When home shows the small clock (decision 1D): from [from] (inclusive) to [to] (exclusive)
 * on [days]. `from` after `to` spans midnight; the start day is the one that counts.
 */
data class ClockSchedule(
    val from: LocalTime = LocalTime.of(9, 0),
    val to: LocalTime = LocalTime.of(17, 0),
    val days: Set<DayOfWeek>,
)

fun showClock(now: LocalDateTime, s: ClockSchedule): Boolean {
    val t = now.toLocalTime()
    return if (!s.from.isAfter(s.to)) {
        now.dayOfWeek in s.days && !t.isBefore(s.from) && t.isBefore(s.to)
    } else when {
        !t.isBefore(s.from) -> now.dayOfWeek in s.days
        t.isBefore(s.to) -> now.dayOfWeek.minus(1) in s.days
        else -> false
    }
}

/** Regions whose weekend is Friday and Saturday (java.time has no CLDR weekend data). */
private val FRI_SAT_WEEKEND = setOf("EG", "SA", "BH", "KW", "OM", "QA", "JO", "IQ", "DZ", "LY", "SD", "YE", "SY", "IL")

/** The five workdays for the phone's region: Sunday–Thursday where the weekend is Fri–Sat, else Monday–Friday. */
fun defaultWorkdays(locale: Locale): Set<DayOfWeek> {
    val start = if (locale.country in FRI_SAT_WEEKEND) DayOfWeek.SUNDAY else DayOfWeek.MONDAY
    return (0L until 5L).map { start.plus(it) }.toSet()
}
