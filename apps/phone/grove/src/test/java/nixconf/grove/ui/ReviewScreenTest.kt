package nixconf.grove.ui

import java.time.LocalDate
import nixconf.grove.About
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStatus
import nixconf.grove.Kind
import nixconf.grove.analysisOf
import nixconf.grove.entryOn
import nixconf.grove.transcriptOf
import org.junit.Assert.assertEquals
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
        // Back from the current week (26 Dec - 1 Jan): the week before it.
        assertEquals(LocalDate.of(2026, 12, 19), reviewWeekOf(LocalDate.of(2026, 12, 19), today))
        // Forward into a week that reaches today is the current week again: null.
        assertNull(reviewWeekOf(LocalDate.of(2026, 12, 26), today))
        assertNull(reviewWeekOf(LocalDate.of(2027, 1, 2), today))
    }

    @Test
    fun ids_are_the_week_entries_and_the_tellings() {
        val range = About.Range("2026-12-21", "2026-12-27")
        val inWeek = entryOn(LocalDate.of(2026, 12, 22))
        val hidden = entryOn(LocalDate.of(2026, 12, 23), hidden = true)
        val before = entryOn(LocalDate.of(2026, 12, 20))
        val lateTelling = entryOn(LocalDate.of(2026, 12, 29), kind = Kind.typed, about = range, text = "the week")
        assertEquals(listOf(inWeek.id, lateTelling.id), reviewIds(listOf(inWeek, hidden, before, lateTelling), range))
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
