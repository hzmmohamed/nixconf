package nixconf.grove

import nixconf.grove.sync.MoodGuess

/** The mood to draw for an entry. [guess]: it is the model's, so it is drawn dashed and called a guess. */
data class ShownMood(val scale: Int?, val words: List<String>, val guess: Boolean)

/** The mood the user set (a scale or any words), or null when there is none. */
val Entry.userMood: Mood?
    get() = mood?.takeIf { it.source == "user" && (it.scale != null || it.words.isNotEmpty()) }

/** The user's mood; without one, [guess] if it says anything; else null. A guess never replaces or completes a user's mood. */
fun shownMood(entry: Entry, guess: MoodGuess?): ShownMood? {
    entry.userMood?.let { return ShownMood(it.scale, it.words, guess = false) }
    if (guess == null || (guess.scale == null && guess.words.isEmpty())) return null
    return ShownMood(guess.scale, guess.words, guess = true)
}
