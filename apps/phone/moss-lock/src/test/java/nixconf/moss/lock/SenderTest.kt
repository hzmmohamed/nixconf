package nixconf.moss.lock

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
}
