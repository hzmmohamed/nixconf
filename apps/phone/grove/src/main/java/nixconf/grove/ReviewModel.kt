package nixconf.grove

import java.time.LocalDate
import java.time.format.DateTimeParseException
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.Mention
import nixconf.grove.sync.Transcript
import nixconf.grove.ui.StripDay
import nixconf.grove.ui.moodDays

// What the weekly Review shows, worked out from what the phone already holds. It words nothing
// itself: a name as spoken, a count, a day, or one of the user's own sentences.

/** The week under review and what was told about it. A telling is a spoken or typed entry about that range. */
object ReviewWeek {
    /**
     * The range of the newest telling recorded in the 7 days ending [today] whose range reaches
     * into them; without one, those 7 days. For an earlier week, [today] is its last day.
     */
    fun range(entries: List<Entry>, today: LocalDate): About.Range {
        val from = today.minusDays(6)
        val told = entries
            .filter { it.canTell() && it.recordedOn() in from..today }
            .sortedByDescending { it.recordedAt }
            .firstNotNullOfOrNull { entry ->
                // A late telling about an earlier week must not pull this one back onto it.
                (entry.about as? About.Range)?.takeIf { LocalDate.parse(it.to) >= from }
            }
        return told ?: About.Range(from.toString(), today.toString())
    }

    /** The tellings about [range], oldest first. */
    fun tellings(entries: List<Entry>, range: About.Range): List<Entry> =
        entries.filter { it.canTell() && it.about == range }.sortedBy { it.recordedAt }

    /** [from]..[to] as a range, or null unless both are YYYY-MM-DD dates with [from] not after [to]. */
    fun rangeOf(from: String?, to: String?): About.Range? {
        if (from == null || to == null) return null
        val start = try {
            LocalDate.parse(from)
        } catch (e: DateTimeParseException) {
            return null
        }
        val end = try {
            LocalDate.parse(to)
        } catch (e: DateTimeParseException) {
            return null
        }
        return if (start <= end) About.Range(start.toString(), end.toString()) else null
    }

    /** A telling about any week: never one of a week's entries, even of the week it was recorded in. */
    fun isTelling(entry: Entry): Boolean = entry.canTell() && entry.about is About.Range

    private fun Entry.canTell() = !hidden && (kind == Kind.spoken || kind == Kind.typed)
}

/** The brain's status words for one entry's transcript and analysis. */
data class EntryStatus(val transcript: String?, val analysis: String?)

/** [analyses], [transcripts], [transcriptEtags] and [statuses] are by entry id. */
data class ReviewInput(
    val entries: List<Entry>,
    val analyses: Map<String, Analysis>,
    val transcripts: Map<String, Transcript>,
    val transcriptEtags: Map<String, String?>,
    val statuses: Map<String, EntryStatus>,
    val book: NameBook,
    val today: LocalDate,
)

/** Where a name came up. The sentence and its times are null when it can't be told which one it was. */
data class Source(val entryId: String, val recordedAt: Long, val zone: String, val startMs: Long?, val endMs: Long?, val text: String?)

enum class NameState { Kept, Suggested }

/** One name in the week. [entryIds], [days] and [sources] are oldest first; [sources] has one per entry. */
data class NameItem(
    val kind: String,
    val shown: String,
    val folded: String,
    val state: NameState,
    val entryIds: List<String>,
    val days: List<LocalDate>,
    val sources: List<Source>,
)

/** "Not in your telling". */
sealed interface NotTold {
    /** No telling has any text yet, so there is nothing to compare with. */
    data object Waiting : NotTold

    data class Items(val items: List<Pair<NameItem, Source>>) : NotTold
}

enum class Note { Reading, WaitingForGpu, CouldNotRead }

data class EntryNote(val entry: Entry, val note: Note)

/** [entryCount] and [moodDays] are of the week's entries, which no telling is, whatever week it is about. */
data class ReviewView(
    val range: About.Range,
    val tellings: List<Entry>,
    val moodDays: List<StripDay>,
    val entryCount: Int,
    val cameUp: List<NameItem>,
    val cameUpMore: List<NameItem>,
    val placesEvents: List<NameItem>,
    val notTold: NotTold,
    val notes: List<EntryNote>,
)

private val repeatKinds = setOf("person", "theme")
private val onceKinds = setOf("place", "event")
private const val CAME_UP_SHOWN = 6
private const val NOT_TOLD_SHOWN = 6

