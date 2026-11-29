package nixconf.grove.ui

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * What the Settings rows and sub-screens say, as pure functions so they run in JVM tests:
 * the recovery key's fingerprint (grouped, abbreviated), the reminders' times, the mood
 * words' preview, the weekday order of the weekly-review picker.
 */
object SettingsText {
    /**
     * A fingerprint as the Recovery key card shows it: hex in groups of four, [perLine]
     * groups to a line, whatever spacing or case it came in ("3ea1f82c…" or "3ea1 f82c …").
     * Lowercase, as `diary-recovery-key.sh` prints it, so the two compare character by
     * character.
     */
    fun fingerprintLines(fingerprint: String, perLine: Int = 4): List<String> =
        hexOf(fingerprint).chunked(4).chunked(perLine).map { it.joinToString(" ") }

    /** The Recovery key row's preview: first and last group, "3ea1 … 0745"; the whole thing if that's no shorter. */
    fun fingerprintShort(fingerprint: String): String {
        val hex = hexOf(fingerprint)
        return if (hex.length <= 8) hex.chunked(4).joinToString(" ") else hex.take(4) + " … " + hex.takeLast(4)
    }

    private fun hexOf(fingerprint: String): String = fingerprint.filterNot { it.isWhitespace() }.lowercase(Locale.ROOT)

    /** The weekly review's supporting line: "Sunday · 19:00" (or "· 7:00 PM"). */
    fun weekly(day: DayOfWeek, time: LocalTime, is24Hour: Boolean, locale: Locale): String =
        GroveFormat.weekdayName(day, locale) + " · " + GroveFormat.time(time, is24Hour, locale)

    /**
     * The Mood words row's preview: the first [shown] words, then "+N" for the rest ("calm,
     * heavy, restless, light, +2"); null when there are none (the row says so in its own words).
     */
    fun moodWordsPreview(words: List<String>, shown: Int = 4): String? {
        if (words.isEmpty()) return null
        val head = words.take(shown).joinToString(", ")
        val rest = words.size - shown
        return if (rest > 0) "$head, +$rest" else head
    }

    /** The seven days in the order [locale]'s calendar starts its week (Monday in the UK, Saturday in Egypt). */
    fun weekOrder(locale: Locale): List<DayOfWeek> {
        val first = WeekFields.of(locale).firstDayOfWeek
        return (0L until 7L).map { first.plus(it) }
    }

    /** A weekday chip's label: "Sun". */
    fun weekdayShort(day: DayOfWeek, locale: Locale): String = day.getDisplayName(TextStyle.SHORT, locale)
}

/**
 * The step logic of the mood words' drag handle: a row being dragged by [offset] px from its
 * resting place swaps with its neighbour once it has passed half of that neighbour's height
 * ([sizeBefore] above, [sizeAfter] below; null at the ends), and its offset shrinks by the
 * neighbour's height so it stays under the finger. One swap per call; the caller loops until
 * the index stops changing.
 */
object DragReorder {
    data class Step(val index: Int, val offset: Float)

    fun step(index: Int, offset: Float, sizeBefore: Float?, sizeAfter: Float?): Step = when {
        sizeAfter != null && offset > sizeAfter / 2 -> Step(index + 1, offset - sizeAfter)
        sizeBefore != null && offset < -sizeBefore / 2 -> Step(index - 1, offset + sizeBefore)
        else -> Step(index, offset)
    }
}
