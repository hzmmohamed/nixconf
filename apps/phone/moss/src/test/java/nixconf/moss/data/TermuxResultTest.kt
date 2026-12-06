package nixconf.moss.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TermuxResultTest {
    @Test
    fun outcomesInWords() {
        assertEquals(true to "", describe(0, -1, ""))
        assertEquals(false to "butternut didn't answer", describe(255, -1, "ssh: connect to host butternut port 7654: No route to host"))
        assertEquals(false to "server-mode: command not found", describe(127, -1, "\nserver-mode: command not found\n"))
        assertEquals(false to "failed (exit 2)", describe(2, -1, ""))
        assertEquals(false to "Termux refused it (allow-external-apps?)", describe(null, 1, null))
        assertEquals(false to "no result", describe(null, null, null))
    }
}
