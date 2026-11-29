package nixconf.grove

import nixconf.grove.sync.PairState
import nixconf.grove.sync.Pairing
import nixconf.grove.sync.SyncSummary
import nixconf.grove.sync.SyncView
import nixconf.grove.ui.SyncText
import nixconf.grove.ui.SyncText.NoTranscript
import nixconf.grove.ui.SyncText.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sync state each surface shows: quiet unless entries wait for an unreachable brain. */
class SyncTextTest {
    private val pairing = Pairing("https://peacelily.tail1a9f7c.ts.net:8443", "brain:ab", "ab12 cd34 ef56 7890", "pem", "0123456789abcdef", "k", PairState.Approved)

    @Test
    fun statuses() {
        assertEquals(Status.NotSetUp, SyncText.status(SyncView()))
        assertEquals(Status.NotSetUp, SyncText.status(SyncView(pairing.copy(state = PairState.Pending))))
        assertEquals(Status.UpToDate, SyncText.status(SyncView(pairing)))
        assertEquals(Status.UpToDate, SyncText.status(SyncView(pairing, offlineSince = 5))) // offline, nothing waits: fine
        assertEquals(Status.Waiting, SyncText.status(SyncView(pairing, SyncSummary(waiting = 2))))
        assertEquals(Status.Offline, SyncText.status(SyncView(pairing, SyncSummary(waiting = 2), offlineSince = 5)))
        assertEquals(Status.Sending, SyncText.status(SyncView(pairing, SyncSummary(waiting = 2), offlineSince = 5, running = true)))
        assertEquals(Status.Ended, SyncText.status(SyncView(pairing, SyncSummary(waiting = 2), unpaired = true)))
    }

    @Test
    fun home_glyph_only_when_waiting_and_unreachable() {
        assertFalse(SyncText.homeGlyph(SyncView()))
        assertFalse(SyncText.homeGlyph(SyncView(pairing, SyncSummary(waiting = 1))))
        assertFalse(SyncText.homeGlyph(SyncView(pairing, offlineSince = 1)))
        assertTrue(SyncText.homeGlyph(SyncView(pairing, SyncSummary(waiting = 1), offlineSince = 1)))
    }

    @Test
    fun the_host_command_and_device_id() {
        assertEquals("doas diary-brain enrol approve K7QF-2M9X", SyncText.approveCommand("K7QF-2M9X"))
        assertEquals("0123 4567 89ab cdef", SyncText.deviceShown(pairing.deviceId))
    }

    @Test
    fun sizes() {
        assertEquals("0 B", SyncText.size(0))
        assertEquals("999 B", SyncText.size(999))
        assertEquals("1.0 kB", SyncText.size(1000))
        assertEquals("820 kB", SyncText.size(820_400))
        assertEquals("9.4 MB", SyncText.size(9_400_000))
        assertEquals("1.2 GB", SyncText.size(1_200_000_000))
    }

    @Test
    fun why_no_transcript() {
        assertEquals(NoTranscript.NotSetUp, SyncText.noTranscript(SyncView(), onBrain = false, status = null))
        assertEquals(NoTranscript.NotSent, SyncText.noTranscript(SyncView(pairing), onBrain = false, status = null))
        assertEquals(NoTranscript.Transcribing, SyncText.noTranscript(SyncView(pairing), onBrain = true, status = "queued"))
        assertEquals(NoTranscript.Failed, SyncText.noTranscript(SyncView(pairing), onBrain = true, status = "failed"))
    }
}
