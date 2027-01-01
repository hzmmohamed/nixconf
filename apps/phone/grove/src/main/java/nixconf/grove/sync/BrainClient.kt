package nixconf.grove.sync

import java.net.URLEncoder
import java.security.SecureRandom
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// The protocol's calls (docs/plans/2026-11-29-diary-brain-protocol.md §4-§7), one method each.
// Blocking: callers run them on Dispatchers.IO or in the sync worker.

internal val BrainJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/** A non-2xx answer: [code] is the protocol's `error` (§9); Grove branches on it, never on `detail`. */
class BrainError(val status: Int, val code: String, val extra: JsonObject = JsonObject(emptyMap())) : Exception("$status $code") {
    fun long(name: String): Long? = extra[name]?.jsonPrimitive?.longOrNull
}

@Serializable
data class BrainInfo(
    val api: Int,
    @SerialName("recipient_id") val recipientId: String,
    val fingerprint: String,
    @SerialName("public_key_pem") val publicKeyPem: String,
    @SerialName("max_meta_bytes") val maxMetaBytes: Long,
    @SerialName("max_audio_bytes") val maxAudioBytes: Long,
    /** Present from the brain that takes photos (§5.5); null: an older one. */
    @SerialName("max_photo_bytes") val maxPhotoBytes: Long? = null,
)

@Serializable
private data class EnrolBody(
    @SerialName("public_key") val publicKey: String,
    val name: String,
    val app: String,
    @SerialName("app_version") val appVersion: String,
)

@Serializable
data class EnrolResponse(
    @SerialName("request_id") val requestId: String,
    @SerialName("device_id") val deviceId: String,
    val code: String,
    @SerialName("expires_at") val expiresAt: Long,
)

@Serializable
private data class EnrolStatus(val status: String)

@Serializable
data class DeviceInfo(
    @SerialName("device_id") val deviceId: String,
    val name: String,
    @SerialName("enrolled_at") val enrolledAt: Long,
)

@Serializable
data class UploadResult(
    @SerialName("entry_id") val entryId: String,
    val file: String,
    val result: String,
    val sha256: String,
    val rev: Long? = null,
    val size: Long,
)

@Serializable
data class FileRef(val sha256: String, val size: Long, val rev: Long? = null)

@Serializable
data class TranscriptRef(
    val status: String,
    @SerialName("run_id") val runId: String? = null,
    @SerialName("model_id") val modelId: String? = null,
    val etag: String? = null,
    @SerialName("updated_at") val updatedAt: Long? = null,
)

/** The feed's `analysis` (protocol §6.3): the state of the served transcript's analysis. */
@Serializable
data class AnalysisRef(
    val status: String,
    @SerialName("run_id") val runId: String? = null,
    @SerialName("model_id") val modelId: String? = null,
    val etag: String? = null,
    @SerialName("updated_at") val updatedAt: Long? = null,
)

@Serializable
data class FeedEntry(
    @SerialName("entry_id") val entryId: String,
    val seq: Long,
    val meta: FileRef? = null,
    val audio: FileRef? = null,
    val hidden: Boolean = false,
    @SerialName("purge_requested") val purgeRequested: Boolean = false,
    val purged: Boolean = false,
    val transcript: TranscriptRef? = null,
    val analysis: AnalysisRef? = null,
)

@Serializable
data class Changes(val entries: List<FeedEntry>, val next: Long, val more: Boolean)

/** One matching sentence (protocol §6.4). [score] only orders one answer's hits; [via] is `fts`, `semantic` or `both`. */
@Serializable
data class SearchHit(
    @SerialName("entry_id") val entryId: String,
    @SerialName("sentence_idx") val sentenceIdx: Int,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    val text: String,
    val score: Double,
    val via: String,
)

/** Best first. [semantic] false: meaning search was asked for and is unavailable, so these matched words only. */
@Serializable
data class SearchResponse(val hits: List<SearchHit>, val semantic: Boolean = true)

/** The filters the brain applies (§6.4): [from]/[to] are inclusive UTC days. It knows nothing of the user's mood taps. */
data class ServerFilters(
    val from: String? = null,
    val to: String? = null,
    val kind: String? = null,
    val person: String? = null,
    val place: String? = null,
)

/** The brain answers 400 to a longer query (§6.4). */
private const val MAX_QUERY_CHARS = 512

/** Percent-encoded UTF-8; [URLEncoder] alone writes a space as `+`, and a literal `+` as `%2B`. */
private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/** GET transcript or analysis: the JSON as sent (cached sealed as is) and its ETag, or "still the one you have". */
sealed interface EtagFetch {
    data class Fetched(val json: ByteArray, val etag: String) : EtagFetch

    data object NotModified : EtagFetch
}

/**
 * diary-brain's API for one device. [signer] signs every call but `GET /v1/brain` (during
 * pairing it is the pending key). [clock] is the phone's; [clockOffsetMs] is added to it and
 * learnt from a `clock_skew` answer (§3: retry once with the server's time, remember the
 * offset for the session).
 */
