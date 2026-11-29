package nixconf.phone.diary

import org.junit.Assert.assertEquals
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
    fun saved_after_recording_goes_to_mood() {
        val seenThisLaunch = Seen(started = true, entryId = "id-1")
        val (stage, seen) = nextStage(Stage.Recording, seenThisLaunch, RecState.Saved("id-1", 4000))
        assertEquals(Stage.Mood("id-1"), stage)
        assertEquals(seenThisLaunch, seen) // already had this id - normalising it is a no-op here
    }

    @Test
    fun saved_after_only_starting_goes_to_mood() {
        // StateFlow conflation can skip the Recording emission entirely (start() reaching
        // Saved quickly, e.g. a Stop queued while still Starting): this launch only ever saw
        // Starting, never captured an entry id - the eventual Saved must still be recognised
        // as this launch's own attempt (begin()'s exclusivity means there's no other
        // candidate), not treated as a stale value from some other launch.
        val seenThisLaunch = Seen(started = true, entryId = null)
        val (stage, seen) = nextStage(Stage.Recording, seenThisLaunch, RecState.Saved("id-1", 0))
        assertEquals(Stage.Mood("id-1"), stage)
        assertEquals(Seen(started = true, entryId = "id-1"), seen)
    }

    @Test
    fun failed_after_starting_shows_error() {
        // A failure before an entry even gets an id (store.create itself failing) only ever
        // follows Starting, never Recording - started alone must be enough.
        val seenThisLaunch = Seen(started = true, entryId = null)
        val (stage, _) = nextStage(Stage.Recording, seenThisLaunch, RecState.Failed(null, "boom"))
        assertEquals(Stage.Error("boom"), stage)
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
        val (stage, seen) = nextStage(Stage.Error("whatever"), afterAFailure, RecState.Starting)
        assertEquals(Stage.Recording, stage)
        assertEquals(Seen(started = true, entryId = null), seen)
    }

    @Test
    fun idle_never_changes_anything() {
        val stageAndSeen = Stage.Mood("id-1") to Seen(started = true, entryId = "id-1")
        val result = nextStage(stageAndSeen.first, stageAndSeen.second, RecState.Idle)
        assertEquals(stageAndSeen, result)
    }

    @Test
    fun about_survives_resaved_state_for_same_entry() {
        // Rotation on the About screen: the recreated LaunchedEffect re-derives the stage from
        // a state that is still Saved(id-1) - it must stay on About, not snap back to Mood.
        val seenThisLaunch = Seen(started = true, entryId = "id-1")
        val (stage, seen) = nextStage(Stage.About("id-1"), seenThisLaunch, RecState.Saved("id-1", 4000))
        assertEquals(Stage.About("id-1"), stage)
        assertEquals(seenThisLaunch, seen)
    }

    @Test
    fun mood_survives_resaved_state_for_same_entry() {
        val seenThisLaunch = Seen(started = true, entryId = "id-1")
        val (stage, seen) = nextStage(Stage.Mood("id-1"), seenThisLaunch, RecState.Saved("id-1", 4000))
        assertEquals(Stage.Mood("id-1"), stage)
        assertEquals(seenThisLaunch, seen)
    }

    @Test
    fun error_survives_refailed_state_for_same_attempt() {
        // Rotation on the Error screen re-delivers the same Failed: the error stays.
        val seenThisLaunch = Seen(started = true, entryId = null)
        val (stage, seen) = nextStage(Stage.Error("boom"), seenThisLaunch, RecState.Failed(null, "boom"))
        assertEquals(Stage.Error("boom"), stage)
        assertEquals(seenThisLaunch, seen)
    }
}
