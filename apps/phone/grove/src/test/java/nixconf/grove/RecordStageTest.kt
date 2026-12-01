package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordStageTest {
    @Test
    fun stale_saved_is_ignored_until_this_launch_starts() {
        // This launch has seen nothing yet (e.g. it just opened, or begin() was refused and
        // the shared state is still whatever the *previous* recording left behind): a Saved
        // for an entry this launch never itself saw reach Recording must not move the stage.
        val (stage, seen) = nextStage(Stage.Recording, Seen(), RecState.Saved("old-id", 1234))
        assertEquals(Stage.Recording, stage)
        assertEquals(Seen(), seen)
    }

    @Test
    fun saved_after_recording_goes_to_wrap_up() {
        val seenThisLaunch = Seen(started = true, entryId = "id-1")
        val (stage, seen) = nextStage(Stage.Recording, seenThisLaunch, RecState.Saved("id-1", 4000))
        assertEquals(Stage.WrapUp("id-1", 4000), stage)
        assertEquals(seenThisLaunch, seen) // already had this id - normalising it is a no-op here
    }

    @Test
    fun saved_after_only_starting_goes_to_wrap_up() {
        // StateFlow conflation can skip the Recording emission entirely (start() reaching
        // Saved quickly, e.g. a Stop queued while still Starting): this launch only ever saw
        // Starting, never captured an entry id - the eventual Saved must still be recognised
        // as this launch's own attempt (begin()'s exclusivity means there's no other
        // candidate), not treated as a stale value from some other launch.
        val seenThisLaunch = Seen(started = true, entryId = null)
        val (stage, seen) = nextStage(Stage.Recording, seenThisLaunch, RecState.Saved("id-1", 0))
        assertEquals(Stage.WrapUp("id-1", 0), stage)
        assertEquals(Seen(started = true, entryId = "id-1"), seen)
    }

    @Test
    fun failed_after_starting_shows_error() {
        // A failure before an entry even gets an id (store.create itself failing) only ever
        // follows Starting, never Recording - started alone must be enough.
        val seenThisLaunch = Seen(started = true, entryId = null)
        val (stage, _) = nextStage(Stage.Recording, seenThisLaunch, RecState.Failed(null, "boom", FailReason.Mic))
        assertEquals(Stage.Error(FailReason.Mic), stage)
    }

    @Test
    fun failed_before_anything_seen_is_ignored() {
        val (stage, seen) = nextStage(Stage.Recording, Seen(), RecState.Failed(null, "stale"))
        assertEquals(Stage.Recording, stage)
        assertEquals(Seen(), seen)
    }

    @Test
    fun starting_resets_any_previously_seen_entry_id() {
        val afterAFailure = Seen(started = true, entryId = "old-id")
        val (stage, seen) = nextStage(Stage.Error(FailReason.Start), afterAFailure, RecState.Starting)
        assertEquals(Stage.Recording, stage)
        assertEquals(Seen(started = true, entryId = null), seen)
    }

    @Test
    fun discarded_closes_only_its_own_launch() {
        assertTrue(cancelledThisLaunch(Seen(started = true, entryId = "id-1"), RecState.Discarded("id-1")))
        assertTrue(cancelledThisLaunch(Seen(started = true, entryId = null), RecState.Discarded("id-1")))
        assertFalse(cancelledThisLaunch(Seen(), RecState.Discarded("old-id"))) // stale, from before
        assertFalse(cancelledThisLaunch(Seen(started = true, entryId = "id-2"), RecState.Discarded("id-1")))
        assertFalse(cancelledThisLaunch(Seen(started = true, entryId = "id-1"), RecState.Saved("id-1", 4000)))
        // The stage itself never moves on a Discarded.
        val seen = Seen(started = true, entryId = "id-1")
        assertEquals(Stage.Recording to seen, nextStage(Stage.Recording, seen, RecState.Discarded("id-1")))
    }

    @Test
    fun idle_never_changes_anything() {
        val stageAndSeen = Stage.WrapUp("id-1", 4000) to Seen(started = true, entryId = "id-1")
        val result = nextStage(stageAndSeen.first, stageAndSeen.second, RecState.Idle)
        assertEquals(stageAndSeen, result)
    }

    @Test
    fun wrap_up_survives_resaved_state_for_same_entry() {
        // Rotation on the wrap-up: the recreated LaunchedEffect re-derives the stage from a
        // state that is still Saved(id-1) - it must stay where it is.
        val seenThisLaunch = Seen(started = true, entryId = "id-1")
        val (stage, seen) = nextStage(Stage.WrapUp("id-1", 4000), seenThisLaunch, RecState.Saved("id-1", 4000))
        assertEquals(Stage.WrapUp("id-1", 4000), stage)
        assertEquals(seenThisLaunch, seen)
    }

    @Test
    fun a_new_entry_replaces_an_old_wrap_up() {
        // Recorded again from the same launch after a wrap-up: the new Saved is a new sheet.
        val seenThisLaunch = Seen(started = true, entryId = "id-2")
        val (stage, _) = nextStage(Stage.WrapUp("id-1", 4000), seenThisLaunch, RecState.Saved("id-2", 9000))
        assertEquals(Stage.WrapUp("id-2", 9000), stage)
    }

    @Test
    fun error_survives_refailed_state_for_same_attempt() {
        // Rotation on the Error screen re-delivers the same Failed: the error stays.
        val seenThisLaunch = Seen(started = true, entryId = null)
        val (stage, seen) = nextStage(Stage.Error(FailReason.Mic), seenThisLaunch, RecState.Failed(null, "boom", FailReason.Mic))
        assertEquals(Stage.Error(FailReason.Mic), stage)
        assertEquals(seenThisLaunch, seen)
    }

    @Test
    fun stage_survives_its_saved_form() {
        for (stage in listOf(Stage.Recording, Stage.WrapUp("01M7Q5CQG00VKP61JMHXG1PGJ8", 3_240), Stage.Error(FailReason.NoKey))) {
            val (kind, payload) = stage.encode()
            assertEquals(stage, decodeStage(kind, payload))
        }
        assertEquals(Stage.Recording, decodeStage("wrapUp", "garbled"))
    }

    @Test
    fun paused_shows_paused_even_when_this_launch_saw_nothing() {
        // A paused entry is live, never stale: a launch whose begin() it refused shows it.
        val (stage, seen) = nextStage(Stage.Recording, Seen(), RecState.Paused("id-1", 4000))
        assertEquals(Stage.Paused("id-1", 4000), stage)
        assertEquals(Seen(started = true, entryId = "id-1"), seen)
    }

    @Test
    fun stop_from_paused_wraps_up_and_cancel_closes() {
        val (paused, seen) = nextStage(Stage.Recording, Seen(), RecState.Paused("id-1", 4000))
        assertEquals(Stage.WrapUp("id-1", 4000), nextStage(paused, seen, RecState.Saved("id-1", 4000)).first)
        assertTrue(cancelledThisLaunch(seen, RecState.Discarded("id-1")))
        assertEquals(Stage.Recording, nextStage(paused, seen, RecState.Recording("id-1", 0L, 0f)).first)
    }

    @Test
    fun paused_stage_survives_its_saved_form() {
        val stage = Stage.Paused("01M7Q5CQG00VKP61JMHXG1PGJ8", 3_240)
        val (kind, payload) = stage.encode()
        assertEquals(stage, decodeStage(kind, payload))
        assertEquals(Stage.Recording, decodeStage("paused", "garbled"))
    }
}
