package nixconf.core.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderSilencedTest {
    @Test
    fun only_our_own_session_counts() {
        val configs = listOf(11 to true, 22 to false)
        assertFalse(Recorder.isSilenced(configs, 22)) // ours, not silenced
        assertFalse(Recorder.isSilenced(configs, 33)) // not listed
        assertTrue(Recorder.isSilenced(configs, 11))
        assertFalse(Recorder.isSilenced(emptyList(), 11))
    }
}
