package nixconf.grove.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pairing card's states (design/grove-sync direction A) against [FakeBrain], through a
 * backend that keeps the pairing the way [BrainSync] does. Synthetic data only.
 */
class PairingControllerTest {
    private val brain = FakeBrain()
    private var signer = testSigner()
    private var view = SyncView()
    private var forgot = 0

    private val backend = object : PairingBackend {
        override fun begin(url: String): Pairing {
            val base = BrainUrl.normalize(url) ?: throw PairingError(PairingError.Reason.BadAddress)
            val p = PairingFlow(BrainClient(brain, signer, { brain.now }), signer, "k").begin(base, "Test phone", "nixconf.grove", "0")
            view = SyncView(pairing = p)
            return p
        }

        override fun poll(): Pairing? {
            val p = view.pairing ?: return null
            val next = PairingFlow(BrainClient(brain, signer, { brain.now }), signer, "k").poll(p, brain.now)
            view = view.copy(pairing = next)
            return next
        }

        override fun forget() {
            forgot++
            signer = testSigner()
            view = SyncView()
        }
    }

    private val c = PairingController(backend, initialUrl = null, io = Dispatchers.Unconfined, clock = { brain.now })

    private fun step() = c.step(view)

    @Test
    fun the_address_is_prefilled_with_peacelily_and_editable() {
        assertEquals("peacelily.tail1a9f7c.ts.net:8443", c.ui.value.address)
        assertEquals(PairStep.Address(null), step())
        c.edit("other.tail1a9f7c.ts.net:8443")
        assertEquals("other.tail1a9f7c.ts.net:8443", c.ui.value.address)
        val again = PairingController(backend, initialUrl = "https://maple.tail1a9f7c.ts.net:8443/")
        assertEquals("maple.tail1a9f7c.ts.net:8443", again.ui.value.address)
    }

    @Test
    fun connect_shows_the_code_then_approval_turns_it_into_the_status_card() = runBlocking {
        c.connect()
        val code = step() as PairStep.Code
        assertEquals("K7QF-2M9X", code.pairing.code)
        assertEquals(brain.fingerprint, code.pairing.fingerprint)
        assertFalse(c.ui.value.busy)
        assertTrue(c.poll()) // still pending: keep polling
        brain.approve(signer.deviceId)
        assertFalse(c.poll())
        assertEquals(PairStep.Paired, step())
    }

    @Test
    fun failures_stay_on_the_address_with_their_reason() = runBlocking {
        c.edit("http://peacelily.tail1a9f7c.ts.net")
        c.connect()
        assertEquals(PairStep.Address(PairingError.Reason.BadAddress), step())
        c.edit("peacelily.tail1a9f7c.ts.net:8443")
        assertEquals(PairStep.Address(null), step()) // typing clears it
        brain.offline = 1
        c.connect()
        assertEquals(PairStep.Address(PairingError.Reason.Unreachable), step())
        c.connect()
        assertTrue(step() is PairStep.Code)
    }

    @Test
    fun an_unreachable_poll_keeps_polling_quietly() = runBlocking {
        c.connect()
        brain.offline = 1
        assertTrue(c.poll())
        assertTrue(step() is PairStep.Code)
    }

    @Test
    fun an_expired_or_rejected_code_asks_for_a_new_one_with_a_new_key() = runBlocking {
        c.connect()
        val first = signer.deviceId
        brain.pending.clear()
        assertFalse(c.poll())
        assertEquals(PairingError.Reason.Expired, (step() as PairStep.Expired).reason)
        c.newCode()
        assertEquals(1, forgot)
        val code = step() as PairStep.Code
        assertTrue(code.pairing.deviceId != first)

        brain.rejected += signer.deviceId
        brain.pending.clear()
        assertFalse(c.poll())
        assertEquals(PairingError.Reason.Rejected, (step() as PairStep.Expired).reason)
    }

    @Test
    fun a_code_past_its_time_is_expired_after_a_restart() = runBlocking {
        c.connect()
        val p = (step() as PairStep.Code).pairing
        val fresh = PairingController(backend, initialUrl = p.url, io = Dispatchers.Unconfined, clock = { brain.now })
        assertTrue(fresh.step(view, now = p.expiresAt!! - 1) is PairStep.Code)
        assertEquals(PairStep.Expired(p, PairingError.Reason.Expired), fresh.step(view, now = p.expiresAt!!))
    }

    @Test
    fun cancel_forgets_and_keeps_the_address() = runBlocking {
        c.edit("peacelily.tail1a9f7c.ts.net:8443")
        c.connect()
        c.forget()
        assertEquals(PairStep.Address(null), step())
        assertEquals("peacelily.tail1a9f7c.ts.net:8443", c.ui.value.address)
    }

    @Test
    fun revoked_shows_ended_and_pair_again_starts_over() = runBlocking {
        c.connect()
        brain.approve(signer.deviceId)
        c.poll()
        view = view.copy(unpaired = true)
        assertEquals(PairStep.Ended(null), step())
        brain.offline = 1
        c.connect()
        assertEquals(PairStep.Ended(PairingError.Reason.Unreachable), step())
        c.newCode()
        assertTrue(step() is PairStep.Code)
    }

    @Test
    fun an_already_enrolled_key_is_paired_at_once() = runBlocking {
        brain.devices[signer.deviceId] = signer.publicKeyDer
        c.connect()
        assertEquals(PairStep.Paired, step())
    }
}
