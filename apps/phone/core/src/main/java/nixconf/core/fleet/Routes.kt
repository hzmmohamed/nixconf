package nixconf.core.fleet

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * How butternut reaches this phone over the tailnet (data usage, decisions 8B + 8C):
 * "lan", "internet" (spends this phone's data and butternut's quota), "relay" (DERP, slow,
 * also spends both) or "idle". Butternut answers GET /routes on its trusted networks
 * (modules/nixos/features/data-usage/routes.py); the phone has no Tailscale API of its own.
 */
data class Route(val route: String, val gbToday: Double?)

/** One online tailnet peer as butternut sees it. */
data class Peer(val name: String, val route: String)

/**
 * A whole /routes answer. [verdict] (the quota verdict: on_track, over_pace, used_up, unset)
 * comes only to the registry's phones, with [you]; [waiting] (agent sessions waiting for the
 * user), [working] (sessions working), [waitingSince] (unix seconds of the oldest wait) and
 * [serverMode] to every tailnet peer (features/phone-status.nix). Null = absent.
 */
data class RoutesAnswer(
    val host: String,
    val peers: List<Peer>,
    val you: Route?,
    val verdict: String?,
    val waiting: Int?,
    val working: Int?,
    val serverMode: Boolean?,
    val waitingSince: Long? = null,
)

internal val fleetJson = Json { ignoreUnknownKeys = true }

internal fun parseObject(body: String): JsonObject? = try {
    fleetJson.parseToJsonElement(body) as? JsonObject
} catch (e: Exception) {
    null
}

internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** A /routes answer; null if it isn't a JSON object. */
fun parseRoutesAnswer(body: String): RoutesAnswer? {
    val root = parseObject(body) ?: return null
    val peers = (root["peers"] as? JsonArray).orEmpty().mapNotNull { p ->
        val o = p as? JsonObject ?: return@mapNotNull null
        val name = o["name"].str() ?: return@mapNotNull null
        Peer(name, o["route"].str() ?: "idle")
    }
    val youObj = root["you"] as? JsonObject
    val you = youObj?.let { y ->
        y["route"].str()?.let { Route(it, (y["gb_today"] as? JsonPrimitive)?.doubleOrNull) }
    }
    return RoutesAnswer(
        host = root["host"].str() ?: "",
        peers = peers,
        you = you,
        verdict = youObj?.get("verdict").str(),
        waiting = (root["waiting"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull,
        working = (root["working"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull,
        serverMode = (root["server_mode"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull,
        waitingSince = (root["waiting_since"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 },
    )
}

/** The `you` entry of a /routes answer; null if absent or not JSON. */
fun parseRoutes(body: String): Route? = parseRoutesAnswer(body)?.you

/** GET of a small JSON endpoint; null when the host is away, slow or answers nonsense. */
internal suspend fun <T> getJson(http: OkHttpClient, url: String, timeoutSeconds: Long, parse: (String) -> T?): T? =
    withContext(Dispatchers.IO) {
        val client = http.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) null else it.body?.string()?.let(parse)
            }
        } catch (e: java.io.IOException) {
            null
        }
    }

/** butternut's /routes (the fleet's `routes` service). */
class RouteClient(private val http: OkHttpClient, private val url: String, private val timeoutSeconds: Long = 5) {
    suspend fun fetchAnswer(): RoutesAnswer? = getJson(http, url, timeoutSeconds, ::parseRoutesAnswer)

    suspend fun fetch(): Route? = fetchAnswer()?.you
}
