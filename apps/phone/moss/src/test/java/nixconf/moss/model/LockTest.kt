package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LockTest {
    private val svc = "nixconf.moss.lock/nixconf.moss.lock.LockService"

    @Test
    fun notInstalled() = assertEquals(LockState.MISSING, lockState(null, "x/y"))

    @Test
    fun installedButServiceOff() {
        assertEquals(LockState.OFF, lockState("nixconf.moss.lock", null))
        assertEquals(LockState.OFF, lockState("nixconf.moss.lock", "com.other/.Svc"))
    }

    @Test
    fun readyWhenItsServiceIsEnabled() {
        assertEquals(LockState.READY, lockState("nixconf.moss.lock", "com.other/.Svc:$svc"))
        // Android may store the short form of the class name
        assertEquals(LockState.READY, lockState("nixconf.moss.lock", "nixconf.moss.lock/.LockService"))
        // alpha companion
        assertEquals(LockState.READY, lockState("nixconf.moss.lock.alpha", "nixconf.moss.lock.alpha/nixconf.moss.lock.LockService"))
    }

    @Test
    fun companionPreference() {
        assertEquals("nixconf.moss.lock", companionFor(setOf("nixconf.moss.lock", "nixconf.moss.lock.alpha")))
        assertEquals("nixconf.moss.lock.alpha", companionFor(setOf("nixconf.moss.lock.alpha")))
        assertEquals(null, companionFor(emptySet()))
    }
}
