package nixconf.grove

import java.time.LocalDate
import nixconf.grove.sync.Mention
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.SearchHit
import nixconf.grove.sync.SearchOutcome
import nixconf.grove.sync.SearchResponse
import nixconf.grove.ui.FilterName
import nixconf.grove.ui.SearchSession
import nixconf.grove.ui.SearchState
import nixconf.grove.ui.filterNames
import nixconf.grove.ui.filterSheetCounts
import nixconf.grove.ui.matchRanges
import nixconf.grove.ui.namedEntries
import nixconf.grove.ui.searchState
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSessionTest {
    private val sun = LocalDate.of(2026, 12, 27)
    private val e1 = entryOn(sun.minusDays(6))
    private val e2 = entryOn(sun.minusDays(1), scale = 4)
    private val hits = listOf(SearchHit(e1.id, 0, 21_000, 29_000, "نور قالت إن الشقة اللي في الكوربة لسه فاضية", 0.1, "fts"))
    private val local = SearchModel.group(hits, mapOf(e1.id to e1), SearchFilters(), sun, emptyMap())

    @Test fun blank_query_without_names_is_idle() = assertEquals(SearchState.Idle, searchState("  ", SearchFilters(), null, emptyList()))

    @Test fun a_name_filter_alone_uses_the_local_groups() = assertEquals(SearchState.Results(local, false), searchState("", SearchFilters(person = "تيتا"), null, local))

    @Test fun a_name_filter_alone_with_nothing_is_empty() = assertEquals(SearchState.Empty(false), searchState("", SearchFilters(place = "الكوربة"), null, emptyList()))

    @Test fun unreachable_is_offline() = assertEquals(SearchState.Offline, searchState("الشقة", SearchFilters(), SearchOutcome.Unreachable, emptyList()))

    @Test fun not_paired_is_not_paired() = assertEquals(SearchState.NotPaired, searchState("الشقة", SearchFilters(), SearchOutcome.NotPaired, emptyList()))

    @Test fun a_query_not_answered_yet_is_searching() = assertEquals(SearchState.Searching, searchState("الشقة", SearchFilters(), null, emptyList()))

    @Test
    fun semantic_false_is_words_only() {
        val answered = SearchOutcome.Answered(SearchResponse(hits, semantic = false))
        assertEquals(SearchState.Results(local, wordsOnly = true), searchState("الشقة", SearchFilters(), answered, local))
        val both = SearchOutcome.Answered(SearchResponse(hits, semantic = true))
        assertEquals(SearchState.Results(local, wordsOnly = false), searchState("الشقة", SearchFilters(), both, local))
    }

    @Test
    fun no_hits_is_empty_and_keeps_words_only() {
        val answered = SearchOutcome.Answered(SearchResponse(emptyList(), semantic = false))
        assertEquals(SearchState.Empty(true), searchState("الشقة", SearchFilters(), answered, emptyList()))
    }

    @Test
    fun clear_drops_everything() {
        val session = SearchSession()
        session.query = "الشقة"
        session.filters = SearchFilters(person = "تيتا")
        session.state = SearchState.Results(local, false)
        session.guesses = mapOf(e1.id to MoodGuess(2))
        session.analyses = mapOf(e1.id to analysisOf())
        session.clear()
        assertEquals("", session.query)
        assertEquals(SearchFilters(), session.filters)
        assertEquals(SearchState.Idle, session.state)
        assertEquals(emptyMap<String, MoodGuess>(), session.guesses)
        assertEquals(null, session.analyses)
    }

    @Test
    fun kept_names_first_then_suggestions_folded_once_without_dropped_ones() {
        val analyses = listOf(
            analysisOf(mentions = arrayOf(Mention("person", "تيتا", 0), Mention("person", "نور", 1), Mention("place", "الكوربة", 2))),
            analysisOf(mentions = arrayOf(Mention("person", "تيتَا", 0), Mention("person", "Omar", 1), Mention("person", "كريم", 2))),
            analysisOf(mentions = arrayOf(Mention("person", "نور", 0), Mention("person", "Teta", 3))),
        )
        val book = NameBook().keep("person", "تيتا", 1).drop("person", "كريم", 2)
        assertEquals(
            listOf(FilterName("تيتا", kept = true), FilterName("نور", kept = false), FilterName("Omar", kept = false), FilterName("Teta", kept = false)),
            filterNames("person", analyses, book),
        )
        assertEquals(listOf(FilterName("الكوربة", kept = false)), filterNames("place", analyses, book))
    }

    @Test
    fun named_entries_need_every_name_and_the_other_filters() {
        val typed = entryOn(sun, kind = Kind.typed, text = "تيتا")
        val hidden = entryOn(sun, hidden = true)
        val analyses = mapOf(
            e1.id to analysisOf(guess = MoodGuess(2), mentions = arrayOf(Mention("person", "تيتا", 0), Mention("place", "الكوربة", 1))),
            e2.id to analysisOf(mentions = arrayOf(Mention("person", "تيتآ", 0))),
            hidden.id to analysisOf(mentions = arrayOf(Mention("person", "تيتا", 0))),
        )
        val all = listOf(e1, e2, typed, hidden)
        assertEquals(listOf(e2.id, e1.id), namedEntries(SearchFilters(person = "تيتا"), all, analyses, sun).map { it.id })
        assertEquals(listOf(e1.id), namedEntries(SearchFilters(person = "تيتا", place = "الكوربة"), all, analyses, sun).map { it.id })
        assertEquals(listOf(e1.id), namedEntries(SearchFilters(person = "تيتا", mood = 2), all, analyses, sun).map { it.id })
        assertEquals(listOf(e2.id), namedEntries(SearchFilters(person = "تيتا", date = DateFilter.Week, mood = 4), all, analyses, sun).map { it.id })
    }

    @Test
    fun the_sheet_counts_each_pick_once() {
        val analyses = mapOf(
            e1.id to analysisOf(mentions = arrayOf(Mention("person", "تيتا", 0), Mention("person", "Omar", 1))),
            e2.id to analysisOf(mentions = arrayOf(Mention("person", "تيتآ", 0))),
        )
        val names = listOf(FilterName("تيتا", kept = true), FilterName("Omar", kept = false))
        val counts = filterSheetCounts("person", names, selected = "نور", SearchFilters(place = "الكوربة"), listOf(e1, e2), analyses, sun)
        assertEquals(mapOf<String?, Int>(null to 0, "تيتا" to 0, "Omar" to 0, "نور" to 0), counts)
        val unfiltered = filterSheetCounts("person", names, selected = null, SearchFilters(person = "Omar"), listOf(e1, e2), analyses, sun)
        assertEquals(mapOf<String?, Int>(null to 2, "تيتا" to 2, "Omar" to 1), unfiltered)
    }

    @Test
    fun matches_are_found_folded_and_mark_the_original_text() {
        val text = "روحت أشوف الشقة اللي في الكوربة"
        val r = matchRanges(text, "الشقه")
        assertEquals(listOf("الشقة"), r.map { text.substring(it) })
        // A diacritic inside the word is marked with it; a hamza form matches the bare alef.
        val marked = "تيتَا قالت"
        assertEquals(listOf("تيتَا"), matchRanges(marked, "تيتا").map { marked.substring(it) })
        assertEquals(listOf("أشوف"), matchRanges(text, "اشوف").map { text.substring(it) })
        // Every word, in text order; case folded; nothing for a blank query.
        val mixed = "The rent is a bit high, the RENT."
        assertEquals(listOf("rent", "RENT"), matchRanges(mixed, "Rent").map { mixed.substring(it) })
        assertEquals(listOf("The", "rent", "the", "RENT"), matchRanges(mixed, "rent the").map { mixed.substring(it) })
        assertEquals(emptyList<IntRange>(), matchRanges(mixed, "  "))
    }
}
