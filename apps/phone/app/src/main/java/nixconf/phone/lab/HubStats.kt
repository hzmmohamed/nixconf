package nixconf.phone.lab

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * What the training lab hub says it holds (GET <lab>/api/stats); a null
 * count is one the hub did not send. [fromPhone] counts every phone's drafts
 * (they all upload as origin "phone").
 */
data class HubStats(
    val fromPhone: Int?,
    val total: Int?,
    val suspects: Int?,
    val cards: Int?,
    /** The correction game page, played in the browser. */
    val gameUrl: String,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Parses an /api/stats answer leniently (unknown keys ignored, missing ones null); null if it is not a JSON object. */
        fun parse(lab: String, body: String): HubStats? {
            val root = try {
                json.parseToJsonElement(body) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return null
            val drafts = root["drafts"] as? JsonObject
            val origins = drafts?.get("by_origin") as? JsonObject
            val path = (root["game_path"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.startsWith("/") } ?: "/"
            return HubStats(
                fromPhone = origins.int("phone"),
                total = drafts.int("total"),
                suspects = root.int("suspects"),
                cards = root.int("cards"),
                gameUrl = lab.trimEnd('/') + path,
            )
        }

        private fun JsonObject?.int(key: String): Int? = (this?.get(key) as? JsonPrimitive)?.intOrNull
    }
}

/** Fetches [HubStats]; null when the hub is away, has no stats yet (404) or answers nonsense. */
class HubStatsClient(private val http: OkHttpClient) {
    suspend fun fetch(lab: String): HubStats? = withContext(Dispatchers.IO) {
        val client = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        try {
            client.newCall(Request.Builder().url("${lab.trimEnd('/')}/api/stats").build()).execute().use {
                if (!it.isSuccessful) null else it.body?.string()?.let { body -> HubStats.parse(lab, body) }
            }
        } catch (e: java.io.IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null // a malformed lab URL
        }
    }
}
