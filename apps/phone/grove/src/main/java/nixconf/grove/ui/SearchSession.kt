package nixconf.grove.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate
import nixconf.grove.Entry
import nixconf.grove.HitGroup
import nixconf.grove.Kind
import nixconf.grove.NameBook
import nixconf.grove.NameChoice
import nixconf.grove.NameDecision
import nixconf.grove.NameFold
import nixconf.grove.SearchFilters
import nixconf.grove.SearchModel
import nixconf.grove.journalDay
import nixconf.grove.shownMood
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.SearchOutcome

// Search's logic (4A, hits by entry 5B), kept apart from its screen so it runs in JVM tests.

/** What the Search screen shows under its field and filters. */
sealed interface SearchState {
    /** Nothing asked yet (or the field was cleared). */
    data object Idle : SearchState

    data object Searching : SearchState

    /** [wordsOnly]: the brain matched exact words only (meaning search is off there). */
    data class Results(val groups: List<HitGroup>, val wordsOnly: Boolean) : SearchState

    data class Empty(val wordsOnly: Boolean) : SearchState

    /** The brain didn't answer. */
    data object Offline : SearchState

    /** No brain paired (or it forgot this phone). */
    data object NotPaired : SearchState
}

/**
 * What a search for [q] under [f] comes to. [groups] is what the phone made of it: the
 * brain's answer with the typed entries' own hits ([SearchModel.group]), or, with no words and
 * a person or place, the phone's own ([SearchModel.filterOnly]); [outcome] is null for those.
 */
internal fun searchState(q: String, f: SearchFilters, outcome: SearchOutcome?, groups: List<HitGroup>): SearchState {
    val named = f.person != null || f.place != null
    if (q.isBlank()) {
        return when {
            !named -> SearchState.Idle
            groups.isEmpty() -> SearchState.Empty(wordsOnly = false)
            else -> SearchState.Results(groups, wordsOnly = false)
        }
    }
    return when (outcome) {
        null -> SearchState.Searching
        SearchOutcome.Unreachable -> SearchState.Offline
        SearchOutcome.NotPaired -> SearchState.NotPaired
        is SearchOutcome.Answered -> {
            val wordsOnly = !outcome.response.semantic
            if (groups.isEmpty()) SearchState.Empty(wordsOnly) else SearchState.Results(groups, wordsOnly)
        }
    }
}

/**
 * The Search page's query, filters and what they found, held above the page (in DiaryActivity's
 * Root) so Back from an entry comes back to the same results without asking the brain again.
 * [asked] is the query [state] answers (its words are marked in the hits), [guesses] the mood
 * guesses of the entries shown, [analyses] every cached analysis once the filter sheet or a
 * name filter needed them (null before). All of it is decrypted or drawn from what was: [clear]
 * drops it when the activity stops or Search is left.
 */
class SearchSession {
    var query by mutableStateOf("")
    var filters by mutableStateOf(SearchFilters())
    var state by mutableStateOf<SearchState>(SearchState.Idle)
    var asked by mutableStateOf("")
    var guesses by mutableStateOf<Map<String, MoodGuess>>(emptyMap())
    var analyses by mutableStateOf<Map<String, Analysis>?>(null)

    /** The pass that reads [analyses], and what it has read so far (kept through a lock). */
    internal val analysisLoader = AnalysisLoader()

    fun clear() {
        query = ""
        filters = SearchFilters()
        state = SearchState.Idle
        asked = ""
        guesses = emptyMap()
        analyses = null
        analysisLoader.clear()
    }
}

/** A name in the filter sheet: [kept] in a review (solid), else still a suggestion (dashed). */
data class FilterName(val name: String, val kept: Boolean)

/**
 * The names of [kind] ("person", "place") to filter by: those kept in [book], then those the
 * [analyses] suggest and nobody kept or dropped, each folded name once (the spelling kept, else
 * the first met), the most mentioned entries first.
 */
