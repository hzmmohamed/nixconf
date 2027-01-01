package nixconf.grove

import java.time.LocalDate
import nixconf.grove.sync.Mention
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.SearchHit
import nixconf.grove.sync.ServerFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchModelTest {
    private val sun = LocalDate.of(2026, 12, 27)
    private val mon = sun.minusDays(6)
    private val sat = sun.minusDays(1)

    private val e1 = entryOn(mon)
    private val e2 = entryOn(sat)
    private val o1 = entryOn(sun.minusDays(40))
    private val entries = listOf(e1, e2, o1).associateBy { it.id }

    private fun hit(entry: Entry, idx: Int, via: String = "fts", startMs: Long = idx * 10_000L) =
        SearchHit(entry.id, idx, startMs, startMs + 8_000, "sentence $idx", 0.01, via)

    private fun group(hits: List<SearchHit>, f: SearchFilters = SearchFilters(), all: List<Entry> = listOf(e1, e2, o1), guesses: Map<String, MoodGuess> = emptyMap()) =
        SearchModel.group(hits, all.associateBy { it.id }, f, sun, guesses)

    @Test
    fun groups_by_entry_best_first_sentences_in_order() {
        val hits = listOf(hit(e2, 0, "both"), hit(e1, 0, "both"), hit(e2, 2, "semantic"), hit(o1, 0), hit(e2, 1, "semantic"))
        val g = SearchModel.group(hits, entries, SearchFilters(), sun, emptyMap())
        assertEquals(listOf(e2.id, e1.id, o1.id), g.map { it.entry.id })
        assertEquals(listOf(0, 1, 2), g[0].hits.map { it.sentenceIdx })
        assertEquals(listOf(false, true, true), g[0].hits.map { it.meaningOnly })
        assertEquals(GroupHit(1, 10_000, 18_000, "sentence 1", meaningOnly = true), g[0].hits[1])
        assertEquals(5, SearchModel.sentenceCount(g))
    }

    @Test
    fun date_filter_is_local_days() {
        val f = SearchFilters(date = DateFilter.Week)
        assertEquals(ServerFilters(from = "2026-12-20", to = "2026-12-28"), SearchModel.serverFilters(f, sun))
        assertEquals(mon..sun, SearchModel.localDays(f, sun))
        // Mon 21 00:30 in Cairo is Sun 20 22:30 UTC.
        val first = entryOn(mon, hour = 0, minute = 30)
        val before = entryOn(mon.minusDays(1), hour = 23)
        val g = group(listOf(hit(before, 0), hit(first, 0)), f, listOf(first, before))
        assertEquals(listOf(first.id), g.map { it.entry.id })
    }

    @Test
    fun server_filters_carry_kind_and_names_never_the_mood() {
        assertNull(SearchModel.localDays(SearchFilters(), sun))
        assertEquals(ServerFilters(), SearchModel.serverFilters(SearchFilters(mood = 2), sun))
        assertEquals(
            ServerFilters(kind = "spoken", person = "تيتا", place = "وادي دجلة"),
            SearchModel.serverFilters(SearchFilters(kind = Kind.spoken, person = "تيتا", place = "وادي دجلة"), sun),
        )
    }

    @Test
    fun mood_filter_uses_the_shown_mood() {
        val tapped = entryOn(mon, scale = 2)
        val guessed = entryOn(mon, hour = 11)
        val tappedOther = entryOn(mon, hour = 12, scale = 3)
        val none = entryOn(mon, hour = 13)
        val all = listOf(tapped, guessed, tappedOther, none)
        val guesses = mapOf(guessed.id to MoodGuess(2), tappedOther.id to MoodGuess(2))
        val g = group(all.map { hit(it, 0) }, SearchFilters(mood = 2), all, guesses)
        assertEquals(listOf(tapped.id, guessed.id), g.map { it.entry.id })
    }

    @Test
    fun hits_for_hidden_or_missing_entries_are_dropped() {
        val hidden = entryOn(mon, hidden = true)
        val gone = entryOn(mon, hour = 11)
        val typed = entryOn(sat, kind = Kind.typed, text = "الشقة")
        val g = group(
            listOf(hit(hidden, 0), hit(gone, 0), hit(typed, 0, startMs = -1), hit(e1, 0)),
            all = listOf(hidden, typed, e1),
        )
        assertEquals(listOf(typed.id, e1.id), g.map { it.entry.id })
        assertNull(g[0].hits[0].startMs)
        assertNull(g[0].hits[0].endMs)
    }

    @Test
    fun kind_and_name_filters_hold_for_typed_hits_too() {
        val typed = entryOn(sat, kind = Kind.typed, text = "الشقة")
        val hits = listOf(hit(typed, 0, startMs = -1), hit(e1, 0))
        assertEquals(listOf(e1.id), group(hits, SearchFilters(kind = Kind.spoken), listOf(typed, e1)).map { it.entry.id })
        assertEquals(listOf(typed.id), group(hits, SearchFilters(kind = Kind.typed), listOf(typed, e1)).map { it.entry.id })
        // A typed entry has no analysis, so it can't mention a name.
        assertEquals(listOf(e1.id), group(hits, SearchFilters(person = "تيتا"), listOf(typed, e1)).map { it.entry.id })
    }

    @Test
    fun typed_text_is_searched_on_the_phone() {
        val typed = entryOn(sat, kind = Kind.typed, text = "Signed nothing yet. لسه بفكر في الشقة.")
        val h = SearchModel.typedHits("الشقه", listOf(typed))
        assertEquals(1, h.size)
        assertEquals(-1L, h[0].startMs)
        assertEquals(-1L, h[0].endMs)
        assertEquals("fts", h[0].via)
        assertEquals(typed.id, h[0].entryId)
    }

    @Test
    fun a_typed_line_needs_every_word_newest_entry_first() {
        val older = entryOn(mon, kind = Kind.typed, text = "Omar called about the flat")
        val newer = entryOn(sat, kind = Kind.typed, text = "Flat viewing.\n\nOMAR likes the flat.")
        val hidden = entryOn(sat, kind = Kind.typed, text = "Omar, flat", hidden = true)
        val spoken = entryOn(sat, text = "Omar, flat")
        val h = SearchModel.typedHits("  flat   omar ", listOf(older, newer, hidden, spoken))
        assertEquals(listOf(newer.id, older.id), h.map { it.entryId })
        assertEquals(listOf("OMAR likes the flat.", "Omar called about the flat"), h.map { it.text })
        assertEquals(emptyList<SearchHit>(), SearchModel.typedHits("   ", listOf(older)))
    }

    @Test
    fun punctuation_on_a_query_word_is_not_searched_for() {
        val typed = entryOn(sat, kind = Kind.typed, text = "Omar called.\nلسه بفكر في الشقة")
        assertEquals(listOf(0), SearchModel.typedHits("Omar?", listOf(typed)).map { it.sentenceIdx })
        assertEquals(listOf(1), SearchModel.typedHits("الشقة؟", listOf(typed)).map { it.sentenceIdx })
        assertEquals(emptyList<SearchHit>(), SearchModel.typedHits(" ? ؟ ", listOf(typed)))
    }

    @Test
    fun a_person_filter_without_text_runs_offline() {
        val e4 = entryOn(sun)
        val stale = entryOn(sun, hour = 11)
        val teta = Mention("person", "تيتَا", 1)
        val analyses = mapOf(
            e2.id to analysisOf(mentions = arrayOf(teta, Mention("place", "وادي دجلة", 0))),
            e4.id to analysisOf(mentions = arrayOf(Mention("person", "تيتا", 0), teta)),
            stale.id to analysisOf(mentions = arrayOf(teta)),
            e1.id to analysisOf(mentions = arrayOf(Mention("place", "تيتا", 0))),
        )
        val all = listOf(e1, e2, e4, stale)
        val transcripts = all.associate { it.id to transcriptOf(it.id, "first", "second") }
        val etags: Map<String, String?> = all.associate { it.id to "\"R.1\"" } + (stale.id to "\"R.2\"")
        fun run(f: SearchFilters) = SearchModel.filterOnly(f, all, analyses, transcripts, etags, sun, emptyMap())

        val g = run(SearchFilters(person = "تيتا"))
        assertEquals(listOf(e4.id, e2.id), g.map { it.entry.id })
        assertEquals(listOf(GroupHit(0, 0, 8_000, "first", false), GroupHit(1, 10_000, 18_000, "second", false)), g[0].hits)
        assertEquals(listOf("second"), g[1].hits.map { it.text })

        // Both names: the entry must mention each, and every such sentence is a hit.
        val both = run(SearchFilters(person = "تيتا", place = "وادي دجلة"))
        assertEquals(listOf(e2.id), both.map { it.entry.id })
        assertEquals(listOf(0, 1), both[0].hits.map { it.sentenceIdx })

        assertEquals(emptyList<HitGroup>(), run(SearchFilters(person = "تيتا", mood = 2)))
        assertEquals(emptyList<HitGroup>(), run(SearchFilters(person = "تيتا", kind = Kind.typed)))
        assertEquals(emptyList<HitGroup>(), run(SearchFilters()))
    }
}
