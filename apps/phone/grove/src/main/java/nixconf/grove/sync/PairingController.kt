package nixconf.grove.sync

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** What pairing needs from [BrainSync] (a fake in the tests). Blocking: network and Keystore. */
interface PairingBackend {
    /** Steps 1-2; throws [PairingError]. */
    fun begin(url: String): Pairing

    /** Step 5, once; throws [PairingError]. */
    fun poll(): Pairing?

    /** Unpair: forgets the brain and this install's signing key. */
    fun forget()
}

/**
 * Where the Sync screen's card is (design/grove-sync, direction A: the card walks through the
 * steps, then becomes the status card). Seven drawn states: [Address] (plain, unreachable, not
 * a brain), [Code], [Expired], [Paired], [Ended].
 */
sealed interface PairStep {
    /** Not set up: the address field and Connect; [error] after a Connect that failed. */
    data class Address(val error: PairingError.Reason?) : PairStep

    /** The code shown, the host command, both fingerprints; polling. */
    data class Code(val pairing: Pairing) : PairStep

    /** The code ran out or was rejected on the host: New code. */
    data class Expired(val pairing: Pairing, val reason: PairingError.Reason) : PairStep

    data object Paired : PairStep

    /** The brain revoked (or forgot) this phone: Pair again, or Forget; [error] after a Pair again that failed. */
    data class Ended(val error: PairingError.Reason?) : PairStep
}

/** The card's own state, next to [SyncView]: what is typed, whether a call is out, how the last one ended. */
data class PairUi(
    /** The address without `https://` (the field draws that as a faint prefix). */
    val address: String,
    val busy: Boolean = false,
    val error: PairingError.Reason? = null,
    /** Expired or Rejected, from the last poll. */
    val stopped: PairingError.Reason? = null,
)

/**
 * The pairing card's view-model: pure decisions in [step], the calls in suspend functions on
 * [io]. Offline is normal: a poll that can't reach the brain just tries again next time.
 */
class PairingController(
    private val backend: PairingBackend,
    initialUrl: String?,
    private val io: CoroutineContext = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutableUi = MutableStateFlow(PairUi(shown(initialUrl ?: BrainUrl.DEFAULT)))
    val ui: StateFlow<PairUi> = mutableUi.asStateFlow()

    fun step(view: SyncView, ui: PairUi = this.ui.value, now: Long = clock()): PairStep {
        val p = view.pairing ?: return PairStep.Address(ui.error)
        if (view.unpaired) return PairStep.Ended(ui.error)
        if (p.state == PairState.Approved) return PairStep.Paired
        ui.stopped?.let { return PairStep.Expired(p, it) }
        if (p.expiresAt != null && now >= p.expiresAt) return PairStep.Expired(p, PairingError.Reason.Expired)
        return PairStep.Code(p)
    }

    fun edit(address: String) = mutableUi.update { it.copy(address = address, error = null) }

    /** Connect (Address), Pair again (Ended: the same address, a new key). */
    suspend fun connect() = begin(forgetFirst = false)

    private suspend fun begin(forgetFirst: Boolean) {
        if (mutableUi.value.busy) return
        mutableUi.update { it.copy(busy = true, error = null) }
        val error = withContext(io) {
            try {
                if (forgetFirst) backend.forget()
                backend.begin(mutableUi.value.address)
                null
            } catch (e: Exception) {
                reasonOf(e)
            }
        }
        mutableUi.update { it.copy(busy = false, error = error, stopped = if (error == null) null else it.stopped) }
    }

    /** One poll while the code shows; false once polling should stop (approved, expired, rejected). */
    suspend fun poll(): Boolean {
        val result = withContext(io) {
            try {
                Result.success(backend.poll())
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        val reason = result.exceptionOrNull()?.let(::reasonOf)
        return when (reason) {
            null -> result.getOrNull()?.state == PairState.Pending
            PairingError.Reason.Expired, PairingError.Reason.Rejected -> {
                mutableUi.update { it.copy(stopped = reason) }
                false
            }
            else -> true // unreachable for now, or an odd answer: the next poll asks again
        }
    }

    /** New code (Expired): a fresh key and request; the old one simply runs out on the host. */
    suspend fun newCode() = begin(forgetFirst = true)

    /** Cancel (Code, Expired) and Forget (Ended, Details): back to the address, as typed. */
    suspend fun forget() {
        withContext(io) { backend.forget() }
        mutableUi.update { it.copy(busy = false, error = null, stopped = null) }
    }

    private fun reasonOf(e: Throwable): PairingError.Reason = when (e) {
        is PairingError -> e.reason
        is BrainError -> if (e.status >= 500) PairingError.Reason.Unreachable else PairingError.Reason.NotABrain
        else -> PairingError.Reason.Failed
    }

    companion object {
        /** The address as the field shows it: no `https://`, no trailing slash. */
        fun shown(url: String): String = url.trim().removePrefix("https://").trimEnd('/')
    }
}
