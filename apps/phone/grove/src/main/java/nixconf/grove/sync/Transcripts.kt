package nixconf.grove.sync

import java.io.File
import java.io.IOException
import java.security.PrivateKey
import javax.crypto.spec.OAEPParameterSpec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import nixconf.grove.ROLE_TRANSCRIPT
import nixconf.grove.Recipient

/** One transcript as diary-brain serves it (protocol §6.2); word timings are left in the cached JSON. */
@Serializable
data class Transcript(
    @SerialName("entry_id") val entryId: String,
    @SerialName("run_id") val runId: String,
    @SerialName("model_id") val modelId: String,
    @SerialName("audio_sha256") val audioSha256: String? = null,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val language: String? = null,
    val sentences: List<Sentence> = emptyList(),
)

@Serializable
data class Sentence(
    val index: Int,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    val text: String,
    val language: String? = null,
    @SerialName("language_prob") val languageProb: Double? = null,
    val confidence: Double? = null,
)

/**
 * The sentence the player is in at [positionMs]: the last one that started at or before it,
 * held through the pause after it until the next one starts. -1 before the first, or with
 * nothing to follow. [sentences] are in time order, as the brain sends them.
 */
fun playingSentence(sentences: List<Sentence>, positionMs: Long): Int {
    var lo = 0
    var hi = sentences.size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (sentences[mid].startMs <= positionMs) {
            found = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return found
}

fun parseTranscript(json: ByteArray): Transcript = BrainJson.decodeFromString(Transcript.serializer(), String(json, Charsets.UTF_8))

/** Transcripts cached sealed (§6.2) as `<root>/<id>/transcript.pdy`, one [ROLE_TRANSCRIPT] frame holding the JSON as sent ([SealedJsonFile]). */
class TranscriptCache(private val root: File, recipients: () -> List<Recipient>, openOaep: OAEPParameterSpec) {
    private val file = SealedJsonFile("transcript.pdy", ROLE_TRANSCRIPT, recipients, openOaep)

    /** Seals [json] for entry [id] (whose directory must exist). Throws when [json] isn't that entry's transcript. */
    fun write(id: String, json: ByteArray) {
        if (parseTranscript(json).entryId != id) throw IOException("transcript is for another entry")
        file.write(File(root, id), json)
    }

    fun has(id: String): Boolean = file.has(File(root, id))

    /** The cached transcript of [id], or null when there is none (or it doesn't open). */
    fun read(id: String, privateKey: PrivateKey): Transcript? = file.read(File(root, id), privateKey)?.let(::parseTranscript)

    fun delete(id: String) = file.delete(File(root, id))
}
