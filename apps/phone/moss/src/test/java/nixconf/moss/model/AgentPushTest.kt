package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPushTest {
    private fun msg(id: String, title: String?, prio: Int? = null, tags: String = "robot,butternut", time: Long = 100) =
        """{"id":"$id","time":$time,"event":"message","topic":"agents"""" +
            (title?.let { ""","title":"$it"""" } ?: "") +
            (prio?.let { ""","priority":$it""" } ?: "") +
            ""","tags":[${tags.split(',').filter { it.isNotEmpty() }.joinToString(",") { "\"$it\"" }}],"message":"body $id"}"""

    @Test
    fun parsesTheThreeEvents() {
        assertEquals(NtfyEvent.Open(5), parseNtfyLine("""{"id":"a","time":5,"event":"open","topic":"agents"}"""))
        assertEquals(NtfyEvent.Keepalive(6), parseNtfyLine("""{"id":"b","time":6,"event":"keepalive","topic":"agents"}"""))
        val m = parseNtfyLine(msg("c", "Claude done - nixconf", 3)) as NtfyEvent.Message
        assertEquals("c", m.id)
        assertEquals("Claude done - nixconf", m.title)
        assertEquals(listOf("robot", "butternut"), m.tags)
        assertEquals("body c", m.message)
    }

    @Test
    fun ignoresJunkAndUnknownEvents() {
        assertNull(parseNtfyLine(""))
        assertNull(parseNtfyLine("not json"))
        assertNull(parseNtfyLine("[1,2]"))
        assertNull(parseNtfyLine("""{"time":1,"event":"poll_request"}"""))
        assertNull(parseNtfyLine("""{"event":"message","id":"x"}""")) // no time
        assertNull(parseNtfyLine("""{"event":"message","time":1}""")) // no id
    }

    @Test
    fun missingPriorityIsDefault() {
        val m = parseNtfyLine(msg("d", "x")) as NtfyEvent.Message
        assertEquals(3, m.priority)
    }

    @Test
    fun priorityAndTagsPickTheChannel() {
        fun kind(line: String) = classify(parseNtfyLine(line) as NtfyEvent.Message)
        val input = kind(msg("1", "Claude needs input - nixconf", 4))
        assertEquals(PushKind.INPUT, input.kind)
        assertEquals("butternut", input.host)
        assertEquals(PushKind.DONE, kind(msg("2", "Claude done - nixconf", 3)).kind)
        assertEquals(PushKind.HOST, kind(msg("3", "maple is up", tags = "computer")).kind)
        // A hot host is high priority but still a host alert, not an agent waiting.
        assertEquals(PushKind.HOST, kind(msg("4", "peacelily is hot", 4, tags = "fire")).kind)
        assertNull(kind(msg("5", "maple is up", tags = "computer")).host)
    }

    @Test
    fun oneNotificationPerProject() {
        fun key(line: String) = classify(parseNtfyLine(line) as NtfyEvent.Message).key
        assertEquals(key(msg("1", "Claude needs input - nixconf", 4)), key(msg("2", "Claude done - nixconf", 3, tags = "robot,peacelily")))
        assertTrue(key(msg("3", "Claude done - kb")) != key(msg("4", "Claude done - nixconf")))
        assertTrue(key(msg("5", "maple is up", tags = "computer")) != key(msg("6", "fern is up", tags = "computer")))
    }

    @Test
    fun untitledPushesGetAName() {
        val p = classify(parseNtfyLine(msg("1", null)) as NtfyEvent.Message)
        assertEquals("Agent", p.title)
    }

    @Test
    fun seenIdsDedupeAndForgetTheOldest() {
        val s = SeenIds(limit = 3)
        assertTrue(s.add("a"))
        assertFalse(s.add("a"))
        s.add("b"); s.add("c"); s.add("d")
        assertEquals(listOf("b", "c", "d"), s.toList())
        assertTrue(s.add("a")) // forgotten
        assertEquals(listOf("b", "c", "d").takeLast(2), SeenIds(listOf("b", "c", "d"), limit = 2).toList())
    }

    @Test
    fun stateAsksTenMinutesFirstThenWhereItStopped() {
        val st = PushState()
        assertEquals(FIRST_SINCE, st.since())
        assertNull(st.accept(NtfyEvent.Open(1000)))
        assertEquals("1000", st.since())
        st.accept(NtfyEvent.Keepalive(1045))
        assertEquals("1045", st.since())
        // An old message replayed by since= doesn't move it back.
        st.accept(parseNtfyLine(msg("x", "Claude done - a", time = 900))!!)
        assertEquals("1045", st.since())
    }

    @Test
    fun replayAfterReconnectOrRestartIsNotShownTwice() {
        val st = PushState()
        val line = parseNtfyLine(msg("m1", "Claude done - nixconf"))!!
        assertEquals("Claude done - nixconf", st.accept(line)?.title)
        assertNull(st.accept(line))
        // A new process with the saved ids.
        val again = PushState(st.seen.toList(), st.through)
        assertNull(again.accept(line))
        assertEquals("100", again.since())
    }

    @Test
    fun backoffDoublesToFiveMinutes() {
        assertEquals(0L, backoffMs(0))
        assertEquals(5_000L, backoffMs(1))
        assertEquals(10_000L, backoffMs(2))
        assertEquals(160_000L, backoffMs(6))
        assertEquals(300_000L, backoffMs(7))
        assertEquals(300_000L, backoffMs(1000))
    }
}
