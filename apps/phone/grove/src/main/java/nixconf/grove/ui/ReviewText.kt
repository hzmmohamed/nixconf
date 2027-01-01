package nixconf.grove.ui

import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import nixconf.core.ui.nameChipLabel
import nixconf.grove.About

/** The Review's words that are built, not looked up: pure, so they run in JVM tests. */
object ReviewText {
    /** "21–27 Dec" within a month, "28 Dec – 3 Jan" across two. */
    fun rangeLabel(range: About.Range, locale: Locale): String {
        val from = LocalDate.parse(range.from)
        val to = LocalDate.parse(range.to)
        val dayMonth = DateTimeFormatter.ofPattern("d MMM", locale)
        return if (from.year == to.year && from.month == to.month) {
            "${from.dayOfMonth}–${to.format(dayMonth)}"
        } else {
            "${from.format(dayMonth)} – ${to.format(dayMonth)}"
        }
    }

    /** "Tue, Thu, Sat": the weekdays of [days], in the order given. */
    fun daysLabel(days: List<LocalDate>, locale: Locale): String {
        val weekday = DateTimeFormatter.ofPattern("EEE", locale)
        return days.joinToString(", ") { it.format(weekday) }
    }

    /** "Sat 22:10" (or "Sat 10:10 PM"): an entry named by its weekday and time, as the brain's notes do. */
    fun dayTime(at: ZonedDateTime, is24Hour: Boolean, locale: Locale): String =
        at.format(DateTimeFormatter.ofPattern("EEE", locale)) + " " + GroveFormat.time(at.toLocalTime(), is24Hour, locale)

    /** [name] wrapped in FSI…PDI, so inside a composed sentence it keeps its own direction. */
    fun isolate(name: String): String = "\u2068$name\u2069"

    /** [name] as its chip shows it: at most 24 characters, then "…". */
    fun chipLabel(name: String): String = nameChipLabel(name)
}
