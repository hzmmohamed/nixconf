package nixconf.grove

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PhotoBatchTest {
    private class Locked : Exception("locked (test)")

    private val locked = { e: Throwable -> e is Locked }

    @Test
    fun every_shot_added_in_order() {
        val b = PhotoBatch.addEach(listOf("a", "b", "c"), locked) { it.uppercase() }
        assertEquals(listOf("A" to "a", "B" to "b", "C" to "c"), b.added)
        assertEquals(emptyList<String>(), b.requeue)
        assertNull(b.failure)
    }

    @Test
    fun the_unlock_window_closing_requeues_the_failed_shot_and_the_rest() {
        val b = PhotoBatch.addEach(listOf("a", "b", "c", "d"), locked) { if (it == "b") throw Locked() else it.uppercase() }
        assertEquals(listOf("A" to "a"), b.added)
        assertEquals(listOf("b", "c", "d"), b.requeue)
        assertEquals(true, b.needsUnlock)
    }

    @Test
    fun locked_from_the_first_shot_requeues_all_of_them() {
        val b = PhotoBatch.addEach(listOf("a", "b"), locked) { throw Locked() }
        assertEquals(emptyList<Pair<String, String>>(), b.added)
        assertEquals(listOf("a", "b"), b.requeue)
    }

    @Test
    fun another_failure_stops_the_batch_and_requeues_nothing() {
        val boom = IOException("disk full (test)")
        val b = PhotoBatch.addEach(listOf("a", "b", "c"), locked) { if (it == "b") throw boom else it }
        assertEquals(listOf("a" to "a"), b.added)
        assertEquals(emptyList<String>(), b.requeue)
        assertSame(boom, b.failure)
        assertEquals(false, b.needsUnlock)
    }
}
