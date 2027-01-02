package nixconf.grove

import java.time.LocalDate
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.Mention
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.Transcript
import nixconf.grove.ui.moodDays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewModelTest {
    // Week Mon 21 - Sun 27 Dec 2026.
    private val mon = LocalDate.of(2026, 12, 21)
    private val tue = mon.plusDays(1)
    private val wed = mon.plusDays(2)
    private val thu = mon.plusDays(3)
    private val fri = mon.plusDays(4)
    private val sat = mon.plusDays(5)
    private val sun = mon.plusDays(6)
    private val week = About.Range("2026-12-21", "2026-12-27")
    private val etag = "\"R.1\""

    private fun person(name: String, sentence: Int = 0) = Mention("person", name, sentence)

    private fun analysed(vararg mentions: Mention): Analysis = analysisOf(etag, null, *mentions)

    private fun telling(date: LocalDate = sun, kind: Kind = Kind.typed, text: String? = null, about: About.Range = week, hidden: Boolean = false) =
        entryOn(date, hour = 19, kind = kind, about = about, text = text, hidden = hidden)

    /** Every analysed entry has a transcript that matches it, unless [etags] says otherwise. */
    private fun input(
        entries: List<Entry>,
        analyses: Map<Entry, Analysis> = emptyMap(),
        transcripts: Map<Entry, Transcript> = analyses.keys.associateWith { transcriptOf(it.id, "first ${it.id}", "second ${it.id}") },
        etags: Map<Entry, String> = transcripts.keys.associateWith { etag },
        statuses: Map<Entry, EntryStatus> = emptyMap(),
        book: NameBook = NameBook(),
        today: LocalDate = sun,
    ) = ReviewInput(
        entries,
        analyses.mapKeys { it.key.id },
        transcripts.mapKeys { it.key.id },
        etags.mapKeys { it.key.id },
        statuses.mapKeys { it.key.id },
        book,
        today,
    )

    @Test
    fun range_is_the_last_seven_days_without_a_telling() = assertEquals(week, ReviewWeek.range(emptyList(), sun))

    @Test
    fun range_follows_a_telling_recorded_this_week() {
        val about = About.Range("2026-12-20", "2026-12-26")
        val older = telling(fri, about = About.Range("2026-12-19", "2026-12-25"))
        val newest = telling(sat, kind = Kind.spoken, about = about)
        val ignored = listOf(
            telling(sun, about = week, hidden = true),
            entryOn(sun, kind = Kind.paper, about = week),
        )
        assertEquals(about, ReviewWeek.range(listOf(newest, older) + ignored, mon.plusDays(7)))
        // Seven days on, it is no longer this week's.
        assertEquals(About.Range("2026-12-27", "2027-01-02"), ReviewWeek.range(listOf(newest), LocalDate.of(2027, 1, 2)))
    }

    @Test
    fun review_of_an_earlier_week_uses_that_week() {
        val earlier = About.Range("2026-12-14", "2026-12-20")
        val weekStart = LocalDate.of(2026, 12, 14)
        val entries = listOf(entryOn(weekStart), telling(sun))
        assertEquals(earlier, ReviewWeek.range(entries, weekStart.plusDays(6)))
        assertEquals(earlier, reviewView(input(entries, today = weekStart.plusDays(6))).range)
    }

    @Test
    fun a_late_telling_about_an_earlier_week_does_not_take_over() {
        val late = telling(LocalDate.of(2026, 12, 14), about = About.Range("2026-12-07", "2026-12-13"))
        assertEquals(About.Range("2026-12-14", "2026-12-20"), ReviewWeek.range(listOf(late), LocalDate.of(2026, 12, 20)))
    }

    @Test
    fun tellings_are_those_about_the_range_oldest_first() {
        val first = telling(sat, kind = Kind.spoken)
        val added = telling(sun)
        val others = listOf(
            telling(sun, about = About.Range("2026-12-14", "2026-12-20")),
            telling(sun, hidden = true),
            entryOn(sun),
        )
        assertEquals(listOf(first, added), ReviewWeek.tellings(listOf(added, first) + others, week))
    }

    @Test
    fun came_up_needs_two_entries_and_ignores_the_telling() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val c = entryOn(fri)
        val d = entryOn(sat)
        val told = telling(kind = Kind.spoken)
        val v = reviewView(
            input(
                listOf(d, c, b, a, told),
                mapOf(
                    a to analysed(person("تيتا"), person("Sara")),
                    b to analysed(person("تيتَا"), person("تيتا", 1), person("Omar", 1)),
                    c to analysed(person("Omar")),
                    d to analysed(person("تيتآ")),
                    told to analysed(person("نور"), person("نور", 1)),
                ),
            ),
        )
        assertEquals(listOf("تيتا", "Omar"), v.cameUp.map { it.shown })
        assertEquals(listOf(3, 2), v.cameUp.map { it.entryIds.size })
        val teta = v.cameUp.first()
        assertEquals(listOf(a.id, b.id, d.id), teta.entryIds)
        assertEquals(listOf(tue, thu, sat), teta.days)
        assertEquals(listOf("first ${a.id}", "first ${b.id}", "first ${d.id}"), teta.sources.map { it.text })
        assertEquals(Source(b.id, b.recordedAt, b.zone, 0, 8_000, "first ${b.id}"), teta.sources[1])
        assertEquals(NameState.Suggested, teta.state)
        assertEquals(emptyList<NameItem>(), v.placesEvents)
        assertEquals(4, v.entryCount)
        assertEquals(listOf(told), v.tellings)
    }

    @Test
    fun a_telling_about_another_week_is_not_an_entry_of_this_one() {
        val a = entryOn(tue, scale = 3)
        val b = entryOn(thu)
        val lastWeek = telling(fri, kind = Kind.spoken, about = About.Range("2026-12-14", "2026-12-20"))
        val v = reviewView(
            input(
                listOf(a, b, lastWeek),
                mapOf(
                    a to analysed(person("Omar")),
                    b to analysed(person("Omar"), Mention("place", "الشقة", 1)),
                    lastWeek to analysed(person("Omar"), Mention("place", "the Corniche", 0), Mention("event", "خطوبة كريم", 1)),
                ),
            ),
        )
        assertEquals(week, v.range)
        assertEquals(2, v.entryCount)
        assertEquals(listOf(listOf(a.id, b.id)), v.cameUp.map { it.entryIds })
        assertEquals(listOf("الشقة"), v.placesEvents.map { it.shown })
        assertEquals(emptyList<Entry>(), v.tellings)
        assertEquals(listOf(0, 1, 0, 1, 0, 0, 0), v.moodDays.map { it.entries })
    }

    @Test
    fun themes_repeat_like_people_and_kinds_do_not_mix() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val v = reviewView(
            input(
                listOf(a, b),
                mapOf(
                    a to analysed(Mention("theme", "الشقة", 0), person("نور")),
                    b to analysed(Mention("theme", "الشقه", 0), Mention("theme", "نور", 1)),
                ),
            ),
        )
        assertEquals(listOf("theme" to "الشقة"), v.cameUp.map { it.kind to it.shown })
    }

    @Test
    fun places_and_events_show_once_in_order_of_first_mention() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val v = reviewView(
            input(
                listOf(b, a),
                mapOf(
                    a to analysed(Mention("event", "خطوبة كريم", 1), Mention("place", "الكوربة", 0)),
                    b to analysed(Mention("place", "the Corniche", 0), Mention("place", "الكوربة", 1)),
                ),
            ),
        )
        assertEquals(listOf("الكوربة", "خطوبة كريم", "the Corniche"), v.placesEvents.map { it.shown })
        assertEquals(listOf(a.id, b.id), v.placesEvents.first().entryIds)
        assertEquals(emptyList<NameItem>(), v.cameUp)
    }

    @Test
    fun a_kept_name_is_solid_and_a_dropped_one_is_gone() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val book = NameBook().keep("person", "تيتَا", at = 1).drop("place", "وادي دجلة", at = 2)
        val analyses = mapOf(
            a to analysed(person("تيتا"), Mention("place", "وادي دجلة", 1)),
            b to analysed(person("تيتا"), Mention("place", "وادى دجله", 1)),
        )
        val v = reviewView(input(listOf(a, b), analyses, book = book))
        assertEquals(listOf("تيتَا" to NameState.Kept), v.cameUp.map { it.shown to it.state })
        assertEquals(emptyList<NameItem>(), v.placesEvents)
    }

    @Test
    fun came_up_caps_at_six() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val eight = (1..8).map { person("name $it") }.toTypedArray()
        val v = reviewView(input(listOf(a, b), mapOf(a to analysed(*eight), b to analysed(*eight))))
        assertEquals((1..6).map { "name $it" }, v.cameUp.map { it.shown })
        assertEquals(listOf("name 7", "name 8"), v.cameUpMore.map { it.shown })
    }

    @Test
    fun hidden_entries_and_other_weeks_are_left_out() {
        val inside = entryOn(mon, hour = 0, minute = 30)
        val before = entryOn(mon.minusDays(1), hour = 23, minute = 30)
        val hidden = entryOn(tue, hidden = true)
        val place = Mention("place", "الكوربة", 0)
        val v = reviewView(input(listOf(inside, before, hidden), listOf(inside, before, hidden).associateWith { analysed(place) }))
        assertEquals(listOf(inside.id), v.placesEvents.single().entryIds)
        assertEquals(1, v.entryCount)
    }

    @Test
    fun a_mention_from_another_transcript_links_no_sentence() {
        val a = entryOn(tue)
        val analyses = mapOf(a to analysed(Mention("place", "الكوربة", 0)))
        val v = reviewView(input(listOf(a), analyses, etags = mapOf(a to "\"R.2\"")))
        val s = v.placesEvents.single().sources.single()
        assertNull(s.text)
        assertNull(s.startMs)
        assertNull(s.endMs)
        assertEquals(a.id, s.entryId)
    }

    @Test
    fun a_mention_past_the_transcript_or_without_one_links_no_sentence() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val analyses = mapOf(
            a to analysed(Mention("place", "الكوربة", 2)),
            b to analysed(Mention("place", "the Corniche", -1)),
        )
        val v = reviewView(input(listOf(a, b), analyses))
        assertEquals(listOf(null, null), v.placesEvents.map { it.sources.single().text })
        val bare = reviewView(input(listOf(a), mapOf(a to analysed(Mention("place", "الكوربة", 0))), transcripts = emptyMap()))
        assertNull(bare.placesEvents.single().sources.single().text)
    }

    @Test
    fun not_told_waits_for_the_tellings_text() {
        val a = entryOn(tue)
        val analyses = mapOf(a to analysed(Mention("place", "الكوربة", 0)))
        val spoken = telling(kind = Kind.spoken)
        assertEquals(NotTold.Waiting, reviewView(input(listOf(a), analyses)).notTold)
        assertEquals(NotTold.Waiting, reviewView(input(listOf(a, spoken), analyses)).notTold)
    }

    @Test
    fun not_told_lists_what_the_telling_left_out() {
        val a = entryOn(tue)
        val b = entryOn(thu)
        val told = telling(text = "كلمت تيتا أخيراً")
        val v = reviewView(input(listOf(a, b, told), listOf(a, b).associateWith { analysed(person("تيتا"), person("Omar", 1)) }))
        val items = (v.notTold as NotTold.Items).items
        assertEquals(listOf("Omar"), items.map { it.first.shown })
        assertEquals("second ${a.id}", items.single().second.text)
    }

    @Test
    fun not_told_reads_a_spoken_tellings_transcript_and_mentions() {
        val a = entryOn(tue)
        val told = telling(kind = Kind.spoken)
        val analyses = mapOf(
            a to analysed(
                Mention("place", "الكوربة", 0),
                Mention("place", "the Corniche", 0),
                Mention("event", "خطوبة كريم", 1),
            ),
            // The telling's own analysis heard the event, though the words differ.
            told to analysed(Mention("event", "خطوبه كريم", 0)),
        )
        val transcripts = mapOf(a to transcriptOf(a.id, "x", "y"), told to transcriptOf(told.id, "Walked along THE CORNICHE"))
        val v = reviewView(input(listOf(a, told), analyses, transcripts))
        assertEquals(listOf("الكوربة"), (v.notTold as NotTold.Items).items.map { it.first.shown })
    }

    @Test
    fun not_told_takes_the_first_linked_sentence_and_caps_at_six() {
        val unlinked = entryOn(tue)
        val linked = entryOn(thu)
        val told = telling(text = "nothing much")
        val places = (1..7).map { Mention("place", "place $it", 0) }.toTypedArray()
        val analyses = mapOf(
            unlinked to analysed(*places, Mention("place", "never linked", 0)),
            linked to analysed(*places),
        )
        val v = reviewView(input(listOf(unlinked, linked, told), analyses, etags = mapOf(unlinked to "\"R.2\"", linked to etag)))
        val items = (v.notTold as NotTold.Items).items
        assertEquals((1..6).map { "place $it" }, items.map { it.first.shown })
        assertEquals(List(6) { linked.id }, items.map { it.second.entryId })
    }

    @Test
    fun statuses_become_notes() {
        val queued = entryOn(mon)
        val running = entryOn(tue)
        val deferred = entryOn(wed)
        val failed = entryOn(thu)
        val untranscribed = entryOn(fri)
        val done = entryOn(sat)
        val told = telling(kind = Kind.spoken)
        val lastWeek = entryOn(mon.minusDays(1))
        val statuses = mapOf(
            queued to EntryStatus("done", "queued"),
            running to EntryStatus("done", "running"),
            deferred to EntryStatus("done", "deferred"),
            failed to EntryStatus("done", "failed"),
            untranscribed to EntryStatus("failed", null),
            done to EntryStatus("done", "done"),
            told to EntryStatus("done", "running"),
            lastWeek to EntryStatus("failed", "failed"),
        )
        val v = reviewView(input(statuses.keys.reversed(), statuses = statuses))
        assertEquals(
            listOf(
                EntryNote(queued, Note.Reading),
                EntryNote(running, Note.Reading),
                EntryNote(deferred, Note.WaitingForGpu),
                EntryNote(failed, Note.CouldNotRead),
                EntryNote(untranscribed, Note.CouldNotRead),
                EntryNote(told, Note.Reading),
            ),
            v.notes,
        )
    }

    @Test
    fun mood_days_cover_the_range_with_guesses() {
        val tapped = entryOn(tue, scale = 4)
        val guessed = entryOn(thu)
        // The telling is about the week, not part of it: its mood marks no day.
        val told = entryOn(sun, kind = Kind.typed, scale = 1, about = week)
        val analyses = mapOf(guessed to analysisOf(etag, MoodGuess(2)))
        val v = reviewView(input(listOf(tapped, guessed, told), analyses))
        assertEquals(moodDays(listOf(tapped, guessed), mon, sun, mapOf(guessed.id to MoodGuess(2))), v.moodDays)
        assertEquals(7, v.moodDays.size)
        assertEquals(listOf(false, false, false, true, false, false, false), v.moodDays.map { it.guess })
    }
}
