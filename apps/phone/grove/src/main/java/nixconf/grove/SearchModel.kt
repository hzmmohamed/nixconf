package nixconf.grove

import java.time.LocalDate
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.SearchHit
import nixconf.grove.sync.ServerFilters
import nixconf.grove.sync.Transcript

// What Search shows: the brain's hits (and the phone's own, for typed text), grouped by entry.

/** The last [days] local days, today included. */
enum class DateFilter(val days: Long?) { Any(null), Week(7), Month(30), Year(365) }

data class SearchFilters(
    val date: DateFilter = DateFilter.Any,
    val person: String? = null,
    val place: String? = null,
    val kind: Kind? = null,
    val mood: Int? = null,
)

/** One sentence of a group. Without times (typed text) there is nothing to play. */
data class GroupHit(val sentenceIdx: Int, val startMs: Long?, val endMs: Long?, val text: String, val meaningOnly: Boolean)

data class HitGroup(val entry: Entry, val hits: List<GroupHit>)

object SearchModel {
    fun localDays(f: SearchFilters, today: LocalDate): ClosedRange<LocalDate>? = f.date.days?.let { today.minusDays(it - 1)..today }

    /** The brain's days are UTC: a day of slack on each side covers the local ones, which [group] then holds to. */
    fun serverFilters(f: SearchFilters, today: LocalDate): ServerFilters {
        val days = localDays(f, today)
        return ServerFilters(
            from = days?.start?.minusDays(1)?.toString(),
            to = days?.endInclusive?.plusDays(1)?.toString(),
            kind = f.kind?.name,
            person = f.person,
            place = f.place,
        )
    }

    /**
     * [hits] (best first) as one group per entry, in the order of each entry's best hit, its
     * sentences in order. Only entries this phone can open and that pass [f] stay. [guesses] are
     * the model's moods by entry id: the mood filter is on the mood the user sees ([shownMood]).
     */
    fun group(
        hits: List<SearchHit>,
        entries: Map<String, Entry>,
        f: SearchFilters,
        today: LocalDate,
        guesses: Map<String, MoodGuess>,
    ): List<HitGroup> {
        val days = localDays(f, today)
        val named = f.person != null || f.place != null
        return hits.groupBy { it.entryId }.mapNotNull { (id, of) ->
            val entry = entries[id]?.takeUnless { it.hidden } ?: return@mapNotNull null
            if (days != null && entry.journalDay()?.let { it in days } != true) return@mapNotNull null
            if (f.kind != null && entry.kind != f.kind) return@mapNotNull null
            // Typed entries have no analysis, so none mentions a name.
            if (named && entry.kind == Kind.typed) return@mapNotNull null
            if (f.mood != null && shownMood(entry, guesses[id])?.scale != f.mood) return@mapNotNull null
            HitGroup(
                entry,
                of.sortedBy { it.sentenceIdx }.map {
                    val timed = it.startMs >= 0
                    GroupHit(it.sentenceIdx, it.startMs.takeIf { timed }, it.endMs.takeIf { timed }, it.text, meaningOnly = it.via == "semantic")
                },
            )
        }
    }

    /**
     * The brain doesn't search typed entries, so the phone does: every line holding all of [q]'s
     * words, folded ([NameFold]) and without the punctuation around them ("Omar?"). Newest entry
     * first; no times.
     */
    fun typedHits(q: String, entries: List<Entry>): List<SearchHit> {
        val words = NameFold.fold(q).split(' ').map { word -> word.trim { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return entries
            .filter { it.kind == Kind.typed && !it.hidden }
            .sortedByDescending { it.recordedAt }
            .flatMap { entry ->
                entry.text.orEmpty().lines().mapIndexedNotNull { i, line ->
                    val folded = NameFold.fold(line)
                    if (words.all { it in folded }) SearchHit(entry.id, i, -1, -1, line.trim(), 0.0, "fts") else null
                }
            }
    }

    /**
     * A person or place filter with no query, from what the phone holds: the sentences that mention
     * each name in entries that mention them all, newest entry first. A sentence is linked only in
     * the very transcript that was analysed.
     */
    fun filterOnly(
        f: SearchFilters,
        entries: List<Entry>,
        analyses: Map<String, Analysis>,
        transcripts: Map<String, Transcript>,
        etags: Map<String, String?>,
        today: LocalDate,
        guesses: Map<String, MoodGuess>,
    ): List<HitGroup> {
        val wanted = listOfNotNull(f.person?.let { "person" to NameFold.fold(it) }, f.place?.let { "place" to NameFold.fold(it) })
        if (wanted.isEmpty()) return emptyList()
        val hits = entries.sortedByDescending { it.recordedAt }.flatMap { entry ->
            val analysis = analyses[entry.id] ?: return@flatMap emptyList()
            val found = wanted.map { name -> analysis.mentions.filter { it.kind to NameFold.fold(it.name) == name } }
            if (found.any { it.isEmpty() }) return@flatMap emptyList()
            val sentences = transcripts[entry.id]?.takeIf { etags[entry.id] == analysis.sourceEtag }?.sentences.orEmpty()
            found.flatten().map { it.sentenceIdx }.distinct().mapNotNull { i ->
                sentences.getOrNull(i)?.let { SearchHit(entry.id, i, it.startMs, it.endMs, it.text, 0.0, "fts") }
            }
        }
        return group(hits, entries.associateBy { it.id }, f, today, guesses)
    }

    fun sentenceCount(groups: List<HitGroup>): Int = groups.sumOf { it.hits.size }
}
