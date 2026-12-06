package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureFeedbackTest {
    @Test
    fun invisibleByDefault() {
        assertEquals(GestureFeedback.HIDDEN, GestureFeedback.parse(null))
        assertEquals(GestureFeedback.HIDDEN, GestureFeedback.parse("nonsense"))
    }

    @Test
    fun storedValuesRoundTrip() {
        GestureFeedback.entries.forEach { assertEquals(it, GestureFeedback.parse(it.name)) }
    }

    @Test
    fun onlyInkShowsTheName() {
        assertEquals(listOf(false, false, true), GestureFeedback.entries.map { it.showsName })
        assertEquals(listOf(false, true, true), GestureFeedback.entries.map { it.drawsTrail })
    }
}
