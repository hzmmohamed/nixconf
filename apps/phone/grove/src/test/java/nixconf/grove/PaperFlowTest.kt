package nixconf.grove

import java.time.LocalDate
import nixconf.grove.ui.PaperEvent
import nixconf.grove.ui.PaperFlow
import nixconf.grove.ui.PaperFlowState
import nixconf.grove.ui.PaperStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperFlowTest {
    private val today = LocalDate.of(2026, 12, 1)
    private val spring = WrittenOns.season(2019, Season.spring, guess = true)

    /** Runs [events] from [from]; returns the end state and what each event wrote to the entry. */
    private fun run(from: PaperFlowState, vararg events: PaperEvent): Pair<PaperFlowState, List<WrittenOn>> {
        var state = from
        val written = mutableListOf<WrittenOn>()
        for (e in events) {
            PaperFlow.saves(state, e)?.let { written += it }
            state = PaperFlow.next(state, e)
        }
        return state to written
    }

    @Test
    fun first_entry_defaults_to_today() {
        val (state, written) = run(PaperFlowState.start, PaperEvent.Shots("e1"), PaperEvent.ReadDone("e1", today))
        assertEquals(PaperStep.WrittenOn, state.step)
        assertEquals("e1", state.entryId)
        assertEquals(WrittenOns.day(today), state.writtenOn)
        assertFalse(state.writtenOn!!.guess)
        assertNull(state.previous)
        assertTrue("nothing is written before Save", written.isEmpty())
        assertFalse("no previous entry, so no Save, next", PaperFlow.canSaveNext(state))
    }

    @Test
    fun next_entry_prefills_previous_written_on() {
        val (saved, written) = run(
            PaperFlowState.start,
            PaperEvent.Shots("e1"),
            PaperEvent.ReadDone("e1", today),
            PaperEvent.Pick(spring),
            PaperEvent.Save(spring),
        )
        assertEquals(PaperStep.Saved, saved.step)
        assertEquals(listOf(spring), written)

        val (fresh, _) = run(saved, PaperEvent.NextEntry)
        assertEquals(PaperFlowState(PaperStep.Photos, null, null, spring), fresh)

        val (second, _) = run(fresh, PaperEvent.Shots("e2"), PaperEvent.ReadDone("e2", today))
        assertEquals(PaperStep.WrittenOn, second.step)
        assertEquals("e2", second.entryId)
        assertEquals(spring, second.writtenOn)
    }

    @Test
    fun abandon_before_confirm_leaves_null() {
        val (state, written) = run(
            PaperFlowState.start,
            PaperEvent.Shots("e1"),
            PaperEvent.ReadDone("e1", today),
            PaperEvent.Pick(spring),
            PaperEvent.Abandon,
        )
        assertTrue("the prefill and the pick are never written", written.isEmpty())
        assertEquals(PaperStep.Photos, state.step)
        assertNull(state.entryId)
        assertNull(state.writtenOn)
        // Leaving from the camera or the read-aloud step writes nothing either.
        assertTrue(run(PaperFlowState.start, PaperEvent.Shots("e1"), PaperEvent.Abandon).second.isEmpty())
    }

    @Test
    fun photos_only_entry_is_kept() {
        // The reading was cancelled (or skipped), but the photos made the entry: it goes on to be dated.
        val (state, written) = run(PaperFlowState.start, PaperEvent.Shots("e1"), PaperEvent.ReadDone("e1", today), PaperEvent.Save(WrittenOns.day(today)))
        assertEquals(PaperStep.Saved, state.step)
        assertEquals("e1", state.entryId)
        assertEquals(listOf(WrittenOns.day(today)), written)
        // Nothing photographed and the reading cancelled: no entry is left, back to the camera.
        val (empty, _) = run(PaperFlowState.start, PaperEvent.SkipPhotos, PaperEvent.ReadDone(null, today))
        assertEquals(PaperFlowState.start, empty)
    }

    @Test
    fun save_next_skips_saved_when_unchanged() {
        val first = run(PaperFlowState.start, PaperEvent.Shots("e1"), PaperEvent.ReadDone("e1", today), PaperEvent.Pick(spring), PaperEvent.Save(spring), PaperEvent.NextEntry).first
        val dating = run(first, PaperEvent.SkipPhotos, PaperEvent.ReadDone("e2", today)).first
        assertTrue(PaperFlow.canSaveNext(dating))

        val (next, written) = run(dating, PaperEvent.SaveNext(spring))
        assertEquals(listOf(spring), written)
        assertEquals(PaperFlowState(PaperStep.Photos, null, null, spring), next)
    }

    @Test
    fun save_next_is_not_offered_when_changed() {
        val first = run(PaperFlowState.start, PaperEvent.Shots("e1"), PaperEvent.ReadDone("e1", today), PaperEvent.Pick(spring), PaperEvent.Save(spring), PaperEvent.NextEntry).first
        val changed = run(first, PaperEvent.Shots("e2"), PaperEvent.ReadDone("e2", today), PaperEvent.Pick(WrittenOns.day(LocalDate.of(2019, 4, 14)))).first
        assertFalse(PaperFlow.canSaveNext(changed))
        val (same, written) = run(changed, PaperEvent.SaveNext(changed.writtenOn!!))
        assertEquals(changed, same)
        assertTrue(written.isEmpty())
        // Changing back to the previous one offers it again; the guess flag counts as a change.
        assertTrue(PaperFlow.canSaveNext(PaperFlow.next(changed, PaperEvent.Pick(spring))))
        assertFalse(PaperFlow.canSaveNext(PaperFlow.next(changed, PaperEvent.Pick(spring.copy(guess = false)))))
    }

    @Test
    fun events_out_of_step_are_ignored() {
        val start = PaperFlowState.start
        assertEquals(start, PaperFlow.next(start, PaperEvent.Save(spring)))
        assertEquals(start, PaperFlow.next(start, PaperEvent.ReadDone("e1", today)))
        val reading = PaperFlow.next(start, PaperEvent.Shots("e1"))
        assertEquals(reading, PaperFlow.next(reading, PaperEvent.Shots("e9")))
        assertNull(PaperFlow.saves(reading, PaperEvent.Save(spring)))
    }

    @Test
    fun state_survives_encoding() {
        val states = listOf(
            PaperFlowState.start,
            PaperFlowState(PaperStep.Read, "e1", null, spring),
            PaperFlowState(PaperStep.WrittenOn, "e1", WrittenOns.day(today), spring),
            PaperFlowState(PaperStep.Saved, "e1", spring, null),
        )
        for (s in states) assertEquals(s, PaperFlowState.decode(s.encode()))
        assertEquals(PaperFlowState.start, PaperFlowState.decode(listOf("nonsense")))
    }

    @Test
    fun save_keeps_the_value_it_wrote_even_if_a_pick_landed_meanwhile() {
        val april = WrittenOns.day(LocalDate.of(2019, 4, 14))
        val dating = run(PaperFlowState.start, PaperEvent.Shots("e1"), PaperEvent.ReadDone("e1", today), PaperEvent.Pick(spring)).first
        // The tap wrote spring; a wheel settled on 14 Apr while the write was on its way.
        val picked = PaperFlow.next(dating, PaperEvent.Pick(april))
        assertEquals(spring, PaperFlow.saves(picked, PaperEvent.Save(spring)))
        val saved = PaperFlow.next(picked, PaperEvent.Save(spring))
        assertEquals(PaperFlowState(PaperStep.Saved, "e1", spring, null), saved)
        // The next entry starts at what was written, not at the stray pick.
        assertEquals(spring, PaperFlow.next(saved, PaperEvent.NextEntry).previous)

        // Save, next the same way: allowed for the value tapped, whatever is on screen now.
        val second = run(saved, PaperEvent.NextEntry, PaperEvent.Shots("e2"), PaperEvent.ReadDone("e2", today), PaperEvent.Pick(april)).first
        assertEquals(spring, PaperFlow.saves(second, PaperEvent.SaveNext(spring)))
        assertEquals(PaperFlowState(PaperStep.Photos, null, null, spring), PaperFlow.next(second, PaperEvent.SaveNext(spring)))
        // And never for a value that isn't the previous one.
        assertNull(PaperFlow.saves(second, PaperEvent.SaveNext(april)))
    }
}
