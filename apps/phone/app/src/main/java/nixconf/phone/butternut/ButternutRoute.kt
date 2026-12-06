package nixconf.phone.butternut

import java.util.Locale
import nixconf.core.fleet.Route

// Route, parseRoutes and RouteClient live in :core (nixconf.core.fleet), shared with Moss.

/** butternut's /routes, over MagicDNS (modules/hosts-registry.nix: tailnet domain). */
const val ROUTES_URL = "http://butternut.tail1a9f7c.ts.net:8193/routes"

fun isCostly(r: Route?): Boolean = r != null && (r.route == "internet" || r.route == "relay")

/** Tile subtitle and whether the tile is lit (only while the route spends data). */
fun tileLabel(r: Route?): Pair<String, Boolean> {
    if (r == null) return "Not reachable" to false
    val name = when (r.route) {
        "lan" -> "LAN"
        "internet" -> "Internet"
        "relay" -> "Relay"
        else -> "Idle"
    }
    val gb = r.gbToday
    return if (isCostly(r) && gb != null) "$name · ${String.format(Locale.ROOT, "%.1f", gb)} GB" to true else name to isCostly(r)
}

fun shouldNotify(r: Route?): Boolean = isCostly(r)

enum class NoticeAction { POST, CANCEL, KEEP }

/** A failed fetch (butternut away for a moment) leaves the notice as it is. */
fun noticeAction(r: Route?): NoticeAction = when {
    r == null -> NoticeAction.KEEP
    isCostly(r) -> NoticeAction.POST
    else -> NoticeAction.CANCEL
}

/**
 * Right after a network change Tailscale may still show the old path (or
 * none): a non-costly or failed answer is checked once more a little later.
 */
fun needsRetry(r: Route?): Boolean = r == null || !isCostly(r)

fun noticeText(r: Route): String {
    val tail = " Clears when you're back on Wi-Fi."
    return if (r.route == "relay") {
        "Butternut reaches this phone through a relay: slow, and it uses your data and its quota.$tail"
    } else {
        val gb = r.gbToday?.let { ": ${String.format(Locale.ROOT, "%.1f", it)} GB today" } ?: ""
        "T3 and sync to butternut use your data and its quota$gb.$tail"
    }
}
