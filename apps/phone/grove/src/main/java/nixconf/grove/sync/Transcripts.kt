package nixconf.grove.sync

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.PrivateKey
import javax.crypto.spec.OAEPParameterSpec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import nixconf.grove.EntryKey
import nixconf.grove.FrameReader
import nixconf.grove.FrameWriter
import nixconf.grove.ROLE_TRANSCRIPT
import nixconf.grove.Recipient
import nixconf.grove.readHeader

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

private const val TRANSCRIPT_FILE = "transcript.pdy"
private const val TRANSCRIPT_TMP = "transcript.pdy.tmp"
private const val DEVICE_PREFIX = "device:"

/**
 * Transcripts cached on the phone sealed like everything else (§6.2): `<root>/<id>/transcript.pdy`,
 * one [ROLE_TRANSCRIPT] frame holding the JSON as the brain sent it, under a fresh key wrapped
 * to [recipients] (this phone's own: device + recovery, public keys only, so the sync worker
 * can write it locked). The plaintext never touches disk. Reading needs the device key.
 */
class TranscriptCache(private val root: File, private val recipients: () -> List<Recipient>, private val openOaep: OAEPParameterSpec) {
    /** Seals [json] for entry [id] (whose directory must exist). Throws when [json] isn't that entry's transcript. */
    fun write(id: String, json: ByteArray) {
        val parsed = parseTranscript(json)
        if (parsed.entryId != id) throw IOException("transcript is for another entry")
        val dir = File(root, id)
        if (!dir.isDirectory) throw IOException("no such entry")
        val key = EntryKey.new(recipients())
        val tmp = File(dir, TRANSCRIPT_TMP)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(key.header())
                FrameWriter(out, key, ROLE_TRANSCRIPT).write(json)
                out.fd.sync()
            }
            if (!tmp.renameTo(File(dir, TRANSCRIPT_FILE))) throw IOException("cannot write the transcript")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    fun has(id: String): Boolean = File(File(root, id), TRANSCRIPT_FILE).isFile

    /** The cached transcript of [id], or null when there is none (or it doesn't open). */
    fun read(id: String, privateKey: PrivateKey): Transcript? {
        val file = File(File(root, id), TRANSCRIPT_FILE)
        if (!file.isFile) return null
        return FileInputStream(file).use { input ->
            val header = readHeader(input)
            val key = EntryKey.open(header, privateKey, DEVICE_PREFIX, openOaep)
            val reader = FrameReader(input, key, ROLE_TRANSCRIPT)
            if (!reader.hasNext()) return null
            parseTranscript(reader.next())
        }
    }

    fun delete(id: String) {
        File(File(root, id), TRANSCRIPT_FILE).delete()
    }
}
