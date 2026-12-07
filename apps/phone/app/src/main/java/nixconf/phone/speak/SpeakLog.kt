package nixconf.phone.speak

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The last finished Speak, for Pollen's screen: [via] is "speak" (menu, share) or "engine" (system TTS). */
@Serializable
data class SpeakRun(val atMs: Long, val via: String, val voice: String, val stats: SpeechStats)

/**
 * `last.json` in [dir], written by the `:tts` process and read by the app
 * screen in the main process (a file, not SharedPreferences: two processes).
 */
class SpeakLog(private val dir: File) {
    private val file = File(dir, "last.json")

    fun record(run: SpeakRun) {
        dir.mkdirs()
        val tmp = File(dir, "last.json.tmp")
        tmp.writeText(json.encodeToString(SpeakRun.serializer(), run))
        tmp.renameTo(file)
    }

    fun last(): SpeakRun? = try {
        if (file.isFile) json.decodeFromString(SpeakRun.serializer(), file.readText()) else null
    } catch (e: Exception) {
        null
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** "first audio 1.4 s (load 0.8 s) · RTF 0.62 · 41 s of speech". */
fun SpeechStats.describe(): String {
    fun sec(ms: Long) = "%.1f s".format(ms / 1000.0)
    val load = if (loadMs > 0) " (load ${sec(loadMs)})" else ""
    return "first audio ${sec(firstAudioMs)}$load · RTF ${"%.2f".format(rtf)} · ${audioSec.toInt()} s of speech"
}
