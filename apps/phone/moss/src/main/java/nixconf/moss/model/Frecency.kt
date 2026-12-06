package nixconf.moss.model

import kotlin.math.pow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** How often and how lately each entry was opened: each launch adds 1, halving every 7 days. */
class Frecency(private val now: () -> Long) {
    private val halfLife = 7 * 86_400_000.0
    // id -> (score at `at`, at)
    private val data = HashMap<String, Pair<Double, Long>>()

    private fun decayed(score: Double, at: Long) = score * 0.5.pow((now() - at) / halfLife)

    fun record(id: String) {
        val t = now()
        val old = data[id]?.let { decayed(it.first, it.second) } ?: 0.0
        data[id] = (old + 1.0) to t
    }

    fun scores(): Map<String, Double> = data.mapValues { (_, v) -> decayed(v.first, v.second) }

    fun toJson(): String = buildJsonObject {
        data.forEach { (id, v) -> put(id, JsonArray(listOf(JsonPrimitive(v.first), JsonPrimitive(v.second)))) }
    }.toString()

    /** Replaces the state; anything unreadable leaves it empty. */
    fun fromJson(text: String) {
        data.clear()
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return
        root.forEach { (id, v) ->
            val a = v as? JsonArray ?: return@forEach
            val s = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@forEach
            val t = (a.getOrNull(1) as? JsonPrimitive)?.longOrNull ?: return@forEach
            data[id] = s to t
        }
    }
}
