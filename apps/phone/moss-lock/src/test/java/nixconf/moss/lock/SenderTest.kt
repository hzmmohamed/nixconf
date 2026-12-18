package nixconf.moss.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderTest {
    @Test
    fun onlyMossMayLock() {
        assertTrue(allowedSender("nixconf.moss"))
        assertTrue(allowedSender("nixconf.moss.alpha"))
        assertFalse(allowedSender("com.example.prank"))
        // No identity shared (older Android or a sender that didn't opt in): refused.
        assertFalse(allowedSender(null))
    }

    @Test
    fun serviceIsAddedOnceAndOthersKept() {
        val me = "nixconf.moss.lock/nixconf.moss.lock.LockService"
        assertEquals(me, withService(null, me))
        assertEquals(me, withService("", me))
        assertEquals("com.a/.S:$me", withService("com.a/.S", me))
        assertEquals("com.a/.S:$me", withService("com.a/.S:$me", me))
    }
}
