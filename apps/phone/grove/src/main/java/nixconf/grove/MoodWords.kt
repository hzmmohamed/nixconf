package nixconf.grove

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

// The words the wrap-up (and later Entry edit) offers next to the mood scale (D3): six
// defaults, then whatever the user adds, removes or reorders - in any language. An ordered
// list in the "diary" SharedPreferences, as JSON. Never entry content: the words an entry
// was tagged with live (sealed) in its own meta.

/** The words a new install starts with (D3), in the order the wrap-up shows them. */
val DEFAULT_MOOD_WORDS = listOf("calm", "heavy", "restless", "light", "tired", "grateful")

/** A word longer than this is cut: a chip is one line. */
const val MOOD_WORD_MAX_CHARS = 24

/** The pure half of [MoodWords]: list edits and the stored form, so they run in JVM tests. */
object MoodWordList {
    /** [raw] as stored; [DEFAULT_MOOD_WORDS] when nothing is stored yet or it doesn't parse. */
    fun decode(raw: String?): List<String> {
        if (raw == null) return DEFAULT_MOOD_WORDS
        return try {
            DiaryJson.decodeFromString(ListSerializer(String.serializer()), raw).mapNotNull(::clean).distinct()
        } catch (e: Exception) {
            DEFAULT_MOOD_WORDS
        }
    }

    fun encode(words: List<String>): String = DiaryJson.encodeToString(ListSerializer(String.serializer()), words)

    /**
     * A word as typed, made fit for a chip: trimmed, inner runs of whitespace as one space,
     * at most [MOOD_WORD_MAX_CHARS]; null when nothing is left.
     */
    fun clean(word: String): String? = word.trim().replace(Regex("\\s+"), " ").take(MOOD_WORD_MAX_CHARS).trim().ifEmpty { null }

    /** [words] with [word] (cleaned) at the end; unchanged when it's blank or already there. */
    fun add(words: List<String>, word: String): List<String> {
        val w = clean(word) ?: return words
        return if (w in words) words else words + w
    }

    fun remove(words: List<String>, word: String): List<String> = words - word

    /** [words] with the word at [from] moved to [to] (both clamped); a drag in Settings. */
    fun move(words: List<String>, from: Int, to: Int): List<String> {
        if (from !in words.indices) return words
        val list = words.toMutableList()
        val w = list.removeAt(from)
        list.add(to.coerceIn(0, list.size), w)
        return list
    }

    /**
     * The chips to show for an entry already tagged [chosen]: the user's [words], then any
     * of [chosen] that isn't among them any more (removed from the list since), so editing
     * an entry never silently drops one of its words.
     */
    fun offered(words: List<String>, chosen: Collection<String>): List<String> = words + chosen.filter { it !in words }
}

/**
 * The user's mood words, one per process ([GroveServices.moodWords]): [words] to show, and
 * edits that persist at once. The wrap-up adds through [add]; the Settings screen (phase 5)
 * uses [remove], [move] and [set].
 */
class MoodWords(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(MoodWordList.decode(prefs.getString(KEY, null)))
    val words: StateFlow<List<String>> = mutable.asStateFlow()

    /** Appends [word] (see [MoodWordList.add]); returns the cleaned word, or null if it was blank. */
    fun add(word: String): String? {
        val w = MoodWordList.clean(word) ?: return null
        update { MoodWordList.add(it, w) }
        return w
    }

    fun remove(word: String) = update { MoodWordList.remove(it, word) }

    fun move(from: Int, to: Int) = update { MoodWordList.move(it, from, to) }

    fun set(words: List<String>) = update { words.mapNotNull(MoodWordList::clean).distinct() }

    @Synchronized
    private fun update(f: (List<String>) -> List<String>) {
        val next = f(mutable.value)
        if (next == mutable.value) return
        prefs.edit().putString(KEY, MoodWordList.encode(next)).apply()
        mutable.value = next
    }

    private companion object {
        // The "diary" file Nudges and DeviceKeys already use.
        const val PREFS = "diary"
        const val KEY = "moodWords"
    }
}
