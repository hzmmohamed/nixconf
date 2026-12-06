package nixconf.moss.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nixconf.core.fleet.BatteryState
import nixconf.core.fleet.RoutesAnswer
import nixconf.moss.model.Snapshot
import nixconf.moss.model.Timed

/** Least time between two pulls (spec §4 A): pressing home twice doesn't fetch twice. */
const val REFRESH_FLOOR_MS = 30_000L

/**
 * The status snapshot, pulled when home shows (never in the background). Fetches run in
 * parallel; one that fails (null) keeps its previous value and time, so a hint fades only
 * once that value is stale (Snapshot.fresh).
 */
class StatusRepo(
    private val routes: suspend () -> RoutesAnswer?,
    private val battery: suspend () -> BatteryState?,
    private val sync: suspend () -> Boolean?,
    private val models: suspend () -> Boolean?,
    private val vpn: () -> Boolean?,
    private val now: () -> Long,
) {
    private val _snapshot = MutableStateFlow(Snapshot(now(), null, null, null, null, null))
    val snapshot: StateFlow<Snapshot> = _snapshot
    private val lock = Mutex()
    private var last: Long? = null

    suspend fun refresh(force: Boolean = false) = lock.withLock {
        val t = now()
        val prev = last
        if (!force && prev != null && t - prev < REFRESH_FLOOR_MS) return@withLock
        last = t
        coroutineScope {
            val r = async { routes() }
            val b = async { battery() }
            val s = async { sync() }
            val m = async { models() }
            val old = _snapshot.value
            fun <T : Any> keep(new: T?, prior: Timed<T>?): Timed<T>? = if (new != null) Timed(new, t) else prior
            _snapshot.value = Snapshot(
                now = t,
                vpnUp = vpn() ?: old.vpnUp,
                routes = keep(r.await(), old.routes),
                battery = keep(b.await(), old.battery),
                syncBehind = keep(s.await(), old.syncBehind),
                modelsLoaded = keep(m.await(), old.modelsLoaded),
            )
        }
    }

    /** Moves `now` on without fetching (the clock and staleness on a resume inside the floor). */
    fun tick() {
        _snapshot.value = _snapshot.value.copy(now = now())
    }
}
