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
    private val on = ready.copy(owned = true, ruleOn = true)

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
        // The last end waits out the grace (a rotation, a handoff), then turns quiet off.
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Spoken, on))
        assertFalse(s.capturing)
        assertEquals(QuietAction.Deactivate, s.settle(on))
    }

    @Test
    fun sessions_ignore_repeats_and_unknown_ends() {
        val s = QuietSessions()
        // The recording's state collector sees an end before any start (Idle at init).
        assertEquals(QuietAction.None, s.end(CaptureKind.Spoken, on))
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Spoken, ready))
        assertEquals(QuietAction.None, s.begin(CaptureKind.Spoken, on))
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Spoken, on))
        assertEquals(QuietAction.Deactivate, s.settle(on))
        assertEquals(QuietAction.None, s.end(CaptureKind.Spoken, ready))
        // A settle with no end waiting does nothing.
        assertEquals(QuietAction.None, s.settle(on))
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
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Spoken, ready))
        assertTrue("kept through the grace", s.paused)
        assertEquals(QuietAction.None, s.settle(ready))
        assertFalse(s.paused)
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Spoken, ready))
    }

    @Test
    fun paused_session_end_still_turns_off_what_it_owns() {
        // Belt and braces: if the rule is somehow Grove's while switched off, the end clears it.
        val s = QuietSessions()
        s.begin(CaptureKind.Spoken, ready)
        s.setPaused(true, on)
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Spoken, on))
        assertEquals(QuietAction.Deactivate, s.settle(on))
    }

    @Test
    fun a_rotation_keeps_quiet_on_without_a_blink() {
        // The screen's session ends and begins again within the grace: nothing is switched.
        val s = QuietSessions()
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Typed, ready))
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Typed, on))
        assertEquals(QuietAction.None, s.begin(CaptureKind.Typed, on))
        assertTrue(s.capturing)
        // The grace running out later finds a capture again: nothing to do.
        assertEquals(QuietAction.None, s.settle(on))
        assertTrue(s.capturing)
    }

    @Test
    fun a_rotation_keeps_the_users_off_choice() {
        val s = QuietSessions()
        s.begin(CaptureKind.Typed, ready)
        assertEquals(QuietAction.Deactivate, s.setPaused(true, on))
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Typed, ready))
        // Back within the grace: still off, and it stays off.
        assertEquals(QuietAction.None, s.begin(CaptureKind.Typed, ready))
        assertTrue(s.paused)
        assertEquals(QuietAction.None, s.settle(ready))
        assertTrue(s.paused)
    }

    @Test
    fun the_paper_loop_handing_over_to_the_recording_keeps_quiet() {
        val s = QuietSessions()
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Paper, ready))
        // The loop's screen stops as the record screen covers it; the recording opens the mic.
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Paper, on))
        assertEquals(QuietAction.None, s.begin(CaptureKind.Spoken, on))
        assertEquals(QuietAction.None, s.settle(on))
    }

    @Test
    fun the_grace_is_short() {
        assertTrue(QuietSessions.END_GRACE_MS in 1_000L..3_000L)
    }

    @Test
    fun the_failsafes_hold_through_the_grace() {
        // Nothing captures while an end waits out its grace: an app start, the watchdog and a
        // crash all still lift what Grove owns.
        val s = QuietSessions()
        s.begin(CaptureKind.Spoken, ready)
        s.end(CaptureKind.Spoken, on)
        assertEquals(QuietAction.Deactivate, s.appStart(owned = true))
        assertEquals(WatchdogStep.Lift, QuietWatchdog.onFire(owned = true, capturing = s.capturing))
    }

    @Test
    fun the_rule_state_is_read_not_assumed() {
        // Not Grove's: never on as far as the chip goes.
        assertFalse(QuietRule.on(owned = false, ruleState = true, filterAll = false, sinceActivateMs = null))
        // API 35+: the rule's own state. The user ended it from the DND tile: off.
        assertFalse(QuietRule.on(owned = true, ruleState = false, filterAll = false, sinceActivateMs = null))
        assertTrue(QuietRule.on(owned = true, ruleState = true, filterAll = false, sinceActivateMs = null))
        // API 31-34: the interruption filter back to "all" means the rule is off.
        assertFalse(QuietRule.on(owned = true, ruleState = null, filterAll = true, sinceActivateMs = null))
        assertTrue(QuietRule.on(owned = true, ruleState = null, filterAll = false, sinceActivateMs = null))
        // Just switched on: Android may not report it yet.
        assertTrue(QuietRule.on(owned = true, ruleState = false, filterAll = true, sinceActivateMs = 300))
        assertFalse(QuietRule.on(owned = true, ruleState = false, filterAll = true, sinceActivateMs = QuietRule.SETTLE_MS))
    }

    @Test
    fun a_rule_the_user_ended_counts_as_switched_off() {
        val s = QuietSessions()
        s.begin(CaptureKind.Typed, ready)
        // Seen off while still owned: the user ended it from the DND tile.
        assertTrue(s.observe(owned = true, ruleOn = false))
        assertTrue(s.paused)
        // A rotation afterwards doesn't switch it back on behind the user's back.
        s.end(CaptureKind.Typed, on.copy(ruleOn = false))
        assertEquals(QuietAction.None, s.begin(CaptureKind.Typed, on.copy(ruleOn = false)))
        // The chip turns it back on: owned already, but the rule is off, so it is switched on.
        assertEquals(QuietAction.Activate, s.setPaused(false, on.copy(ruleOn = false)))
        // On and owned: nothing to notice; not capturing: nothing either.
        assertFalse(s.observe(owned = true, ruleOn = true))
        assertFalse(QuietSessions().observe(owned = true, ruleOn = false))
    }

    @Test
    fun sessions_failsafe_counts_live_captures() {
        val s = QuietSessions()
        assertEquals(QuietAction.Deactivate, s.appStart(on))
        s.begin(CaptureKind.Paper, ready)
        assertEquals(QuietAction.None, s.appStart(on))
    }

    @Test
    fun watchdog_lifts_a_rule_nothing_captures_for() {
        // A kill the crash handler never saw (low memory, ANR, native crash): the alarm starts a
        // fresh process, where nothing captures, so the rule goes off.
        assertEquals(WatchdogStep.Lift, QuietWatchdog.onFire(owned = true, capturing = false))
        // Still recording (or writing): try again later.
        assertEquals(WatchdogStep.Rearm, QuietWatchdog.onFire(owned = true, capturing = true))
        // Grove owns nothing (it ended, the chip switched it off, the user's own DND): stop.
        assertEquals(WatchdogStep.Lapse, QuietWatchdog.onFire(owned = false, capturing = false))
        assertEquals(WatchdogStep.Lapse, QuietWatchdog.onFire(owned = false, capturing = true))
    }

    @Test
    fun watchdog_retries_a_lift_that_failed() {
        assertEquals(WatchdogStep.Rearm, QuietWatchdog.afterLift(stillOwned = true))
        assertEquals(WatchdogStep.Lapse, QuietWatchdog.afterLift(stillOwned = false))
    }

    @Test
    fun watchdog_fires_within_a_quarter_hour() {
        assertTrue(QuietWatchdog.INTERVAL_MS in 5 * 60_000L..15 * 60_000L)
    }

    @Test
    fun failsafe_decides_from_owned_alone() {
        // The locked-boot failsafe can't read the setting (credential-encrypted): it needs none.
        assertEquals(QuietAction.Deactivate, QuietPolicy.onAppStart(owned = true, capturing = false))
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(owned = true, capturing = true))
        assertEquals(QuietAction.None, QuietPolicy.onAppStart(owned = false, capturing = false))
        val s = QuietSessions()
        assertEquals(QuietAction.Deactivate, s.appStart(owned = true))
        s.begin(CaptureKind.Typed, ready)
        assertEquals(QuietAction.None, s.appStart(owned = true))
    }

    @Test
    fun a_rule_the_user_ended_is_switched_off_before_on_again() {
        // Android 15+ may ignore an app's STATE_TRUE for a rule it still thinks the app has on:
        // seen off while owned (ended from the DND tile), Grove sends STATE_FALSE first.
        assertTrue(QuietRule.offFirst(owned = true, ruleOn = false))
        assertFalse(QuietRule.offFirst(owned = true, ruleOn = true))
        // Not Grove's yet: a plain switch-on.
        assertFalse(QuietRule.offFirst(owned = false, ruleOn = false))
    }

    @Test
    fun a_begin_right_after_the_user_ended_the_rule_keeps_it_off() {
        // Ended from the DND tile, then a rotation within one refresh tick: the begin itself
        // sees the rule off while owned and counts it as the user's "off".
        val s = QuietSessions()
        assertEquals(QuietAction.Activate, s.begin(CaptureKind.Typed, ready))
        assertEquals(QuietAction.Settle, s.end(CaptureKind.Typed, on.copy(ruleOn = false)))
        assertEquals(QuietAction.None, s.begin(CaptureKind.Typed, on.copy(ruleOn = false)))
        assertTrue(s.paused)
        // While another capture is live, too.
        val t = QuietSessions()
        t.begin(CaptureKind.Spoken, ready)
        assertEquals(QuietAction.None, t.begin(CaptureKind.Typed, on.copy(ruleOn = false)))
        assertTrue(t.paused)
        // A first capture with a stale owned (a dead process's) still switches it on.
        assertEquals(QuietAction.Activate, QuietSessions().begin(CaptureKind.Typed, on.copy(ruleOn = false)))
    }

    @Test
    fun switching_the_setting_off_ends_what_grove_owns() {
        // "Quiet while capturing" off means "don't silence me": now, not at the session's end.
        assertEquals(QuietAction.Deactivate, QuietPolicy.onSettingOff(owned = true))
        assertEquals(QuietAction.None, QuietPolicy.onSettingOff(owned = false))
    }
}
