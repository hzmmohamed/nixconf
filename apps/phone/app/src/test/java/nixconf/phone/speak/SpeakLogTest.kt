package nixconf.phone.speak

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeakLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun records_and_reads_back_the_last_run() {
        val log = SpeakLog(tmp.root.resolve("speak"))
        assertNull(log.last())
        val run = SpeakRun(1L, "speak", "af_river", SpeechStats(1400, 800, 0.62, 41.5, 9))
        log.record(run)
        log.record(run.copy(atMs = 2L))
        assertEquals(run.copy(atMs = 2L), log.last())
    }

    @Test
    fun garbage_reads_as_nothing() {
        tmp.root.resolve("last.json").writeText("{")
        assertNull(SpeakLog(tmp.root).last())
    }

    @Test
    fun describes_the_acceptance_numbers() {
        Locale.setDefault(Locale.US)
        assertEquals(
            "first audio 1.4 s (load 0.8 s) · RTF 0.62 · 41 s of speech",
            SpeechStats(1400, 800, 0.62, 41.5, 9).describe(),
        )
        assertEquals("first audio 0.3 s · RTF 0.50 · 2 s of speech", SpeechStats(300, 0, 0.5, 2.0, 1).describe())
    }
}
