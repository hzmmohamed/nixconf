package nixconf.prune.model

import kotlinx.serialization.Serializable

// Plain-Kotlin model of another app's notification channel, so sorting, actions and the
// change log are JVM-testable. The Android side (Scanner, Applier) maps NotificationChannel
// to and from these.

/** Android's NotificationManager importance values, mirrored so the model needs no Android. */
object Importance {
    const val NONE = 0
    const val MIN = 1
    const val LOW = 2
    const val DEFAULT = 3
    const val HIGH = 4
}

/** What Prune changes on a channel: its importance and whether it vibrates. */
@Serializable
data class ChannelState(val importance: Int, val vibrates: Boolean) {
    val blocked: Boolean get() = importance == Importance.NONE
    /** Shown in the shade without sound or vibration (Silent, or an app's own quiet channel). */
    val silent: Boolean get() = importance in Importance.MIN..Importance.LOW
}

/** One channel of one app, as scanned. [key] identifies it across scans. */
data class ChannelInfo(
    val pkg: String,
    val app: String,
    val id: String,
    val name: String,
    val description: String,
    val group: String,
    val state: ChannelState,
) {
    val key: String get() = channelKey(pkg, id)
}

fun channelKey(pkg: String, id: String) = "$pkg/$id"

/** How a channel was sorted. */
enum class Verdict { Promo, Unsure, Useful }

/** The bulk actions. */
enum class Action(val label: String, val past: String) {
    /** Importance NONE: the channel never shows. */
    Block("Block", "Blocked"),

    /** Importance LOW: still in the shade, but no sound, vibration or pop-up. */
    Silent("Silent", "Silent"),

    /** Vibration off, sound and importance kept. */
    NoBuzz("No buzz", "No buzz");

    /** The state after this action. Silent never raises a channel that is already quieter. */
    fun applyTo(state: ChannelState): ChannelState = when (this) {
        Block -> state.copy(importance = Importance.NONE)
        Silent -> state.copy(importance = minOf(state.importance, Importance.LOW))
        NoBuzz -> state.copy(vibrates = false)
    }
}
