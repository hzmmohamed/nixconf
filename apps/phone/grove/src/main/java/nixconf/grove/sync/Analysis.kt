package nixconf.grove.sync

import java.io.File
import java.security.PrivateKey
import javax.crypto.spec.OAEPParameterSpec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import nixconf.grove.ROLE_ANALYSIS
import nixconf.grove.Recipient

/** The model's guess at a mood (protocol §6.3): it never replaces one the user set. */
@Serializable
data class MoodGuess(val scale: Int? = null, val words: List<String> = emptyList())

/** A name the model found, and the sentence of the analysed transcript it is in. */
@Serializable
data class Mention(
    val kind: String,
    val name: String,
    @SerialName("sentence_idx") val sentenceIdx: Int,
    @SerialName("want_to_return") val wantToReturn: Boolean? = null,
)

/** One analysis as diary-brain serves it (protocol §6.3). [sourceEtag] is the analysed transcript's. */
@Serializable
data class Analysis(
    @SerialName("run_id") val runId: String,
    @SerialName("model_id") val modelId: String,
    @SerialName("source_etag") val sourceEtag: String,
    @SerialName("mood_guess") val moodGuess: MoodGuess? = null,
    val mentions: List<Mention> = emptyList(),
)

fun parseAnalysis(json: ByteArray): Analysis = BrainJson.decodeFromString(Analysis.serializer(), String(json, Charsets.UTF_8))

/** Analyses cached sealed as `<root>/<id>/analysis.pdy`, one [ROLE_ANALYSIS] frame holding the JSON as sent ([SealedJsonFile]). */
class AnalysisCache(private val root: File, recipients: () -> List<Recipient>, openOaep: OAEPParameterSpec) {
    private val file = SealedJsonFile("analysis.pdy", ROLE_ANALYSIS, recipients, openOaep)

    /**
     * Seals [json] for entry [id] (whose directory must exist). Throws when [json] isn't an
     * analysis; it names no entry, so the caller answers for it being [id]'s.
     */
    fun write(id: String, json: ByteArray) {
        parseAnalysis(json)
        file.write(File(root, id), json)
    }

    fun has(id: String): Boolean = file.has(File(root, id))

    /** Changes when [id]'s analysis is rewritten (the file's modified time); 0 when there is none. */
    fun stamp(id: String): Long = File(File(root, id), "analysis.pdy").lastModified()

    /** The cached analysis of [id], or null when there is none (or it doesn't open). */
    fun read(id: String, privateKey: PrivateKey): Analysis? = file.read(File(root, id), privateKey)?.let(::parseAnalysis)

    fun delete(id: String) = file.delete(File(root, id))
}
