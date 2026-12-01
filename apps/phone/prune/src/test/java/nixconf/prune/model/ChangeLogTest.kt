package nixconf.prune.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeLogTest {
    private val loud = ChannelState(Importance.HIGH, vibrates = true)

    private fun change(action: Action, before: ChannelState, at: Long, id: String = "promo") =
        Change("com.example.rides", "Swift Rides", id, "Promotions", action, before, action.applyTo(before), at)

    @Test fun actions() {
        assertEquals(ChannelState(Importance.NONE, true), Action.Block.applyTo(loud))
        assertEquals(ChannelState(Importance.LOW, true), Action.Silent.applyTo(loud))
        assertEquals(ChannelState(Importance.MIN, true), Action.Silent.applyTo(ChannelState(Importance.MIN, true)))
        assertEquals(ChannelState(Importance.HIGH, false), Action.NoBuzz.applyTo(loud))
    }

    @Test fun keepsTheFirstBefore() {
        val silent = Action.Silent.applyTo(loud)
        val log = ChangeLog()
            .record(change(Action.Silent, loud, 1))
            .record(change(Action.Block, silent, 2))
        val c = log["com.example.rides/promo"]!!
        assertEquals(loud, c.before)
        assertEquals(Action.Block, c.action)
        assertEquals(Importance.NONE, c.after.importance)
        assertEquals(1, log.changes.size)
    }

    @Test fun newestFirstAndForget() {
        val log = ChangeLog().record(change(Action.Block, loud, 1, "a")).record(change(Action.Block, loud, 2, "b"))
        assertEquals(listOf("b", "a"), log.changes.map { it.channelId })
        assertEquals(listOf("a"), log.forget("com.example.rides/b").changes.map { it.channelId })
    }

    @Test fun backToTheOriginalDropsTheEntry() {
        val log = ChangeLog().record(change(Action.Block, loud, 1))
        val back = Change("com.example.rides", "Swift Rides", "promo", "Promotions", Action.Block, Action.Block.applyTo(loud), loud, 2)
        assertTrue(log.record(back).changes.isEmpty())
    }

    @Test fun jsonRoundTrip() {
        val log = ChangeLog().record(change(Action.NoBuzz, loud, 42))
        assertEquals(log, ChangeLog.fromJson(log.toJson()))
    }

    @Test fun unreadableJsonIsEmpty() {
        assertTrue(ChangeLog.fromJson("not json").changes.isEmpty())
        assertNull(ChangeLog.fromJson("{}")["x/y"])
    }
}