class BrainClient(
    private val transport: Transport,
    private val signer: DeviceSigner,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    @Volatile var clockOffsetMs: Long = 0L

    fun brainInfo(): BrainInfo = decode(call("GET", "/v1/brain", null, signed = false))

    fun enrol(name: String, app: String, appVersion: String): EnrolResponse {
        val body = EnrolBody(java.util.Base64.getEncoder().encodeToString(signer.publicKeyDer), name.take(64), app, appVersion)
        return decode(call("POST", "/v1/enrol", BytesBody(BrainJson.encodeToString(EnrolBody.serializer(), body).toByteArray(), JSON_TYPE)))
    }

    /** `pending`, `approved`, `expired`, `rejected` or `unknown` (§4.5). */
    fun enrolStatus(): String = decode<EnrolStatus>(call("GET", "/v1/enrol/status", null)).status

    fun device(): DeviceInfo = decode(call("GET", "/v1/device", null))

    fun putAudio(entryId: String, body: Body): UploadResult = decode(call("PUT", "/v1/entries/$entryId/audio", body))

    fun putPhoto(entryId: String, photoId: String, body: Body): UploadResult = decode(call("PUT", "/v1/entries/$entryId/photos/$photoId", body))

    fun putMeta(entryId: String, rev: Long, body: Body): UploadResult = decode(call("PUT", "/v1/entries/$entryId/meta?rev=$rev", body))

    fun changes(since: Long, limit: Int = 200): Changes = decode(call("GET", "/v1/entries?since=$since&limit=$limit", null))

    fun entry(entryId: String): FeedEntry = decode(call("GET", "/v1/entries/$entryId", null))

    fun transcript(entryId: String, etag: String?): EtagFetch = etagFetch("/v1/entries/$entryId/transcript", etag)

    fun analysis(entryId: String, etag: String?): EtagFetch = etagFetch("/v1/entries/$entryId/analysis", etag)

    fun search(q: String, filters: ServerFilters, mode: String = "both", limit: Int = 50): SearchResponse {
        // Characters as the brain counts them: code points, so a surrogate pair is never split.
        val text = if (q.codePointCount(0, q.length) <= MAX_QUERY_CHARS) q else q.substring(0, q.offsetByCodePoints(0, MAX_QUERY_CHARS))
        val params = listOf(
            "q" to text,
            "limit" to limit.toString(),
            "mode" to mode,
            "from" to filters.from,
            "to" to filters.to,
            "kind" to filters.kind,
            "person" to filters.person,
            "place" to filters.place,
        )
        val query = params.filterNot { it.second.isNullOrEmpty() }.joinToString("&") { "${it.first}=${encode(it.second!!)}" }
        return decode(call("GET", "/v1/search?$query", null))
    }

    private fun etagFetch(target: String, etag: String?): EtagFetch {
        val r = call("GET", target, null, extraHeaders = etag?.let { mapOf("If-None-Match" to it) }.orEmpty())
        if (r.status == 304) return EtagFetch.NotModified
        return EtagFetch.Fetched(r.body, r.headers["etag"] ?: throw BrainError(r.status, "bad_response"))
    }

    fun purgeRequest(entryId: String, requested: Boolean) {
        call(if (requested) "POST" else "DELETE", "/v1/entries/$entryId/purge-request", if (requested) BytesBody(ByteArray(0), OCTET_STREAM) else null)
    }

    private inline fun <reified T> decode(r: HttpResponse): T = try {
        BrainJson.decodeFromString<T>(String(r.body, Charsets.UTF_8))
    } catch (e: IllegalArgumentException) {
        throw BrainError(r.status, "bad_response")
    }

    /** One call; a 2xx or 304 is returned, anything else thrown as [BrainError]. */
    private fun call(method: String, target: String, body: Body?, signed: Boolean = true, extraHeaders: Map<String, String> = emptyMap()): HttpResponse {
        val sha = body?.sha256() ?: DiarySig.EMPTY_SHA256
        var retriedSkew = false
        while (true) {
            val headers = LinkedHashMap(extraHeaders)
            if (signed) headers += DiarySig.headers(signer, method, target, sha, clock() + clockOffsetMs, DiarySig.newNonce(random))
            val r = transport.exchange(HttpRequest(method, target, headers, body))
            if (r.status in 200..299 || r.status == 304) return r
            val error = errorOf(r)
            if (error.code == "clock_skew" && !retriedSkew) {
                val serverTime = error.long("server_time")
                if (serverTime != null) {
                    clockOffsetMs = serverTime - clock()
                    retriedSkew = true
                    continue
                }
            }
            throw error
        }
    }

    private fun errorOf(r: HttpResponse): BrainError {
        val obj = try {
            BrainJson.parseToJsonElement(String(r.body, Charsets.UTF_8)) as? JsonObject
        } catch (e: Exception) {
            null
        }
        val code = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: if (r.status >= 500) "internal" else "bad_response"
        return BrainError(r.status, code, obj ?: JsonObject(emptyMap()))
    }
}