internal fun filterNames(kind: String, analyses: Collection<Analysis>, book: NameBook): List<FilterName> {
    val entriesOf = HashMap<String, Int>()
    val firstSpelling = LinkedHashMap<String, String>()
    for (analysis in analyses) {
        val seen = HashSet<String>()
        for (m in analysis.mentions) {
            if (m.kind != kind) continue
            val folded = NameFold.fold(m.name)
            if (folded.isEmpty()) continue
            firstSpelling.putIfAbsent(folded, m.name.trim())
            if (seen.add(folded)) entriesOf[folded] = (entriesOf[folded] ?: 0) + 1
        }
    }
    val decided = book.decisions.filter { it.kind == kind && it.choice != null }
    val kept = decided.filter { it.choice == NameChoice.keep }
        .sortedWith(compareByDescending<NameDecision> { entriesOf[it.folded] ?: 0 }.thenBy { it.folded })
        .map { FilterName(it.shown, kept = true) }
    val decidedKeys = decided.map { it.folded }.toSet()
    val suggested = firstSpelling.filterKeys { it !in decidedKeys }
        .entries.sortedWith(compareByDescending<Map.Entry<String, String>> { entriesOf[it.key] ?: 0 }.thenBy { it.key })
        .map { FilterName(it.value, kept = false) }
    return kept + suggested
}

/**
 * What the [kind] sheet's "Show N entries" says for each pick: no name (null), each of [names]
 * and the [selected] one, with [f]'s other filters. Worked out once per sheet, not per frame.
 */
internal fun filterSheetCounts(
    kind: String,
    names: List<FilterName>,
    selected: String?,
    f: SearchFilters,
    entries: List<Entry>,
    analyses: Map<String, Analysis>,
    today: LocalDate,
): Map<String?, Int> = (listOf(null, selected) + names.map { it.name }).distinct().associateWith { name ->
    val picked = if (kind == "person") f.copy(person = name) else f.copy(place = name)
    namedEntries(picked, entries, analyses, today).size
}

/**
 * The [entries] this phone can open that mention every name of [f] in their cached analyses
 * and pass its date, kind and mood, newest first: what the sheet's "Show N entries" counts.
 */
internal fun namedEntries(f: SearchFilters, entries: List<Entry>, analyses: Map<String, Analysis>, today: LocalDate): List<Entry> {
    val wanted = listOfNotNull(f.person?.let { "person" to NameFold.fold(it) }, f.place?.let { "place" to NameFold.fold(it) })
    val days = SearchModel.localDays(f, today)
    return entries.filter { entry ->
        val analysis = analyses[entry.id]
        when {
            entry.hidden || entry.kind == Kind.typed -> false
            analysis == null && wanted.isNotEmpty() -> false
            days != null && entry.journalDay()?.let { it in days } != true -> false
            f.kind != null && entry.kind != f.kind -> false
            f.mood != null && shownMood(entry, analysis?.moodGuess)?.scale != f.mood -> false
            else -> wanted.all { name -> analysis!!.mentions.any { it.kind to NameFold.fold(it.name) == name } }
        }
    }.sortedByDescending { it.recordedAt }
}

/**
 * Where [q]'s words are in [text], folded as the brain folds ([NameFold]: hamza forms, teh
 * marbuta, diacritics, case), as ranges of [text] to mark, in order and never overlapping.
 */
internal fun matchRanges(text: String, q: String): List<IntRange> {
    val words = NameFold.fold(q).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    // The folded text, and for each of its chars the index of the char of [text] it came from.
    val folded = StringBuilder()
    val from = ArrayList<Int>()
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val n = Character.charCount(cp)
        val piece = if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) " " else NameFold.fold(text.substring(i, i + n))
        for (c in piece) {
            folded.append(c)
            from.add(i)
        }
        i += n
    }
    val hay = folded.toString()
    val found = ArrayList<IntRange>()
    for (word in words) {
        var at = hay.indexOf(word)
        while (at >= 0) {
            val start = from[at]
            val lastFrom = from[at + word.length - 1]
            val end = lastFrom + Character.charCount(text.codePointAt(lastFrom)) - 1
            found.add(start..end)
            at = hay.indexOf(word, at + word.length)
        }
    }
    val merged = ArrayList<IntRange>()
    for (r in found.sortedBy { it.first }) {
        val last = merged.lastOrNull()
        if (last != null && r.first <= last.last + 1) merged[merged.size - 1] = last.first..maxOf(last.last, r.last) else merged.add(r)
    }
    return merged
}
