package nixconf.phone.butternut

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * How butternut reaches this phone over the tailnet (data usage, decisions
 * 8B + 8C): "lan", "internet" (spends this phone's data and butternut's
 * quota), "relay" (DERP, slow, also spends both) or "idle". Butternut answers
 * GET /routes on its trusted networks (features/data-usage/routes.py); the
 * phone has no Tailscale API of its own.
 */
data class Route(val route: String, val gbToday: Double?)

/** butternut's /routes, over MagicDNS (modules/hosts-registry.nix: tailnet domain). */
const val ROUTES_URL = "http://butternut.tail1a9f7c.ts.net:8193/routes"

private val json = Json { ignoreUnknownKeys = true }

/** The `you` entry of a /routes answer; null if absent or not JSON. */
fun parseRoutes(body: String): Route? {
    val root = try {
        json.parseToJsonElement(body) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: return null
    val you = root["you"] as? JsonObject ?: return null
    val route = (you["route"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return Route(route, (you["gb_today"] as? JsonPrimitive)?.doubleOrNull)
}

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

/** One GET of /routes; null when butternut is away or answers nonsense. */
class RouteClient(private val http: OkHttpClient, private val url: String = ROUTES_URL) {
    suspend fun fetch(): Route? = withContext(Dispatchers.IO) {
        val client = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) null else it.body?.string()?.let(::parseRoutes)
            }
        } catch (e: java.io.IOException) {
            null
        }
    }
}
