package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShotTrayTest {
    private fun tray(vararg s: String) = ShotTray(s.toList())

    @Test
    fun add_appends_in_order() {
        val t = ShotTray<String>().add("a").add("b").add("c")
        assertEquals(listOf("a", "b", "c"), t.shots)
        assertNull(t.retaking)
    }

    @Test
    fun retake_replaces_in_place() {
        val t = tray("a", "b", "c").retake(1)
        assertEquals(1, t.retaking)
        val after = t.add("B")
        assertEquals(listOf("a", "B", "c"), after.shots)
        assertNull(after.retaking)
        // Out of range: nothing to retake.
        assertNull(tray("a").retake(3).retaking)
        assertEquals(listOf("a", "x"), tray("a").retake(-1).add("x").shots)
    }

    @Test
    fun cancel_retake_keeps_the_shots() {
        val t = tray("a", "b").retake(0).cancelRetake()
        assertNull(t.retaking)
        assertEquals(listOf("a", "b", "c"), t.add("c").shots)
    }

    @Test
    fun remove_drops_one_and_keeps_the_retake_target() {
        assertEquals(listOf("a", "c"), tray("a", "b", "c").remove(1).shots)
        assertEquals(listOf("a", "b", "c"), tray("a", "b", "c").remove(5).shots)
        // Removing the shot being retaken ends the retake; one before it shifts the target.
        assertNull(tray("a", "b", "c").retake(1).remove(1).retaking)
        val shifted = tray("a", "b", "c").retake(2).remove(0)
        assertEquals(1, shifted.retaking)
        assertEquals(listOf("b", "C"), shifted.add("C").shots)
        assertEquals(0, tray("a", "b", "c").retake(0).remove(2).retaking)
    }

    @Test
    fun move_reorders_and_follows_the_retake_target() {
        assertEquals(listOf("b", "c", "a"), tray("a", "b", "c").move(0, 2).shots)
        assertEquals(listOf("c", "a", "b"), tray("a", "b", "c").move(2, 0).shots)
        assertEquals(listOf("a", "c", "b"), tray("a", "b", "c").move(1, 9).shots) // clamped
        assertEquals(listOf("a", "b"), tray("a", "b").move(7, 0).shots) // no such shot
        // The shot being retaken keeps being the one replaced, wherever it went.
        assertEquals(listOf("b", "c", "A"), tray("a", "b", "c").retake(0).move(0, 2).add("A").shots)
        assertEquals(listOf("c", "a", "B"), tray("a", "b", "c").retake(1).move(2, 0).add("B").shots)
        assertEquals(listOf("b", "A", "c"), tray("a", "b", "c").retake(0).move(1, 0).add("A").shots)
    }
}
