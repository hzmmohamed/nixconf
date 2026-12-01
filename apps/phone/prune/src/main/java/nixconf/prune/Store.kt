package nixconf.prune

import android.content.Context
import androidx.core.content.edit
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import nixconf.prune.model.ChangeLog
import nixconf.prune.model.Verdict

/** peacelily's sort of one channel, kept until its name, description or group changes. */
@Serializable
data class CachedVerdict(val fingerprint: String, val verdict: Verdict)

/**
 * What Prune keeps, all in its private storage (backup off): the change log (what Restore
 * returns to), peacelily's verdicts, and the model server settings.
 */
class Store(context: Context) {
    private val dir = context.filesDir
    private val prefs = context.getSharedPreferences("prune", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val cacheSerializer = MapSerializer(String.serializer(), CachedVerdict.serializer())

    var serverUrl: String
        get() = prefs.getString("server", null) ?: DEFAULT_SERVER
        set(v) = prefs.edit { putString("server", v.trim()) }

    var model: String
        get() = prefs.getString("model", null) ?: DEFAULT_MODEL
        set(v) = prefs.edit { putString("model", v.trim()) }

    fun loadLog(): ChangeLog = read("changes.json")?.let(ChangeLog::fromJson) ?: ChangeLog()

    fun saveLog(log: ChangeLog) = write("changes.json", log.toJson())

    fun loadVerdicts(): Map<String, CachedVerdict> =
        read("ai-verdicts.json")?.let { runCatching { json.decodeFromString(cacheSerializer, it) }.getOrNull() }.orEmpty()

    fun saveVerdicts(v: Map<String, CachedVerdict>) = write("ai-verdicts.json", json.encodeToString(cacheSerializer, v))

    private fun read(name: String): String? = File(dir, name).takeIf { it.exists() }?.readText()

    // Write-then-rename, so a kill mid-write never leaves half a change log.
    private fun write(name: String, text: String) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        tmp.renameTo(File(dir, name))
    }

    companion object {
        /** peacelily's llama-swap on the tailnet (modules/nixos/features/ai-server.nix, port 9292). */
        const val DEFAULT_SERVER = "http://peacelily.tail1a9f7c.ts.net:9292/v1"

        /** The resident small model (never unloaded), so a sort doesn't evict a chat model. */
        const val DEFAULT_MODEL = "qwen3.5:4b"
    }
}
