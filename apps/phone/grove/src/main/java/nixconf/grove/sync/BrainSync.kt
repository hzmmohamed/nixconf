package nixconf.grove.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.io.File
import java.security.PrivateKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nixconf.grove.BuildConfig
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStore
import nixconf.grove.OAEP_DEVICE
import nixconf.grove.Recipient
import nixconf.grove.Rewrap
import nixconf.grove.needsUnlock

/** What the Sync screen, Settings and Home read: the pairing, the queue's counts, the last pass. */
data class SyncView(
    val pairing: Pairing? = null,
    val summary: SyncSummary = SyncSummary(),
    val lastSyncedAt: Long? = null,
    val offlineSince: Long? = null,
    val unpaired: Boolean = false,
    val running: Boolean = false,
) {
    val paired: Boolean get() = pairing?.state == PairState.Approved && !unpaired

    /** Home's cloud glyph shows only then (design: "only when something waits"). */
    val somethingWaits: Boolean get() = paired && summary.waiting > 0
}

/** How a search went. [Unreachable] also covers an answer the phone can't use. */
sealed interface SearchOutcome {
    data class Answered(val response: SearchResponse) : SearchOutcome

    data object Unreachable : SearchOutcome

    data object NotPaired : SearchOutcome
}

/** [call]'s answer or why there is none. It never throws, and logs no more than the failure's kind. */
fun searchOutcome(call: () -> SearchResponse): SearchOutcome = try {
    SearchOutcome.Answered(call())
} catch (e: BrainError) {
    DiaryLog.w("search refused: ${e.status}")
    if (e.status == 401 && (e.code == "revoked" || e.code == "unknown_device")) SearchOutcome.NotPaired else SearchOutcome.Unreachable
} catch (e: Exception) {
    DiaryLog.w("search failed: ${e.javaClass.simpleName}")
    SearchOutcome.Unreachable
}

/**
 * Grove's [Sync] to diary-brain over the tailnet (protocol 2026-11-29, design §11). Local-first:
 * Grove works the same without it, and nothing here ever blocks capture or reading. Sealed
 * files leave as they are; the brain is one more recipient of entries sealed after pairing
 * ([brainRecipients]) and of older ones once re-wrapped ([backfill], while the diary is
 * unlocked). Passes run in [SyncWorker] (WorkManager, network required), one at a time.
 *
 * Its state lives in `files/diary-sync/` (excluded from backup and transfer, like the diary):
 * the pairing (address, the brain's public key, ids) and the queue (ids, hashes, sizes).
 */
