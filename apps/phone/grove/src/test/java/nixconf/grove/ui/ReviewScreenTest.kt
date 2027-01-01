package nixconf.grove.ui

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import nixconf.grove.About
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStatus
import nixconf.grove.Kind
import nixconf.grove.NameBook
import nixconf.grove.NameChoice
import nixconf.grove.NameDecision
import nixconf.grove.ReviewWeek
import nixconf.grove.analysisOf
import nixconf.grove.entryOn
import nixconf.grove.transcriptOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stands in for android.security.keystore.UserNotAuthenticatedException ([nixconf.grove.needsUnlock] matches by name). */
private class UserNotAuthenticatedException : Exception("locked")

class ReviewScreenTest {
    private val today = LocalDate.of(2027, 1, 1)

    @Test
    fun the_page_week_is_the_first_day_and_the_range_takes_the_last() {
        assertEquals(LocalDate.of(2026, 12, 20), reviewLastDay(LocalDate.of(2026, 12, 14), today))
        assertEquals(today, reviewLastDay(null, today))
    }

    @Test
    fun arrows_stop_at_the_current_week() {
        // No telling: the current week is the 7 days ending today, 26 Dec - 1 Jan.
        val currentFrom = LocalDate.parse(ReviewWeek.range(emptyList(), today).from)
        assertEquals(LocalDate.of(2026, 12, 19), reviewWeekOf(LocalDate.of(2026, 12, 19), currentFrom))
        assertNull(reviewWeekOf(LocalDate.of(2026, 12, 26), currentFrom))
        assertNull(reviewWeekOf(LocalDate.of(2027, 1, 2), currentFrom))
    }

    @Test
    fun the_current_week_can_be_a_telling_and_next_comes_back_to_it() {
        // Fri 1 Jan; a telling about 21-27 Dec recorded on the 27th is the current review.
        val told = About.Range("2026-12-21", "2026-12-27")
        val entries = listOf(entryOn(LocalDate.of(2026, 12, 27), hour = 19, kind = Kind.typed, about = told, text = "the week"))
        val current = ReviewWeek.range(entries, today)
        assertEquals(told, current)
        val currentFrom = LocalDate.parse(current.from)
        // Previous: the week of 14 Dec, which shows 14-20 Dec.
        val previous = reviewWeekOf(currentFrom.minusDays(7), currentFrom)
        assertEquals(LocalDate.of(2026, 12, 14), previous)
        val shown = ReviewWeek.range(entries, reviewLastDay(previous, today))
        assertEquals(About.Range("2026-12-14", "2026-12-20"), shown)
        // Next from there is the current page again (null), not a 21 Dec page showing the same range.
        assertNull(reviewWeekOf(LocalDate.parse(shown.from).plusDays(7), currentFrom))
    }

    @Test
    fun an_edit_after_a_failed_load_never_saves() = runBlocking {
        val saved = mutableListOf<NameBook>()
        val names = ReviewBook { saved += it; true }
        names.opened(OpenBook(NameBook().keep("place", "وادي دجلة", 1), readOnly = false))
        // Dropped, and the Undo still on screen when the screen stops.
        var previous: NameDecision? = null
        assertTrue(names.edit { previous = it.get("place", "وادي دجلة"); it.drop("place", "وادي دجلة", 2) })
        names.clear()
        // On the way back names.pdy won't open: an empty, read-only book.
        names.opened(OpenBook(NameBook(), readOnly = true))
        assertFalse(names.edit { it.set("place", "وادي دجلة", previous) })
        assertEquals(1, saved.size)
        assertEquals(NameChoice.drop, saved.single().get("place", "وادي دجلة")?.choice)
        assertEquals(OpenBook(NameBook(), readOnly = true), names.open.value)
    }

    @Test
    fun an_edit_after_the_screen_stopped_never_saves() = runBlocking {
        val saved = mutableListOf<NameBook>()
        val names = ReviewBook { saved += it; true }
        names.opened(OpenBook(NameBook(), readOnly = false))
        names.clear()
        assertFalse(names.edit { it.keep("person", "تيتا", 1) })
        assertTrue(saved.isEmpty())
        assertNull(names.open.value)
    }

