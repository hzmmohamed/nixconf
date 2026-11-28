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
        assertEquals(seenThisLaunch, seen) // unchanged: Saved doesn't itself add to what's seen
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
}
