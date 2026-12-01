package nixconf.prune.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One channel Prune changed: what it was before Prune first touched it, and what it is now. */
@Serializable
data class Change(
    val pkg: String,
    val app: String,
    val channelId: String,
    val channelName: String,
    /** The last action applied (for the label). */
    val action: Action,
    /** The state before Prune's first change: what Restore goes back to. */
    val before: ChannelState,
    val after: ChannelState,
    /** Epoch millis of the last change. */
    val at: Long,
) {
    val key: String get() = channelKey(pkg, channelId)
}

/**
 * Every channel Prune has changed, one entry per channel, newest first. Changing a channel
 * twice keeps the first [Change.before], so Restore always returns to the state the app had
 * before Prune. Immutable: each operation returns a new log.
 */
@Serializable
data class ChangeLog(val changes: List<Change> = emptyList()) {
    operator fun get(key: String): Change? = changes.firstOrNull { it.key == key }

    fun record(change: Change): ChangeLog {
        val old = get(change.key)
        val merged = if (old == null) change else change.copy(before = old.before)
        val rest = changes.filterNot { it.key == change.key }
        // Back to the original: nothing left to restore.
        return if (merged.after == merged.before) ChangeLog(rest) else ChangeLog(listOf(merged) + rest)
    }

    fun forget(key: String): ChangeLog = ChangeLog(changes.filterNot { it.key == key })

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

        /** Reads a saved log; an unreadable one is empty rather than a crash. */
        fun fromJson(text: String): ChangeLog = runCatching { json.decodeFromString(serializer(), text) }.getOrDefault(ChangeLog())
    }
}
