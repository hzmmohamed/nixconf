package nixconf.grove

// The wrap-up after Stop (Wrap-up A, design system §7): mood scale and words on one sheet,
// both optional. Plain code, so the rules are JVM tests: nothing chosen stores nothing. An
// entry's old `about` is never written here; it stays as it was.

/**
 * What the wrap-up has gathered: a [scale] 1..5 or none and [words] in the order the user's list
 * shows them. The initial value is "nothing chosen".
 */
data class WrapUp(
    val scale: Int? = null,
    val words: List<String> = emptyList(),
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

    /** [entry] with this wrap-up's mood, replacing whatever it had; its [Entry.about] is left alone. */
    fun applyTo(entry: Entry): Entry = entry.copy(mood = mood())

    /**
     * Whether Done (or Back, or leaving) has anything to write, given what was last written
     * ([saved], `WrapUp()` before the first write): "nothing chosen" never reseals the entry,
     * but clearing a choice that was already written does.
     */
    fun needsWrite(saved: WrapUp): Boolean = mood() != saved.mood()
}

/** What an existing entry's Edit card starts from: its mood. */
fun wrapUpOf(entry: Entry): WrapUp = WrapUp(scale = entry.mood?.scale, words = entry.mood?.words.orEmpty())

/** [entry] after its Edit card: this choice's mood (the user's now, whatever it was before). */
fun WrapUp.applyEdit(entry: Entry): Entry = entry.copy(mood = mood())
