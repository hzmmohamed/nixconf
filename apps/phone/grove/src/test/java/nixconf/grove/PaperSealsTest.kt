package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperSealsTest {
    @Test
    fun a_seal_is_held_until_taken() {
        val seals = PaperSeals<String>()
        val token = seals.begin()!!
        assertTrue(seals.sealing)
        // Still going: nothing to take yet.
        assertNull(seals.take())
        assertTrue(seals.finish(token, PaperSeal.Sealed("e1", kept = 2, notKept = 1, thumbs = listOf("t1", "t2"))))
        assertFalse(seals.sealing)
        // Whoever looks next (a recreated screen) gets the result, once.
        assertEquals(PaperSeal.Sealed("e1", 2, 1, listOf("t1", "t2")), seals.take())
        assertNull(seals.take())
        assertNull(seals.state.value)
    }

    @Test
    fun only_one_seal_at_a_time() {
        val seals = PaperSeals<String>()
        assertNotNull(seals.begin())
        assertNull(seals.begin())
    }

    @Test
    fun leaving_the_loop_drops_a_seal_still_going() {
        val seals = PaperSeals<String>()
        val token = seals.begin()!!
        seals.cancel()
        assertFalse(seals.finish(token, PaperSeal.Sealed("e1", 1, 0, emptyList())))
        assertNull(seals.take())
        // A later seal isn't confused with the dropped one.
        val next = seals.begin()!!
        assertFalse(seals.finish(token, PaperSeal.Failed(needsUnlock = false)))
        assertTrue(seals.sealing)
        assertTrue(seals.finish(next, PaperSeal.Failed(needsUnlock = true)))
        assertEquals(PaperSeal.Failed(needsUnlock = true), seals.take())
    }
}