class BrainSync(
    private val context: Context,
    private val store: EntryStore,
    private val diaryRoot: File,
    /** The phone's own recipients (device + recovery), for sealing transcripts and analyses without the brain. */
    private val ownRecipients: () -> List<Recipient>,
) : Sync {
    private val dir = File(context.filesDir, SYNC_DIR)
    private val pairingStore = PairingStore(File(dir, "pairing.json"))
    private val stateStore = SyncStateStore(File(dir, "state.json"))
    val transcripts = TranscriptCache(diaryRoot, ownRecipients, OAEP_DEVICE)
    val analyses = AnalysisCache(diaryRoot, ownRecipients, OAEP_DEVICE)

    @Volatile private var pairing: Pairing? = pairingStore.load()
    @Volatile private var state: SyncState = stateStore.load()
    private val lock = Any()
    private val mutableView = MutableStateFlow(SyncView(pairing = pairing, lastSyncedAt = state.lastSyncedAt, offlineSince = state.offlineSince, unpaired = state.unpaired))
    val view: StateFlow<SyncView> = mutableView.asStateFlow()

    @Volatile private var clientCache: Pair<String, BrainClient>? = null

    init {
        watchVpn()
    }

    /** The brain as an entry recipient once paired; empty before (capture never waits on this). */
    fun brainRecipients(): List<Recipient> {
        val p = pairing?.takeIf { it.state == PairState.Approved && !state.unpaired } ?: return emptyList()
        return try {
            listOf(p.recipient())
        } catch (e: Exception) {
            emptyList()
        }
    }

    override fun uploaded(id: String): Boolean = state.entries[id]?.onBrain == true

    /** [EntrySync.deletePending] for [id], while paired. */
    fun deletePending(id: String): Boolean = paired() && state.entries[id]?.deletePending == true

    override suspend fun entriesChanged(store: EntryStore) {
        // A little later rather than at once: the wrap-up usually edits the meta of what was
        // just saved, and Discard (D4) stays possible while nothing has left.
        refresh()
        if (paired()) SyncWorker.kick(context, delayMs = CHANGED_DELAY_MS)
    }

    /** "Try now", app start, Tailscale coming up. */
    fun kickNow() {
        if (paired()) SyncWorker.kick(context, delayMs = 0)
    }

    private fun paired() = pairing?.state == PairState.Approved && !state.unpaired

    private fun client(p: Pairing): BrainClient {
        clientCache?.let { (alias, c) -> if (alias == p.keyAlias + p.url) return c }
        val c = BrainClient(UrlConnectionTransport(p.url), DeviceSigningKey.signer(p.keyAlias))
        clientCache = (p.keyAlias + p.url) to c
        return c
    }

    private fun engine(p: Pairing) = SyncEngine(
        client = client(p),
        scan = LocalScan(diaryRoot) { p.recipientId },
        store = stateStore,
        transcripts = transcripts,
        activeId = { store.activeId },
        deleteLocal = { id ->
            try {
                store.discard(id)
            } catch (e: Exception) {
                DiaryLog.w("purged entry not deleted here: ${e.javaClass.simpleName}")
            }
        },
        onState = { s ->
            state = s
            // The counts need a directory scan: at most once a second while a pass saves.
            val now = System.currentTimeMillis()
            if (now - lastPublish > 1_000) publish()
        },
        analyses = analyses,
    )

    /** One pass (the worker calls this, off the main thread). */
    fun runPass(): PassResult = synchronized(lock) {
        val p = pairing?.takeIf { it.state == PairState.Approved } ?: return PassResult.Off
        mutableView.value = mutableView.value.copy(running = true)
        try {
            engine(p).pass()
        } finally {
            refresh(running = false)
        }
    }

    /** Re-reads the queue's counts from disk (cheap: stamps are cached). Off the main thread. */
    fun refresh(running: Boolean = mutableView.value.running) {
        state = stateStore.load()
        publish(running)
    }

    @Volatile private var lastPublish = 0L

    private fun publish(running: Boolean = mutableView.value.running) {
        lastPublish = System.currentTimeMillis()
        val p = pairing
        val summary = if (p != null) UploadQueue.summary(state, LocalScan(diaryRoot) { p.recipientId }.scan(state), store.activeId) else SyncSummary()
        mutableView.value = SyncView(p, summary, state.lastSyncedAt, state.offlineSince, state.unpaired, running)
    }

    /**
     * §5.1 backfill: adds the brain to every entry sealed before pairing, by re-wrapping its
     * headers with the device key. Called after a successful unlock (Home's list loaded), off the
     * main thread; stops quietly when the key's unlock window closes (the next unlock resumes).
     */
    fun backfill(privateKey: PrivateKey) {
        val brain = brainRecipients().ifEmpty { return }
        val entries = LocalScan(diaryRoot) { brain[0].id }.scan(state).filter { e ->
            (listOfNotNull(e.meta, e.audio) + e.photos.values).any { !it.hasBrain }
        }
        if (entries.isEmpty()) return
        var done = 0
        for (e in entries.sortedBy { it.id }) {
            try {
                if (store.addRecipients(e.id, brain, privateKey).contains(Rewrap.Done)) done++
            } catch (err: Exception) {
                if (needsUnlock(err)) break
                DiaryLog.w("re-wrap failed: ${err.javaClass.simpleName}")
            }
        }
        DiaryLog.i("re-wrapped $done of ${entries.size} entries for the brain")
        refresh()
        if (done > 0) kickNow()
    }

    /** Searches the brain's transcripts (§6.4). Network: off the main thread; it doesn't wait for a running pass. */
    fun search(q: String, filters: ServerFilters): SearchOutcome {
        val p = pairing?.takeIf { paired() } ?: return SearchOutcome.NotPaired
        return searchOutcome { client(p).search(q, filters) }
    }

    /** The cached transcript of [id], if any. Needs the unlocked device key. */
    fun transcript(id: String, privateKey: PrivateKey): Transcript? = try {
        transcripts.read(id, privateKey)
    } catch (e: Exception) {
        if (needsUnlock(e)) throw e
        DiaryLog.w("transcript unreadable: ${e.javaClass.simpleName}")
        null
    }

    /** The cached analysis of [id], if any. Needs the unlocked device key. */
    fun analysis(id: String, privateKey: PrivateKey): Analysis? = try {
        analyses.read(id, privateKey)
    } catch (e: Exception) {
        if (needsUnlock(e)) throw e
        DiaryLog.w("analysis unreadable: ${e.javaClass.simpleName}")
        null
    }

    /** What sync knows of [id], or null before it has heard of it. */
    fun entrySync(id: String): EntrySync? = state.entries[id]

    /**
     * Asks the brain how [ids] stand now ([SyncEngine.refreshEntries]), and starts a pass when
     * that found a transcript or analysis to fetch. Off the main thread; waits for a running pass.
     */
    fun refreshEntries(ids: List<String>) {
        synchronized(lock) {
            val p = pairing?.takeIf { paired() } ?: return
            engine(p).refreshEntries(ids)
            refresh()
        }
        if (UploadQueue.fetchWaits(state, ids)) kickNow()
    }

    /** What the brain says about [id]'s transcript (status), for the Entry screen's caption. */
    fun transcriptStatus(id: String): String? = state.entries[id]?.transcript?.status

    // --- pairing (protocol §4) ---------------------------------------------------------

    /** Steps 1-2. Network: call off the main thread. Throws [PairingError]. */
    fun beginPairing(url: String, now: Long = System.currentTimeMillis()): Pairing {
        val base = BrainUrl.normalize(url) ?: throw PairingError(PairingError.Reason.BadAddress)
        // A pending request with the same address keeps its key (re-asking returns the same code).
        val alias = pairing?.takeIf { it.url == base && it.state == PairState.Pending }?.keyAlias ?: DeviceSigningKey.newAlias(now)
        val signer = DeviceSigningKey.signer(alias)
        val flow = PairingFlow(BrainClient(UrlConnectionTransport(base), signer), signer, alias)
        val p = flow.begin(base, Build.MODEL.take(64), BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME)
        // Pair again after a revoke: the old key is done with.
        pairing?.keyAlias?.takeIf { it != alias }?.let { DeviceSigningKey.delete(it) }
        savePairing(p, freshState = true)
        if (p.state == PairState.Approved) kickNow()
        return p
    }

    /** Step 5, once (the UI polls every 3 s while it shows the code). Throws [PairingError]. */
    fun pollPairing(now: Long = System.currentTimeMillis()): Pairing? {
        val p = pairing?.takeIf { it.state == PairState.Pending } ?: return pairing
        val signer = DeviceSigningKey.signer(p.keyAlias)
        val next = PairingFlow(BrainClient(UrlConnectionTransport(p.url), signer), signer, p.keyAlias).poll(p, now)
        if (next != p) {
            savePairing(next, freshState = false)
            kickNow()
        }
        return next
    }

    /** Stops syncing and forgets the brain (its copy stays there; `diary-brain devices revoke` drops the device). */
    fun forget() = synchronized(lock) {
        pairing?.let { DeviceSigningKey.delete(it.keyAlias) }
        savePairing(null, freshState = true)
    }

    private fun savePairing(p: Pairing?, freshState: Boolean) {
        pairingStore.save(p)
        pairing = p
        clientCache = null
        if (freshState) {
            stateStore.delete()
            state = SyncState()
        }
        publish()
    }

    /** The Sync screen's pairing card talks to this ([PairingController]). */
    val pairingBackend: PairingBackend = object : PairingBackend {
        override fun begin(url: String) = beginPairing(url)

        override fun poll() = pollPairing()

        override fun forget() = this@BrainSync.forget()
    }

    /**
     * Delete everywhere (§7, [SyncEngine.deleteEverywhere]): true when [id] went from this phone
     * at once (it never left); otherwise the purge request goes on the next pass and the entry
     * goes here once the owner confirms it on the brain. Waits for a running pass: off the main thread.
     */
    fun deleteEverywhere(id: String): Boolean = synchronized(lock) {
        val p = pairing ?: return false
        val now = engine(p).deleteEverywhere(id)
        refresh()
        if (!now) kickNow()
        now
    }

    /** Asks the brain to purge [id] (§7) on the next pass, or withdraws that. */
    fun requestPurge(id: String, wanted: Boolean) = synchronized(lock) {
        val p = pairing ?: return
        engine(p).setPurgeWanted(id, wanted)
        kickNow()
    }

    /** Tailscale is a VPN on Android: when one comes up, try at once instead of waiting out the backoff. */
    private fun watchVpn() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(
                request,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (state.failures > 0) kickNow()
                    }
                },
            )
        } catch (e: RuntimeException) {
            DiaryLog.w("no VPN callback: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        const val SYNC_DIR = "diary-sync"
        private const val CHANGED_DELAY_MS = 60_000L
    }
}