    @Test
    fun a_failed_save_is_put_back() = runBlocking {
        val names = ReviewBook { false }
        val before = NameBook().keep("person", "Omar", 1)
        names.opened(OpenBook(before, readOnly = false))
        assertFalse(names.edit { it.drop("person", "Omar", 2) })
        assertEquals(before, names.open.value?.book)
    }

    @Test
    fun ids_are_the_week_entries_and_the_tellings() {
        val range = About.Range("2026-12-21", "2026-12-27")
        val inWeek = entryOn(LocalDate.of(2026, 12, 22))
        val hidden = entryOn(LocalDate.of(2026, 12, 23), hidden = true)
        val before = entryOn(LocalDate.of(2026, 12, 20))
        val lateTelling = entryOn(LocalDate.of(2026, 12, 29), kind = Kind.typed, about = range, text = "the week")
        val otherWeek = entryOn(LocalDate.of(2026, 12, 25), kind = Kind.spoken, about = About.Range("2026-12-14", "2026-12-20"))
        assertEquals(listOf(inWeek.id, lateTelling.id), reviewIds(listOf(inWeek, hidden, before, lateTelling, otherWeek), range))
    }

    @Test
    fun only_spoken_tellings_without_a_transcript_are_asked_about_again() {
        val range = About.Range("2026-12-21", "2026-12-27")
        val spoken = entryOn(LocalDate.of(2026, 12, 27), hour = 19, kind = Kind.spoken, about = range)
        val transcribed = entryOn(LocalDate.of(2026, 12, 27), hour = 20, kind = Kind.spoken, about = range)
        val typed = entryOn(LocalDate.of(2026, 12, 27), hour = 21, kind = Kind.typed, about = range, text = "the week")
        assertEquals(listOf(spoken.id), untranscribedTellings(listOf(spoken, transcribed, typed), setOf(transcribed.id)))
        assertEquals(emptyList<String>(), untranscribedTellings(listOf(transcribed, typed), setOf(transcribed.id)))
    }

    @Test
    fun one_unreadable_cache_does_not_stop_the_rest() {
        val logged = mutableListOf<String>()
        DiaryLog.sink = { _, msg -> logged += msg }
        val ids = listOf("a", "b", "c")
        val caches = readReviewCaches(
            ids,
            analysis = { if (it == "b") error("bad frame") else analysisOf() },
            transcript = { if (it == "a") throw IllegalArgumentException("bad json") else transcriptOf(it, "hi") },
            etag = { "\"$it\"" },
            status = { if (it == "c") EntryStatus("done", "deferred") else null },
        )
        assertEquals(setOf("a", "c"), caches.analyses.keys)
        assertEquals(setOf("b", "c"), caches.transcripts.keys)
        assertEquals("\"b\"", caches.etags["b"])
        assertEquals(mapOf("c" to EntryStatus("done", "deferred")), caches.statuses)
        // Class names only: never an id or what the failure said.
        assertEquals(2, logged.size)
        assertTrue(logged.none { "bad" in it || "\"" in it })
    }

    @Test
    fun a_lock_ends_the_read() {
        assertThrows(UserNotAuthenticatedException::class.java) {
            readReviewCaches(listOf("a"), { throw UserNotAuthenticatedException() }, { null }, { null }, { null })
        }
    }

    @Test
    fun the_telling_card_says_where_the_telling_is() {
        assertEquals(TellingNote.None, tellingNote(spoken = false, transcribed = false, paired = true, uploaded = false, offline = true))
        assertEquals(TellingNote.None, tellingNote(spoken = true, transcribed = true, paired = true, uploaded = true, offline = false))
        assertEquals(TellingNote.None, tellingNote(spoken = true, transcribed = false, paired = false, uploaded = false, offline = false))
        assertEquals(TellingNote.UploadsWhenBack, tellingNote(spoken = true, transcribed = false, paired = true, uploaded = false, offline = true))
        assertEquals(TellingNote.Transcribing, tellingNote(spoken = true, transcribed = false, paired = true, uploaded = true, offline = true))
        assertEquals(TellingNote.Transcribing, tellingNote(spoken = true, transcribed = false, paired = true, uploaded = false, offline = false))
    }
}