fun reviewView(input: ReviewInput): ReviewView {
    val range = ReviewWeek.range(input.entries, input.today)
    val from = LocalDate.parse(range.from)
    val to = LocalDate.parse(range.to)
    val tellings = ReviewWeek.tellings(input.entries, range)
    val week = input.entries
        .filter { entry -> !entry.hidden && !ReviewWeek.isTelling(entry) && entry.journalDay()?.let { it in from..to } == true }
        .sortedBy { it.recordedAt }

    // In order of first mention, which the sort below keeps for names in as many entries.
    val names = names(week, input)
    val repeated = names.filter { it.kind in repeatKinds && it.entryIds.size >= 2 }.sortedByDescending { it.entryIds.size }
    val placesEvents = names.filter { it.kind in onceKinds }

    return ReviewView(
        range = range,
        tellings = tellings,
        moodDays = moodDays(
            week, from, to,
            week.mapNotNull { entry -> input.analyses[entry.id]?.moodGuess?.let { entry.id to it } }.toMap(),
        ),
        entryCount = week.size,
        cameUp = repeated.take(CAME_UP_SHOWN),
        cameUpMore = repeated.drop(CAME_UP_SHOWN),
        placesEvents = placesEvents,
        notTold = notTold(tellings, repeated + placesEvents, input),
        notes = (week + tellings).sortedBy { it.recordedAt }.mapNotNull { entry ->
            input.statuses[entry.id]?.note()?.let { EntryNote(entry, it) }
        },
    )
}

/** The names [week]'s analyses mention, one per kind and folded name, without the dropped ones. */
private fun names(week: List<Entry>, input: ReviewInput): List<NameItem> {
    val found = LinkedHashMap<Pair<String, String>, MutableList<Pair<Entry, Mention>>>()
    for (entry in week) {
        val mentions = input.analyses[entry.id]?.mentions.orEmpty().sortedBy { it.sentenceIdx }
        for (mention in mentions.distinctBy { it.kind to NameFold.fold(it.name) }) {
            found.getOrPut(mention.kind to NameFold.fold(mention.name)) { mutableListOf() }.add(entry to mention)
        }
    }
    return found.mapNotNull { (key, at) ->
        val (kind, folded) = key
        val decision = input.book.get(kind, folded)
        if (decision?.choice == NameChoice.drop) return@mapNotNull null
        val kept = decision?.takeIf { it.choice == NameChoice.keep }
        NameItem(
            kind = kind,
            shown = kept?.shown ?: at.first().second.name,
            folded = folded,
            state = if (kept == null) NameState.Suggested else NameState.Kept,
            entryIds = at.map { it.first.id },
            days = at.mapNotNull { it.first.journalDay() }.distinct().sorted(),
            sources = at.map { (entry, mention) -> source(entry, mention, input) },
        )
    }
}

/** [mention]'s sentence is linked only in the very transcript that was analysed: re-transcription moves sentences. */
private fun source(entry: Entry, mention: Mention, input: ReviewInput): Source {
    val analysed = input.analyses[entry.id]?.sourceEtag
    val sentence = input.transcripts[entry.id]
        ?.takeIf { input.transcriptEtags[entry.id] == analysed }
        ?.sentences?.getOrNull(mention.sentenceIdx)
    return Source(entry.id, entry.recordedAt, entry.zone, sentence?.startMs, sentence?.endMs, sentence?.text)
}

/** Of [names], those no telling says, in its words or its analysis, each with a sentence that does. */
private fun notTold(tellings: List<Entry>, names: List<NameItem>, input: ReviewInput): NotTold {
    val texts = tellings.mapNotNull { telling ->
        telling.text?.takeIf { telling.kind == Kind.typed }
            ?: input.transcripts[telling.id]?.sentences?.joinToString(" ") { it.text }
    }
    if (texts.isEmpty()) return NotTold.Waiting
    val said = NameFold.fold(texts.joinToString(" "))
    val mentioned = tellings.flatMap { input.analyses[it.id]?.mentions.orEmpty() }.map { NameFold.fold(it.name) }.toSet()
    return NotTold.Items(
        names
            .filter { it.folded !in mentioned && it.folded !in said }
            .mapNotNull { name -> name.sources.firstOrNull { it.text != null }?.let { name to it } }
            .take(NOT_TOLD_SHOWN),
    )
}

private fun EntryStatus.note(): Note? = when {
    transcript == "failed" || analysis == "failed" -> Note.CouldNotRead
    analysis == "deferred" -> Note.WaitingForGpu
    analysis == "queued" || analysis == "running" -> Note.Reading
    else -> null
}
