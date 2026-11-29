package nixconf.phone.ime

import nixconf.phone.engine.Engine
import nixconf.phone.session.DictationSession
import nixconf.phone.session.SessionState
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelLayoutTest {
    @Test fun idle_has_no_flanks() = assertEquals(Flank.NONE to Flank.NONE, flanks(SessionState.Idle, false))
    @Test fun recording_cancel_and_keep_on() = assertEquals(Flank.CANCEL to Flank.KEEP_ON, flanks(SessionState.Recording(null, 0), false))
    @Test fun finishing_stop_waiting_and_switch_after() = assertEquals(Flank.STOP_WAITING to Flank.SWITCH_AFTER, flanks(SessionState.Finishing(null), false))
    @Test fun done_undo_and_copy() = assertEquals(Flank.UNDO to Flank.COPY, flanks(SessionState.Done("x"), false))
    @Test fun kept_with_text_insert_and_copy() = assertEquals(Flank.INSERT to Flank.COPY, flanks(SessionState.Kept(draft(text = "x"), DictationSession.FIELD_CHANGED), false))
    @Test fun kept_without_text_retry_only() {
        assertEquals(Flank.RETRY to Flank.NONE, flanks(SessionState.Kept(draft(text = null), DictationSession.NO_SERVER), false))
        assertEquals(Flank.NONE to Flank.NONE, flanks(SessionState.Kept(draft(text = null), DictationSession.NO_SERVER), retrying = true))
    }
    @Test fun kept_no_speech_nothing_undone_copy_only() {
        assertEquals(Flank.NONE to Flank.NONE, flanks(SessionState.Kept(draft(text = null), DictationSession.NO_SPEECH), false))
        assertEquals(Flank.NONE to Flank.COPY, flanks(SessionState.Kept(draft(text = "x"), DictationSession.UNDONE), false))
    }

    @Test fun headline_idle_peeks_the_newest_draft_unless_dismissed() {
        val old = draft(id = "a", text = "older", createdMs = 1)
        val new = draft(id = "b", text = "newer", createdMs = 2)
        assertEquals(Headline.Peek(new), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(old, new), emptySet()))
        assertEquals(Headline.Peek(old), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(old, new), setOf("b")))
        assertEquals(Headline.Status("Tap to dictate"), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(old, new), setOf("a", "b")))
    }
    @Test fun peeked_is_the_newest_not_dismissed() {
        val old = draft(id = "a", text = "an older note", createdMs = 1)
        val new = draft(id = "b", text = "a newer note", createdMs = 2)
        assertEquals(new, peeked(listOf(old, new), emptySet()))
        assertEquals(old, peeked(listOf(new, old), setOf("b")))
        assertEquals(null, peeked(listOf(old, new), setOf("a", "b")))
    }
    @Test fun headline_untranscribed_draft_still_peeks() {
        val d = draft(id = "a", text = null)
        assertEquals(Headline.Peek(d), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(d), emptySet()))
    }
    @Test fun headline_kept_ignores_dismissal() {
        val d = draft(id = "a", text = "x")
        assertEquals(Headline.Kept("Saved as draft (field changed)", "x"), headline(SessionState.Kept(d, DictationSession.FIELD_CHANGED), FieldKind.TEXT, false, listOf(d), setOf("a")))
    }
    @Test fun headline_active_and_done_and_password() {
        assertEquals(Headline.Status("Finishing 1 of 3 · butternut"), headline(SessionState.Finishing(butternut, 1, 3), FieldKind.TEXT, false, emptyList(), emptySet()))
        assertEquals(Headline.Typed("hi"), headline(SessionState.Done("hi"), FieldKind.TEXT, false, emptyList(), emptySet()))
        assertEquals(Headline.NoDictation, headline(SessionState.Idle, FieldKind.PASSWORD, false, listOf(draft()), emptySet()))
        assertEquals(Headline.NoDictation, headline(SessionState.Idle, FieldKind.DIARY, false, listOf(draft()), emptySet()))
        // The incognito idle line still shows (no draft kept there).
        assertEquals(Headline.Status("Tap to dictate · incognito, no draft kept"), headline(SessionState.Idle, FieldKind.TEXT, true, emptyList(), emptySet()))
    }
    @Test fun headline_numeric_field_keeps_its_hint_over_a_pending_draft() {
        // The hint says dictated words may not fit: the peek must not hide it.
        assertEquals(Headline.Status("Number field: dictated words may not fit"), headline(SessionState.Idle, FieldKind.NUMERIC, false, listOf(draft()), emptySet()))
    }
    @Test fun headline_incognito_text_field_still_peeks() {
        val d = draft(id = "a", text = "an invented note")
        assertEquals(Headline.Peek(d), headline(SessionState.Idle, FieldKind.TEXT, true, listOf(d), emptySet()))
    }
    @Test fun headline_recording_shows_elapsed_time() {
        assertEquals(
            Headline.Status("0:05 · on phone"),
            headline(SessionState.Recording(Engine.Local, 0), FieldKind.TEXT, false, emptyList(), emptySet(), elapsedMs = 5_000),
        )
    }
    @Test fun headline_recording_in_a_password_field_still_shows_controls() {
        assertEquals(
            Headline.Status("0:05 · on phone"),
            headline(SessionState.Recording(Engine.Local, 0), FieldKind.PASSWORD, false, emptyList(), emptySet(), elapsedMs = 5_000),
        )
    }
    @Test fun third_row() {
        assertEquals(ThirdRow.CHIPS, thirdRow(SessionState.Idle, false))
        assertEquals(ThirdRow.CHIPS, thirdRow(SessionState.Done("x"), false))
        assertEquals(ThirdRow.SUMMARY, thirdRow(SessionState.Recording(null, 0), false))
        assertEquals(ThirdRow.SUMMARY, thirdRow(SessionState.Finishing(null), false))
        assertEquals(ThirdRow.EMPTY, thirdRow(SessionState.Idle, true))
    }
    @Test fun password_field_gets_no_dictation_after_a_session_too() {
        // R3: only a live recording or transcription keeps the controls there.
        assertEquals(Headline.NoDictation, headline(SessionState.Kept(draft(), DictationSession.FIELD_CHANGED), FieldKind.PASSWORD, false, emptyList(), emptySet()))
        assertEquals(Headline.NoDictation, headline(SessionState.Done("x"), FieldKind.PASSWORD, false, emptyList(), emptySet()))
    }
    @Test fun background_recording_seen_from_a_password_field_shows_the_summary() =
        assertEquals(ThirdRow.SUMMARY, thirdRow(SessionState.Recording(null, 0), noDictation = false))
    @Test fun offered_hides_nothing_heard_and_sorts_newest_first() {
        val heard = draft(id = "a", createdMs = 1)
        val nothing = draft(id = "b", createdMs = 2, error = DictationSession.NOTHING_HEARD)
        val newer = draft(id = "c", createdMs = 3)
        assertEquals(listOf(newer, heard), offered(listOf(heard, nothing, newer)))
    }
}
