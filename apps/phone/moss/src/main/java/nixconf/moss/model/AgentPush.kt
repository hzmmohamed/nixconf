package nixconf.moss.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Agent pushes: butternut's ntfy topic (modules/nixos/features/ntfy.nix) as Moss notifications.
 * The same protocol as the desktop's agent-ntfy-listen (agent-common.nix): stream
 * `<topic>/json?since=…`, ndjson events (open | keepalive | message), dedupe by id.
 * Pure logic here; the service (data/AgentPushService) holds the connection.
 */

/** One line of ntfy's JSON stream. `time` is the server's clock, unix seconds. */
sealed interface NtfyEvent {
    val time: Long

    data class Open(override val time: Long) : NtfyEvent
    data class Keepalive(override val time: Long) : NtfyEvent
    data class Message(
        val id: String,
        override val time: Long,
        val title: String?,
        val message: String,
        val priority: Int,
        val tags: List<String>,
    ) : NtfyEvent
}

private val json = Json { ignoreUnknownKeys = true }

/** One ndjson line; null for blank lines, other events and anything that isn't ntfy's shape. */
fun parseNtfyLine(line: String): NtfyEvent? {
    if (line.isBlank()) return null
    val o = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return null
    fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
    val time = (o["time"] as? JsonPrimitive)?.longOrNull ?: return null
    return when (str("event")) {
        "open" -> NtfyEvent.Open(time)
        "keepalive" -> NtfyEvent.Keepalive(time)
        "message" -> NtfyEvent.Message(
            id = str("id") ?: return null,
            time = time,
            title = str("title"),
            message = str("message").orEmpty(),
            priority = (o["priority"] as? JsonPrimitive)?.intOrNull ?: 3,
            tags = (o["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
        )
        else -> null
    }
}

/** Which channel a push goes to. */
enum class PushKind { INPUT, DONE, HOST }

/** A push ready to show: [key] is the notification tag, so a newer push for it replaces the last. */
data class AgentPush(val kind: PushKind, val key: String, val title: String, val text: String, val host: String?, val time: Long)

/**
 * agent-notify tags its pushes `robot,<host>`: priority 4+ ("Claude needs input - <project>")
 * is INPUT, the rest ("Claude done - <project>") DONE. Anything untagged by robot ("<host> is
 * up", "<host> is hot") is a HOST alert. Agent pushes are keyed by project, so one project
 * shows one notification (needs input, then done, replace each other); host alerts by title.
 */
fun classify(m: NtfyEvent.Message): AgentPush {
    val agent = "robot" in m.tags
    val kind = when {
        !agent -> PushKind.HOST
        m.priority >= 4 -> PushKind.INPUT
        else -> PushKind.DONE
    }
    val title = m.title?.takeIf { it.isNotBlank() } ?: if (agent) "Agent" else "Fleet"
    val host = if (agent) m.tags.firstOrNull { it != "robot" } else null
    val key = if (agent) "agent:" + title.substringAfter(" - ", title) else "host:$title"
    return AgentPush(kind, key, title, m.message, host, m.time)
}

/** The last [limit] message ids, oldest first; survives restarts as one line per id. */
class SeenIds(initial: List<String> = emptyList(), private val limit: Int = 100) {
    private val ids = ArrayDeque(initial.takeLast(limit))

    /** True the first time an id is offered; false for a repeat. */
    fun add(id: String): Boolean {
        if (id in ids) return false
        ids.addLast(id)
        while (ids.size > limit) ids.removeFirst()
        return true
    }

    fun toList(): List<String> = ids.toList()
}

/** First connect ever: what the desktop listener asks for. */
const val FIRST_SINCE = "10m"

/**
 * The connection's memory: dedupes messages and tracks how far the stream has been read
 * (server time, any event), so a reconnect asks `since=<that>` and loses nothing in between.
 */
class PushState(seen: List<String> = emptyList(), var through: Long? = null) {
    val seen = SeenIds(seen)

    fun since(): String = through?.toString() ?: FIRST_SINCE

    /** The push to show for [e], or null (not a message, or seen before). */
    fun accept(e: NtfyEvent): AgentPush? {
        through = maxOf(through ?: e.time, e.time)
        if (e !is NtfyEvent.Message || !seen.add(e.id)) return null
        return classify(e)
    }
}

/** Wait before reconnect attempt n (1, 2, …): 5 s doubling, at most 5 min. */
fun backoffMs(failures: Int): Long =
    if (failures <= 0) 0L else minOf(5_000L shl minOf(failures - 1, 16), 300_000L)
