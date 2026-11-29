package nixconf.grove

import java.time.LocalDate

// The wrap-up after Stop (Wrap-up A, design system §7): mood scale, words and "About when?"
// on one sheet, every part optional. Plain code, so the rules are JVM tests: nothing chosen
// stores nothing, Today means "about the day it was recorded" (no About at all).

/** The "About when?" chips. [Today] is preselected and stores no [About]. */
sealed interface AboutChoice {
    data object Today : AboutChoice
    data object Yesterday : AboutChoice

    /** Picked in the date picker; [date] today counts as [Today]. */
    data class Day(val date: LocalDate) : AboutChoice
}

/**
 * What the wrap-up has gathered: a [scale] 1..5 or none, [words] in the order the user's list
 * shows them, and [about]. The initial value is "nothing chosen".
 */
data class WrapUp(
    val scale: Int? = null,
    val words: List<String> = emptyList(),
    val about: AboutChoice = AboutChoice.Today,
) {
    /** Tapping a step selects it; tapping the selected one again clears it. */
    fun tapScale(step: Int): WrapUp = copy(scale = if (scale == step) null else step)

    /** [word] on or off; [words] keep the order of [order] (the chips), unknown ones last. */
    fun toggleWord(word: String, order: List<String>): WrapUp {
        val next = if (word in words) words - word else words + word
        return copy(words = next.sortedBy { order.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } })
    }

    /** Null when neither a scale nor a word was picked: nothing worth storing. */
    fun mood(): Mood? = if (scale == null && words.isEmpty()) null else Mood(scale = scale, words = words)

    /** The [About] to store, judged against [recordedOn] (the entry's own local day). */
    fun about(recordedOn: LocalDate): About? {
        val date = when (val a = about) {
            AboutChoice.Today -> return null
            AboutChoice.Yesterday -> recordedOn.minusDays(1)
            is AboutChoice.Day -> a.date
        }
        return if (date == recordedOn) null else About.Day(date.toString())
    }

    /** [entry] with this wrap-up's mood and about, replacing whatever it had. */
    fun applyTo(entry: Entry, recordedOn: LocalDate): Entry = entry.copy(mood = mood(), about = about(recordedOn))

    /**
     * Whether Done (or Back, or leaving) has anything to write, given what was last written
     * ([saved], `WrapUp()` before the first write): "nothing chosen" never reseals the entry,
     * but clearing a choice that was already written does.
     */
    fun needsWrite(saved: WrapUp, recordedOn: LocalDate): Boolean =
        mood() != saved.mood() || about(recordedOn) != saved.about(recordedOn)
}

/**
 * What an existing entry's Edit card starts from: its mood and its [About] as the chips show
 * it. A range (a weekly review) has no chip, so it shows as Today; [applyEdit] keeps it.
 */
fun wrapUpOf(entry: Entry): WrapUp {
    val recordedOn = entry.recordedOn()
    val about = when (val a = entry.about) {
        is About.Day -> LocalDate.parse(a.date).let { d ->
            when (d) {
                recordedOn -> AboutChoice.Today
                recordedOn.minusDays(1) -> AboutChoice.Yesterday
                else -> AboutChoice.Day(d)
            }
        }
        is About.Range, null -> AboutChoice.Today
    }
    return WrapUp(scale = entry.mood?.scale, words = entry.mood?.words.orEmpty(), about = about)
}

/**
 * [entry] after its Edit card: this choice's mood (the user's now, whatever it was before), and
 * its about unless the about chips were left as [initial] showed them (so a range, which has
 * no chip, survives an edit of the mood).
 */
fun WrapUp.applyEdit(entry: Entry, initial: WrapUp): Entry {
    val about = if (about == initial.about) entry.about else about(entry.recordedOn())
    return entry.copy(mood = mood(), about = about)
}

/** The Entry screen's Change day: [day] as the entry's [About]; its own recorded day clears it. */
fun Entry.withDay(day: LocalDate): Entry = copy(about = if (day == recordedOn()) null else About.Day(day.toString()))
