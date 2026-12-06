package nixconf.moss.launch

import nixconf.moss.model.CommandSpec
import org.junit.Assert.assertEquals
import org.junit.Test

class TermuxTest {
    @Test
    fun runCommandExtras() {
        val r = termuxRequest(CommandSpec.Termux(listOf("ssh", "-p", "7654", "butternut"), "ssh butternut"))
        assertEquals("/data/data/com.termux/files/usr/bin/ssh", r.path)
        assertEquals(listOf("-p", "7654", "butternut"), r.arguments)
        assertEquals(false, r.background)
        assertEquals("0", r.sessionAction)
    }

    @Test
    fun backgroundRequest() {
        val r = termuxRequest(CommandSpec.Termux(listOf("ssh", "butternut", "caffeine off"), "caffeine off", background = true))
        assertEquals(true, r.background)
        assertEquals(listOf("butternut", "caffeine off"), r.arguments)
    }
}
