package nixconf.prune.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The request and reply of peacelily's sort: an OpenAI-compatible chat completion (llama-swap)
 * over channel **metadata only** (app label and package, channel id, name, description,
 * group). Notification contents are never part of it: Prune never reads them.
 */
object AiPrompt {
    const val SYSTEM = """You sort Android notification channels (categories that apps define).
For each channel decide what a user who hates marketing would want:
- "promo": marketing, offers, deals, discounts, recommendations, news digests, re-engagement, rewards nags, surveys.
- "useful": things the user acted on or must know: orders, deliveries, rides, bookings, payments, security codes, messages, calls, reminders, alarms, downloads, media playback, ongoing services.
- "unsure": the name could mean either (e.g. "General", "Updates", "Other").
Names may be in any language, including Arabic. Reply with only a JSON object mapping each channel's "k" to "promo", "useful" or "unsure". No prose."""

    private val json = Json { ignoreUnknownKeys = true }

    /** The chat-completion request body for [channels], keyed by their index in the list. */
    fun request(model: String, channels: List<ChannelInfo>): String {
        val list = buildJsonArray {
            channels.forEachIndexed { i, c ->
                add(
                    buildJsonObject {
                        put("k", i.toString())
                        put("app", c.app)
                        put("package", c.pkg)
                        put("id", c.id)
                        put("name", c.name)
                        if (c.description.isNotBlank()) put("description", c.description)
                        if (c.group.isNotBlank()) put("group", c.group)
                    },
                )
            }
        }
        val body = buildJsonObject {
            put("model", model)
            put("temperature", 0)
            put("stream", false)
            put(
                "messages",
                buildJsonArray {
                    add(buildJsonObject { put("role", "system"); put("content", SYSTEM) })
                    add(buildJsonObject { put("role", "user"); put("content", list.toString()) })
                },
            )
        }
        return body.toString()
    }

    /**
     * The verdicts in a chat-completion [response] for a batch of [count] channels: index ->
     * verdict. Lenient: skips `<think>` blocks and code fences, takes the first JSON object in
     * the text, ignores unknown keys and values. Channels it says nothing about are absent.
     */
    fun parse(response: String, count: Int): Map<Int, Verdict> {
        val content = runCatching {
            val root = json.parseToJsonElement(response).jsonObject
            val choice = (root["choices"] as JsonArray).first().jsonObject
            choice["message"]!!.jsonObject["content"]!!.jsonPrimitive.contentOrNull.orEmpty()
        }.getOrElse { return emptyMap() }
        return parseContent(content, count)
    }

    internal fun parseContent(content: String, count: Int): Map<Int, Verdict> {
        val text = content.replace(Regex("(?s)<think>.*?</think>"), "")
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyMap()
        val obj = runCatching { json.parseToJsonElement(text.substring(start, end + 1)) as JsonObject }.getOrElse { return emptyMap() }
        val out = mutableMapOf<Int, Verdict>()
        for ((k, v) in obj) {
            val i = k.trim().toIntOrNull() ?: continue
            if (i !in 0 until count) continue
            val verdict = when ((v as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()) {
                "promo", "promotional", "marketing" -> Verdict.Promo
                "useful", "important", "keep" -> Verdict.Useful
                "unsure", "unknown", "maybe" -> Verdict.Unsure
                else -> null
            } ?: continue
            out[i] = verdict
        }
        return out
    }

    /** What the cache compares to decide a channel must be asked about again. */
    fun fingerprint(c: ChannelInfo): String = "${c.name}\u0000${c.description}\u0000${c.group}".hashCode().toString(16)
}
