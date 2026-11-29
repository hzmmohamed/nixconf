package nixconf.grove.sync

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

/** Pairing (protocol §4) against [FakeBrain]: code, pending, approval, the failure cases. */
class PairingTest {
    private val brain = FakeBrain()
    private val signer = testSigner()
    private val flow = PairingFlow(BrainClient(brain, signer, { brain.now }), signer, "diary-sync-1")
    private val url = "https://peacelily.tail1a9f7c.ts.net:8443"

    private fun reason(f: () -> Unit): PairingError.Reason {
        try {
            f()
        } catch (e: PairingError) {
            return e.reason
        }
        fail("no PairingError")
        throw AssertionError()
    }

    @Test
    fun request_wait_approve() {
        val p = flow.begin(url, "Test phone", "nixconf.grove", "0.1.0")
        assertEquals(PairState.Pending, p.state)
        assertEquals("K7QF-2M9X", p.code)
        assertEquals(signer.deviceId, p.deviceId)
        assertEquals(brain.fingerprint, p.fingerprint)
        assertEquals(brain.recipientId, p.recipientId)
        assertEquals("peacelily", p.label)
        assertEquals(brain.recipientId, p.recipient().id)
        assertSame(p, flow.poll(p, brain.now))
        brain.approve(signer.deviceId)
        val done = flow.poll(p, brain.now)
        assertEquals(PairState.Approved, done.state)
        assertNull(done.code)
        assertEquals(brain.now, done.approvedAt)
        // Asking again with an enrolled key is "you're in" (an approval whose answer was lost).
        assertEquals(PairState.Approved, flow.begin(url, "Test phone", "nixconf.grove", "0.1.0").state)
    }

    @Test
    fun failures_have_reasons() {
        brain.offline = 1
        assertEquals(PairingError.Reason.Unreachable, reason { flow.begin(url, "x", "nixconf.grove", "0") })
        val p = flow.begin(url, "x", "nixconf.grove", "0")
        brain.pending.clear()
        assertEquals(PairingError.Reason.Expired, reason { flow.poll(p, brain.now) })
        brain.rejected += signer.deviceId
        assertEquals(PairingError.Reason.Rejected, reason { flow.poll(p, brain.now) })
    }

    @Test
    fun a_brain_whose_id_is_not_its_key_is_refused() {
        val info = BrainClient(brain, signer).brainInfo()
        verifyBrain(info)
        assertEquals(PairingError.Reason.NotABrain, reason { verifyBrain(info.copy(recipientId = "brain:0000000000000000")) })
        assertEquals(PairingError.Reason.NotABrain, reason { verifyBrain(info.copy(publicKeyPem = "nope")) })
        assertEquals(PairingError.Reason.NotABrain, reason { verifyBrain(info.copy(api = 2)) })
    }

    @Test
    fun the_pairing_survives_a_restart() {
        val dir = Files.createTempDirectory("pairing").toFile()
        try {
            val store = PairingStore(File(dir, "pairing.json"))
            assertNull(store.load())
            val p = flow.begin(url, "x", "nixconf.grove", "0")
            store.save(p)
            assertEquals(p, store.load())
            store.save(null)
            assertNull(store.load())
        } finally {
            dir.deleteRecursively()
        }
    }
}
