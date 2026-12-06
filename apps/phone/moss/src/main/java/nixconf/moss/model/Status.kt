package nixconf.moss.model

import nixconf.core.fleet.BatteryState
import nixconf.core.fleet.Fleet
import nixconf.core.fleet.RoutesAnswer

/** A value and when it was fetched (ms). */
data class Timed<T>(val value: T, val at: Long)

/** A fetched value older than this counts as absent: its hints drop, never turn into errors. */
const val STALE_MS = 600_000L

/** Everything the hints and the device sheet are computed from; null = never known. */
data class Snapshot(
    val now: Long,
    val vpnUp: Boolean?,
    val routes: Timed<RoutesAnswer>?,
    val battery: Timed<BatteryState>?,
    val syncBehind: Timed<Boolean>?,
    val modelsLoaded: Timed<Boolean>?,
    /** When the last /routes attempt failed while the tailnet was up; null after a success. */
    val routesFailedAt: Long? = null,
) {
    fun <T> fresh(t: Timed<T>?): T? = t?.takeIf { now - it.at <= STALE_MS }?.value

    val freshRoutes get() = fresh(routes)
}

/** Hue-fixed status: muted informative, warning costs or needs you, error failure. */
enum class Tone { MUTED, WARNING, ERROR }

/** The host that serves /routes (butternut): its fleet entry, else the answer's own name. */
internal fun routesHost(s: Snapshot, fleet: Fleet): String =
    fleet.hosts.firstOrNull { h -> h.services.any { it.name == "routes" } }?.name
        ?: s.routes?.value?.host?.takeIf { it.isNotEmpty() }
        ?: "butternut"

internal fun dataText(gb: Double) = String.format(java.util.Locale.ROOT, "%.1fG today", gb)

internal fun dataTone(verdict: String?) = if (verdict == "over_pace" || verdict == "used_up") Tone.WARNING else Tone.MUTED
