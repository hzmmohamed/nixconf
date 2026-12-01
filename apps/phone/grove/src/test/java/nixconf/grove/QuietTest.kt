package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Quiet mode (spec §3 goals 4-6, §5): Grove's own DND rule while capturing. The two bugs this
// guards against: the phone left silent after a crash or kill, and Grove turning off a DND the
// user had turned on themselves.
class QuietTest {
    private val ready = QuietState(granted = true, enabled = true, userFilterActive = false, owned = false)
    private val on = ready.copy(owned = true)

    @Test
    fun activates_on_start_when_granted_and_enabled() {
        assertEquals(QuietAction.Activate, QuietPolicy.onCaptureStart(ready))
        assertEquals(QuietAction.None, QuietPolicy.onCaptureStart(ready.copy(enabled = false)))
        // Already Grove's: nothing to do.
        assertEquals(QuietAction.None, QuietPolicy.onCaptureStart(on))
    }

    @Test
    fun user_dnd_is_left_alone() {
        val userDnd = ready.copy(userFilterActive = true)
        assertEquals(QuietAction.None, QuietPolicy.onCaptureStart(userDnd))
        // Grove never took it, so the end must not turn the user's DND off.
        assertEquals(QuietAction.None, QuietPolicy.onCaptureEnd(userDnd))
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(userDnd, capturing = false))
    }

    @Test
    fun deactivates_only_what_it_owns() {
        assertEquals(QuietAction.Deactivate, QuietPolicy.onCaptureEnd(on))
        assertEquals(QuietAction.None, QuietPolicy.onCaptureEnd(ready))
        // Owned wins over everything else at the end: a revoked grant or the setting switched
        // off mid-session must not leave the phone silent.
        assertEquals(QuietAction.Deactivate, QuietPolicy.onCaptureEnd(on.copy(granted = false, enabled = false)))
    }

    @Test
    fun not_granted_does_nothing() {
        val denied = ready.copy(granted = false)
        assertEquals(QuietAction.None, QuietPolicy.onCaptureStart(denied))
        assertEquals(QuietAction.None, QuietPolicy.onCaptureEnd(denied))
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(denied, capturing = false))
    }

    @Test
    fun failsafe_turns_off_owned_rule_when_nothing_records() {
        // Grove killed while quiet: the next start (app, service, boot) finds owned set.
        assertEquals(QuietAction.Deactivate, QuietPolicy.onAppStart(on, capturing = false))
        assertEquals(QuietAction.Deactivate, QuietPolicy.onAppStart(on.copy(granted = false), capturing = false))
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(ready, capturing = false))
    }

    @Test
    fun failsafe_keeps_rule_while_capturing() {
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(on, capturing = true))
        // An app start never turns quiet on by itself.
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(ready, capturing = true))
    }

    @Test
    fun crash_lifts_quiet_then_delegates() {
        val calls = mutableListOf<String>()
        var seen: Pair<Thread, Throwable>? = null
        val previous = Thread.UncaughtExceptionHandler { t, e ->
            calls += "previous"
            seen = t to e
        }
        val handler = liftingQuietOnCrash(previous) { calls += "lift" }
        val thread = Thread.currentThread()
        val error = IllegalStateException("boom")
        handler.uncaughtException(thread, error)
        assertEquals(listOf("lift", "previous"), calls)
        assertEquals(thread to error, seen)
    }

    @Test
    fun crash_delegates_even_if_lifting_throws() {
        var seen: Throwable? = null
        val previous = Thread.UncaughtExceptionHandler { _, e -> seen = e }
        val error = RuntimeException("boom")
        liftingQuietOnCrash(previous) { throw SecurityException("no access") }.uncaughtException(Thread.currentThread(), error)
        assertEquals(error, seen)
        // No previous handler: lifting still runs, nothing throws.
        var lifted = false
        liftingQuietOnCrash(null) { lifted = true }.uncaughtException(Thread.currentThread(), error)
        assertTrue(lifted)
    }

    @Test
    fun sessions_overlap_until_the_last_ends() {
        val s = QuietSessions()
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Typed, ready))
        assertTrue(s.capturing)
        // A recording starting while Write is open: already Grove's.
        assertEquals(QuietAction.None, s.begin(CaptureKind.Spoken, on))
        assertEquals(QuietAction.None, s.end(CaptureKind.Typed, on))
        assertTrue(s.capturing)
        assertEquals(QuietAction.Deactivate, s.end(CaptureKind.Spoken, on))
        assertFalse(s.capturing)
    }

    @Test
    fun sessions_ignore_repeats_and_unknown_ends() {
        val s = QuietSessions()
        // The recording's state collector sees an end before any start (Idle at init).
        assertEquals(QuietAction.None, s.end(CaptureKind.Spoken, on))
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Spoken, ready))
        assertEquals(QuietAction.None, s.begin(CaptureKind.Spoken, on))
        assertEquals(QuietAction.Deactivate, s.end(CaptureKind.Spoken, on))
        assertEquals(QuietAction.None, s.end(CaptureKind.Spoken, ready))
    }

    @Test
    fun paused_chip_switches_quiet_off_and_on_mid_session() {
        val s = QuietSessions()
        // Not capturing: the chip isn't there, nothing happens.
        assertEquals(QuietAction.None, s.setPaused(true, ready))
        assertFalse(s.paused)

        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Spoken, ready))
        assertEquals(QuietAction.Deactivate, s.setPaused(true, on))
        assertTrue(s.paused)
        // Another capture starting while switched off stays loud.
        assertEquals(QuietAction.None, s.begin(CaptureKind.Typed, ready))
        assertEquals(QuietAction.Activate, s.setPaused(false, ready))
        assertFalse(s.paused)

        // The pause lasts the session only.
        s.setPaused(true, on)
        s.end(CaptureKind.Typed, ready)
        assertEquals(QuietAction.None, s.end(CaptureKind.Spoken, ready))
        assertFalse(s.paused)
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Spoken, ready))
    }

    @Test
    fun paused_session_end_still_turns_off_what_it_owns() {
        // Belt and braces: if the rule is somehow Grove's while switched off, the end clears it.
        val s = QuietSessions()
        s.begin(CaptureKind.Spoken, ready)
        s.setPaused(true, on)
        assertEquals(QuietAction.Deactivate, s.end(CaptureKind.Spoken, on))
    }

    @Test
    fun sessions_failsafe_counts_live_captures() {
        val s = QuietSessions()
        assertEquals(QuietAction.Deactivate, s.appStart(on))
        s.begin(CaptureKind.Paper, ready)
        assertEquals(QuietAction.None, s.appStart(on))
    }
}
