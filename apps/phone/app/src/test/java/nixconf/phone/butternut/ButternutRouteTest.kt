package nixconf.phone.butternut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import nixconf.core.fleet.Route
import org.junit.Test

class ButternutRouteTest {
    @Test
    fun tileLabels() {
        assertEquals("LAN" to false, tileLabel(Route("lan", 0.3)))
        assertEquals("Internet · 0.9 GB" to true, tileLabel(Route("internet", 0.9)))
        assertEquals("Internet" to true, tileLabel(Route("internet", null)))
        assertEquals("Relay · 1.2 GB" to true, tileLabel(Route("relay", 1.2)))
        assertEquals("Idle" to false, tileLabel(Route("idle", 0.0)))
        assertEquals("Not reachable" to false, tileLabel(null))
    }

    @Test
    fun notifyOnlyWhileCostly() {
        assertTrue(shouldNotify(Route("internet", 0.9)))
        assertTrue(shouldNotify(Route("relay", null)))
        assertFalse(shouldNotify(Route("lan", 0.3)))
        assertFalse(shouldNotify(Route("idle", null)))
        assertFalse(shouldNotify(null))
    }

    @Test
    fun failedFetchKeepsTheNotice() {
        assertEquals(NoticeAction.KEEP, noticeAction(null))
        assertEquals(NoticeAction.POST, noticeAction(Route("internet", 0.9)))
        assertEquals(NoticeAction.CANCEL, noticeAction(Route("lan", 0.1)))
        assertEquals(NoticeAction.CANCEL, noticeAction(Route("idle", null)))
    }

    @Test
    fun retryWhileTailscaleMayStillBeSwitching() {
        assertTrue(needsRetry(null))
        assertTrue(needsRetry(Route("lan", 0.1)))
        assertTrue(needsRetry(Route("idle", null)))
        assertFalse(needsRetry(Route("relay", null)))
    }

    @Test
    fun noticeText() {
        assertEquals(
            "T3 and sync to butternut use your data and its quota: 0.9 GB today. Clears when you're back on Wi-Fi.",
            noticeText(Route("internet", 0.9)),
        )
        assertEquals(
            "Butternut reaches this phone through a relay: slow, and it uses your data and its quota. Clears when you're back on Wi-Fi.",
            noticeText(Route("relay", null)),
        )
    }
}
